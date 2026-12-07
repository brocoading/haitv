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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.media.HaiTvMediaBridge
import com.example.media.HaiTvMediaCoordinator

class BackgroundPlayableWebView(context: Context) : WebView(context) {
  @Volatile var keepAliveInBackground: Boolean = false
  @Volatile var isBeingDestroyed: Boolean = false

  private fun shouldKeepAlive(): Boolean {
    if (isBeingDestroyed || !isAttachedToWindow) return false
    return HaiTvMediaCoordinator.isInPipMode.value ||
      HaiTvMediaCoordinator.isPipTransitioning.value
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    if (shouldKeepAlive() && visibility != View.VISIBLE) {
      super.onWindowVisibilityChanged(View.VISIBLE)
    } else {
      super.onWindowVisibilityChanged(visibility)
    }
  }

  override fun onVisibilityAggregated(isVisible: Boolean) {
    if (shouldKeepAlive() && !isVisible) {
      super.onVisibilityAggregated(true)
    } else {
      super.onVisibilityAggregated(isVisible)
    }
  }
}

class HaiTvWebController {
  internal var webView: BackgroundPlayableWebView? = null
  private var customViewCallback: WebChromeClient.CustomViewCallback? = null
  private var customViewHiddenListener: (() -> Unit)? = null

  val hasCustomView: Boolean
    get() = customViewCallback != null

  fun goBack() {
    webView?.takeUnless { it.isBeingDestroyed }?.let { if (it.canGoBack()) it.goBack() }
  }

  fun reload() {
    webView?.takeUnless { it.isBeingDestroyed }?.reload()
  }

  fun loadHome(homeUrl: String) {
    webView?.takeUnless { it.isBeingDestroyed }?.loadUrl(homeUrl)
  }

  internal fun attachCustomViewCallback(callback: WebChromeClient.CustomViewCallback?) {
    customViewCallback = callback
  }

  internal fun notifyCustomViewHidden() {
    customViewCallback = null
    val listener = customViewHiddenListener
    customViewHiddenListener = null
    listener?.invoke()
  }

  fun awaitCustomViewHidden(onHidden: () -> Unit) {
    if (customViewCallback == null) {
      onHidden()
    } else {
      customViewHiddenListener = onHidden
    }
  }

  fun exitFullscreen(): Boolean {
    val cb = customViewCallback ?: return false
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
        setBackgroundColor(android.graphics.Color.parseColor("#080D20"))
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
              CookieManager.getInstance().flush()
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
              val didCrash = detail?.didCrash() ?: true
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
              controller.attachCustomViewCallback(callback)
              onShowFullscreenView(view)
            }

            override fun onHideCustomView() {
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
    var activePipToken: String? = null
    var activePipFinish: Runnable? = null
    var pipTokenSeq = 0L

    HaiTvMediaCoordinator.registerPipFrameCommitListener { committedToken ->
      val finish = activePipFinish
      val expected = activePipToken
      if (finish != null && expected != null && committedToken == expected) {
        activePipToken = null
        activePipFinish = null
        webView.post(finish)
      }
    }

    HaiTvMediaCoordinator.registerPrePipPreparer { fromUserLeave, onReady ->
      val hadCustomView = controller.hasCustomView
      if (hadCustomView) {
        HaiTvMediaCoordinator.exitFullscreenForPip()
      }
      if (webView.isBeingDestroyed || !webView.isAttachedToWindow) {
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
        val token = (++pipTokenSeq).toString()
        val invoked = java.util.concurrent.atomic.AtomicBoolean(false)
        val finishOnce = Runnable {
          if (invoked.compareAndSet(false, true)) {
            if (activePipToken == token) {
              activePipToken = null
              activePipFinish = null
            }
            onReady()
          }
        }
        val domStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        val startDomIsolationAndCommit = Runnable {
          if (!domStarted.compareAndSet(false, true)) return@Runnable
          if (webView.isBeingDestroyed) {
            finishOnce.run()
            return@Runnable
          }
          activePipToken = token
          activePipFinish = finishOnce
          val script =
            "(function(){if(window.__haitvControl&&window.__haitvControl.enterPipLayoutAndCommit){window.__haitvControl.enterPipLayoutAndCommit('$token');return true;}return false;})();"
          webView.evaluateJavascript(script) { result ->
            if (result == "false") {
              finishOnce.run()
            }
          }
        }
        if (hadCustomView) {
          controller.awaitCustomViewHidden {
            webView.post(startDomIsolationAndCommit)
          }
          webView.postDelayed(startDomIsolationAndCommit, 180L)
          webView.postDelayed(finishOnce, 420L)
        } else {
          startDomIsolationAndCommit.run()
          webView.postDelayed(finishOnce, 220L)
        }
      }
    }
    val observer = LifecycleEventObserver { _, event ->
      if (webView.isBeingDestroyed) return@LifecycleEventObserver
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          webView.onResume()
          webView.resumeTimers()
          webView.evaluateJavascript(
            HaiTvMediaBridge.buildCommandScript(
              com.example.media.MediaCommandEvent(com.example.media.MediaCommand.APP_FOREGROUND),
            ),
            null,
          )
        }
        Lifecycle.Event.ON_PAUSE -> {
          val mediaActive = HaiTvMediaCoordinator.snapshot.value.hasActiveMedia
          val inPip = HaiTvMediaCoordinator.isInPipMode.value || HaiTvMediaCoordinator.isPipTransitioning.value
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
      activePipToken = null
      activePipFinish = null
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
