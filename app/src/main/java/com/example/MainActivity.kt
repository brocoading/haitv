package com.example

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.media.HaiTvMediaCoordinator
import com.example.media.HaiTvMediaService
import com.example.media.MediaCommand
import com.example.media.MediaPlaybackSnapshot
import com.example.ui.HaiTvScreen
import com.example.ui.theme.HaiTvTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  @Volatile private var pendingPipDismissCheck = false
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
          combine(
            HaiTvMediaCoordinator.snapshot,
            HaiTvMediaCoordinator.isFullscreenActive,
          ) { snap, isFullscreen -> snap to isFullscreen }
            .distinctUntilChanged { old, new ->
              val (s1, f1) = old
              val (s2, f2) = new
              s1.hasActiveMedia == s2.hasActiveMedia &&
                s1.isPlaying == s2.isPlaying &&
                s1.isVideo == s2.isVideo &&
                s1.videoWidth == s2.videoWidth &&
                s1.videoHeight == s2.videoHeight &&
                f1 == f2 &&
                (s1.videoRectLeftNorm * 50f).roundToInt() == (s2.videoRectLeftNorm * 50f).roundToInt() &&
                (s1.videoRectTopNorm * 50f).roundToInt() == (s2.videoRectTopNorm * 50f).roundToInt() &&
                (s1.videoRectRightNorm * 50f).roundToInt() == (s2.videoRectRightNorm * 50f).roundToInt() &&
                (s1.videoRectBottomNorm * 50f).roundToInt() == (s2.videoRectBottomNorm * 50f).roundToInt()
            }
            .collectLatest { (snapshot, isFullscreen) ->
              if (!HaiTvMediaCoordinator.isPipTransitioning.value) {
                updatePipParamsIfSupported(snapshot, isFullscreen)
              }
            }
        }
      }
      lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
          HaiTvMediaCoordinator.pipRequests.collect { enter ->
            if (enter) {
              enterPipModeIfSupported()
            } else {
              HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
              if (isInPictureInPictureMode) {
                val restoreIntent =
                  Intent(this@MainActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                  }
                runCatching { startActivity(restoreIntent) }
              }
            }
          }
        }
      }
    }

    setContent {
      HaiTvTheme {
        HaiTvScreen(onEnterPip = { enterPipModeIfSupported() })
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    HaiTvMediaCoordinator.trimMemory(level)
  }

  override fun onResume() {
    super.onResume()
    pendingPipDismissCheck = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isInPictureInPictureMode) {
      if (HaiTvMediaCoordinator.isInPipMode.value) {
        HaiTvMediaCoordinator.setPipMode(false)
      }
      if (HaiTvMediaCoordinator.isPipTransitioning.value) {
        HaiTvMediaCoordinator.setPipTransitioning(false)
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
      }
    }
  }

  override fun onStop() {
    super.onStop()
    if (pendingPipDismissCheck) {
      pendingPipDismissCheck = false
      HaiTvMediaCoordinator.dispatchCommand(MediaCommand.PAUSE)
    }
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val needsManualLeavePip =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
          HaiTvMediaCoordinator.isFullscreenActive.value
      val snapshot = HaiTvMediaCoordinator.snapshot.value
      if (
        needsManualLeavePip &&
          snapshot.hasActiveMedia &&
          snapshot.isPlaying &&
          snapshot.isVideo &&
          !isInPictureInPictureMode &&
          !isInMultiWindowMode
      ) {
        enterPipModeIfSupported(fromUserLeave = true)
      }
    }
  }

  override fun onPictureInPictureModeChanged(
    isInPictureInPictureMode: Boolean,
    newConfig: Configuration,
  ) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
    HaiTvMediaCoordinator.setPipTransitioning(false)
    HaiTvMediaCoordinator.setPipMode(isInPictureInPictureMode)
    if (isInPictureInPictureMode) {
      pendingPipDismissCheck = false
      val snapshot = HaiTvMediaCoordinator.snapshot.value
      if (snapshot.hasActiveMedia && snapshot.isVideo) {
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.ENTER_PIP_LAYOUT)
      }
    } else {
      pendingPipDismissCheck = true
      HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
      HaiTvMediaCoordinator.requestWebViewRefresh()
    }
  }

  fun enterPipModeIfSupported(fromUserLeave: Boolean = false): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
    val initialSnapshot = HaiTvMediaCoordinator.snapshot.value
    if (!initialSnapshot.hasActiveMedia || !initialSnapshot.isPlaying || !initialSnapshot.isVideo) return false
    if (isInPictureInPictureMode || HaiTvMediaCoordinator.isPipTransitioning.value) return true

    HaiTvMediaCoordinator.preparePipLayoutAndRun(fromUserLeave = fromUserLeave) {
      if (isFinishing || isDestroyed || isInPictureInPictureMode) {
        HaiTvMediaCoordinator.setPipTransitioning(false)
        if (!isInPictureInPictureMode) {
          HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
        }
        return@preparePipLayoutAndRun
      }
      val currentSnapshot = HaiTvMediaCoordinator.snapshot.value
      if (!currentSnapshot.hasActiveMedia || !currentSnapshot.isVideo) {
        HaiTvMediaCoordinator.setPipTransitioning(false)
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
        return@preparePipLayoutAndRun
      }
      val params = buildPipParams(currentSnapshot, isFullscreenActive = false)
      val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
      if (!entered) {
        HaiTvMediaCoordinator.setPipTransitioning(false)
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
      }
    }
    return true
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun updatePipParamsIfSupported(
    snapshot: MediaPlaybackSnapshot,
    isFullscreenActive: Boolean,
  ) {
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
    if (!isInPictureInPictureMode && (!snapshot.hasActiveMedia || !snapshot.isVideo)) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        runCatching {
          setPictureInPictureParams(
            PictureInPictureParams.Builder().setAutoEnterEnabled(false).build(),
          )
        }
      }
      return
    }
    runCatching {
      setPictureInPictureParams(
        buildPipParams(
          snapshot = snapshot,
          isFullscreenActive = isFullscreenActive,
          includeSourceRectHint = !isInPictureInPictureMode,
        ),
      )
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun buildPipParams(
    snapshot: MediaPlaybackSnapshot,
    isFullscreenActive: Boolean = HaiTvMediaCoordinator.isFullscreenActive.value,
    includeSourceRectHint: Boolean = true,
  ): PictureInPictureParams {
    val rawRatio =
      if (snapshot.videoWidth > 0 && snapshot.videoHeight > 0) {
        snapshot.videoWidth.toFloat() / snapshot.videoHeight.toFloat()
      } else {
        16f / 9f
      }
    // Android requires aspect ratio between 1:2.39 and 2.39:1
    val clampedRatio =
      when {
        rawRatio < 0.42f -> Rational(42, 100)
        rawRatio > 2.38f -> Rational(238, 100)
        else -> Rational(snapshot.videoWidth.coerceAtLeast(1), snapshot.videoHeight.coerceAtLeast(1))
      }

    val builder =
      PictureInPictureParams.Builder()
        .setAspectRatio(clampedRatio)
        .setActions(HaiTvMediaService.buildPipRemoteActions(this, snapshot.isPlaying))

    if (includeSourceRectHint) {
      val webRect = HaiTvMediaCoordinator.captureLiveVideoSourceRect()
      if (webRect != null && webRect.width() > 0 && webRect.height() > 0) {
        val hasNormRect =
          (snapshot.videoRectRightNorm - snapshot.videoRectLeftNorm) > 0.05f &&
            (snapshot.videoRectBottomNorm - snapshot.videoRectTopNorm) > 0.05f
        val hintRect =
          if (hasNormRect) {
            val l = (webRect.left + (webRect.width() * snapshot.videoRectLeftNorm).toInt())
              .coerceIn(webRect.left, webRect.right - 1)
            val t = (webRect.top + (webRect.height() * snapshot.videoRectTopNorm).toInt())
              .coerceIn(webRect.top, webRect.bottom - 1)
            val r = (webRect.left + (webRect.width() * snapshot.videoRectRightNorm).toInt())
              .coerceIn(l + 1, webRect.right)
            val b = (webRect.top + (webRect.height() * snapshot.videoRectBottomNorm).toInt())
              .coerceIn(t + 1, webRect.bottom)
            android.graphics.Rect(l, t, r, b)
          } else {
            val containerW = webRect.width().toFloat()
            val containerH = webRect.height().toFloat()
            val targetAspect = clampedRatio.toFloat().coerceIn(0.42f, 2.38f)
            if (containerW / containerH > targetAspect) {
              val fittedW = (containerH * targetAspect).toInt().coerceAtLeast(1)
              val left = webRect.left + ((webRect.width() - fittedW) / 2)
              android.graphics.Rect(left, webRect.top, left + fittedW, webRect.bottom)
            } else {
              val fittedH = (containerW / targetAspect).toInt().coerceAtLeast(1)
              val top = webRect.top + ((webRect.height() - fittedH) / 2)
              android.graphics.Rect(webRect.left, top, webRect.right, top + fittedH)
            }
          }
        builder.setSourceRectHint(hintRect)
      }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val shouldAutoEnter =
        !isInPictureInPictureMode &&
          snapshot.hasActiveMedia &&
          snapshot.isPlaying &&
          snapshot.isVideo &&
          !isFullscreenActive &&
          !isInMultiWindowMode
      builder.setAutoEnterEnabled(shouldAutoEnter)
      builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
  }
}
