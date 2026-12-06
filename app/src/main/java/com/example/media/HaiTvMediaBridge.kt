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
        ),
    )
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
          if (window.__haitvReportState) window.__haitvReportState();
          return;
        }
        window.__haitvMediaBridgeInstalled = true;

        var activeMedia = null;
        var lastTimeEmit = 0;
        var pipStyleEl = null;
        var pipWrappedMedia = null;
        var appInBackground = false;
        var userWantedPlaying = false;
        var explicitPause = false;
        var lastUserInputAt = 0;
        var bgResumeTimer = null;

        // Track genuine user taps/keys inside foreground UI
        ['pointerdown', 'touchstart', 'mousedown', 'keydown'].forEach(function(evt) {
          document.addEventListener(evt, function() {
            lastUserInputAt = Date.now();
          }, true);
        });

        // Keep background media streaming by preventing page visibility auto-pause
        try {
          Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
          Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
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

        function pickActiveMedia() {
          var list = document.querySelectorAll('video, audio');
          for (var i = 0; i < list.length; i++) {
            if (!list[i].paused && !list[i].ended) {
              activeMedia = list[i];
              return activeMedia;
            }
          }
          if (activeMedia && document.contains(activeMedia)) {
            return activeMedia;
          }
          for (var j = 0; j < list.length; j++) {
            if (list[j].readyState > 0 || list[j].currentSrc || list[j].src) {
              activeMedia = list[j];
              return activeMedia;
            }
          }
          if (list.length > 0) {
            activeMedia = list[0];
            return activeMedia;
          }
          return null;
        }

        function resolveMetadata(media) {
          var title = document.title || '';
          var subtitle = '';
          var artwork = '';
          try {
            var ms = navigator.mediaSession && navigator.mediaSession.metadata;
            if (ms) {
              if (ms.title) title = ms.title;
              if (ms.artist) subtitle = ms.artist;
              else if (ms.album) subtitle = ms.album;
              if (ms.artwork && ms.artwork.length > 0) {
                artwork = ms.artwork[ms.artwork.length - 1].src || '';
              }
            }
          } catch (e) {}
          if (!artwork && media && media.poster) {
            artwork = media.poster;
          }
          return { title: title, subtitle: subtitle, artwork: artwork };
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
          bgResumeTimer = setTimeout(function() {
            attemptResume();
            setTimeout(attemptResume, 300);
          }, 120);
        }

        function reportState(force) {
          var bridge = window.$BRIDGE_NAME;
          if (!bridge || !bridge.onMediaStateUpdate) return;
          var media = pickActiveMedia();
          if (!media) {
            bridge.onMediaStateUpdate(false, false, false, !!document.fullscreenElement, '', '', '', 0, 0, 16, 9);
            return;
          }
          var now = Date.now();
          if (!force && (now - lastTimeEmit) < 900) return;
          lastTimeEmit = now;

          var isVideo = media.tagName && media.tagName.toLowerCase() === 'video';
          var isPlaying = !media.paused && !media.ended;
          var meta = resolveMetadata(media);
          var posMs = (isFinite(media.currentTime) ? media.currentTime : 0) * 1000;
          var durMs = (isFinite(media.duration) && media.duration > 0) ? media.duration * 1000 : 0;
          var vw = (isVideo && media.videoWidth > 0) ? media.videoWidth : 16;
          var vh = (isVideo && media.videoHeight > 0) ? media.videoHeight : 9;

          bridge.onMediaStateUpdate(
            true,
            isPlaying,
            !!isVideo,
            !!(document.fullscreenElement || document.webkitFullscreenElement),
            meta.title || '',
            meta.subtitle || '',
            meta.artwork || '',
            posMs,
            durMs,
            vw,
            vh
          );
        }

        window.__haitvReportState = function() { reportState(true); };

        document.addEventListener('play', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            activeMedia = e.target;
            userWantedPlaying = true;
            explicitPause = false;
            reportState(true);
          }
        }, true);

        document.addEventListener('playing', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            activeMedia = e.target;
            userWantedPlaying = true;
            explicitPause = false;
            reportState(true);
          }
        }, true);

        document.addEventListener('pause', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            var target = e.target;
            var recentForegroundTap = !appInBackground && (Date.now() - lastUserInputAt) < 1200;
            if (appInBackground && userWantedPlaying && !explicitPause && !target.ended) {
              // Chromium WebView paused the stream due to background/lockscreen surface change; recover immediately
              scheduleBackgroundResume(target);
              return;
            }
            if (explicitPause || recentForegroundTap || !appInBackground) {
              userWantedPlaying = false;
            }
            reportState(true);
          }
        }, true);

        document.addEventListener('ended', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            userWantedPlaying = false;
            explicitPause = false;
            reportState(true);
          }
        }, true);

        var otherEvents = ['loadedmetadata', 'durationchange', 'seeked'];
        for (var k = 0; k < otherEvents.length; k++) {
          document.addEventListener(otherEvents[k], function(e) {
            if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
              activeMedia = e.target;
              reportState(true);
            }
          }, true);
        }

        document.addEventListener('timeupdate', function(e) {
          if (e && e.target && (e.target.tagName === 'VIDEO' || e.target.tagName === 'AUDIO')) {
            if (!activeMedia || !e.target.paused) activeMedia = e.target;
            reportState(false);
          }
        }, true);

        document.addEventListener('fullscreenchange', function() { reportState(true); }, true);
        document.addEventListener('webkitfullscreenchange', function() { reportState(true); }, true);

        if (typeof MutationObserver !== 'undefined') {
          var obs = new MutationObserver(function() {
            if (document.querySelector('video, audio')) reportState(false);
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
              if (p && p.catch) p.catch(function(){});
            }
            reportState(true);
          },
          pause: function() {
            explicitPause = true;
            userWantedPlaying = false;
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
            var m = pickActiveMedia();
            if (appInBackground && userWantedPlaying && !explicitPause && m && m.paused && !m.ended) {
              scheduleBackgroundResume(m);
            } else if (!appInBackground && userWantedPlaying && !explicitPause && m && m.paused && !m.ended) {
              scheduleBackgroundResume(m);
            }
          },
          enterPipLayout: function() {
            var m = pickActiveMedia();
            if (!m || m.tagName.toLowerCase() !== 'video') return;
            if (document.fullscreenElement || document.webkitFullscreenElement) return;
            if (!pipStyleEl) {
              pipStyleEl = document.createElement('style');
              pipStyleEl.id = '__haitv_pip_style__';
              pipStyleEl.textContent = 'video.__haitv_pip_active__ { position: fixed !important; inset: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; object-fit: contain !important; background: #000 !important; z-index: 2147483647 !important; }';
              document.head && document.head.appendChild(pipStyleEl);
            }
            pipWrappedMedia = m;
            m.classList.add('__haitv_pip_active__');
          },
          exitPipLayout: function() {
            if (pipWrappedMedia) {
              pipWrappedMedia.classList.remove('__haitv_pip_active__');
              pipWrappedMedia = null;
            }
          }
        };

        reportState(true);
      })();
      """.trimIndent()
  }
}
