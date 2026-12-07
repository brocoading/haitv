package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.media.HaiTvMediaCoordinator
import com.example.ui.theme.CoralPrimary
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.MidnightBg

@Composable
fun HaiTvScreen(
  viewModel: HaiTvViewModel = viewModel(),
  onEnterPip: () -> Unit = {},
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val mediaSnapshot by HaiTvMediaCoordinator.snapshot.collectAsStateWithLifecycle()
  val isInPipMode by HaiTvMediaCoordinator.isInPipMode.collectAsStateWithLifecycle()
  val isPipTransitioning by HaiTvMediaCoordinator.isPipTransitioning.collectAsStateWithLifecycle()
  val isFullscreenForPip = isInPipMode
  val webController = remember { HaiTvWebController() }
  var fullscreenView by remember { mutableStateOf<View?>(null) }
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  val isCompactHandset = configuration.smallestScreenWidthDp < 600
  var isSlowSplashTimeoutReached by rememberSaveable { mutableStateOf(false) }

  var hasPromptedNotificationPermission by rememberSaveable { mutableStateOf(false) }
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
      if (isGranted) {
        HaiTvMediaCoordinator.forceNotificationRefresh(context.applicationContext)
      }
    }

  LaunchedEffect(uiState.isInitialSplashVisible) {
    if (uiState.isInitialSplashVisible) {
      isSlowSplashTimeoutReached = false
      delay(8500L)
      isSlowSplashTimeoutReached = true
    } else {
      isSlowSplashTimeoutReached = false
      if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !hasPromptedNotificationPermission
      ) {
        val granted =
          ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        hasPromptedNotificationPermission = true
        if (!granted) {
          notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
      }
    }
  }

  val isErrorState = uiState.loadState is WebLoadState.Error
  DisposableEffect(isErrorState) {
    if (!isErrorState) {
      onDispose {}
    } else {
      val cm = context.getSystemService(ConnectivityManager::class.java)
      val startedDisconnected = cm?.activeNetwork == null
      var sawDisconnect = startedDisconnected
      var didAutoRetry = false
      val callback =
        object : ConnectivityManager.NetworkCallback() {
          override fun onLost(network: Network) {
            sawDisconnect = true
          }

          override fun onAvailable(network: Network) {
            if (sawDisconnect && !didAutoRetry) {
              didAutoRetry = true
              (context as? Activity)?.runOnUiThread {
                viewModel.prepareRetry()
                webController.reload()
              }
            }
          }
        }
      val registered =
        if (cm != null) {
          runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        } else {
          false
        }
      onDispose {
        if (registered && cm != null) {
          runCatching { cm.unregisterNetworkCallback(callback) }
        }
      }
    }
  }

  DisposableEffect(webController) {
    HaiTvMediaCoordinator.registerExitFullscreenAction { immediateHide ->
      val hadFullscreen = fullscreenView != null || webController.hasCustomView
      if (hadFullscreen) {
        val handledByCallback = webController.exitFullscreen()
        if (!handledByCallback || immediateHide) {
          fullscreenView = null
          viewModel.onFullscreenChanged(false)
          HaiTvMediaCoordinator.setFullscreenActive(false)
        }
      }
      hadFullscreen
    }
    onDispose {
      HaiTvMediaCoordinator.registerExitFullscreenAction(null)
    }
  }

  DisposableEffect(fullscreenView, isInPipMode, isPipTransitioning, isCompactHandset) {
    val activity = context as? Activity
    val window = activity?.window
    val inMultiWindow = activity?.isInMultiWindowMode == true
    if (activity != null && window != null) {
      val controller = WindowCompat.getInsetsController(window, window.decorView)
      if (fullscreenView != null && !isInPipMode && !isPipTransitioning) {
        controller.systemBarsBehavior =
          WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          window.attributes =
            window.attributes.apply {
              layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (isCompactHandset && !inMultiWindow && mediaSnapshot.videoWidth >= mediaSnapshot.videoHeight) {
          activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
          activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
      } else if (!isInPipMode && !isPipTransitioning) {
        controller.show(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
      }
    }
    onDispose {
      if (
        activity != null &&
          window != null &&
          fullscreenView != null &&
          !HaiTvMediaCoordinator.isInPipMode.value &&
          !HaiTvMediaCoordinator.isPipTransitioning.value
      ) {
        WindowCompat.getInsetsController(window, window.decorView)
          .show(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
      }
    }
  }

  BackHandler(enabled = fullscreenView != null || uiState.canGoBack) {
    if (fullscreenView != null) {
      if (!webController.exitFullscreen()) {
        fullscreenView = null
        viewModel.onFullscreenChanged(false)
        HaiTvMediaCoordinator.setFullscreenActive(false)
      }
    } else if (uiState.canGoBack) {
      webController.goBack()
    }
  }

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(
          if (isFullscreenForPip || fullscreenView != null) {
            Color.Black
          } else {
            MaterialTheme.colorScheme.background
          },
        ),
  ) {
    val contentModifier =
      Modifier.fillMaxSize().windowInsetsPadding(
        if (isFullscreenForPip || fullscreenView != null) {
          WindowInsets(0, 0, 0, 0)
        } else {
          WindowInsets.safeDrawing.union(WindowInsets.ime)
        },
      )

    Box(modifier = contentModifier) {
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
          HaiTvMediaCoordinator.setFullscreenActive(true)
        },
        onHideFullscreenView = {
          fullscreenView = null
          viewModel.onFullscreenChanged(false)
          HaiTvMediaCoordinator.setFullscreenActive(false)
        },
        modifier = Modifier.fillMaxSize().testTag("haitv_webview"),
      )

      AnimatedVisibility(
        visible =
          !isFullscreenForPip &&
            uiState.isPageLoading &&
            !uiState.isInitialSplashVisible &&
            uiState.loadState !is WebLoadState.Error,
        enter = fadeIn(tween(150)),
        exit = if (isFullscreenForPip) ExitTransition.None else fadeOut(tween(250)),
        modifier = Modifier.align(Alignment.TopCenter),
      ) {
        SlimGradientProgressBar(progress = uiState.progress)
      }

      AnimatedVisibility(
        visible =
          !isFullscreenForPip &&
            fullscreenView == null &&
            !uiState.isInitialSplashVisible &&
            uiState.loadState !is WebLoadState.Error &&
            mediaSnapshot.hasActiveMedia &&
            mediaSnapshot.isPlaying &&
            mediaSnapshot.isVideo,
        enter = fadeIn(tween(180)),
        exit = if (isFullscreenForPip) ExitTransition.None else fadeOut(tween(180)),
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 20.dp),
      ) {
        PipQuickActionPill(onEnterPip = onEnterPip)
      }

      AnimatedVisibility(
        visible = !isFullscreenForPip && uiState.loadState is WebLoadState.Error,
        enter = fadeIn(tween(220)),
        exit = if (isFullscreenForPip) ExitTransition.None else fadeOut(tween(180)),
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
        visible = !isFullscreenForPip && uiState.isInitialSplashVisible,
        enter = fadeIn(tween(120)),
        exit = if (isFullscreenForPip) ExitTransition.None else fadeOut(tween(280)),
      ) {
        HaiTvSplashOverlay(
          progress = uiState.progress,
          showSlowLoadActions = isSlowSplashTimeoutReached,
          onRetry = {
            viewModel.prepareRetry()
            webController.reload()
          },
          onContinue = viewModel::dismissSplash,
        )
      }
    }

    fullscreenView?.takeIf { !isFullscreenForPip }?.let { activeCustomView ->
      Box(
        modifier =
          Modifier.fillMaxSize()
            .background(Color.Black)
            .testTag("fullscreen_video_container"),
      ) {
        key(activeCustomView) {
          FullscreenVideoContainer(
            customView = activeCustomView,
            modifier = Modifier.fillMaxSize(),
          )
        }

        FullscreenOverlayControls(
          canEnterPip =
            mediaSnapshot.hasActiveMedia &&
              mediaSnapshot.isPlaying &&
              mediaSnapshot.isVideo,
          onEnterPip = onEnterPip,
          onExitFullscreen = {
            if (!webController.exitFullscreen()) {
              fullscreenView = null
              viewModel.onFullscreenChanged(false)
            }
          },
          modifier =
            Modifier.align(Alignment.TopEnd)
              .windowInsetsPadding(WindowInsets.safeDrawing)
              .padding(top = 12.dp, end = 12.dp),
        )
      }
    }
  }
}

@Composable
private fun PipQuickActionPill(onEnterPip: () -> Unit) {
  Surface(
    shape = CircleShape,
    color = MidnightBg.copy(alpha = 0.82f),
    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
    tonalElevation = 4.dp,
    shadowElevation = 6.dp,
  ) {
    IconButton(
      onClick = onEnterPip,
      modifier = Modifier.size(48.dp).testTag("enter_pip_button"),
    ) {
      Icon(
        imageVector = Icons.Rounded.PictureInPictureAlt,
        contentDescription = stringResource(id = R.string.pip_enter_cd),
        tint = Color.White,
        modifier = Modifier.size(22.dp),
      )
    }
  }
}

@Composable
private fun FullscreenOverlayControls(
  canEnterPip: Boolean,
  onEnterPip: () -> Unit,
  onExitFullscreen: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = CircleShape,
    color = Color.Black.copy(alpha = 0.65f),
    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
    tonalElevation = 4.dp,
    modifier = modifier,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      if (canEnterPip) {
        IconButton(
          onClick = onEnterPip,
          modifier = Modifier.size(48.dp).testTag("fullscreen_pip_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.PictureInPictureAlt,
            contentDescription = stringResource(id = R.string.pip_enter_cd),
            tint = Color.White,
            modifier = Modifier.size(22.dp),
          )
        }
      }
      IconButton(
        onClick = onExitFullscreen,
        modifier = Modifier.size(48.dp).testTag("exit_fullscreen_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.FullscreenExit,
          contentDescription = stringResource(id = R.string.fullscreen_exit_cd),
          tint = Color.White,
          modifier = Modifier.size(22.dp),
        )
      }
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
private fun HaiTvSplashOverlay(
  progress: Int,
  showSlowLoadActions: Boolean,
  onRetry: () -> Unit,
  onContinue: () -> Unit,
) {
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

  BoxWithConstraints(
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
    val isNarrowCover = maxWidth < 360.dp
    val isCompactHeight = maxHeight < 440.dp
    val isExpandedWidth = maxWidth >= 600.dp
    val logoSize =
      when {
        isCompactHeight -> 72.dp
        isNarrowCover -> 84.dp
        isExpandedWidth -> 116.dp
        else -> 104.dp
      }
    val titleGap = if (isCompactHeight) 14.dp else 24.dp
    val progressGap = if (isCompactHeight) 18.dp else 30.dp
    val progressWidth =
      when {
        isNarrowCover -> 150.dp
        isExpandedWidth -> 220.dp
        else -> 180.dp
      }
    val titleStyle =
      if (isNarrowCover || isCompactHeight) {
        MaterialTheme.typography.headlineMedium
      } else {
        MaterialTheme.typography.displayLarge
      }

    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier =
        Modifier.fillMaxWidth()
          .widthIn(max = 520.dp)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = if (isNarrowCover) 16.dp else 28.dp, vertical = 16.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        tonalElevation = 8.dp,
        shadowElevation = 16.dp,
        modifier = Modifier.size(logoSize),
      ) {
        Image(
          painter = painterResource(id = R.drawable.ic_haitv_logo),
          contentDescription = stringResource(id = R.string.brand_logo_cd),
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }

      Spacer(modifier = Modifier.height(titleGap))

      Text(
        text = stringResource(id = R.string.app_name),
        style = titleStyle,
        color = MaterialTheme.colorScheme.onBackground,
      )

      Spacer(modifier = Modifier.height(8.dp))

      Text(
        text = stringResource(id = R.string.splash_tagline),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )

      Spacer(modifier = Modifier.height(progressGap))

      val animatedFraction by
        animateFloatAsState(
          targetValue = (progress.coerceIn(12, 100)) / 100f,
          animationSpec = tween(220),
          label = "splash_progress",
        )

      Box(
        modifier =
          Modifier.width(progressWidth)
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
        text =
          if (showSlowLoadActions) {
            stringResource(id = R.string.slow_load_hint)
          } else {
            stringResource(id = R.string.loading_status)
          },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      AnimatedVisibility(
        visible = showSlowLoadActions,
        enter = fadeIn(tween(240)),
        exit = fadeOut(tween(150)),
      ) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.padding(top = 16.dp),
        ) {
          OutlinedButton(
            onClick = onRetry,
            modifier = Modifier.height(48.dp).testTag("splash_retry_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(id = R.string.retry_button),
              style = MaterialTheme.typography.labelLarge,
            )
          }
          TextButton(
            onClick = onContinue,
            modifier = Modifier.height(48.dp).testTag("splash_continue_button"),
          ) {
            Text(
              text = stringResource(id = R.string.continue_button),
              style = MaterialTheme.typography.labelLarge,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun OfflineErrorOverlay(
  errorDescription: String,
  onRetry: () -> Unit,
  onGoHome: () -> Unit,
) {
  BoxWithConstraints(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 20.dp)
        .testTag("offline_error_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    val isNarrowCover = maxWidth < 360.dp
    val useTwoColumn =
      (maxWidth >= 600.dp && maxHeight >= 360.dp) ||
        (maxWidth > maxHeight && maxHeight < 480.dp && maxWidth >= 480.dp)
    val imageMaxHeight =
      when {
        maxHeight < 480.dp -> 130.dp
        isNarrowCover -> 150.dp
        else -> 220.dp
      }

    if (useTwoColumn) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(32.dp),
        modifier = Modifier.fillMaxWidth().widthIn(max = 860.dp),
      ) {
        Image(
          painter = painterResource(id = R.drawable.img_offline_cinema_1796110155032),
          contentDescription = stringResource(id = R.string.offline_illustration_cd),
          contentScale = ContentScale.Crop,
          modifier =
            Modifier.weight(1f)
              .heightIn(min = 140.dp, max = 260.dp)
              .clip(MaterialTheme.shapes.large),
        )
        Column(
          horizontalAlignment = Alignment.Start,
          verticalArrangement = Arrangement.Center,
          modifier = Modifier.weight(1f),
        ) {
          OfflineErrorDetails(
            errorDescription = errorDescription,
            centered = false,
            onRetry = onRetry,
            onGoHome = onGoHome,
          )
        }
      }
    } else {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
      ) {
        Image(
          painter = painterResource(id = R.drawable.img_offline_cinema_1796110155032),
          contentDescription = stringResource(id = R.string.offline_illustration_cd),
          contentScale = ContentScale.Crop,
          modifier =
            Modifier.fillMaxWidth()
              .heightIn(min = 110.dp, max = imageMaxHeight)
              .clip(MaterialTheme.shapes.large),
        )

        Spacer(modifier = Modifier.height(if (isNarrowCover) 16.dp else 22.dp))

        OfflineErrorDetails(
          errorDescription = errorDescription,
          centered = true,
          onRetry = onRetry,
          onGoHome = onGoHome,
        )
      }
    }
  }
}

@Composable
private fun OfflineErrorDetails(
  errorDescription: String,
  centered: Boolean,
  onRetry: () -> Unit,
  onGoHome: () -> Unit,
) {
  val textAlign = if (centered) TextAlign.Center else TextAlign.Start

  Text(
    text = stringResource(id = R.string.offline_title),
    style = MaterialTheme.typography.headlineMedium,
    color = MaterialTheme.colorScheme.onBackground,
    textAlign = textAlign,
    modifier = Modifier.fillMaxWidth(),
  )

  Spacer(modifier = Modifier.height(10.dp))

  Text(
    text = stringResource(id = R.string.offline_description),
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = textAlign,
    modifier = Modifier.fillMaxWidth(),
  )

  if (errorDescription.isNotBlank()) {
    Spacer(modifier = Modifier.height(12.dp))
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

  Spacer(modifier = Modifier.height(22.dp))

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
    onRelease = { container ->
      container.removeAllViews()
    },
    modifier = modifier,
  )
}
