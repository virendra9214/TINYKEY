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

data class TinyKeyGameDef(
    val bitIndex: Int,
    val title: String,
    val description: String,
    val controls: String
)

const val DEFAULT_GAMES_MASK = 0x000FFFFF
const val ALL_GAMES_MASK = 0x00FFFFFF

val ALL_GAMES = listOf(
    TinyKeyGameDef(0,  "Snake",         "Classic growing snake",        "D-Pad:Move  A:Boost"),
    TinyKeyGameDef(1,  "Tetris",        "Falling tetromino stacker",    "L/R:Move  A/Up:Rot"),
    TinyKeyGameDef(2,  "Pong",          "Retro arcade paddle duel",     "Up/Dn:Move Paddle"),
    TinyKeyGameDef(3,  "Flappy Bird",   "Tap to fly through pipes",     "A/Up:Flap"),
    TinyKeyGameDef(4,  "Space Invaders","Defend wave by wave",          "L/R:Move  A:Shoot"),
    TinyKeyGameDef(5,  "Star Shooter",  "Side-scroll space blaster",    "D-Pad:Fly  A:Laser"),
    TinyKeyGameDef(6,  "Cyber Runner",  "Endless jump & duck dash",     "A/Up:Jump  Dn:Duck"),
    TinyKeyGameDef(7,  "Brick Breaker", "Paddle & bouncing ball",       "L/R:Move  A:Serve"),
    TinyKeyGameDef(8,  "Turbo Racer",   "3-lane highway dodge",         "L/R:Steer  A/Up:Boost"),
    TinyKeyGameDef(9,  "Sky Dodger",    "Survive falling meteors",      "L/R:Dodge  A:Sprint"),
    TinyKeyGameDef(10, "2048",          "4x4 sliding number merge",     "D-Pad:Slide & Merge"),
    TinyKeyGameDef(11, "Memory Simon",  "Repeat the direction pattern", "D-Pad:Repeat"),
    TinyKeyGameDef(12, "Frogger",       "Cross traffic & river logs",   "D-Pad:Hop to Bays"),
    TinyKeyGameDef(13, "Asteroids",     "360° thruster & rocks",        "L/R:Turn  Up:Fly  A:Fire"),
    TinyKeyGameDef(14, "Heli Cave",     "Hold to lift through cave",    "Hold A/Up:Fly Up"),
    TinyKeyGameDef(15, "Whack-a-Mole",  "Fast grid mole smash",         "D-Pad:Hit Moles"),
    TinyKeyGameDef(16, "Minesweeper",   "Classic mine puzzle grid",     "A:Open  B:Flag"),
    TinyKeyGameDef(17, "Coin Dash",     "Collect coins, evade ghosts",  "D-Pad:Move"),
    TinyKeyGameDef(18, "Target Sniper", "Aim crosshair & fire",         "D-Pad:Aim  A:Shoot"),
    TinyKeyGameDef(19, "Tower Stacker", "Time the block drops",         "A/Up:Drop Block"),
    TinyKeyGameDef(20, "Tic-Tac-Toe",   "3x3 X vs O smart AI",          "D-Pad:Cursor  A:Place"),
    TinyKeyGameDef(21, "Blackjack 21",  "Casino 21 with chip bankroll", "Up:Hit  Dn:Stand  A:Deal"),
    TinyKeyGameDef(22, "Reaction Test", "5-round reflex timer (ms)",    "A:Hit on Flash"),
    TinyKeyGameDef(23, "Word Guess",    "Tech/retro 5-letter hangman",  "L/R:Letter  A:Guess")
)
