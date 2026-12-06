package com.example.media

data class MediaPlaybackSnapshot(
  val hasActiveMedia: Boolean = false,
  val isPlaying: Boolean = false,
  val isVideo: Boolean = false,
  val isHtmlFullscreen: Boolean = false,
  val title: String = "",
  val subtitle: String = "",
  val artworkUrl: String = "",
  val currentPositionMs: Long = 0L,
  val durationMs: Long = 0L,
  val videoWidth: Int = 16,
  val videoHeight: Int = 9,
  val videoRectLeftNorm: Float = 0f,
  val videoRectTopNorm: Float = 0f,
  val videoRectRightNorm: Float = 0f,
  val videoRectBottomNorm: Float = 0f,
)

enum class MediaCommand {
  PLAY,
  PAUSE,
  TOGGLE_PLAY_PAUSE,
  REWIND,
  FAST_FORWARD,
  SEEK_TO,
  STOP,
  ENTER_PIP_LAYOUT,
  EXIT_PIP_LAYOUT,
  APP_BACKGROUND,
  APP_FOREGROUND,
}

data class MediaCommandEvent(
  val command: MediaCommand,
  val positionMs: Long = 0L,
)
