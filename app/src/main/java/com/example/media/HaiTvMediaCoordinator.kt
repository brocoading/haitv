package com.example.media

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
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

  private val _isPipTransitioning = MutableStateFlow(false)
  val isPipTransitioning: StateFlow<Boolean> = _isPipTransitioning.asStateFlow()

  private val _isFullscreenActive = MutableStateFlow(false)
  val isFullscreenActive: StateFlow<Boolean> = _isFullscreenActive.asStateFlow()

  @Volatile var videoSourceRect: Rect? = null
  @Volatile private var isServiceRunning = false
  private val serviceStartPending = AtomicBoolean(false)
  @Volatile private var prePipPreparer: ((fromUserLeave: Boolean, onReady: () -> Unit) -> Unit)? = null
  @Volatile private var pipFrameCommitListener: ((String?) -> Unit)? = null
  @Volatile private var webViewRectProvider: (() -> Rect?)? = null
  @Volatile private var webViewRefreshAction: (() -> Unit)? = null
  @Volatile private var webViewTrimMemoryAction: ((Int) -> Unit)? = null
  @Volatile private var commandExecutor: ((MediaCommandEvent) -> Unit)? = null
  @Volatile private var exitFullscreenAction: ((Boolean) -> Boolean)? = null

  fun registerPrePipPreparer(preparer: ((fromUserLeave: Boolean, onReady: () -> Unit) -> Unit)?) {
    prePipPreparer = preparer
  }

  fun registerPipFrameCommitListener(listener: ((String?) -> Unit)?) {
    pipFrameCommitListener = listener
  }

  fun registerWebViewRectProvider(provider: (() -> Rect?)?) {
    webViewRectProvider = provider
  }

  fun registerWebViewRefreshAction(action: (() -> Unit)?) {
    webViewRefreshAction = action
  }

  fun registerWebViewTrimMemoryAction(action: ((Int) -> Unit)?) {
    webViewTrimMemoryAction = action
  }

  fun registerCommandExecutor(executor: ((MediaCommandEvent) -> Unit)?) {
    commandExecutor = executor
  }

  fun registerExitFullscreenAction(action: ((Boolean) -> Boolean)?) {
    exitFullscreenAction = action
  }

  fun setFullscreenActive(active: Boolean) {
    _isFullscreenActive.value = active
  }

  fun exitFullscreenForPip(immediateHide: Boolean = false): Boolean =
    exitFullscreenAction?.invoke(immediateHide) == true

  fun trimMemory(level: Int) {
    webViewTrimMemoryAction?.invoke(level)
  }

  fun requestWebViewRefresh() {
    webViewRefreshAction?.invoke()
  }

  fun captureLiveVideoSourceRect(): Rect? = webViewRectProvider?.invoke() ?: videoSourceRect

  fun notifyPipLayoutCommitted(token: String?) {
    pipFrameCommitListener?.invoke(token)
  }

  fun preparePipLayoutAndRun(fromUserLeave: Boolean = false, onReady: () -> Unit) {
    _isPipTransitioning.value = true
    val preparer = prePipPreparer
    if (preparer != null) {
      preparer(fromUserLeave, onReady)
    } else {
      exitFullscreenForPip(immediateHide = fromUserLeave)
      dispatchCommand(MediaCommand.ENTER_PIP_LAYOUT)
      onReady()
    }
  }

  fun markServiceRunning() {
    isServiceRunning = true
    serviceStartPending.set(false)
  }

  fun markServiceStopped() {
    isServiceRunning = false
    serviceStartPending.set(false)
  }

  fun updateSnapshot(appContext: Context, next: MediaPlaybackSnapshot) {
    _snapshot.value = next

    if (next.hasActiveMedia && next.isPlaying && !isServiceRunning) {
      if (serviceStartPending.compareAndSet(false, true)) {
        val intent =
          Intent(appContext, HaiTvMediaService::class.java).apply {
            action = HaiTvMediaService.ACTION_SYNC_STATE
          }
        val started = runCatching { ContextCompat.startForegroundService(appContext, intent) }.isSuccess
        if (!started) {
          serviceStartPending.set(false)
        }
      }
    }
  }

  fun forceNotificationRefresh(appContext: Context) {
    val current = _snapshot.value
    if (!current.hasActiveMedia) return
    val intent =
      Intent(appContext, HaiTvMediaService::class.java).apply {
        action = HaiTvMediaService.ACTION_REFRESH_NOTIFICATION
      }
    if (isServiceRunning) {
      runCatching { appContext.startService(intent) }
    } else if (serviceStartPending.compareAndSet(false, true)) {
      val started = runCatching { ContextCompat.startForegroundService(appContext, intent) }.isSuccess
      if (!started) {
        serviceStartPending.set(false)
      }
    }
  }

  fun dispatchCommand(command: MediaCommand, positionMs: Long = 0L) {
    val event = MediaCommandEvent(command = command, positionMs = positionMs)
    val executor = commandExecutor
    if (executor != null) {
      executor(event)
    } else {
      _commands.tryEmit(event)
    }
  }

  fun requestPip(enter: Boolean) {
    _pipRequests.tryEmit(enter)
  }

  fun setPipMode(inPip: Boolean) {
    if (inPip) {
      _isPipTransitioning.value = false
    }
    _isInPipMode.value = inPip
  }

  fun setPipTransitioning(transitioning: Boolean) {
    _isPipTransitioning.value = transitioning
  }

  fun clearMedia(appContext: Context) {
    _snapshot.value = MediaPlaybackSnapshot()
    _isPipTransitioning.value = false
    _isFullscreenActive.value = false
    videoSourceRect = null
    serviceStartPending.set(false)
    if (isServiceRunning) {
      val intent =
        Intent(appContext, HaiTvMediaService::class.java).apply {
          action = HaiTvMediaService.ACTION_STOP
        }
      runCatching { appContext.startService(intent) }
    }
  }
}
