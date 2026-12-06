package com.example.media

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

object HaiTvMediaCoordinator {
  private val _snapshot = MutableStateFlow(MediaPlaybackSnapshot())
  val snapshot: StateFlow<MediaPlaybackSnapshot> = _snapshot.asStateFlow()

  private val _commands = MutableSharedFlow<MediaCommandEvent>(extraBufferCapacity = 32)
  val commands: SharedFlow<MediaCommandEvent> = _commands.asSharedFlow()

  private val _pipRequests = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
  val pipRequests: SharedFlow<Boolean> = _pipRequests.asSharedFlow()

  private val _isInPipMode = MutableStateFlow(false)
  val isInPipMode: StateFlow<Boolean> = _isInPipMode.asStateFlow()

  @Volatile var videoSourceRect: Rect? = null
  @Volatile private var isServiceRunning = false

  fun markServiceRunning() {
    isServiceRunning = true
  }

  fun markServiceStopped() {
    isServiceRunning = false
  }

  fun updateSnapshot(appContext: Context, next: MediaPlaybackSnapshot) {
    val previous = _snapshot.value
    _snapshot.value = next

    if (next.hasActiveMedia && next.isPlaying && !isServiceRunning) {
      val intent =
        Intent(appContext, HaiTvMediaService::class.java).apply {
          action = HaiTvMediaService.ACTION_SYNC_STATE
        }
      runCatching { ContextCompat.startForegroundService(appContext, intent) }
    } else if (!next.hasActiveMedia && previous.hasActiveMedia && isServiceRunning) {
      val intent =
        Intent(appContext, HaiTvMediaService::class.java).apply {
          action = HaiTvMediaService.ACTION_STOP
        }
      runCatching { appContext.startService(intent) }
    }
  }

  fun dispatchCommand(command: MediaCommand, positionMs: Long = 0L) {
    _commands.tryEmit(MediaCommandEvent(command = command, positionMs = positionMs))
  }

  fun requestPip(enter: Boolean) {
    _pipRequests.tryEmit(enter)
  }

  fun setPipMode(inPip: Boolean) {
    _isInPipMode.value = inPip
  }

  fun clearMedia(appContext: Context) {
    _snapshot.value = MediaPlaybackSnapshot()
    videoSourceRect = null
    if (isServiceRunning) {
      val intent =
        Intent(appContext, HaiTvMediaService::class.java).apply {
          action = HaiTvMediaService.ACTION_STOP
        }
      runCatching { appContext.startService(intent) }
    }
  }
}
