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
import android.graphics.ImageDecoder
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.graphics.scale
import com.example.MainActivity
import com.example.R
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class HaiTvMediaService : Service() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private lateinit var mediaSession: MediaSession
  private lateinit var notificationManager: NotificationManager
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var isForegroundActive = false

  private var cachedArtworkUrl: String = ""
  private var cachedArtworkBitmap: Bitmap? = null
  private var fallbackArtworkBitmap: Bitmap? = null
  private var artworkJob: Job? = null
  private var pendingStopJob: Job? = null
  private var lastMetaTitle: String = ""
  private var lastMetaSubtitle: String = ""
  private var lastMetaDurationMs: Long = -1L
  private var lastMetaArtwork: Bitmap? = null
  private var lastNotifIsPlaying: Boolean? = null
  private var lastStateIsPlaying: Boolean? = null
  private var lastStatePositionMs: Long = -1L
  private var lastStateUpdateElapsedMs: Long = 0L
  private var lastStateActions: Long = 0L

  private val noisyReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
          HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
        }
      }
    }
  private var noisyReceiverRegistered = false

  override fun onCreate() {
    super.onCreate()
    notificationManager = getSystemService(NotificationManager::class.java)
    fallbackArtworkBitmap = decodeBoundedFallbackArtwork()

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
          pendingStopJob?.cancel()
          pendingStopJob = null
          syncSessionAndNotification(snapshot)
        } else if (isForegroundActive) {
          scheduleDebouncedStop()
        }
      }
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val action = intent?.action
    when (action) {
      ACTION_PLAY -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PLAY)
      ACTION_PAUSE -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
      ACTION_TOGGLE_PLAY_PAUSE ->
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.TOGGLE_PLAY_PAUSE)
      ACTION_REWIND -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.REWIND)
      ACTION_FAST_FORWARD -> HaiTvMediaCoordinator.dispatchCommand(MediaCommand.FAST_FORWARD)
      ACTION_REFRESH_NOTIFICATION -> {
        lastNotifIsPlaying = null
      }
      ACTION_STOP -> {
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.STOP)
        stopMediaSessionAndService()
        return START_NOT_STICKY
      }
    }

    val current = HaiTvMediaCoordinator.snapshot.value
    if (current.hasActiveMedia) {
      pendingStopJob?.cancel()
      pendingStopJob = null
      syncSessionAndNotification(current)
    } else if (!isForegroundActive || action == ACTION_SYNC_STATE || action == ACTION_REFRESH_NOTIFICATION) {
      if (!isForegroundActive) {
        startForegroundCompat(buildNotification(current))
      }
      scheduleDebouncedStop()
    }
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    super.onDestroy()
    pendingStopJob?.cancel()
    pendingStopJob = null
    artworkJob?.cancel()
    artworkJob = null
    HaiTvMediaCoordinator.markServiceStopped()
    unregisterNoisyReceiver()
    releasePlaybackLocks()
    mediaSession.isActive = false
    mediaSession.release()
    serviceScope.cancel()
  }

  private fun scheduleDebouncedStop() {
    if (pendingStopJob?.isActive == true) return
    pendingStopJob =
      serviceScope.launch {
        delay(1500L)
        if (!HaiTvMediaCoordinator.snapshot.value.hasActiveMedia) {
          stopMediaSessionAndService()
        }
      }
  }

  private fun syncSessionAndNotification(snapshot: MediaPlaybackSnapshot) {
    if (snapshot.isPlaying) {
      registerNoisyReceiver()
      acquirePlaybackLocks()
    } else {
      unregisterNoisyReceiver()
      releasePlaybackLocks()
    }

    if (snapshot.artworkUrl.isNotBlank() && snapshot.artworkUrl != cachedArtworkUrl) {
      loadArtworkAsync(snapshot.artworkUrl)
    } else if (snapshot.artworkUrl.isBlank()) {
      artworkJob?.cancel()
      artworkJob = null
      cachedArtworkUrl = ""
      cachedArtworkBitmap = null
    }

    val artwork =
      if (snapshot.artworkUrl.isNotBlank() && snapshot.artworkUrl == cachedArtworkUrl) {
        cachedArtworkBitmap ?: fallbackArtworkBitmap
      } else {
        fallbackArtworkBitmap
      }
    val resolvedTitle = snapshot.title.ifBlank { getString(R.string.default_media_title) }
    val resolvedSubtitle = snapshot.subtitle.ifBlank { getString(R.string.default_media_subtitle) }
    val metadataChanged =
      resolvedTitle != lastMetaTitle ||
        resolvedSubtitle != lastMetaSubtitle ||
        snapshot.durationMs != lastMetaDurationMs ||
        artwork !== lastMetaArtwork

    if (metadataChanged) {
      val metadataBuilder =
        MediaMetadata.Builder()
          .putString(MediaMetadata.METADATA_KEY_TITLE, resolvedTitle)
          .putString(MediaMetadata.METADATA_KEY_ARTIST, resolvedSubtitle)
          .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, resolvedTitle)
          .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, resolvedSubtitle)
      if (snapshot.durationMs > 0L) {
        metadataBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs)
      }
      if (artwork != null) {
        metadataBuilder.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
        metadataBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
      }
      mediaSession.setMetadata(metadataBuilder.build())
      lastMetaTitle = resolvedTitle
      lastMetaSubtitle = resolvedSubtitle
      lastMetaDurationMs = snapshot.durationMs
      lastMetaArtwork = artwork
    }

    val baseActions =
      PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_REWIND or
        PlaybackState.ACTION_FAST_FORWARD or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
        PlaybackState.ACTION_SKIP_TO_NEXT or
        PlaybackState.ACTION_STOP
    val actions =
      if (snapshot.durationMs > 0L) {
        baseActions or PlaybackState.ACTION_SEEK_TO
      } else {
        baseActions
      }

    val elapsedNow = SystemClock.elapsedRealtime()
    val expectedInterpolatedPos =
      if (lastStateIsPlaying == true && lastStatePositionMs >= 0L) {
        lastStatePositionMs + (elapsedNow - lastStateUpdateElapsedMs).coerceAtLeast(0L)
      } else {
        lastStatePositionMs
      }
    val positionDrifted =
      lastStatePositionMs < 0L ||
        if (snapshot.isPlaying) {
          abs(snapshot.currentPositionMs - expectedInterpolatedPos) > 2500L
        } else {
          abs(snapshot.currentPositionMs - lastStatePositionMs) > 200L
        }
    val stateChanged =
      lastStateIsPlaying != snapshot.isPlaying ||
        lastStateActions != actions ||
        positionDrifted

    if (stateChanged) {
      val playbackState =
        PlaybackState.Builder()
          .setActions(actions)
          .setState(
            if (snapshot.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
            snapshot.currentPositionMs,
            if (snapshot.isPlaying) 1.0f else 0.0f,
            elapsedNow,
          )
          .build()

      mediaSession.setPlaybackState(playbackState)
      lastStateIsPlaying = snapshot.isPlaying
      lastStatePositionMs = snapshot.currentPositionMs
      lastStateUpdateElapsedMs = elapsedNow
      lastStateActions = actions
    }
    mediaSession.isActive = true

    val notificationChanged = !isForegroundActive || metadataChanged || lastNotifIsPlaying != snapshot.isPlaying
    if (notificationChanged) {
      lastNotifIsPlaying = snapshot.isPlaying
      val notification = buildNotification(snapshot)
      if (!isForegroundActive) {
        startForegroundCompat(notification)
      } else {
        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
      }
    }
  }

  private fun decodeBoundedFallbackArtwork(): Bitmap? =
    runCatching {
      val decoded = BitmapFactory.decodeResource(resources, R.drawable.ic_haitv_logo) ?: return@runCatching null
      val maxDim = 256
      if (decoded.width <= maxDim && decoded.height <= maxDim) {
        decoded
      } else {
        val scale = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height)
        val scaledW = (decoded.width * scale).toInt().coerceAtLeast(1)
        val scaledH = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = decoded.scale(scaledW, scaledH)
        if (scaled !== decoded) {
          decoded.recycle()
        }
        scaled
      }
    }.getOrNull()

  private fun startForegroundCompat(notification: Notification) {
    val type =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
      } else {
        0
      }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    isForegroundActive = true
    HaiTvMediaCoordinator.markServiceRunning()
  }

  private fun stopMediaSessionAndService() {
    pendingStopJob?.cancel()
    pendingStopJob = null
    unregisterNoisyReceiver()
    releasePlaybackLocks()
    artworkJob?.cancel()
    artworkJob = null
    cachedArtworkUrl = ""
    cachedArtworkBitmap = null
    lastNotifIsPlaying = null
    lastStateIsPlaying = null
    lastStatePositionMs = -1L
    lastStateUpdateElapsedMs = 0L
    lastStateActions = 0L
    lastMetaTitle = ""
    lastMetaSubtitle = ""
    lastMetaDurationMs = -1L
    lastMetaArtwork = null
    mediaSession.isActive = false
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    isForegroundActive = false
    HaiTvMediaCoordinator.markServiceStopped()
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

    val artwork =
      if (snapshot.artworkUrl.isNotBlank() && snapshot.artworkUrl == cachedArtworkUrl) {
        cachedArtworkBitmap ?: fallbackArtworkBitmap
      } else {
        fallbackArtworkBitmap
      }
    return builder
      .setSmallIcon(R.drawable.ic_media_tv_notif)
      .setLargeIcon(artwork)
      .setContentTitle(snapshot.title.ifBlank { getString(R.string.default_media_title) })
      .setContentText(snapshot.subtitle.ifBlank { getString(R.string.default_media_subtitle) })
      .setContentIntent(contentIntent)
      .setCategory(Notification.CATEGORY_TRANSPORT)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setShowWhen(false)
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
    cachedArtworkBitmap = null
    artworkJob?.cancel()
    artworkJob =
      serviceScope.launch(Dispatchers.IO) {
        val decoded =
          runCatching {
            if (urlString.endsWith(".svg", ignoreCase = true)) return@runCatching null
            val connection =
              (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) HaiTV/1.0")
                setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*")
              }
            try {
              if (connection.responseCode !in 200..299) return@runCatching null
              val contentType = connection.contentType.orEmpty()
              if (contentType.contains("svg", ignoreCase = true)) return@runCatching null
              val bytes =
                connection.inputStream.use { stream ->
                  val out = ByteArrayOutputStream()
                  val buf = ByteArray(8192)
                  var total = 0
                  val maxBytes = 2 * 1024 * 1024
                  while (total < maxBytes) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                  }
                  out.toByteArray()
                }
              decodeArtworkBytes(bytes, 256, 256)
            } finally {
              connection.disconnect()
            }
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

  private fun decodeArtworkBytes(bytes: ByteArray, maxW: Int, maxH: Int): Bitmap? {
    if (bytes.isEmpty()) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val imageDecoderBitmap =
        runCatching {
          val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
          ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val srcW = info.size.width.coerceAtLeast(1)
            val srcH = info.size.height.coerceAtLeast(1)
            if (srcW > maxW || srcH > maxH) {
              val scale = minOf(maxW.toFloat() / srcW.toFloat(), maxH.toFloat() / srcH.toFloat())
              decoder.setTargetSize(
                (srcW * scale).toInt().coerceAtLeast(1),
                (srcH * scale).toInt().coerceAtLeast(1),
              )
            }
          }
        }.getOrNull()
      if (imageDecoderBitmap != null) return imageDecoderBitmap
    }
    return decodeSampledBitmap(bytes, maxW, maxH)
  }

  private fun decodeSampledBitmap(bytes: ByteArray, maxW: Int, maxH: Int): Bitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while ((bounds.outWidth / sampleSize) > maxW * 2 || (bounds.outHeight / sampleSize) > maxH * 2) {
      sampleSize *= 2
    }
    val opts =
      BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
      }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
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

  private fun acquirePlaybackLocks() {
    runCatching {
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
    runCatching {
      if (wifiLock == null) {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val mode =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
          } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
          }
        wifiLock =
          wm?.createWifiLock(mode, "HaiTV::MediaPlaybackWifiLock")?.apply {
            setReferenceCounted(false)
          }
      }
      if (wifiLock?.isHeld == false) {
        wifiLock?.acquire()
      }
    }
  }

  private fun releasePlaybackLocks() {
    if (wakeLock?.isHeld == true) {
      runCatching { wakeLock?.release() }
    }
    if (wifiLock?.isHeld == true) {
      runCatching { wifiLock?.release() }
    }
  }

  companion object {
    const val CHANNEL_ID = "haitv_media_playback"
    const val NOTIFICATION_ID = 4102

    const val ACTION_SYNC_STATE = "com.example.media.ACTION_SYNC_STATE"
    const val ACTION_REFRESH_NOTIFICATION = "com.example.media.ACTION_REFRESH_NOTIFICATION"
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
