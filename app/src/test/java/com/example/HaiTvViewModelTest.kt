package com.example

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
  }
}
