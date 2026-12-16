package com.maxrave.common

import org.json.JSONObject

/** Only a watch app that explicitly opts in can request help from a phone. */
fun interface GuestAssistPreference {
    suspend fun bluetoothHelpEnabled(): Boolean
}

data class WatchSettingChoice(val value: String, val label: String)

/** Explicit allowlist: settings messages never accept arbitrary preference names or values. */
enum class WatchSetting(val key: String, val title: String, val description: String,
    val group: String, val default: String, val choices: List<WatchSettingChoice> = booleanChoices) {
    COLOURS("wear_accent_preset", "Watch colours", "Choose a palette or follow your companion.", "Appearance", "ocean",
        listOf("phone" to "Follow phone", "ocean" to "Ocean blue", "forest" to "Forest green", "sunset" to "Sunset orange", "orchid" to "Orchid purple", "mono" to "Monochrome").asChoices()),
    PLAYER("wear_player_style", "Player layout", "Choose your now playing layout.", "Appearance", "immersive",
        listOf("immersive" to "Immersive", "legacy" to "Classic").asChoices()),
    VOLUME("volume_step", "Volume steps", "Bezel and volume-button increments.", "Playback", "5",
        listOf("1" to "1%", "2" to "2%", "5" to "5%", "0" to "System steps").asChoices()),
    BATTERY("wear_battery_saver_mode", "Battery saver", "Reduce animations and lyric updates.", "Playback", "FALSE"),
    NORMALIZE("normalize", "Normalize volume", "Keep track loudness more consistent.", "Playback", "FALSE"),
    SILENCE("skip_silence", "Skip silence", "Skip detected silent sections.", "Playback", "FALSE"),
    ENDLESS("endless", "Endless queue", "Add related tracks when your queue ends.", "Playback", "FALSE"),
    RESTORE("restore_playback", "Restore playback", "Remember playback after restarting the app.", "Playback", "FALSE"),
    RECENT("recent_queue", "Save recent queue", "Remember the latest track and queue.", "Playback", "FALSE"),
    BT_ASSIST("wear_bluetooth_guest_assist", "Bluetooth playback help",
        "If a song loads slowly over Bluetooth, send its ID to the nearby companion for help. Audio stays on your watch.",
        "Playback", "FALSE"),
    OFFLOAD("wear_phone_offload_controls", "Phone player view", "Show the companion’s phone player on your watch.", "Playback", "FALSE"),
    EXPLICIT("explicit", "Explicit content", "Allow explicit recordings in results.", "Content & privacy", "TRUE"),
    WATCH_TIME("watch_time", "Report playback", "Send listening-time updates to YouTube.", "Content & privacy", "FALSE"),
    SPONSOR("sponsor_block", "SponsorBlock", "Skip community-marked sponsored segments.", "Content & privacy", "FALSE"),
    PROXY("proxy_fallback", "Proxy fallback", "Try proxy instances when direct playback fails.", "Content & privacy", "TRUE"),
    UPDATES("automatic_updates", "Automatic update checks", "Check once a day when you open the watch app.", "App", "TRUE");

    fun label(value: String): String = choices.firstOrNull { it.value == value }?.label
        ?: if (this == VOLUME && customVolumeStep(value) != null) "$value% (custom)" else choices.first { it.value == default }.label
    val isToggle get() = choices == booleanChoices
    fun validate(value: String) {
        val valid = if (this == VOLUME) value.toIntOrNull()?.let { it in 0..100 && it.toString() == value } == true
            else choices.any { it.value == value }
        require(valid) { "Invalid watch setting value." }
    }
    companion object {
        fun fromKey(key: String): WatchSetting = entries.firstOrNull { it.key == key } ?: error("Unknown watch setting.")
    }
}

private val booleanChoices = listOf(WatchSettingChoice("FALSE", "Off"), WatchSettingChoice("TRUE", "On"))
private fun List<Pair<String, String>>.asChoices() = map { WatchSettingChoice(it.first, it.second) }

data class PhonePalette(val primary: Int, val secondary: Int, val tertiary: Int) {
    fun toJson() = JSONObject().put("primary", primary).put("secondary", secondary).put("tertiary", tertiary)
    companion object {
        const val KEY = "wear_phone_palette"
        const val PATH = "/simpmusic/appearance/palette"
        fun fromJson(value: JSONObject): PhonePalette {
            fun colour(key: String): Int {
                val number = value.getLong(key)
                require(number in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Invalid phone palette." }
                return number.toInt().also { require(it ushr 24 == 255) { "Phone colours must be opaque." } }
            }
            return PhonePalette(colour("primary"), colour("secondary"), colour("tertiary"))
        }
    }
}
