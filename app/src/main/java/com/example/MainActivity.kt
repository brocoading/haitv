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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
          HaiTvMediaCoordinator.snapshot.collectLatest { snapshot ->
            updatePipParamsIfSupported(snapshot)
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

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S) {
      val snapshot = HaiTvMediaCoordinator.snapshot.value
      if (snapshot.hasActiveMedia && snapshot.isPlaying && snapshot.isVideo && !isInPictureInPictureMode) {
        enterPipModeIfSupported()
      }
    }
  }

  override fun onPictureInPictureModeChanged(
    isInPictureInPictureMode: Boolean,
    newConfig: Configuration,
  ) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
    HaiTvMediaCoordinator.setPipMode(isInPictureInPictureMode)
    if (isInPictureInPictureMode) {
      val snapshot = HaiTvMediaCoordinator.snapshot.value
      if (snapshot.hasActiveMedia && snapshot.isVideo) {
        HaiTvMediaCoordinator.dispatchCommand(MediaCommand.ENTER_PIP_LAYOUT)
      }
    } else {
      HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
    }
  }

  fun enterPipModeIfSupported(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
    val snapshot = HaiTvMediaCoordinator.snapshot.value
    if (!snapshot.hasActiveMedia || !snapshot.isPlaying || !snapshot.isVideo) return false
    HaiTvMediaCoordinator.dispatchCommand(MediaCommand.ENTER_PIP_LAYOUT)
    val params = buildPipParams(snapshot)
    val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
    if (!entered) {
      HaiTvMediaCoordinator.dispatchCommand(MediaCommand.EXIT_PIP_LAYOUT)
    }
    return entered
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun updatePipParamsIfSupported(snapshot: MediaPlaybackSnapshot) {
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
    runCatching { setPictureInPictureParams(buildPipParams(snapshot)) }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun buildPipParams(snapshot: MediaPlaybackSnapshot): PictureInPictureParams {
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

    val sourceRect = HaiTvMediaCoordinator.videoSourceRect
    if (sourceRect != null && sourceRect.width() > 0 && sourceRect.height() > 0) {
      builder.setSourceRectHint(sourceRect)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      builder.setAutoEnterEnabled(snapshot.hasActiveMedia && snapshot.isPlaying && snapshot.isVideo)
      builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
  }
}
