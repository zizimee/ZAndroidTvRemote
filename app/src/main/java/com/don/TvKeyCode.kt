package com.don

enum class TvKeyCode(val code: Int) {
    UNKNOWN(0),
    HOME(3),
    BACK(4),
    DPAD_UP(19),
    DPAD_DOWN(20),
    DPAD_LEFT(21),
    DPAD_RIGHT(22),
    DPAD_CENTER(23),
    VOLUME_UP(24),
    VOLUME_DOWN(25),
    POWER(26),
    MEDIA_PLAY_PAUSE(85),
    MEDIA_STOP(86),
    MEDIA_NEXT(87),
    MEDIA_PREVIOUS(88),
    MEDIA_REWIND(89),
    MEDIA_FAST_FORWARD(90),
    MUTE(164),
    CHANNEL_UP(166),
    CHANNEL_DOWN(167),
    SETTINGS(176),
    TV_INPUT(178),
    GUIDE(172)
}

enum class KeyDirection(val value: Int) {
    START_LONG(1),
    END_LONG(2),
    SHORT(3)
}

data class DiscoveredTv(
    val name: String,
    val host: String,
    val port: Int
)
