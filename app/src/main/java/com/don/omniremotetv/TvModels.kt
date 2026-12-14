package com.don.omniremotetv

enum class TvPlatform(val displayName: String, val badgeColor: Long, val defaultPort: Int) {
    ANDROID_TV("Android / Google TV", 0xFF38BDF8, 6466),
    ROKU("Roku TV", 0xFFA855F7, 8060),
    SAMSUNG_TIZEN("Samsung Tizen", 0xFF3B82F6, 8001),
    LG_WEBOS("LG webOS", 0xFFEC4899, 3000),
    FIRE_TV("Fire TV", 0xFFF59E0B, 6466)
}

enum class TvKeyCode(val androidCode: Int, val rokuKey: String, val samsungKey: String, val webOsKey: String) {
    UNKNOWN(0, "", "", ""),
    HOME(3, "Home", "KEY_HOME", "HOME"),
    BACK(4, "Back", "KEY_RETURN", "BACK"),
    DPAD_UP(19, "Up", "KEY_UP", "UP"),
    DPAD_DOWN(20, "Down", "KEY_DOWN", "DOWN"),
    DPAD_LEFT(21, "Left", "KEY_LEFT", "LEFT"),
    DPAD_RIGHT(22, "Right", "KEY_RIGHT", "RIGHT"),
    DPAD_CENTER(23, "Select", "KEY_ENTER", "ENTER"),
    VOLUME_UP(24, "VolumeUp", "KEY_VOLUP", "VOLUMEUP"),
    VOLUME_DOWN(25, "VolumeDown", "KEY_VOLDOWN", "VOLUMEDOWN"),
    POWER(26, "PowerOff", "KEY_POWER", "POWER"),
    MEDIA_PLAY_PAUSE(85, "Play", "KEY_PLAY", "PLAY"),
    MEDIA_REWIND(89, "Rev", "KEY_REWIND", "REWIND"),
    MEDIA_FAST_FORWARD(90, "Fwd", "KEY_FF", "FASTFORWARD"),
    MUTE(164, "VolumeMute", "KEY_MUTE", "MUTE"),
    CHANNEL_UP(166, "ChannelUp", "KEY_CHUP", "CHANNELUP"),
    CHANNEL_DOWN(167, "ChannelDown", "KEY_CHDOWN", "CHANNELDOWN"),
    SETTINGS(176, "Info", "KEY_MENU", "MENU"),
    TV_INPUT(178, "InputTuner", "KEY_SOURCE", "INPUT_HUB")
}

enum class OttApp(
    val label: String,
    val deepLinkUrl: String,
    val rokuAppId: String,
    val samsungAppId: String,
    val webOsAppId: String,
    val accentColor: Long
) {
    NETFLIX("Netflix", "https://www.netflix.com/title", "12", "11101200001", "netflix", 0xFFE50914),
    YOUTUBE("YouTube", "https://www.youtube.com", "837", "111299001912", "youtube.leanback.v4", 0xFFFF0000),
    PRIME_VIDEO("Prime", "https://app.primevideo.com", "13", "3201512006785", "amazon", 0xFF00A8E1),
    DISNEY_PLUS("Disney+", "https://www.disneyplus.com", "291097", "3201901017640", "com.disney.disneyplus-prod", 0xFF113CCF)
}

enum class KeyDirection(val value: Int) {
    START_LONG(1),
    END_LONG(2),
    SHORT(3)
}

data class DiscoveredTv(
    val name: String,
    val host: String,
    val port: Int,
    val platform: TvPlatform = TvPlatform.ANDROID_TV
)
