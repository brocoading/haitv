package com.example.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteAction
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class HaiTvMediaService : Service() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private lateinit var mediaSession: MediaSession
  private lateinit var notificationManager: NotificationManager
  private lateinit var audioManager: AudioManager
  private var wakeLock: PowerManager.WakeLock? = null
  private var audioFocusRequest: AudioFocusRequest? = null
  private var hasAudioFocus = false
  private var isForegroundActive = false

  private var cachedArtworkUrl: String = ""
  private var cachedArtworkBitmap: Bitmap? = null
  private var fallbackArtworkBitmap: Bitmap? = null
  private var artworkJob: Job? = null

  private val noisyReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
          HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
        }
      }
    }
  private var noisyReceiverRegistered = false

  private val audioFocusListener =
    AudioManager.OnAudioFocusChangeListener { focusChange ->
      when (focusChange) {
        AudioManager.AUDIOFOCUS_LOSS,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
        -> {
          hasAudioFocus = false
          HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
        }
        AudioManager.AUDIOFOCUS_GAIN -> hasAudioFocus = true
      }
    }

  override fun onCreate() {
    super.onCreate()
    notificationManager = getSystemService(NotificationManager::class.java)
    audioManager = getSystemService(AudioManager::class.java)
    fallbackArtworkBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_haitv_logo)

    createNotificationChannelIfNeeded()

    mediaSession =
      MediaSession(this, "HaiTvMediaSession").apply {
        @Suppress("DEPRECATION")
        setFlags(
          MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
            MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
        )
        setCallback(
          object : MediaSession.Callback() {
            override fun onPlay() {
              requestAudioFocusIfNeeded()
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PLAY)
            }

            override fun onPause() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
            }

            override fun onRewind() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.REWIND)
            }

            override fun onFastForward() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.FAST_FORWARD)
            }

            override fun onSkipToPrevious() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.REWIND)
            }

            override fun onSkipToNext() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.FAST_FORWARD)
            }

            override fun onSeekTo(pos: Long) {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.SEEK_TO, pos)
            }

            override fun onStop() {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.STOP)
              stopMediaSessionAndService()
            }
          },
        )
      }

    serviceScope.launch {
      HaiTvMediaCoordinator.snapshot.collectLatest { snapshot ->
        if (snapshot.hasActiveMedia) {
          syncSessionAndNotification(snapshot)
        } else if (isForegroundActive) {
          stopMediaSessionAndService()
        }
      }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_PLAY -> {
        requestAudioFocusIfNeeded()
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PLAY)
      }
      ACTION_PAUSE -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
      ACTION_TOGGLE_PLAY_PAUSE -> {
        if (!HaiTvMediaCoordinator.snapshot.value.isPlaying) {
          requestAudioFocusIfNeeded()
        }
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.TOGGLE_PLAY_PAUSE)
      }
      ACTION_REWIND -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.REWIND)
      ACTION_FAST_FORWARD -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.FAST_FORWARD)
      ACTION_STOP -> {
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.STOP)
        stopMediaSessionAndService()
        return START_NOT_STICKY
      }
      else -> {
        val current = HaiTvMediaCoordinator.snapshot.value
        if (current.hasActiveMedia) {
          syncSessionAndNotification(current)
        } else {
          // Ensure startForegroundService contract is honored if started right as media cleared
          val notification = buildNotification(current)
          startForegroundCompat(notification)
          stopMediaSessionAndService()
          return START_NOT_STICKY
        }
      }
    }
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    super.onDestroy()
    unregisterNoisyReceiver()
    abandonAudioFocus()
    releaseWakeLock()
    mediaSession.isActive = false
    mediaSession.release()
    serviceScope.cancel()
  }

  private fun syncSessionAndNotification(snapshot: MediaPlaybackSnapshot) {
    if (snapshot.isPlaying) {
      requestAudioFocusIfNeeded()
      registerNoisyReceiver()
      acquireWakeLock()
    } else {
      unregisterNoisyReceiver()
      releaseWakeLock()
    }

    if (snapshot.artworkUrl.isNotBlank() && snapshot.artworkUrl != cachedArtworkUrl) {
      loadArtworkAsync(snapshot.artworkUrl)
    } else if (snapshot.artworkUrl.isBlank()) {
      cachedArtworkUrl = ""
      cachedArtworkBitmap = null
    }

    val artwork = cachedArtworkBitmap ?: fallbackArtworkBitmap
    val metadataBuilder =
      MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, snapshot.title.ifBlank { getString(R.string.default_media_title) })
        .putString(
          MediaMetadata.METADATA_KEY_ARTIST,
          snapshot.subtitle.ifBlank { getString(R.string.default_media_subtitle) },
        )
        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, snapshot.title.ifBlank { getString(R.string.default_media_title) })
        .putString(
          MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
          snapshot.subtitle.ifBlank { getString(R.string.default_media_subtitle) },
        )
    if (snapshot.durationMs > 0L) {
      metadataBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs)
    }
    if (artwork != null) {
      metadataBuilder.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
      metadataBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
    }

    val actions =
      PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_REWIND or
        PlaybackState.ACTION_FAST_FORWARD or
        PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_STOP

    val playbackState =
      PlaybackState.Builder()
        .setActions(actions)
        .setState(
          if (snapshot.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
          snapshot.currentPositionMs,
          if (snapshot.isPlaying) 1.0f else 0.0f,
        )
        .build()

    mediaSession.setMetadata(metadataBuilder.build())
    mediaSession.setPlaybackState(playbackState)
    mediaSession.isActive = true

    val notification = buildNotification(snapshot)
    if (!isForegroundActive) {
      startForegroundCompat(notification)
    } else {
      notificationManager.notify(NOTIFICATION_ID, notification)
    }
  }

  private fun startForegroundCompat(notification: Notification) {
    val type =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
      } else {
        0
      }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    isForegroundActive = true
  }

  private fun stopMediaSessionAndService() {
    unregisterNoisyReceiver()
    abandonAudioFocus()
    releaseWakeLock()
    mediaSession.isActive = false
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    isForegroundActive = false
    stopSelf()
  }

  private fun buildNotification(snapshot: MediaPlaybackSnapshot): Notification {
    val contentIntent =
      PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val rewindAction =
      Notification.Action.Builder(
        Icon.createWithResource(this, R.drawable.ic_media_rewind_10),
        getString(R.string.media_action_rewind),
        servicePendingIntent(ACTION_REWIND, 101),
      ).build()

    val playPauseAction =
      if (snapshot.isPlaying) {
        Notification.Action.Builder(
          Icon.createWithResource(this, R.drawable.ic_media_pause),
          getString(R.string.media_action_pause),
          servicePendingIntent(ACTION_PAUSE, 102),
        ).build()
      } else {
        Notification.Action.Builder(
          Icon.createWithResource(this, R.drawable.ic_media_play),
          getString(R.string.media_action_play),
          servicePendingIntent(ACTION_PLAY, 103),
        ).build()
      }

    val forwardAction =
      Notification.Action.Builder(
        Icon.createWithResource(this, R.drawable.ic_media_forward_10),
        getString(R.string.media_action_forward),
        servicePendingIntent(ACTION_FAST_FORWARD, 104),
      ).build()

    val stopAction =
      Notification.Action.Builder(
        Icon.createWithResource(this, R.drawable.ic_media_stop),
        getString(R.string.media_action_stop),
        servicePendingIntent(ACTION_STOP, 105),
      ).build()

    val mediaStyle =
      Notification.MediaStyle()
        .setMediaSession(mediaSession.sessionToken)
        .setShowActionsInCompactView(0, 1, 2)

    val builder =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Notification.Builder(this, CHANNEL_ID)
      } else {
        @Suppress("DEPRECATION")
        Notification.Builder(this)
      }

    val artwork = cachedArtworkBitmap ?: fallbackArtworkBitmap
    return builder
      .setSmallIcon(R.drawable.ic_media_tv_notif)
      .setLargeIcon(artwork)
      .setContentTitle(snapshot.title.ifBlank { getString(R.string.default_media_title) })
      .setContentText(snapshot.subtitle.ifBlank { getString(R.string.default_media_subtitle) })
      .setContentIntent(contentIntent)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setOngoing(snapshot.isPlaying)
      .setOnlyAlertOnce(true)
      .addAction(rewindAction)
      .addAction(playPauseAction)
      .addAction(forwardAction)
      .addAction(stopAction)
      .setStyle(mediaStyle)
      .build()
  }

  private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
    val intent = Intent(this, HaiTvMediaService::class.java).apply { this.action = action }
    return PendingIntent.getService(
      this,
      requestCode,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  private fun createNotificationChannelIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.media_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = getString(R.string.media_channel_description)
          lockscreenVisibility = Notification.VISIBILITY_PUBLIC
          setShowBadge(false)
        }
      notificationManager.createNotificationChannel(channel)
    }
  }

  private fun loadArtworkAsync(urlString: String) {
    cachedArtworkUrl = urlString
    artworkJob?.cancel()
    artworkJob =
      serviceScope.launch(Dispatchers.IO) {
        val decoded =
          runCatching {
            val connection =
              (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
                instanceFollowRedirects = true
              }
            connection.inputStream.use { stream -> BitmapFactory.decodeStream(stream) }
          }.getOrNull()
        if (decoded != null && cachedArtworkUrl == urlString) {
          cachedArtworkBitmap = decoded
          val current = HaiTvMediaCoordinator.snapshot.value
          if (current.hasActiveMedia) {
            serviceScope.launch { syncSessionAndNotification(current) }
          }
        }
      }
  }

  private fun requestAudioFocusIfNeeded() {
    if (hasAudioFocus) return
    val result =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val attrs =
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val req =
          AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = req
        audioManager.requestAudioFocus(req)
      } else {
        @Suppress("DEPRECATION")
        audioManager.requestAudioFocus(
          audioFocusListener,
          AudioManager.STREAM_MUSIC,
          AudioManager.AUDIOFOCUS_GAIN,
        )
      }
    hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
  }

  private fun abandonAudioFocus() {
    if (!hasAudioFocus) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
    } else {
      @Suppress("DEPRECATION")
      audioManager.abandonAudioFocus(audioFocusListener)
    }
    hasAudioFocus = false
  }

  private fun registerNoisyReceiver() {
    if (noisyReceiverRegistered) return
    val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(noisyReceiver, filter, RECEIVER_NOT_EXPORTED)
    } else {
      registerReceiver(noisyReceiver, filter)
    }
    noisyReceiverRegistered = true
  }

  private fun unregisterNoisyReceiver() {
    if (!noisyReceiverRegistered) return
    runCatching { unregisterReceiver(noisyReceiver) }
    noisyReceiverRegistered = false
  }

  private fun acquireWakeLock() {
    if (wakeLock == null) {
      val pm = getSystemService(PowerManager::class.java)
      wakeLock =
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HaiTV::MediaPlaybackWakeLock").apply {
          setReferenceCounted(false)
        }
    }
    if (wakeLock?.isHeld == false) {
      wakeLock?.acquire(4 * 60 * 60 * 1000L)
    }
  }

  private fun releaseWakeLock() {
    if (wakeLock?.isHeld == true) {
      runCatching { wakeLock?.release() }
    }
  }

  companion object {
    const val CHANNEL_ID = "haitv_media_playback"
    const val NOTIFICATION_ID = 4102

    const val ACTION_SYNC_STATE = "com.example.media.ACTION_SYNC_STATE"
    const val ACTION_PLAY = "com.example.media.ACTION_PLAY"
    const val ACTION_PAUSE = "com.example.media.ACTION_PAUSE"
    const val ACTION_TOGGLE_PLAY_PAUSE = "com.example.media.ACTION_TOGGLE_PLAY_PAUSE"
    const val ACTION_REWIND = "com.example.media.ACTION_REWIND"
    const val ACTION_FAST_FORWARD = "com.example.media.ACTION_FAST_FORWARD"
    const val ACTION_STOP = "com.example.media.ACTION_STOP"

    @RequiresApi(Build.VERSION_CODES.O)
    fun buildPipRemoteActions(context: Context, isPlaying: Boolean): List<RemoteAction> {
      fun actionIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(context, HaiTvMediaService::class.java).apply { this.action = action }
        return PendingIntent.getService(
          context,
          code,
          intent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      }

      val rewind =
        RemoteAction(
          Icon.createWithResource(context, R.drawable.ic_media_rewind_10),
          context.getString(R.string.media_action_rewind),
          context.getString(R.string.media_action_rewind),
          actionIntent(ACTION_REWIND, 201),
        )

      val playPause =
        if (isPlaying) {
          RemoteAction(
            Icon.createWithResource(context, R.drawable.ic_media_pause),
            context.getString(R.string.media_action_pause),
            context.getString(R.string.media_action_pause),
            actionIntent(ACTION_TOGGLE_PLAY_PAUSE, 202),
          )
        } else {
          RemoteAction(
            Icon.createWithResource(context, R.drawable.ic_media_play),
            context.getString(R.string.media_action_play),
            context.getString(R.string.media_action_play),
            actionIntent(ACTION_TOGGLE_PLAY_PAUSE, 202),
          )
        }

      val forward =
        RemoteAction(
          Icon.createWithResource(context, R.drawable.ic_media_forward_10),
          context.getString(R.string.media_action_forward),
          context.getString(R.string.media_action_forward),
          actionIntent(ACTION_FAST_FORWARD, 203),
        )

      return listOf(rewind, playPause, forward)
    }
  }
}
