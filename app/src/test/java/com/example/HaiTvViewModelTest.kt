package com.example

import com.example.media.HaiTvMediaBridge
import com.example.media.MediaCommand
import com.example.media.MediaCommandEvent
import com.example.ui.HaiTvUiState
import com.example.ui.HaiTvViewModel
import com.example.ui.WebLoadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HaiTvViewModelTest {

  @Test
  fun `viewModel transitions from splash to loaded and handles error retry`() {
    val viewModel = HaiTvViewModel()
    assertEquals(HaiTvUiState.HOME_URL, viewModel.uiState.value.homeUrl)
    assertTrue(viewModel.uiState.value.isInitialSplashVisible)

    viewModel.onProgressChanged(90)
    assertFalse(viewModel.uiState.value.isInitialSplashVisible)
    assertEquals(WebLoadState.Loaded, viewModel.uiState.value.loadState)

    viewModel.onReceivedMainFrameError(-2, "ERR_INTERNET_DISCONNECTED")
    assertTrue(viewModel.uiState.value.loadState is WebLoadState.Error)

    viewModel.prepareRetry()
    assertEquals(WebLoadState.Loaded, viewModel.uiState.value.loadState)
    assertTrue(viewModel.uiState.value.isPageLoading)

    val slowVm = HaiTvViewModel()
    assertTrue(slowVm.uiState.value.isInitialSplashVisible)
    slowVm.dismissSplash()
    assertFalse(slowVm.uiState.value.isInitialSplashVisible)
    assertEquals(WebLoadState.Loaded, slowVm.uiState.value.loadState)
  }

  @Test
  fun `media bridge generates valid javascript commands for pip and media controls`() {
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.PLAY)).contains(".play()"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.PAUSE)).contains(".pause()"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.REWIND)).contains("seekBy(-10)"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.FAST_FORWARD)).contains("seekBy(10)"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.SEEK_TO, 42000L)).contains("seekTo(42000)"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.ENTER_PIP_LAYOUT)).contains("enterPipLayout()"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.EXIT_PIP_LAYOUT)).contains("exitPipLayout()"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.APP_BACKGROUND)).contains("setAppBackground(true)"))
    assertTrue(HaiTvMediaBridge.buildCommandScript(MediaCommandEvent(MediaCommand.APP_FOREGROUND)).contains("setAppBackground(false)"))
  }

  @Test
  fun `media bridge observer includes detach cleanup, visible player filter, and shadow dom cleanup`() {
    val js = HaiTvMediaBridge.MEDIA_OBSERVER_JS
    assertTrue(js.contains("hadActiveMediaReported"))
    assertTrue(js.contains("video:fullscreen"))
    assertTrue(js.contains("resolveMetadata(media, !!force)"))
    assertTrue(js.contains("isElementVisibleForPlayer"))
    assertTrue(js.contains("pipInjectedShadowStyles"))

    com.example.media.HaiTvMediaCoordinator.setFullscreenActive(true)
    assertTrue(com.example.media.HaiTvMediaCoordinator.isFullscreenActive.value)
    com.example.media.HaiTvMediaCoordinator.setFullscreenActive(false)
    assertFalse(com.example.media.HaiTvMediaCoordinator.isFullscreenActive.value)
  }
}
