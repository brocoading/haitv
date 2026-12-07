package com.example.ui

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface WebLoadState {
  data object InitialLoading : WebLoadState

  data object Loaded : WebLoadState

  data class Error(val errorCode: Int, val description: String) : WebLoadState
}

data class HaiTvUiState(
  val homeUrl: String = HOME_URL,
  val currentUrl: String = HOME_URL,
  val progress: Int = 0,
  val isPageLoading: Boolean = true,
  val isInitialSplashVisible: Boolean = true,
  val canGoBack: Boolean = false,
  val isFullscreen: Boolean = false,
  val loadState: WebLoadState = WebLoadState.InitialLoading,
) {
  companion object {
    const val HOME_URL = "https://haitv.vercel.app"
  }
}

class HaiTvViewModel : ViewModel() {
  private val _uiState = MutableStateFlow(HaiTvUiState())
  val uiState: StateFlow<HaiTvUiState> = _uiState.asStateFlow()

  private var hasSeenMainFrameError = false

  fun onPageStarted(url: String) {
    hasSeenMainFrameError = false
    _uiState.update { state ->
      state.copy(
        currentUrl = url,
        isPageLoading = true,
        loadState = if (state.isInitialSplashVisible) WebLoadState.InitialLoading else WebLoadState.Loaded,
      )
    }
  }

  fun onProgressChanged(newProgress: Int) {
    _uiState.update { state ->
      val shouldDismissSplash = state.isInitialSplashVisible && newProgress >= 85 && !hasSeenMainFrameError
      state.copy(
        progress = newProgress.coerceIn(0, 100),
        isPageLoading = newProgress < 100,
        isInitialSplashVisible = if (shouldDismissSplash) false else state.isInitialSplashVisible,
        loadState =
          if (shouldDismissSplash && state.loadState is WebLoadState.InitialLoading) {
            WebLoadState.Loaded
          } else {
            state.loadState
          },
      )
    }
  }

  fun onPageCommitOrFinished(url: String, canGoBack: Boolean) {
    _uiState.update { state ->
      if (hasSeenMainFrameError) {
        state.copy(
          currentUrl = url,
          canGoBack = canGoBack,
          isPageLoading = false,
          isInitialSplashVisible = false,
        )
      } else {
        state.copy(
          currentUrl = url,
          canGoBack = canGoBack,
          progress = 100,
          isPageLoading = false,
          isInitialSplashVisible = false,
          loadState = WebLoadState.Loaded,
        )
      }
    }
  }

  fun onNavigationStateChanged(canGoBack: Boolean) {
    _uiState.update { it.copy(canGoBack = canGoBack) }
  }

  fun onReceivedMainFrameError(errorCode: Int, description: String) {
    hasSeenMainFrameError = true
    _uiState.update {
      it.copy(
        isPageLoading = false,
        isInitialSplashVisible = false,
        loadState = WebLoadState.Error(errorCode = errorCode, description = description),
      )
    }
  }

  fun onFullscreenChanged(isFullscreen: Boolean) {
    _uiState.update { it.copy(isFullscreen = isFullscreen) }
  }

  fun prepareRetry() {
    hasSeenMainFrameError = false
    _uiState.update {
      it.copy(
        progress = 10,
        isPageLoading = true,
        loadState = WebLoadState.Loaded,
      )
    }
  }

  fun dismissSplash() {
    _uiState.update { state ->
      if (!state.isInitialSplashVisible) {
        state
      } else {
        state.copy(
          isInitialSplashVisible = false,
          loadState =
            if (state.loadState is WebLoadState.InitialLoading) {
              WebLoadState.Loaded
            } else {
              state.loadState
            },
        )
      }
    }
  }
}
