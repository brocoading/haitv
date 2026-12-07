package com.example.media

import android.content.Context
import android.webkit.JavascriptInterface
import androidx.annotation.Keep

@Keep
class HaiTvMediaBridge(
  private val appContext: Context,
  private val defaultTitle: String,
  private val defaultSubtitle: String,
) {
  @JavascriptInterface
  fun onMediaStateUpdate(
    hasActiveMedia: Boolean,
    isPlaying: Boolean,
    isVideo: Boolean,
    isHtmlFullscreen: Boolean,
    title: String?,
    subtitle: String?,
    artworkUrl: String?,
    currentPositionMs: Double,
    durationMs: Double,
    videoWidth: Int,
    videoHeight: Int,
    rectLeftNorm: Float,
    rectTopNorm: Float,
    rectRightNorm: Float,
    rectBottomNorm: Float,
  ) {
    val cleanTitle = title?.trim().takeUnless { it.isNullOrEmpty() } ?: defaultTitle
    val cleanSubtitle = subtitle?.trim().takeUnless { it.isNullOrEmpty() } ?: defaultSubtitle
    val cleanArtwork = artworkUrl?.trim().orEmpty()
    val safePosition = currentPositionMs.takeIf { it.isFinite() && it >= 0 }?.toLong() ?: 0L
    val safeDuration = durationMs.takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0L
    val safeWidth = videoWidth.takeIf { it > 0 } ?: 16
    val safeHeight = videoHeight.takeIf { it > 0 } ?: 9

    HaiTvMediaCoordinator.updateSnapshot(
      appContext = appContext,
      next =
        MediaPlaybackSnapshot(
          hasActiveMedia = hasActiveMedia,
          isPlaying = isPlaying,
          isVideo = isVideo,
          isHtmlFullscreen = isHtmlFullscreen,
          title = cleanTitle,
          subtitle = cleanSubtitle,
          artworkUrl = cleanArtwork,
          currentPositionMs = safePosition,
          durationMs = safeDuration,
          videoWidth = safeWidth,
          videoHeight = safeHeight,
          videoRectLeftNorm = rectLeftNorm.coerceIn(0f, 1f),
          videoRectTopNorm = rectTopNorm.coerceIn(0f, 1f),
          videoRectRightNorm = rectRightNorm.coerceIn(0f, 1f),
          videoRectBottomNorm = rectBottomNorm.coerceIn(0f, 1f),
        ),
    )
  }

  @JavascriptInterface
  fun requestNativePip() {
    HaiTvMediaCoordinator.requestPip(true)
  }

  @JavascriptInterface
  fun exitNativePip() {
    HaiTvMediaCoordinator.requestPip(false)
  }

  @JavascriptInterface
  fun onPipLayoutCommitted(token: String?) {
    HaiTvMediaCoordinator.notifyPipLayoutCommitted(token)
  }

  companion object {
    const val BRIDGE_NAME = "HaiTvAndroidMedia"

    fun buildCommandScript(event: MediaCommandEvent): String =
      when (event.command) {
        MediaCommand.PLAY -> "window.__haitvControl && window.__haitvControl.play();"
        MediaCommand.PAUSE -> "window.__haitvControl && window.__haitvControl.pause();"
        MediaCommand.TOGGLE_PLAY_PAUSE ->
          "window.__haitvControl && window.__haitvControl.togglePlayPause();"
        MediaCommand.REWIND -> "window.__haitvControl && window.__haitvControl.seekBy(-10);"
        MediaCommand.FAST_FORWARD -> "window.__haitvControl && window.__haitvControl.seekBy(10);"
        MediaCommand.SEEK_TO ->
          "window.__haitvControl && window.__haitvControl.seekTo(${event.positionMs});"
        MediaCommand.STOP -> "window.__haitvControl && window.__haitvControl.stop();"
        MediaCommand.ENTER_PIP_LAYOUT ->
          "window.__haitvControl && window.__haitvControl.enterPipLayout();"
        MediaCommand.EXIT_PIP_LAYOUT ->
          "window.__haitvControl && window.__haitvControl.exitPipLayout();"
        MediaCommand.APP_BACKGROUND ->
          "window.__haitvControl && window.__haitvControl.setAppBackground(true);"
        MediaCommand.APP_FOREGROUND ->
          "window.__haitvControl && window.__haitvControl.setAppBackground(false);"
      }

    val MEDIA_OBSERVER_JS: String =
      """
      (function() {
        if (window.__haitvMediaBridgeInstalled) {
          if (window.__haitvEnsureWebCss) window.__haitvEnsureWebCss();
          if (window.__haitvReportState) window.__haitvReportState();
          return;
        }
        window.__haitvMediaBridgeInstalled = true;

        function ensureWebCssAndViewport() {
          try {
            var head = document.head;
            if (!head || !document.body) return;
            if (!document.getElementById('__haitv_web_video_css__')) {
              var baseStyle = document.createElement('style');
              baseStyle.id = '__haitv_web_video_css__';
              baseStyle.textContent =
                'html, body { touch-action: pan-x pan-y !important; -ms-touch-action: pan-x pan-y !important; overscroll-behavior-y: contain; } ' +
                'video { object-fit: contain !important; max-width: 100%; } ' +
                'video:fullscreen, video:-webkit-full-screen, :fullscreen video, :-webkit-full-screen video { width: 100% !important; height: 100% !important; object-fit: contain !important; }';
              head.appendChild(baseStyle);
            }
            var viewportMeta = document.querySelector('meta[name="viewport"]');
            if (!viewportMeta) {
              viewportMeta = document.createElement('meta');
              viewportMeta.setAttribute('name', 'viewport');
              viewportMeta.setAttribute('content', 'width=device-width, initial-scale=1.0, viewport-fit=cover');
              head.appendChild(viewportMeta);
            } else {
              var currentContent = viewportMeta.getAttribute('content') || '';
              if (currentContent.indexOf('width=device-width') === -1) {
                viewportMeta.setAttribute('content', 'width=device-width, initial-scale=1.0, viewport-fit=cover');
              } else if (currentContent.indexOf('viewport-fit=cover') === -1) {
                viewportMeta.setAttribute('content', currentContent + ', viewport-fit=cover');
              }
            }
          } catch (e) {}
        }
        window.__haitvEnsureWebCss = ensureWebCssAndViewport;
        ensureWebCssAndViewport();

        var activeMedia = null;
        var hadActiveMediaReported = false;
        var lastTimeEmit = 0;
        var lastMetaScrapeAt = 0;
        var cachedMetaMedia = null;
        var cachedMetaDocTitle = '';
        var cachedMetaResult = { title: '', subtitle: '', artwork: '' };
        var pipStyleEl = null;
        var pipWrappedVideo = null;
        var pipVideoElement = null;
        var pipTaggedAncestors = [];
        var pipTaggedHidden = [];
        var pipInjectedShadowStyles = [];
        var isPipLayoutActive = false;
        var pipEnteredAt = 0;
        var lastVideoWidth = 16;
        var lastVideoHeight = 9;
        var lastRectLeft = 0;
        var lastRectTop = 0;
        var lastRectRight = 1;
        var lastRectBottom = 1;
        var appInBackground = false;
        var userWantedPlaying = false;
        var explicitPause = false;
        var lastUserInputAt = 0;
        var bgResumeTimer = null;
        var bgWatchdogTimer = null;

        // Track genuine user taps/keys inside foreground UI
        ['pointerdown', 'touchstart', 'mousedown', 'click', 'keydown'].forEach(function(evt) {
          document.addEventListener(evt, function() {
            lastUserInputAt = Date.now();
          }, true);
        });

        // Keep background media streaming by preventing page visibility auto-pause
        try {
          Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
          Object.defineProperty(document, 'webkitHidden', { configurable: true, get: function() { return false; } });
          Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
          Object.defineProperty(document, 'webkitVisibilityState', { configurable: true, get: function() { return 'visible'; } });
          try {
            Object.defineProperty(document, 'onvisibilitychange', { configurable: true, get: function() { return null; }, set: function() {} });
          } catch (e) {}
          try {
            Object.defineProperty(window, 'onvisibilitychange', { configurable: true, get: function() { return null; }, set: function() {} });
            Object.defineProperty(window, 'onpagehide', { configurable: true, get: function() { return null; }, set: function() {} });
          } catch (e) {}
          var origDocAddEvent = document.addEventListener.bind(document);
          document.addEventListener = function(type, listener, options) {
            if (type === 'visibilitychange' || type === 'webkitvisibilitychange' || type === 'pagehide' || type === 'freeze') return;
            return origDocAddEvent(type, listener, options);
          };
          var origWinAddEvent = window.addEventListener.bind(window);
          window.addEventListener = function(type, listener, options) {
            if (type === 'visibilitychange' || type === 'webkitvisibilitychange' || type === 'pagehide' || type === 'freeze') return;
            return origWinAddEvent(type, listener, options);
          };
        } catch (e) {}

        // Enable HTML5 Video Picture-in-Picture API bridged to native Android PiP for playing <video> elements only
        try {
          if (typeof HTMLVideoElement !== 'undefined') {
            Object.defineProperty(document, 'pictureInPictureEnabled', {
              configurable: true,
              get: function() { return true; }
            });
            Object.defineProperty(document, 'pictureInPictureElement', {
              configurable: true,
              get: function() { return pipVideoElement; }
            });
            HTMLVideoElement.prototype.requestPictureInPicture = function() {
              var video = this;
              return new Promise(function(resolve, reject) {
                if (!video || video.paused || video.ended || !(video.videoWidth > 0 && video.videoHeight > 0)) {
                  reject(new DOMException('Picture-in-Picture is only available while an HTML5 video is playing.', 'InvalidStateError'));
                  return;
                }
                activeMedia = video;
                pipVideoElement = video;
                exitDocumentFullscreenIfActive();
                reportState(true);
                var bridge = window.$BRIDGE_NAME;
                if (bridge && bridge.requestNativePip) {
                  bridge.requestNativePip();
                }
                var pipWin = {
                  width: video.videoWidth || 320,
                  height: video.videoHeight || 180,
                  addEventListener: function() {},
                  removeEventListener: function() {},
                  onresize: null
                };
                resolve(pipWin);
              });
            };
            document.exitPictureInPicture = function() {
              return new Promise(function(resolve) {
                var bridge = window.$BRIDGE_NAME;
                if (bridge && bridge.exitNativePip) {
                  bridge.exitNativePip();
                }
                resolve();
              });
            };
          }
        } catch (e) {}

        function ensurePipAllowedOnVideos() {
          var videos = document.querySelectorAll('video');
          for (var i = 0; i < videos.length; i++) {
            try {
              if (videos[i].disablePictureInPicture) {
                videos[i].disablePictureInPicture = false;
                videos[i].removeAttribute('disablepictureinpicture');
              }
            } catch (e) {}
          }
        }

        function isElementVisibleForPlayer(el) {
          if (!el || !document.contains(el)) return false;
          if (isPipLayoutActive && el === pipWrappedVideo) return true;
          try {
            if (window.getComputedStyle) {
              var cs = window.getComputedStyle(el);
              if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity) <= 0.01)) {
                return false;
              }
            }
            if (el.tagName && el.tagName.toLowerCase() === 'video' && el.getBoundingClientRect) {
              var r = el.getBoundingClientRect();
              if (!r || r.width < 120 || r.height < 80) {
                return false;
              }
            }
          } catch (e) {}
          return true;
        }

        function isPlayableVideoElement(el) {
          return !!(
            el &&
            el.tagName &&
            el.tagName.toLowerCase() === 'video' &&
            isElementVisibleForPlayer(el) &&
            !el.paused &&
            !el.ended &&
            el.videoWidth > 0 &&
            el.videoHeight > 0
          );
        }

        function hasDocumentFullscreen() {
          return !!(document.fullscreenElement || document.webkitFullscreenElement);
        }

        function exitDocumentFullscreenIfActive() {
          try {
            if (document.fullscreenElement && document.exitFullscreen) {
              var p = document.exitFullscreen();
              if (p && p.catch) p.catch(function(){});
              return true;
            }
            if (document.webkitFullscreenElement && document.webkitExitFullscreen) {
              document.webkitExitFullscreen();
              return true;
            }
          } catch (e) {}
          return false;
        }

        function pickPlayingVideo() {
          var videos = document.querySelectorAll('video');
          var best = null;
          var bestArea = -1;
          for (var i = 0; i < videos.length; i++) {
            var candidate = videos[i];
            if (isPlayableVideoElement(candidate)) {
              var rect = candidate.getBoundingClientRect ? candidate.getBoundingClientRect() : null;
              var area = rect ? (rect.width * rect.height) : 0;
              if (area > bestArea) {
                best = candidate;
                bestArea = area;
              }
            }
          }
          if (best) return best;
          if (isPlayableVideoElement(activeMedia)) {
            return activeMedia;
          }
          return null;
        }

        function pickVideoForPip() {
          var playing = pickPlayingVideo();
          if (playing) return playing;
          if (pipVideoElement && pipVideoElement.tagName && pipVideoElement.tagName.toLowerCase() === 'video' && document.contains(pipVideoElement)) {
            return pipVideoElement;
          }
          if (activeMedia && activeMedia.tagName && activeMedia.tagName.toLowerCase() === 'video' && isElementVisibleForPlayer(activeMedia)) {
            return activeMedia;
          }
          var videos = document.querySelectorAll('video');
          for (var i = 0; i < videos.length; i++) {
            if (isElementVisibleForPlayer(videos[i]) && (videos[i].currentSrc || videos[i].src || videos[i].readyState > 0)) {
              return videos[i];
            }
          }
          return null;
        }

        function pickActiveMedia() {
          var playingVideo = pickPlayingVideo();
          if (playingVideo) {
            activeMedia = playingVideo;
            return activeMedia;
          }
          var list = document.querySelectorAll('video, audio');
          for (var i = 0; i < list.length; i++) {
            var el = list[i];
            if (!el.paused && !el.ended) {
              if (el.tagName && el.tagName.toLowerCase() === 'video' && !isElementVisibleForPlayer(el)) {
                continue;
              }
              activeMedia = el;
              return activeMedia;
            }
          }
          if (activeMedia && document.contains(activeMedia)) {
            var isVideoEl = activeMedia.tagName && activeMedia.tagName.toLowerCase() === 'video';
            if (!isVideoEl || isElementVisibleForPlayer(activeMedia)) {
              return activeMedia;
            }
          }
          for (var j = 0; j < list.length; j++) {
            var cand = list[j];
            var isVid = cand.tagName && cand.tagName.toLowerCase() === 'video';
            if (isVid && (!isElementVisibleForPlayer(cand) || (cand.videoWidth <= 0 && cand.currentTime <= 0))) {
              continue;
            }
            if (cand.readyState > 0 || cand.currentSrc || cand.src) {
              activeMedia = cand;
              return activeMedia;
            }
          }
          return null;
        }

        function normalizeUrl(raw) {
          if (!raw) return '';
          var trimmed = String(raw).trim();
          if (!trimmed || trimmed.indexOf('data:') === 0 && trimmed.length < 32) return '';
          try {
            return new URL(trimmed, window.location.href).href;
          } catch (e) {
            return '';
          }
        }

        function cleanText(raw) {
          if (!raw) return '';
          var s = String(raw).replace(/\s+/g, ' ').trim();
          if (s.length < 2 || s.length > 120) return '';
          return s;
        }

        function firstText(selectors) {
          for (var i = 0; i < selectors.length; i++) {
            try {
              var el = document.querySelector(selectors[i]);
              if (el) {
                var txt = cleanText(el.getAttribute('title') || el.getAttribute('aria-label') || el.textContent);
                if (txt) return txt;
              }
            } catch (e) {}
          }
          return '';
        }

        function resolveMetadata(media, forceScrape) {
          var docTitle = cleanText(document.title || '');
          var now = Date.now();
          var hasSessionMeta = false;
          var title = '';
          var subtitle = '';
          var artwork = '';
          try {
            var ms = navigator.mediaSession && navigator.mediaSession.metadata;
            if (ms) {
              if (ms.title) {
                title = cleanText(ms.title);
                hasSessionMeta = !!title;
              }
              if (ms.artist) subtitle = cleanText(ms.artist);
              else if (ms.album) subtitle = cleanText(ms.album);
              if (ms.artwork && ms.artwork.length > 0) {
                for (var a = ms.artwork.length - 1; a >= 0; a--) {
                  var cand = normalizeUrl(ms.artwork[a] && ms.artwork[a].src);
                  if (cand) {
                    artwork = cand;
                    break;
                  }
                }
              }
            }
          } catch (e) {}

          if (
            !forceScrape &&
            !hasSessionMeta &&
            cachedMetaMedia === media &&
            cachedMetaDocTitle === docTitle &&
            cachedMetaResult.title &&
            (now - lastMetaScrapeAt) < 3500
          ) {
            return cachedMetaResult;
          }

          if (!title && media) {
            title = cleanText(media.getAttribute('title') || media.getAttribute('aria-label'));
          }

          if (!title || title === docTitle) {
            var activeDomTitle = firstText([
              '[class*="player-title"]',
              '[class*="playerTitle"]',
              '[class*="now-playing"]',
              '[class*="nowPlaying"]',
              '[class*="channel-title"]',
              '[class*="channelTitle"]',
              '[class*="channel-name"]',
              '[class*="channelName"]',
              '[data-testid*="channel-name"]',
              '[data-testid*="player-title"]',
              '[aria-current="true"] h1, [aria-current="true"] h2, [aria-current="true"] h3, [aria-current="true"] [class*="title"], [aria-current="true"] [class*="name"]',
              '[aria-selected="true"] h1, [aria-selected="true"] h2, [aria-selected="true"] h3, [aria-selected="true"] [class*="title"], [aria-selected="true"] [class*="name"]',
              '[data-active="true"] [class*="title"], [data-active="true"] [class*="name"]',
              '.active[class*="channel"] [class*="title"], .active[class*="channel"] [class*="name"]',
              '[aria-current="true"], [aria-selected="true"], [data-active="true"]',
              'main h1, main h2, header h1'
            ]);
            if (activeDomTitle) {
              title = activeDomTitle;
            }
          }

          if (!title) {
            title = docTitle;
          }

          if (!subtitle) {
            var activeSub = firstText([
              '[class*="player-subtitle"]',
              '[class*="playerSubtitle"]',
              '[class*="channel-category"]',
              '[class*="channelCategory"]',
              '[class*="program-title"]',
              '[class*="programTitle"]',
              '[aria-current="true"] [class*="subtitle"], [aria-current="true"] [class*="category"], [aria-current="true"] p',
              '[aria-selected="true"] [class*="subtitle"], [aria-selected="true"] [class*="category"], [aria-selected="true"] p',
              '[data-active="true"] [class*="subtitle"], [data-active="true"] [class*="category"], [data-active="true"] p'
            ]);
            if (activeSub && activeSub !== title) {
              subtitle = activeSub;
            } else if (docTitle && title && docTitle !== title) {
              subtitle = docTitle;
            }
          }

          if (!artwork && media && media.poster) {
            artwork = normalizeUrl(media.poster);
          }
          if (!artwork) {
            var imgSelectors = [
              '[aria-current="true"] img',
              '[aria-selected="true"] img',
              '[data-active="true"] img',
              '.active[class*="channel"] img',
              '[class*="player"] img[class*="logo"], [class*="player"] img[class*="channel"]',
              '[class*="channel-logo"] img, img[class*="channel-logo"], img[class*="channelLogo"]'
            ];
            for (var s = 0; s < imgSelectors.length; s++) {
              try {
                var imgEl = document.querySelector(imgSelectors[s]);
                var imgSrc = imgEl && (imgEl.currentSrc || imgEl.getAttribute('src'));
                var resolvedImg = normalizeUrl(imgSrc);
                if (resolvedImg) {
                  artwork = resolvedImg;
                  break;
                }
              } catch (e) {}
            }
          }
          if (!artwork) {
            var metaSelectors = [
              'meta[property="og:image"]',
              'meta[name="twitter:image"]',
              'link[rel="apple-touch-icon"]',
              'link[rel="icon"][sizes*="192"], link[rel="icon"][sizes*="180"], link[rel="icon"]'
            ];
            for (var m = 0; m < metaSelectors.length; m++) {
              try {
                var metaEl = document.querySelector(metaSelectors[m]);
                var rawMeta = metaEl && (metaEl.getAttribute('content') || metaEl.getAttribute('href'));
                var resolvedMeta = normalizeUrl(rawMeta);
                if (resolvedMeta) {
                  artwork = resolvedMeta;
                  break;
                }
              } catch (e) {}
            }
          }

          cachedMetaMedia = media;
          cachedMetaDocTitle = docTitle;
          lastMetaScrapeAt = now;
          cachedMetaResult = { title: title || '', subtitle: subtitle || '', artwork: artwork || '' };
          return cachedMetaResult;
        }

        function stopBgWatchdog() {
          if (bgWatchdogTimer) {
            clearInterval(bgWatchdogTimer);
            bgWatchdogTimer = null;
          }
        }

        function startBgWatchdog() {
          if (!appInBackground || !userWantedPlaying || explicitPause) {
            stopBgWatchdog();
            return;
          }
          if (bgWatchdogTimer) return;
          bgWatchdogTimer = setInterval(function() {
            if (!appInBackground || !userWantedPlaying || explicitPause) {
              stopBgWatchdog();
              return;
            }
            var target = pickActiveMedia();
            if (target && target.paused && !target.ended && target.play) {
              var p = target.play();
              if (p && p.catch) p.catch(function(){});
            }
          }, 1000);
        }

        function scheduleBackgroundResume(media) {
          if (!media || !userWantedPlaying || explicitPause) return;
          if (bgResumeTimer) clearTimeout(bgResumeTimer);
          var attemptResume = function() {
            if (!userWantedPlaying || explicitPause) return;
            var target = pickActiveMedia() || media;
            if (target && target.paused && !target.ended && target.play) {
              var p = target.play();
              if (p && p.catch) p.catch(function(){});
            }
          };
          attemptResume();
          startBgWatchdog();
          bgResumeTimer = setTimeout(function() {
            attemptResume();
            setTimeout(attemptResume, 300);
          }, 120);
        }

        function reportState(force) {
          var bridge = window.$BRIDGE_NAME;
          if (!bridge || !bridge.onMediaStateUpdate) return;
          var now = Date.now();
          if (!force && (now - lastTimeEmit) < 900) return;
          lastTimeEmit = now;

          ensurePipAllowedOnVideos();
          var media = pickActiveMedia();
          if (!media) {
            hadActiveMediaReported = false;
            bridge.onMediaStateUpdate(false, false, false, !!hasDocumentFullscreen(), '', '', '', 0, 0, 16, 9, 0, 0, 0, 0);
            return;
          }
          hadActiveMediaReported = true;

          var isVideoTag = media.tagName && media.tagName.toLowerCase() === 'video';
          var hasVideoFrames = isVideoTag && media.videoWidth > 0 && media.videoHeight > 0;
          if (hasVideoFrames) {
            lastVideoWidth = media.videoWidth;
            lastVideoHeight = media.videoHeight;
          }
          var inPipGraceWindow = pipEnteredAt > 0 && ((Date.now() - pipEnteredAt) < 1800);
          var isVideo = !!hasVideoFrames || (isVideoTag && isPipLayoutActive);
          var isPlaying = (!media.paused && !media.ended) || (inPipGraceWindow && userWantedPlaying && !explicitPause && !media.ended);
          var meta = resolveMetadata(media, !!force);
          var posMs = (isFinite(media.currentTime) ? media.currentTime : 0) * 1000;
          var durMs = (isFinite(media.duration) && media.duration > 0) ? media.duration * 1000 : 0;
          var vw = hasVideoFrames ? media.videoWidth : (lastVideoWidth > 0 ? lastVideoWidth : 16);
          var vh = hasVideoFrames ? media.videoHeight : (lastVideoHeight > 0 ? lastVideoHeight : 9);

          if (hasVideoFrames && !isPipLayoutActive && media.getBoundingClientRect) {
            try {
              var vr = media.getBoundingClientRect();
              var iw = window.innerWidth || 0;
              var ih = window.innerHeight || 0;
              if (vr && iw > 0 && ih > 0 && vr.width > 16 && vr.height > 16 && vr.right > 0 && vr.bottom > 0 && vr.left < iw && vr.top < ih) {
                lastRectLeft = Math.max(0, Math.min(1, vr.left / iw));
                lastRectTop = Math.max(0, Math.min(1, vr.top / ih));
                lastRectRight = Math.max(lastRectLeft, Math.min(1, vr.right / iw));
                lastRectBottom = Math.max(lastRectTop, Math.min(1, vr.bottom / ih));
              }
            } catch (e) {}
          }

          bridge.onMediaStateUpdate(
            true,
            isPlaying,
            !!isVideo,
            !!hasDocumentFullscreen(),
            meta.title || '',
            meta.subtitle || '',
            meta.artwork || '',
            posMs,
            durMs,
            vw,
            vh,
            lastRectLeft,
            lastRectTop,
            lastRectRight,
            lastRectBottom
          );
        }

        window.__haitvReportState = function() { reportState(true); };

        document.addEventListener('play', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            if (e.target.tagName === 'VIDEO' && !isElementVisibleForPlayer(e.target)) return;
            activeMedia = e.target;
            userWantedPlaying = true;
            explicitPause = false;
            if (isPipLayoutActive && e.target.tagName === 'VIDEO' && e.target !== pipWrappedVideo && window.__haitvControl) {
              window.__haitvControl.enterPipLayout();
            }
            if (appInBackground) startBgWatchdog();
            reportState(true);
          }
        }, true);

        document.addEventListener('playing', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            if (e.target.tagName === 'VIDEO' && !isElementVisibleForPlayer(e.target)) return;
            activeMedia = e.target;
            userWantedPlaying = true;
            explicitPause = false;
            if (isPipLayoutActive && e.target.tagName === 'VIDEO' && e.target !== pipWrappedVideo && window.__haitvControl) {
              window.__haitvControl.enterPipLayout();
            }
            if (appInBackground) startBgWatchdog();
            reportState(true);
          }
        }, true);

        document.addEventListener('pause', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            var target = e.target;
            var inPipGraceWindow = pipEnteredAt > 0 && ((Date.now() - pipEnteredAt) < 1800);
            var recentForegroundTap = !appInBackground && !inPipGraceWindow && (Date.now() - lastUserInputAt) < 2000;
            if ((appInBackground || inPipGraceWindow) && userWantedPlaying && !explicitPause && !target.ended) {
              scheduleBackgroundResume(target);
              return;
            }
            if (explicitPause || recentForegroundTap) {
              userWantedPlaying = false;
              stopBgWatchdog();
            }
            reportState(true);
          }
        }, true);

        document.addEventListener('ended', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            userWantedPlaying = false;
            explicitPause = false;
            stopBgWatchdog();
            reportState(true);
          }
        }, true);

        var otherEvents = ['loadedmetadata', 'loadeddata', 'canplay', 'durationchange', 'seeked', 'resize'];
        for (var k = 0; k < otherEvents.length; k++) {
          document.addEventListener(otherEvents[k], function(e) {
            if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
              if (e.target.tagName === 'VIDEO' && !isElementVisibleForPlayer(e.target)) return;
              activeMedia = e.target;
              reportState(true);
            }
          }, true);
        }

        window.addEventListener('resize', function() {
          if (isPipLayoutActive && window.__haitvControl) {
            window.__haitvControl.refreshPipIsolation();
          } else {
            reportState(true);
          }
        });

        document.addEventListener('timeupdate', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            if (e.target.tagName === 'VIDEO' && !isElementVisibleForPlayer(e.target)) return;
            if (!activeMedia || !e.target.paused) activeMedia = e.target;
            reportState(false);
          }
        }, true);

        function onDocumentFullscreenChanged() {
          if (isPipLayoutActive && window.__haitvControl) {
            window.__haitvControl.enterPipLayout();
            var m = pickActiveMedia();
            if (userWantedPlaying && !explicitPause && m && m.paused && !m.ended) {
              scheduleBackgroundResume(m);
            }
          }
          reportState(true);
        }
        document.addEventListener('fullscreenchange', onDocumentFullscreenChanged, true);
        document.addEventListener('webkitfullscreenchange', onDocumentFullscreenChanged, true);

        if (typeof MutationObserver !== 'undefined') {
          var mutationTimer = null;
          var obs = new MutationObserver(function() {
            if (mutationTimer) return;
            mutationTimer = setTimeout(function() {
              mutationTimer = null;
              ensureWebCssAndViewport();
              if (isPipLayoutActive && window.__haitvControl) {
                if (!pipWrappedVideo || !document.contains(pipWrappedVideo)) {
                  window.__haitvControl.enterPipLayout();
                } else {
                  window.__haitvControl.refreshPipIsolation();
                  window.__haitvControl.applyInlineVideoFullscreen(pipWrappedVideo);
                }
              }
              if ((activeMedia && document.contains(activeMedia)) || document.querySelector('video, audio')) {
                reportState(false);
              } else if (hadActiveMediaReported) {
                activeMedia = null;
                userWantedPlaying = false;
                explicitPause = false;
                stopBgWatchdog();
                reportState(true);
              }
            }, 200);
          });
          if (document.documentElement) {
            obs.observe(document.documentElement, { childList: true, subtree: true });
          }
        }

        window.__haitvControl = {
          play: function() {
            explicitPause = false;
            userWantedPlaying = true;
            var m = pickActiveMedia();
            if (m && m.play) {
              var p = m.play();
              if (p && p.then) {
                p.then(function() {
                  if (appInBackground) startBgWatchdog();
                  reportState(true);
                }).catch(function() {
                  reportState(true);
                });
              }
            }
            reportState(true);
          },
          pause: function() {
            explicitPause = true;
            userWantedPlaying = false;
            stopBgWatchdog();
            if (bgResumeTimer) {
              clearTimeout(bgResumeTimer);
              bgResumeTimer = null;
            }
            var m = pickActiveMedia();
            if (m && m.pause) m.pause();
            reportState(true);
          },
          togglePlayPause: function() {
            var m = pickActiveMedia();
            if (!m) return;
            if (m.paused) this.play(); else this.pause();
          },
          seekBy: function(deltaSec) {
            var m = pickActiveMedia();
            if (!m) return;
            var target = (m.currentTime || 0) + deltaSec;
            if (isFinite(m.duration) && m.duration > 0) {
              target = Math.max(0, Math.min(m.duration, target));
            } else {
              target = Math.max(0, target);
            }
            m.currentTime = target;
            reportState(true);
          },
          seekTo: function(posMs) {
            var m = pickActiveMedia();
            if (!m) return;
            m.currentTime = Math.max(0, posMs / 1000);
            reportState(true);
          },
          stop: function() {
            explicitPause = true;
            userWantedPlaying = false;
            stopBgWatchdog();
            if (bgResumeTimer) {
              clearTimeout(bgResumeTimer);
              bgResumeTimer = null;
            }
            var list = document.querySelectorAll('video, audio');
            for (var i = 0; i < list.length; i++) {
              try { list[i].pause(); } catch (e) {}
            }
            reportState(true);
          },
          setAppBackground: function(inBg) {
            appInBackground = !!inBg;
            if (!appInBackground) {
              stopBgWatchdog();
            } else if (userWantedPlaying && !explicitPause) {
              startBgWatchdog();
            }
            var m = pickActiveMedia();
            if (appInBackground && userWantedPlaying && !explicitPause && m && m.paused && !m.ended) {
              scheduleBackgroundResume(m);
            } else if (!appInBackground && userWantedPlaying && !explicitPause && m && m.paused && !m.ended) {
              scheduleBackgroundResume(m);
            }
          },
          refreshPipIsolation: function() {
            if (!isPipLayoutActive) return;
            var v = (pipWrappedVideo && document.contains(pipWrappedVideo))
              ? pipWrappedVideo
              : pickVideoForPip();
            if (!v) return;
            try {
              var rootNode = v.getRootNode ? v.getRootNode() : null;
              if (rootNode && rootNode !== document && rootNode.host && pipStyleEl && !rootNode.getElementById('__haitv_pip_shadow_style__')) {
                var cloned = document.createElement('style');
                cloned.id = '__haitv_pip_shadow_style__';
                cloned.textContent = pipStyleEl.textContent;
                rootNode.appendChild(cloned);
                pipInjectedShadowStyles.push(cloned);
              }
            } catch (e) {}
            var chain = [];
            var node = v;
            while (node && node !== document.documentElement) {
              chain.push(node);
              node = node.parentElement || (node.parentNode && node.parentNode.host) || null;
            }
            for (var i = 0; i < chain.length; i++) {
              var current = chain[i];
              var parent = current.parentElement || (current.parentNode && current.parentNode.host) || null;
              if (!parent) continue;
              if (current !== v && current !== document.body) {
                if (!current.classList.contains('__haitv_pip_ancestor__')) {
                  current.classList.add('__haitv_pip_ancestor__');
                }
                if (current.getAttribute('data-haitv-pip') !== 'ancestor') {
                  current.setAttribute('data-haitv-pip', 'ancestor');
                }
                if (pipTaggedAncestors.indexOf(current) === -1) {
                  pipTaggedAncestors.push(current);
                }
              }
              var children = parent.children;
              if (!children) continue;
              for (var j = 0; j < children.length; j++) {
                var sibling = children[j];
                if (sibling === current) continue;
                var tag = sibling.tagName ? sibling.tagName.toUpperCase() : '';
                if (tag === 'STYLE' || tag === 'SCRIPT' || tag === 'LINK' || tag === 'HEAD') continue;
                if (!sibling.classList.contains('__haitv_pip_hidden__')) {
                  sibling.classList.add('__haitv_pip_hidden__');
                }
                if (sibling.getAttribute('data-haitv-pip') !== 'hidden') {
                  sibling.setAttribute('data-haitv-pip', 'hidden');
                }
                if (pipTaggedHidden.indexOf(sibling) === -1) {
                  pipTaggedHidden.push(sibling);
                }
              }
            }
            if (!v.classList.contains('__haitv_pip_active__')) {
              v.classList.add('__haitv_pip_active__');
            }
            if (v.getAttribute('data-haitv-pip') !== 'active') {
              v.setAttribute('data-haitv-pip', 'active');
            }
          },
          applyInlineVideoFullscreen: function(v) {
            if (!v) return;
            try {
              if (!v.__haitvOrigStyleSaved) {
                v.__haitvOrigStyleAttr = v.getAttribute('style');
                v.__haitvOrigStyleSaved = true;
              }
              var s = v.style;
              s.setProperty('position', 'fixed', 'important');
              s.setProperty('inset', '0', 'important');
              s.setProperty('top', '0', 'important');
              s.setProperty('right', '0', 'important');
              s.setProperty('bottom', '0', 'important');
              s.setProperty('left', '0', 'important');
              s.setProperty('width', '100%', 'important');
              s.setProperty('height', '100%', 'important');
              s.setProperty('min-width', '0', 'important');
              s.setProperty('min-height', '0', 'important');
              s.setProperty('max-width', '100%', 'important');
              s.setProperty('max-height', '100%', 'important');
              s.setProperty('box-sizing', 'border-box', 'important');
              s.setProperty('object-fit', 'contain', 'important');
              s.setProperty('object-position', 'center center', 'important');
              s.setProperty('transform', 'none', 'important');
              s.setProperty('translate', 'none', 'important');
              s.setProperty('border-radius', '0', 'important');
              s.setProperty('margin', '0', 'important');
              s.setProperty('padding', '0', 'important');
              s.setProperty('background', 'transparent', 'important');
              s.setProperty('z-index', '99999', 'important');
              s.setProperty('visibility', 'visible', 'important');
              s.setProperty('display', 'block', 'important');
              s.setProperty('opacity', '1', 'important');
            } catch (e) {}
          },
          enterPipLayout: function() {
            var v = pickVideoForPip();
            if (!v) return false;
            if (pipWrappedVideo && pipWrappedVideo !== v) {
              pipWrappedVideo.classList.remove('__haitv_pip_active__');
              pipWrappedVideo.removeAttribute('data-haitv-pip');
            }
            isPipLayoutActive = true;
            if (!pipEnteredAt) pipEnteredAt = Date.now();
            pipVideoElement = v;
            try { v.dispatchEvent(new Event('enterpictureinpicture')); } catch (e) {}
            if (!pipStyleEl) {
              pipStyleEl = document.createElement('style');
              pipStyleEl.id = '__haitv_pip_style__';
              pipStyleEl.textContent =
                'html.__haitv_pip_root__, body.__haitv_pip_root__, html[data-haitv-pip-mode="1"], html[data-haitv-pip-mode="1"] body { margin: 0 !important; padding: 0 !important; width: 100% !important; height: 100% !important; min-width: 0 !important; min-height: 0 !important; max-width: 100% !important; max-height: 100% !important; overflow: hidden !important; background: #000 !important; }' +
                '.__haitv_pip_hidden__, [data-haitv-pip="hidden"] { display: none !important; visibility: hidden !important; opacity: 0 !important; pointer-events: none !important; }' +
                '.__haitv_pip_ancestor__, [data-haitv-pip="ancestor"] { display: block !important; position: static !important; transform: none !important; translate: none !important; scale: none !important; rotate: none !important; will-change: auto !important; container-type: normal !important; isolation: auto !important; opacity: 1 !important; visibility: visible !important; mix-blend-mode: normal !important; transform-style: flat !important; content-visibility: visible !important; filter: none !important; backdrop-filter: none !important; perspective: none !important; contain: none !important; clip: auto !important; clip-path: none !important; mask: none !important; -webkit-mask: none !important; overflow: visible !important; border-radius: 0 !important; margin: 0 !important; padding: 0 !important; border: 0 !important; width: auto !important; height: auto !important; min-width: 0 !important; min-height: 0 !important; max-width: none !important; max-height: none !important; aspect-ratio: auto !important; z-index: auto !important; background: transparent !important; }' +
                '.__haitv_pip_ancestor__::before, .__haitv_pip_ancestor__::after, [data-haitv-pip="ancestor"]::before, [data-haitv-pip="ancestor"]::after { display: none !important; content: none !important; }' +
                'html[data-haitv-pip-mode="1"] video.__haitv_pip_active__, html[data-haitv-pip-mode="1"] video[data-haitv-pip="active"], video.__haitv_pip_active__, video[data-haitv-pip="active"] { position: fixed !important; inset: 0 !important; top: 0 !important; right: 0 !important; bottom: 0 !important; left: 0 !important; width: 100% !important; height: 100% !important; min-width: 0 !important; min-height: 0 !important; max-width: 100% !important; max-height: 100% !important; box-sizing: border-box !important; object-fit: contain !important; object-position: center center !important; transform: none !important; translate: none !important; border-radius: 0 !important; margin: 0 !important; padding: 0 !important; background: transparent !important; z-index: 99999 !important; visibility: visible !important; display: block !important; opacity: 1 !important; }' +
                'video.__haitv_pip_active__::-webkit-media-controls, video.__haitv_pip_active__::-webkit-media-controls-enclosure, video[data-haitv-pip="active"]::-webkit-media-controls, video[data-haitv-pip="active"]::-webkit-media-controls-enclosure { display: none !important; opacity: 0 !important; }';
              document.head && document.head.appendChild(pipStyleEl);
            }
            if (document.documentElement) {
              document.documentElement.classList.add('__haitv_pip_root__');
              document.documentElement.setAttribute('data-haitv-pip-mode', '1');
            }
            if (document.body) {
              document.body.classList.add('__haitv_pip_root__');
            }
            pipWrappedVideo = v;
            this.applyInlineVideoFullscreen(v);
            this.refreshPipIsolation();
            return true;
          },
          prepareFullscreenToPip: function() {
            pipEnteredAt = Date.now();
            var m = pickActiveMedia();
            if (m && !m.paused && !m.ended) {
              userWantedPlaying = true;
              explicitPause = false;
            }
            var hadFs = exitDocumentFullscreenIfActive();
            reportState(true);
            return hadFs;
          },
          enterPipLayoutAndCommit: function(token) {
            this.enterPipLayout();
            var notify = function() {
              var bridge = window.$BRIDGE_NAME;
              if (bridge && bridge.onPipLayoutCommitted) {
                bridge.onPipLayoutCommitted(token || '');
              }
            };
            if (typeof requestAnimationFrame === 'function') {
              requestAnimationFrame(notify);
            } else {
              setTimeout(notify, 16);
            }
          },
          exitPipLayout: function() {
            isPipLayoutActive = false;
            pipEnteredAt = 0;
            var prevVideo = pipWrappedVideo || pipVideoElement;
            if (pipWrappedVideo) {
              pipWrappedVideo.classList.remove('__haitv_pip_active__');
              pipWrappedVideo.removeAttribute('data-haitv-pip');
              if (pipWrappedVideo.__haitvOrigStyleSaved) {
                if (pipWrappedVideo.__haitvOrigStyleAttr === null || pipWrappedVideo.__haitvOrigStyleAttr === undefined || pipWrappedVideo.__haitvOrigStyleAttr === '') {
                  pipWrappedVideo.removeAttribute('style');
                } else {
                  pipWrappedVideo.setAttribute('style', pipWrappedVideo.__haitvOrigStyleAttr);
                }
                pipWrappedVideo.__haitvOrigStyleSaved = false;
                pipWrappedVideo.__haitvOrigStyleAttr = null;
              }
              pipWrappedVideo = null;
            }
            function clearPipAncestorNode(node) {
              if (!node) return;
              try {
                node.classList.remove('__haitv_pip_ancestor__');
                if (node.getAttribute('data-haitv-pip') === 'ancestor') {
                  node.removeAttribute('data-haitv-pip');
                }
              } catch (e) {}
            }
            function clearPipHiddenNode(node) {
              if (!node) return;
              try {
                node.classList.remove('__haitv_pip_hidden__');
                if (node.getAttribute('data-haitv-pip') === 'hidden') {
                  node.removeAttribute('data-haitv-pip');
                }
              } catch (e) {}
            }
            for (var a = 0; a < pipTaggedAncestors.length; a++) {
              clearPipAncestorNode(pipTaggedAncestors[a]);
            }
            pipTaggedAncestors = [];
            var taggedAncestors = document.querySelectorAll('.__haitv_pip_ancestor__, [data-haitv-pip="ancestor"]');
            for (var i = 0; i < taggedAncestors.length; i++) {
              clearPipAncestorNode(taggedAncestors[i]);
            }
            for (var h = 0; h < pipTaggedHidden.length; h++) {
              clearPipHiddenNode(pipTaggedHidden[h]);
            }
            pipTaggedHidden = [];
            var taggedHidden = document.querySelectorAll('.__haitv_pip_hidden__, [data-haitv-pip="hidden"]');
            for (var j = 0; j < taggedHidden.length; j++) {
              clearPipHiddenNode(taggedHidden[j]);
            }
            for (var sIdx = 0; sIdx < pipInjectedShadowStyles.length; sIdx++) {
              try {
                var st = pipInjectedShadowStyles[sIdx];
                if (st && st.parentNode) st.parentNode.removeChild(st);
              } catch (e) {}
            }
            pipInjectedShadowStyles = [];
            if (document.documentElement) {
              document.documentElement.classList.remove('__haitv_pip_root__');
              document.documentElement.removeAttribute('data-haitv-pip-mode');
            }
            if (document.body) {
              document.body.classList.remove('__haitv_pip_root__');
            }
            pipVideoElement = null;
            if (prevVideo) {
              try { prevVideo.dispatchEvent(new Event('leavepictureinpicture')); } catch (e) {}
            }
          }
        };

        ensurePipAllowedOnVideos();
        reportState(true);
      })();
      """.trimIndent()
  }
}
