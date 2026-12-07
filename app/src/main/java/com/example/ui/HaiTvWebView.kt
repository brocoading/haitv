package com.example.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.R
import com.example.media.HaiTvMediaBridge
import com.example.media.HaiTvMediaCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BackgroundPlayableWebView(context: Context) : WebView(context) {
  @Volatile var keepAliveInBackground: Boolean = false
  @Volatile var isBeingDestroyed: Boolean = false
}

class HaiTvWebController {
  internal var webView: BackgroundPlayableWebView? = null
  private var customViewCallback: WebChromeClient.CustomViewCallback? = null
  private var activeCustomView: View? = null
  private var customViewHiddenListener: (() -> Unit)? = null

  val hasCustomView: Boolean
    get() = customViewCallback != null || activeCustomView != null

  fun goBack() {
    webView?.takeUnless { it.isBeingDestroyed }?.let { if (it.canGoBack()) it.goBack() }
  }

  fun reload() {
    webView?.takeUnless { it.isBeingDestroyed }?.reload()
  }

  fun loadHome(homeUrl: String) {
    webView?.takeUnless { it.isBeingDestroyed }?.loadUrl(homeUrl)
  }

  internal fun attachCustomView(view: View, callback: WebChromeClient.CustomViewCallback?) {
    val previousCallback = customViewCallback
    if (previousCallback != null && previousCallback !== callback) {
      runCatching { previousCallback.onCustomViewHidden() }
    }
    activeCustomView = view
    customViewCallback = callback
  }

  internal fun notifyCustomViewHidden() {
    customViewCallback = null
    activeCustomView = null
    val listener = customViewHiddenListener
    customViewHiddenListener = null
    listener?.invoke()
  }

  fun awaitCustomViewHidden(onHidden: () -> Unit) {
    if (!hasCustomView) {
      onHidden()
    } else {
      customViewHiddenListener = onHidden
    }
  }

  fun exitFullscreen(): Boolean {
    val cb = customViewCallback
    if (cb == null) {
      activeCustomView = null
      return false
    }
    cb.onCustomViewHidden()
    return true
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HaiTvWebView(
  homeUrl: String,
  controller: HaiTvWebController,
  onPageStarted: (String) -> Unit,
  onProgressChanged: (Int) -> Unit,
  onPageFinished: (String, Boolean) -> Unit,
  onNavigationStateChanged: (Boolean) -> Unit,
  onMainFrameError: (Int, String) -> Unit,
  onShowFullscreenView: (View) -> Unit,
  onHideFullscreenView: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  val fileChooserCallbackHolder = remember { arrayOfNulls<ValueCallback<Array<Uri>>>(1) }
  val filePickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
      val callback = fileChooserCallbackHolder[0]
      fileChooserCallbackHolder[0] = null
      callback?.onReceiveValue(uris.toTypedArray())
    }

  val pendingPermissionRequestHolder = remember { arrayOfNulls<PermissionRequest>(1) }
  val micPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
      val pending = pendingPermissionRequestHolder[0]
      pendingPermissionRequestHolder[0] = null
      if (pending != null) {
        if (isGranted) {
          pending.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
          pending.deny()
        }
      }
    }

  val currentUrlHolder = remember(homeUrl) { arrayOf(homeUrl) }
  var webViewRecoveryKey by remember { mutableIntStateOf(0) }
  var recoveryAttempts by remember { mutableIntStateOf(0) }
  var clearCacheOnNextInit by remember { mutableIntStateOf(0) }

  key(webViewRecoveryKey) {
    val webView =
      remember(context, webViewRecoveryKey) {
        BackgroundPlayableWebView(context).apply {
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
        setBackgroundColor("#080D20".toColorInt())
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER

        settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          mediaPlaybackRequiresUserGesture = false
          useWideViewPort = true
          loadWithOverviewMode = false
          textZoom = 100
          cacheMode = WebSettings.LOAD_DEFAULT
          offscreenPreRaster = true
          mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
          setSupportZoom(false)
          builtInZoomControls = false
          displayZoomControls = false
          javaScriptCanOpenWindowsAutomatically = false
          setSupportMultipleWindows(false)
          allowFileAccess = false
          allowContentAccess = true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          settings.safeBrowsingEnabled = true
          setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        if (clearCacheOnNextInit > 0) {
          clearCacheOnNextInit = 0
          clearCache(false)
        }

        val mediaBridge =
          HaiTvMediaBridge(
            appContext = context.applicationContext,
            defaultTitle = context.getString(R.string.default_media_title),
            defaultSubtitle = context.getString(R.string.default_media_subtitle),
          )
        addJavascriptInterface(mediaBridge, HaiTvMediaBridge.BRIDGE_NAME)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        webViewClient =
          object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
              view: WebView?,
              request: WebResourceRequest?,
            ): Boolean {
              val uri = request?.url ?: return false
              val scheme = uri.scheme?.lowercase() ?: return false
              if (scheme == "http" || scheme == "https") {
                return false
              }
              return runCatching {
                val intent =
                  if (scheme == "intent") {
                    Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                  } else {
                    Intent(Intent.ACTION_VIEW, uri)
                  }
                context.startActivity(intent)
                true
              }.getOrDefault(true)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
              super.onPageStarted(view, url, favicon)
              if (url != null) {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                  currentUrlHolder[0] = url
                }
                onPageStarted(url)
              }
              onNavigationStateChanged(view?.canGoBack() == true)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
              super.onPageCommitVisible(view, url)
              if (url != null) {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                  currentUrlHolder[0] = url
                  recoveryAttempts = 0
                }
                onPageFinished(url, view?.canGoBack() == true)
              }
              view?.evaluateJavascript(HaiTvMediaBridge.MEDIA_OBSERVER_JS, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
              super.onPageFinished(view, url)
              if (url != null) {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                  currentUrlHolder[0] = url
                  recoveryAttempts = 0
                }
                onPageFinished(url, view?.canGoBack() == true)
              }
              view?.evaluateJavascript(HaiTvMediaBridge.MEDIA_OBSERVER_JS, null)
            }

            override fun doUpdateVisitedHistory(
              view: WebView?,
              url: String?,
              isReload: Boolean,
            ) {
              super.doUpdateVisitedHistory(view, url, isReload)
              if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                currentUrlHolder[0] = url
              }
              onNavigationStateChanged(view?.canGoBack() == true)
              view?.evaluateJavascript(HaiTvMediaBridge.MEDIA_OBSERVER_JS, null)
            }

            override fun onReceivedError(
              view: WebView?,
              request: WebResourceRequest?,
              error: WebResourceError?,
            ) {
              super.onReceivedError(view, request, error)
              if (request?.isForMainFrame == true) {
                val code = error?.errorCode ?: ERROR_UNKNOWN
                val desc = error?.description?.toString().orEmpty()
                onMainFrameError(code, desc)
              }
            }

            override fun onReceivedHttpError(
              view: WebView?,
              request: WebResourceRequest?,
              errorResponse: WebResourceResponse?,
            ) {
              super.onReceivedHttpError(view, request, errorResponse)
              if (request?.isForMainFrame == true) {
                val status = errorResponse?.statusCode ?: return
                if (status >= 500) {
                  val reason = errorResponse.reasonPhrase.orEmpty()
                  val msg = if (reason.isNotBlank()) "HTTP $status $reason" else "HTTP $status"
                  onMainFrameError(status, msg)
                }
              }
            }

            override fun onRenderProcessGone(
              view: WebView?,
              detail: RenderProcessGoneDetail?,
            ): Boolean {
              (view as? BackgroundPlayableWebView)?.isBeingDestroyed = true
              controller.webView = null
              val urlToRestore =
                view?.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                  ?: currentUrlHolder[0]
              currentUrlHolder[0] = urlToRestore
              HaiTvMediaCoordinator.clearMedia(context.applicationContext)
              onHideFullscreenView()
              val didCrash =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                  detail?.didCrash() ?: true
                } else {
                  true
                }
              if (!didCrash || recoveryAttempts < 3) {
                if (didCrash) {
                  recoveryAttempts++
                  clearCacheOnNextInit = 1
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                  { webViewRecoveryKey++ },
                  150L,
                )
              } else {
                onMainFrameError(
                  ERROR_UNKNOWN,
                  "Renderer process terminated unexpectedly.",
                )
              }
              return true
            }
          }

        webChromeClient =
          object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              super.onProgressChanged(view, newProgress)
              onProgressChanged(newProgress)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
              if (view == null) {
                callback?.onCustomViewHidden()
                return
              }
              controller.attachCustomView(view, callback)
              onShowFullscreenView(view)
            }

            override fun onHideCustomView() {
              if (!controller.hasCustomView) return
              controller.notifyCustomViewHidden()
              onHideFullscreenView()
            }

            override fun onShowFileChooser(
              webView: WebView?,
              filePathCallback: ValueCallback<Array<Uri>>?,
              fileChooserParams: FileChooserParams?,
            ): Boolean {
              fileChooserCallbackHolder[0]?.onReceiveValue(null)
              fileChooserCallbackHolder[0] = filePathCallback
              val acceptType = fileChooserParams?.acceptTypes?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: "*/*"
              runCatching { filePickerLauncher.launch(acceptType) }
                .onFailure {
                  fileChooserCallbackHolder[0]?.onReceiveValue(null)
                  fileChooserCallbackHolder[0] = null
                }
              return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
              if (request == null) return
              val wantsAudio =
                request.resources?.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) == true
              val isHttpsOrigin = request.origin?.scheme.equals("https", ignoreCase = true)
              if (!wantsAudio || !isHttpsOrigin) {
                request.deny()
                return
              }
              val hasMicPermission =
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                  PackageManager.PERMISSION_GRANTED
              if (hasMicPermission) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
              } else {
                pendingPermissionRequestHolder[0]?.deny()
                pendingPermissionRequestHolder[0] = request
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
              }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
              if (pendingPermissionRequestHolder[0] == request) {
                pendingPermissionRequestHolder[0] = null
              }
            }
          }

        loadUrl(currentUrlHolder[0])
      }
    }

  LaunchedEffect(webView) {
    HaiTvMediaCoordinator.snapshot.collect { snap ->
      webView.keepAliveInBackground = snap.hasActiveMedia
      if (snap.hasActiveMedia && snap.isVideo && snap.isPlaying) {
        val webRect = android.graphics.Rect()
        if (webView.getGlobalVisibleRect(webRect) && webRect.width() > 0 && webRect.height() > 0) {
          HaiTvMediaCoordinator.videoSourceRect = webRect
        } else {
          HaiTvMediaCoordinator.videoSourceRect = null
        }
      } else {
        HaiTvMediaCoordinator.videoSourceRect = null
      }
    }
  }

  DisposableEffect(lifecycleOwner, webView) {
    controller.webView = webView
    HaiTvMediaCoordinator.registerCommandExecutor { event ->
      webView.post {
        if (!webView.isBeingDestroyed) {
          webView.resumeTimers()
          webView.evaluateJavascript(HaiTvMediaBridge.buildCommandScript(event), null)
        }
      }
    }
    HaiTvMediaCoordinator.registerWebViewRectProvider {
      if (webView.isBeingDestroyed || !webView.isAttachedToWindow) {
        null
      } else {
        android.graphics.Rect().takeIf { rect ->
          webView.getGlobalVisibleRect(rect) && rect.width() > 0 && rect.height() > 0
        }
      }
    }
    HaiTvMediaCoordinator.registerWebViewRefreshAction {
      webView.post {
        if (!webView.isBeingDestroyed && webView.isAttachedToWindow) {
          webView.requestLayout()
          webView.invalidate()
        }
      }
    }
    HaiTvMediaCoordinator.registerWebViewTrimMemoryAction { level ->
      @Suppress("DEPRECATION")
      val shouldTrim =
        level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
          level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
      val mediaBusy =
        HaiTvMediaCoordinator.snapshot.value.hasActiveMedia ||
          HaiTvMediaCoordinator.isInPipMode.value ||
          HaiTvMediaCoordinator.isPipTransitioning.value
      if (shouldTrim && !mediaBusy) {
        webView.post {
          if (!webView.isBeingDestroyed) {
            webView.clearCache(false)
          }
        }
      }
    }
    HaiTvMediaCoordinator.registerPrePipPreparer { fromUserLeave, onReady ->
      val hadCustomView = controller.hasCustomView
      if (hadCustomView) {
        HaiTvMediaCoordinator.exitFullscreenForPip(immediateHide = fromUserLeave)
      }
      if (webView.isBeingDestroyed || !webView.isAttachedToWindow || !hadCustomView) {
        onReady()
      } else if (fromUserLeave) {
        webView.resumeTimers()
        webView.evaluateJavascript(
          "window.__haitvControl && window.__haitvControl.prepareFullscreenToPip();",
          null,
        )
        onReady()
      } else {
        webView.resumeTimers()
        val invoked = java.util.concurrent.atomic.AtomicBoolean(false)
        val finishOnce = Runnable {
          if (invoked.compareAndSet(false, true)) {
            onReady()
          }
        }
        controller.awaitCustomViewHidden {
          webView.post(finishOnce)
        }
        webView.evaluateJavascript(
          "window.__haitvControl && window.__haitvControl.prepareFullscreenToPip();",
          null,
        )
        webView.postDelayed(finishOnce, 220L)
      }
    }
    val observer = LifecycleEventObserver { _, event ->
      if (webView.isBeingDestroyed) return@LifecycleEventObserver
      when (event) {
        Lifecycle.Event.ON_START,
        Lifecycle.Event.ON_RESUME -> {
          webView.onResume()
          webView.resumeTimers()
          if (event == Lifecycle.Event.ON_RESUME) {
            webView.evaluateJavascript(
              HaiTvMediaBridge.buildCommandScript(
                com.example.media.MediaCommandEvent(com.example.media.MediaCommand.APP_FOREGROUND),
              ),
              null,
            )
          }
        }
        Lifecycle.Event.ON_PAUSE -> {
          val mediaActive = HaiTvMediaCoordinator.snapshot.value.hasActiveMedia
          val inPip =
            HaiTvMediaCoordinator.isInPipMode.value ||
              HaiTvMediaCoordinator.isPipTransitioning.value
          if (!inPip) {
            webView.evaluateJavascript(
              HaiTvMediaBridge.buildCommandScript(
                com.example.media.MediaCommandEvent(com.example.media.MediaCommand.APP_BACKGROUND),
              ),
              null,
            )
          }
          if (!mediaActive && !inPip) {
            webView.onPause()
          } else {
            webView.resumeTimers()
          }
        }
        Lifecycle.Event.ON_STOP -> {
          val mediaActive = HaiTvMediaCoordinator.snapshot.value.hasActiveMedia
          val inPip =
            HaiTvMediaCoordinator.isInPipMode.value ||
              HaiTvMediaCoordinator.isPipTransitioning.value
          if (mediaActive || inPip) {
            webView.resumeTimers()
          }
          lifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { CookieManager.getInstance().flush() }
          }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      pendingPermissionRequestHolder[0]?.deny()
      pendingPermissionRequestHolder[0] = null
      fileChooserCallbackHolder[0]?.onReceiveValue(null)
      fileChooserCallbackHolder[0] = null
      webView.isBeingDestroyed = true
      HaiTvMediaCoordinator.registerCommandExecutor(null)
      HaiTvMediaCoordinator.registerPipFrameCommitListener(null)
      HaiTvMediaCoordinator.registerPrePipPreparer(null)
      HaiTvMediaCoordinator.registerWebViewRectProvider(null)
      HaiTvMediaCoordinator.registerWebViewRefreshAction(null)
      HaiTvMediaCoordinator.registerWebViewTrimMemoryAction(null)
      controller.webView = null
      HaiTvMediaCoordinator.clearMedia(context.applicationContext)
      webView.stopLoading()
      webView.removeJavascriptInterface(HaiTvMediaBridge.BRIDGE_NAME)
      webView.webChromeClient = null
      (webView.parent as? ViewGroup)?.removeView(webView)
      webView.removeAllViews()
      webView.destroy()
    }
  }

  AndroidView(factory = { webView }, modifier = modifier)
  }
}
