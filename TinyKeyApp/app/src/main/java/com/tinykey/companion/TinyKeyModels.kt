package com.tinykey.companion

import androidx.compose.ui.graphics.Color

enum class WatchFaceStyle(val id: Int, val label: String) {
    DIGITAL(0, "Digital"),
    ANALOG(1, "Analog"),
    FLIP(2, "Flip"),
    CLASSIC(3, "Classic"),
    CUSTOM_IMG(4, "Custom Img"),
    CUSTOM_CLOCK(5, "Img + Clock"),
    SECONDS(6, "Seconds"),
    BINARY(7, "Binary"),
    RADAR(8, "Radar"),
    MINIMAL(9, "Minimal"),
    STACKED(10, "Stacked"),
    NUMERALS(11, "Numerals"),
    CALIFORNIA(12, "Calif Dial"),
    MODULAR(13, "Modular"),
    RINGS(14, "Activity"),
    SOLAR(15, "Solar")
}

enum class HomeAnimStyle(val id: Int, val label: String) {
    NONE(0, "None"),
    STARS(1, "Stars"),
    BOUNCE(2, "Bounce"),
    MATRIX(3, "Matrix"),
    SPARK(4, "Fuel Spark"),
    SNOW(5, "Snow"),
    WAVE(6, "Wave"),
    FIREWORKS(7, "Fireworks"),
    SCANLINE(8, "Scanline"),
    PULSE(9, "Pulse"),
    BLOOM(10, "Bloom"),
    LEAVES(11, "Leaves")
}

data class NotifEntry(
    val app: String,
    val title: String,
    val body: String,
    val pkg: String = ""
)

data class OledTextBox(
    val id: Long,
    val text: String,
    val x: Float,
    val y: Float,
    val boxW: Float,
    val boxH: Float
)

enum class AppThemePalette(
    val id: String,
    val title: String,
    val accent: Color,
    val bg: Color,
    val card: Color
) {
    WATCH_ORANGE("orange", "Watch Orange", Color(0xFFFF9F0A), Color(0xFF000000), Color(0xFF1C1C1E)),
    GAMEBOY_GREEN("green", "Retro Green", Color(0xFF34C759), Color(0xFF040905), Color(0xFF121D15)),
    CYBER_BLUE("blue", "Cyber Blue", Color(0xFF0A84FF), Color(0xFF03070F), Color(0xFF121A2A)),
    GASCAN_RED("red", "Gas-Can Red", Color(0xFFFF3B30), Color(0xFF0D0303), Color(0xFF211212)),
    AMOLED_MONO("mono", "AMOLED Mono", Color(0xFFE5E5EA), Color(0xFF000000), Color(0xFF18181B))
}

data class ReminderItem(
    val id: Long = System.currentTimeMillis(),
    val timeStr: String,
    val text: String,
    val done: Boolean = false
)

data class SavedFaceItem(
    val name: String,
    val faceStyle: WatchFaceStyle,
    val animStyle: HomeAnimStyle,
    val customBytes: ByteArray? = null
)

data class BonusGameDef(
    val bitIndex: Int,
    val title: String,
    val description: String,
    val controls: String
)

val BONUS_GAMES = listOf(
    BonusGameDef(0, "Tic-Tac-Toe", "3x3 X vs O smart AI", "D-Pad:Cursor  A:Place"),
    BonusGameDef(1, "Blackjack 21", "Casino 21 with chip bankroll", "Up:Hit  Dn:Stand  A:Deal"),
    BonusGameDef(2, "Reaction Test", "5-round reflex timer (ms)", "A:Hit on Flash"),
    BonusGameDef(3, "Word Guess", "Tech/retro 5-letter hangman", "L/R:Letter  A:Guess")
)
