package com.example.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.ui.theme.CoralPrimary
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.MidnightBg

@Composable
fun HaiTvScreen(
  viewModel: HaiTvViewModel = viewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val webController = remember { HaiTvWebController() }
  var fullscreenView by remember { mutableStateOf<View?>(null) }
  val context = LocalContext.current

  DisposableEffect(fullscreenView) {
    val window = (context as? Activity)?.window
    if (window != null) {
      val controller = WindowCompat.getInsetsController(window, window.decorView)
      if (fullscreenView != null) {
        controller.systemBarsBehavior =
          WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
      } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
      }
    }
    onDispose {
      if (window != null && fullscreenView != null) {
        WindowCompat.getInsetsController(window, window.decorView)
          .show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  BackHandler(enabled = fullscreenView != null || uiState.canGoBack) {
    if (fullscreenView != null) {
      webController.exitFullscreen()
      fullscreenView = null
      viewModel.onFullscreenChanged(false)
    } else if (uiState.canGoBack) {
      webController.goBack()
    }
  }

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.background),
  ) {
    Box(
      modifier =
        Modifier.fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)),
    ) {
      HaiTvWebView(
        homeUrl = uiState.homeUrl,
        controller = webController,
        onPageStarted = viewModel::onPageStarted,
        onProgressChanged = viewModel::onProgressChanged,
        onPageFinished = viewModel::onPageCommitOrFinished,
        onNavigationStateChanged = viewModel::onNavigationStateChanged,
        onMainFrameError = viewModel::onReceivedMainFrameError,
        onShowFullscreenView = { view ->
          fullscreenView = view
          viewModel.onFullscreenChanged(true)
        },
        onHideFullscreenView = {
          fullscreenView = null
          viewModel.onFullscreenChanged(false)
        },
        modifier = Modifier.fillMaxSize().testTag("haitv_webview"),
      )

      AnimatedVisibility(
        visible = uiState.isPageLoading && !uiState.isInitialSplashVisible && uiState.loadState !is WebLoadState.Error,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(250)),
        modifier = Modifier.align(Alignment.TopCenter),
      ) {
        SlimGradientProgressBar(progress = uiState.progress)
      }

      AnimatedVisibility(
        visible = uiState.loadState is WebLoadState.Error,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
      ) {
        val errorState = uiState.loadState as? WebLoadState.Error
        OfflineErrorOverlay(
          errorDescription = errorState?.description.orEmpty(),
          onRetry = {
            viewModel.prepareRetry()
            webController.reload()
          },
          onGoHome = {
            viewModel.prepareRetry()
            webController.loadHome(uiState.homeUrl)
          },
        )
      }

      AnimatedVisibility(
        visible = uiState.isInitialSplashVisible,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(280)),
      ) {
        HaiTvSplashOverlay(progress = uiState.progress)
      }
    }

    if (fullscreenView != null) {
      FullscreenVideoContainer(
        customView = fullscreenView!!,
        modifier = Modifier.fillMaxSize().background(Color.Black).testTag("fullscreen_video_container"),
      )
    }
  }
}

@Composable
private fun SlimGradientProgressBar(progress: Int) {
  val animatedFraction by
    animateFloatAsState(
      targetValue = (progress.coerceIn(5, 100)) / 100f,
      animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
      label = "web_progress",
    )

  Box(
    modifier =
      Modifier.fillMaxWidth()
        .height(3.dp)
        .background(Color.White.copy(alpha = 0.08f))
        .testTag("top_loading_bar"),
  ) {
    Box(
      modifier =
        Modifier.fillMaxWidth(animatedFraction)
          .height(3.dp)
          .background(Brush.horizontalGradient(listOf(CoralPrimary, ElectricViolet))),
    )
  }
}

@Composable
private fun HaiTvSplashOverlay(progress: Int) {
  val infiniteTransition = rememberInfiniteTransition(label = "splash_glow")
  val pulseAlpha by
    infiniteTransition.animateFloat(
      initialValue = 0.25f,
      targetValue = 0.5f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(1400, easing = FastOutSlowInEasing),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "pulse_alpha",
    )

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(MidnightBg)
        .drawBehind {
          drawCircle(
            brush =
              Brush.radialGradient(
                colors = listOf(CoralPrimary.copy(alpha = pulseAlpha * 0.45f), Color.Transparent),
                center = Offset(size.width * 0.35f, size.height * 0.42f),
                radius = size.minDimension * 0.55f,
              ),
          )
          drawCircle(
            brush =
              Brush.radialGradient(
                colors = listOf(ElectricViolet.copy(alpha = pulseAlpha * 0.45f), Color.Transparent),
                center = Offset(size.width * 0.65f, size.height * 0.55f),
                radius = size.minDimension * 0.55f,
              ),
          )
        }
        .testTag("splash_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier = Modifier.padding(24.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        tonalElevation = 8.dp,
        shadowElevation = 16.dp,
        modifier = Modifier.size(104.dp),
      ) {
        Image(
          painter = painterResource(id = R.drawable.ic_haitv_logo),
          contentDescription = stringResource(id = R.string.brand_logo_cd),
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }

      Spacer(modifier = Modifier.height(24.dp))

      Text(
        text = stringResource(id = R.string.app_name),
        style = MaterialTheme.typography.displayLarge,
        color = MaterialTheme.colorScheme.onBackground,
      )

      Spacer(modifier = Modifier.height(8.dp))

      Text(
        text = stringResource(id = R.string.splash_tagline),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Spacer(modifier = Modifier.height(32.dp))

      val animatedFraction by
        animateFloatAsState(
          targetValue = (progress.coerceIn(12, 100)) / 100f,
          animationSpec = tween(220),
          label = "splash_progress",
        )

      Box(
        modifier =
          Modifier.width(180.dp)
            .height(5.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
      ) {
        Box(
          modifier =
            Modifier.fillMaxWidth(animatedFraction)
              .height(5.dp)
              .clip(CircleShape)
              .background(Brush.horizontalGradient(listOf(CoralPrimary, ElectricViolet))),
        )
      }

      Spacer(modifier = Modifier.height(12.dp))

      Text(
        text = stringResource(id = R.string.loading_status),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun OfflineErrorOverlay(
  errorDescription: String,
  onRetry: () -> Unit,
  onGoHome: () -> Unit,
) {
  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(horizontal = 24.dp, vertical = 32.dp)
        .testTag("offline_error_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier = Modifier.fillMaxWidth().widthIn(max = 460.dp),
    ) {
      Image(
        painter = painterResource(id = R.drawable.img_offline_cinema_1796110155032),
        contentDescription = stringResource(id = R.string.offline_illustration_cd),
        contentScale = ContentScale.Crop,
        modifier =
          Modifier.fillMaxWidth()
            .height(210.dp)
            .clip(MaterialTheme.shapes.large),
      )

      Spacer(modifier = Modifier.height(28.dp))

      Text(
        text = stringResource(id = R.string.offline_title),
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center,
      )

      Spacer(modifier = Modifier.height(12.dp))

      Text(
        text = stringResource(id = R.string.offline_description),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )

      if (errorDescription.isNotBlank()) {
        Spacer(modifier = Modifier.height(14.dp))
        Surface(
          shape = MaterialTheme.shapes.small,
          color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        ) {
          Text(
            text = "${stringResource(id = R.string.error_code_prefix)} $errorDescription",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          )
        }
      }

      Spacer(modifier = Modifier.height(28.dp))

      Button(
        onClick = onRetry,
        shape = MaterialTheme.shapes.medium,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("retry_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Refresh,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(id = R.string.retry_button),
          style = MaterialTheme.typography.labelLarge,
        )
      }

      Spacer(modifier = Modifier.height(12.dp))

      OutlinedButton(
        onClick = onGoHome,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("home_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Home,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(id = R.string.go_home_button),
          style = MaterialTheme.typography.labelLarge,
        )
      }
    }
  }
}

@Composable
private fun FullscreenVideoContainer(
  customView: View,
  modifier: Modifier = Modifier,
) {
  AndroidView(
    factory = { context ->
      FrameLayout(context).apply {
        (customView.parent as? ViewGroup)?.removeView(customView)
        addView(
          customView,
          FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          ),
        )
      }
    },
    modifier = modifier,
  )
}
