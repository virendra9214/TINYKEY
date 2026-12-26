/*
 * ============================================================================
 *  TINYKEY - Handheld Retro Gaming Console Firmware for Seeed XIAO ESP32-S3
 * ============================================================================
 *  Hardware Wiring:
 *    - Display : I2C 128x64 OLED (SSD1306) on hardware I2C
 *                  SDA -> D4 (GPIO 5)
 *                  SCL -> D5 (GPIO 6)
 *    - D-Pad   : Active-LOW momentary buttons to GND (external pull-up resistors)
 *                  UP    -> D3 (GPIO 4)
 *                  DOWN  -> D1 (GPIO 2)
 *                  LEFT  -> D2 (GPIO 3)
 *                  RIGHT -> D6 (GPIO 43)
 *    - Buttons : Active-LOW momentary buttons to GND (external pull-up resistors)
 *                  A (Select / Action) -> D10 (GPIO 9)
 *                  B (Back / Pause)    -> D9  (GPIO 8)
 *    - Power   : 3.7V LiPo connected directly to XIAO ESP32-S3 BAT+ / BAT- pads.
 *
 *  IMPORTANT XIAO ESP32-S3 NOTES:
 *    1. Arduino IDE -> Tools:
 *         - Board: "XIAO_ESP32S3"
 *         - USB CDC On Boot: "Enabled" (keeps UART0 TX off D6 / GPIO 43!)
 *    2. OLED Orientation:
 *         Default is flipped 180 deg (DEFAULT_OLED_FLIP = true). Can be toggled
 *         anytime in Settings -> Flip 180.
 *    3. Controls:
 *         - Home Screen : Press any D-Pad arrow key -> Main Menu (A -> Games)
 *         - Menus       : B goes Back
 *         - In-Game     : B (or Long-Press B in Mines/Test) -> Pause / Back
 *
 *  Required Libraries (Install via Arduino Library Manager):
 *    - Adafruit GFX Library
 *    - Adafruit SSD1306
 * ============================================================================
 */

#include <Wire.h>
#include <Preferences.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <sys/time.h>
#include <time.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <BLEHIDDevice.h>
#include <BLESecurity.h>
#include "esp_sleep.h"
#include "driver/rtc_io.h"

// ----------------------------------------------------------------------------
// Hardware Configuration & Pin Definitions
// ----------------------------------------------------------------------------
#ifndef D0
  #define D0 1
  #define D1 2
  #define D2 3
  #define D3 4
  #define D4 5
  #define D5 6
  #define D6 43
  #define D9 8
  #define D10 9
#endif

#define PIN_UP       D3   // GPIO 4
#define PIN_DOWN     D1   // GPIO 2
#define PIN_LEFT     D2   // GPIO 3
#define PIN_RIGHT    D6   // GPIO 43 (UART0 TX - keep USB CDC On Boot Enabled!)
#define PIN_BTN_A    D10  // GPIO 9  (RTC GPIO - also wakes from Deep Sleep)
#define PIN_BTN_B    D9   // GPIO 8

#define PIN_I2C_SDA  D4   // GPIO 5
#define PIN_I2C_SCL  D5   // GPIO 6

// Passive/Piezo Buzzer on D0 (GPIO 1)
#define PIN_BUZZER          D0  // GPIO 1 (LEDC PWM tone output)

// Set to 1 if an external 1:1 voltage divider (2x 100kOhm) is wired to D0
#define HAS_BATTERY_DIVIDER 0
#define PIN_BATTERY         D0  // GPIO 1 (ADC1_CH0)

// OLED Display Settings
#define SCREEN_WIDTH       128
#define SCREEN_HEIGHT      64
#define OLED_ADDRESS       0x3C   // Change to 0x3D if your OLED uses 0x3D
#define OLED_RESET         -1
#define DEFAULT_OLED_FLIP  true   // Rotates screen 180 deg for upside-down OLED

// Frame Timing
#define FRAME_INTERVAL_MS  25     // ~40 FPS UI & game loop

// ----------------------------------------------------------------------------
// Global Objects & Constants
// ----------------------------------------------------------------------------
Adafruit_SSD1306 display(SCREEN_WIDTH, SCREEN_HEIGHT, &Wire, OLED_RESET);
Preferences prefs;

enum ButtonIndex : uint8_t {
  BTN_UP = 0,
  BTN_DOWN,
  BTN_LEFT,
  BTN_RIGHT,
  BTN_A,
  BTN_B,
  BTN_COUNT
};

enum AppState : uint8_t {
  STATE_HOME = 0,
  STATE_MAIN_MENU,
  STATE_GAME_SELECT,
  STATE_REMINDERS,
  STATE_NOTIFS,
  STATE_FIND_PHONE,
  STATE_MUSIC,
  STATE_CAMERA,
  STATE_UTILITIES,
  STATE_STOPWATCH,
  STATE_TIMER,
  STATE_ALARM,
  STATE_HIGH_SCORES,
  STATE_SETTINGS,
  STATE_CONTROLS_TEST,
  STATE_PLAYING,
  STATE_PAUSED,
  STATE_GAME_OVER
};

enum GameId : uint8_t {
  GAME_SNAKE = 0,
  GAME_TETRIS,
  GAME_PONG,
  GAME_FLAPPY,
  GAME_INVADERS,
  GAME_SHOOTER,
  GAME_RUNNER,
  GAME_BREAKOUT,
  GAME_RACER,
  GAME_DODGER,
  GAME_2048,
  GAME_MEMORY,
  GAME_FROGGER,
  GAME_ASTEROIDS,
  GAME_HELI,
  GAME_MOLE,
  GAME_MINES,
  GAME_COINDASH,
  GAME_TARGET,
  GAME_STACK,
  GAME_TICTACTOE,
  GAME_BLACKJACK,
  GAME_REACTION,
  GAME_HANGMAN,
  GAME_COUNT
};

constexpr uint8_t BASE_GAME_COUNT = 20;

struct GameMeta {
  const char* title;
  const char* controlsHint;
  const char* nvsKey;
};

static const GameMeta GAMES[GAME_COUNT] = {
  { "SNAKE",      "D-Pad:Move  A:Boost",   "hs_snake" },
  { "TETRIS",     "L/R:Mv A/Up:Rot Dn:Drp", "hs_tet"   },
  { "PONG",       "Up/Dn:Move Paddle",     "hs_pong"  },
  { "FLAPPY",     "A/Up:Flap",             "hs_flap"  },
  { "INVADERS",   "L/R:Move  A:Shoot",     "hs_inv"   },
  { "STAR SHOT",  "D-Pad:Fly  A:Laser",    "hs_shoot" },
  { "CYBER RUN",  "A/Up:Jump  Dn:Duck",    "hs_run"   },
  { "BRICK OUT",  "L/R:Move  A:Serve",     "hs_brick" },
  { "RACER",      "L/R:Steer A/Up:Boost",  "hs_race"  },
  { "DODGER",     "L/R:Dodge A:Sprint",    "hs_dodge" },
  { "2048",       "D-Pad:Slide & Merge",   "hs_2048"  },
  { "MEMORY",     "Repeat D-Pad Pattern",  "hs_mem"   },
  { "FROGGER",    "D-Pad:Hop to Bays",     "hs_frog"  },
  { "ASTEROIDS",  "L/R:Turn Up:Fly A:Fir", "hs_ast"   },
  { "HELI CAVE",  "Hold A/Up:Fly Up",      "hs_heli"  },
  { "WHACK MOLE", "D-Pad:Hit Moles",       "hs_mole"  },
  { "MINES",      "A:Open B:Flag HoldB:P", "hs_mine"  },
  { "COIN DASH",  "D-Pad:Eat Coins",       "hs_coin"  },
  { "SNIPER",     "D-Pad:Aim  A:Shoot",    "hs_targ"  },
  { "STACKER",    "A/Up:Drop Block",       "hs_stack" },
  { "TIC TAC TOE","D-Pad:Cur  A:Place",    "hs_ttt"   },
  { "BLACKJACK",  "Up:Hit Dn:Stand A:New", "hs_bj"    },
  { "REACTION",   "A:Hit on Flash!",       "hs_react" },
  { "WORD GUESS", "L/R:Letter A:Pick",     "hs_hang"  }
};

// ----------------------------------------------------------------------------
// Input Manager (External Pull-Up, Active-LOW Debounced)
// ----------------------------------------------------------------------------
class InputManager {
public:
  void begin() {
    const uint8_t pins[BTN_COUNT] = {
      PIN_UP, PIN_DOWN, PIN_LEFT, PIN_RIGHT, PIN_BTN_A, PIN_BTN_B
    };
    for (uint8_t i = 0; i < BTN_COUNT; i++) {
      _pins[i] = pins[i];
      pinMode(_pins[i], INPUT);
      _raw[i] = false;
      _stable[i] = false;
      _prevStable[i] = false;
      _lastDebounceMs[i] = 0;
      _pressedAtMs[i] = 0;
      _lastRepeatMs[i] = 0;
    }
    _lastActivityMs = millis();
  }

  void update() {
    uint32_t now = millis();
    for (uint8_t i = 0; i < BTN_COUNT; i++) {
      _prevStable[i] = _stable[i];
      bool reading = (digitalRead(_pins[i]) == LOW);
      if (reading != _raw[i]) {
        _raw[i] = reading;
        _lastDebounceMs[i] = now;
      }
      if ((now - _lastDebounceMs[i]) >= 22) {
        if (reading != _stable[i]) {
          _stable[i] = reading;
          if (_stable[i]) {
            _pressedAtMs[i] = now;
            _lastRepeatMs[i] = now;
          }
        }
      }
      if (_stable[i]) _lastActivityMs = now;
    }
  }

  bool isHeld(uint8_t b) const { return _stable[b]; }
  bool justPressed(uint8_t b) const { return _stable[b] && !_prevStable[b]; }
  bool justReleased(uint8_t b) const { return !_stable[b] && _prevStable[b]; }

  bool anyArrowJustPressed() const {
    return justPressed(BTN_UP) || justPressed(BTN_DOWN) ||
           justPressed(BTN_LEFT) || justPressed(BTN_RIGHT);
  }

  bool repeatNav(uint8_t b) {
    if (!_stable[b]) return false;
    if (justPressed(b)) return true;
    uint32_t now = millis();
    if ((now - _pressedAtMs[b] > 300) && (now - _lastRepeatMs[b] >= 90)) {
      _lastRepeatMs[b] = now;
      return true;
    }
    return false;
  }

  uint32_t heldMs(uint8_t b) const {
    return _stable[b] ? (millis() - _pressedAtMs[b]) : 0;
  }

  uint32_t idleMs() const { return millis() - _lastActivityMs; }

private:
  uint8_t _pins[BTN_COUNT];
  bool _raw[BTN_COUNT];
  bool _stable[BTN_COUNT];
  bool _prevStable[BTN_COUNT];
  uint32_t _lastDebounceMs[BTN_COUNT];
  uint32_t _pressedAtMs[BTN_COUNT];
  uint32_t _lastRepeatMs[BTN_COUNT];
  uint32_t _lastActivityMs;
};

InputManager input;

// ----------------------------------------------------------------------------
// Console Settings, Watch Faces, Reminders & Saved Data
// ----------------------------------------------------------------------------
enum WatchFaceStyle : uint8_t {
  FACE_DIGITAL = 0,
  FACE_ANALOG,
  FACE_FLIP,
  FACE_CLASSIC,
  FACE_CUSTOM_IMG,
  FACE_CUSTOM_CLOCK,
  FACE_SECONDS,
  FACE_BINARY,
  FACE_RADAR,
  FACE_MINIMAL,
  FACE_STACKED,
  FACE_NUMERALS,
  FACE_CALIFORNIA,
  FACE_MODULAR,
  FACE_RINGS,
  FACE_SOLAR,
  FACE_STYLE_COUNT
};

enum HomeAnimStyle : uint8_t {
  ANIM_NONE = 0,
  ANIM_STARS,
  ANIM_BOUNCE,
  ANIM_MATRIX,
  ANIM_SPARK,
  ANIM_SNOW,
  ANIM_WAVE,
  ANIM_FIREWORKS,
  ANIM_SCANLINE,
  ANIM_PULSE,
  ANIM_BLOOM,
  ANIM_LEAVES,
  ANIM_STYLE_COUNT
};

struct ConsoleSettings {
  uint8_t brightness;    // 0=Low, 1=Med, 2=High
  bool flipScreen;       // false=0 deg, true=180 deg
  bool invertOled;       // false=normal, true=inverted
  uint8_t sleepMins;     // 0=Off, 1=1m, 2=3m, 3=5m
  bool bleEnabled;       // Bluetooth On/Off toggle
  uint8_t faceStyle;     // WatchFaceStyle
  uint8_t animStyle;     // HomeAnimStyle
  bool use24h;           // 12h/24h clock format
  int16_t tzOffsetMin;   // Local timezone offset from UTC in minutes
  uint8_t extraGamesMask;// Bitmask for bonus games 20..23
  bool alarmEnabled;     // Daily Tools alarm ON/OFF
  uint8_t alarmHour;     // 0..23
  uint8_t alarmMin;      // 0..59
  bool soundGames;       // In-game SFX ON/OFF
  bool soundNotif;       // Incoming notification tone ON/OFF
  bool soundGeneral;     // Shutter, Timer, Reminder, Alarm & General tones ON/OFF
};

constexpr uint8_t MAX_REMINDERS = 10;
struct ReminderItem {
  bool used;
  bool done;
  char timeStr[8];
  char text[84];
};

constexpr uint8_t MAX_NOTIFS = 8;
struct NotifItem {
  bool used;
  char app[14];
  char title[26];
  char body[84];
};

ConsoleSettings settings;
uint16_t highScores[GAME_COUNT] = { 0 };
uint8_t customFaceBuf[1024] = { 0 };
bool hasCustomFace = false;
ReminderItem reminders[MAX_REMINDERS];
uint8_t reminderCount = 0;
NotifItem notifs[MAX_NOTIFS];
uint8_t notifCount = 0;

AppState appState = STATE_HOME;
uint8_t activeGame = GAME_SNAKE;
uint8_t mainMenuCursor = 0;
uint8_t gameSelectCursor = 0;
uint8_t reminderCursor = 0;
uint8_t notifCursor = 0;
uint8_t utilCursor = 0;
uint8_t scoresCursor = 0;
uint8_t settingsCursor = 0;
uint8_t pauseCursor = 0;
uint16_t lastGameScore = 0;
bool lastGameNewBest = false;
bool isDimmed = false;

float filteredBatteryV = 4.0f;
uint32_t lastBattReadMs = 0;

// Pending cross-task BLE sync flags (processed safely in loop())
volatile bool bleConnected = false;
volatile bool pendingTimeSync = false;
volatile uint32_t stagedEpoch = 0;
volatile int16_t stagedTzMin = 0;
volatile bool pendingFaceSave = false;
volatile bool pendingImgCommit = false;
volatile bool pendingRemSave = false;
volatile bool pendingNotifSave = false;
volatile bool pendingGamesSave = false;
volatile bool pendingCmdRx = false;

// Staging buffer for chunked 128x64 bitmap upload
uint8_t imgRxBuf[1024];
uint16_t imgRxExpectedLen = 0;
uint16_t imgRxExpectedCrc = 0;
uint16_t imgRxWritten = 0;
char remRxBuf[1024];
char notifRxBuf[1024];
char cmdRxBuf[32];
char prevTopNotifKey[128] = "";

// ----------------------------------------------------------------------------
// Non-blocking D0 Buzzer Engine & Scheduled Alert Overlay State
// ----------------------------------------------------------------------------
namespace Buzzer {
  enum SoundCategory : uint8_t { SND_ALWAYS = 0, SND_GAMES = 1, SND_NOTIF = 2, SND_GENERAL = 3 };
  struct Step { uint16_t freq; uint16_t durMs; };
  Step steps[8];
  uint8_t count = 0;
  uint8_t idx = 0;
  uint8_t activePrio = 0;
  uint32_t stepEndMs = 0;
  bool active = false;

  void begin() {
    ledcAttach(PIN_BUZZER, 2000, 10);
    ledcWriteTone(PIN_BUZZER, 0);
  }

  void stop() {
    active = false;
    count = 0;
    idx = 0;
    activePrio = 0;
    ledcWriteTone(PIN_BUZZER, 0);
  }

  bool isBusy() { return active; }

  void playSeq(const Step* seq, uint8_t n, uint8_t prio, uint8_t sndCat) {
    if (sndCat == SND_GAMES && !settings.soundGames) return;
    if (sndCat == SND_NOTIF && !settings.soundNotif) return;
    if (sndCat == SND_GENERAL && !settings.soundGeneral) return;
    if (active && prio < activePrio) return;
    if (n == 0 || n > 8) return;
    memcpy(steps, seq, n * sizeof(Step));
    count = n;
    idx = 0;
    activePrio = prio;
    active = true;
    stepEndMs = millis() + steps[0].durMs;
    ledcWriteTone(PIN_BUZZER, steps[0].freq);
  }

  void update() {
    if (!active) return;
    uint32_t now = millis();
    if ((int32_t)(now - stepEndMs) >= 0) {
      idx++;
      if (idx >= count) {
        stop();
      } else {
        stepEndMs = now + steps[idx].durMs;
        ledcWriteTone(PIN_BUZZER, steps[idx].freq);
      }
    }
  }

  void playSfx(uint16_t freq, uint16_t durMs) {
    const Step s[1] = { { freq, durMs } };
    playSeq(s, 1, 1, SND_GAMES);
  }
  void playGeneralSfx(uint16_t freq, uint16_t durMs) {
    const Step s[1] = { { freq, durMs } };
    playSeq(s, 1, 2, SND_GENERAL);
  }
  void playJump()     { const Step s[1] = { { 560, 32 } }; playSeq(s, 1, 1, SND_GAMES); }
  void playShoot()    { const Step s[2] = { { 1150, 22 }, { 720, 22 } }; playSeq(s, 2, 1, SND_GAMES); }
  void playScore()    { const Step s[2] = { { 880, 36 }, { 1319, 52 } }; playSeq(s, 2, 2, SND_GAMES); }
  void playHit()      { const Step s[2] = { { 250, 48 }, { 155, 65 } }; playSeq(s, 2, 2, SND_GAMES); }
  void playWin()      { const Step s[4] = { { 523, 55 }, { 659, 55 }, { 784, 55 }, { 1047, 95 } }; playSeq(s, 4, 2, SND_GAMES); }
  void playGameOver() { const Step s[4] = { { 440, 85 }, { 370, 85 }, { 311, 85 }, { 220, 180 } }; playSeq(s, 4, 3, SND_GAMES); }
  void playShutter()  { const Step s[2] = { { 1850, 35 }, { 2450, 45 } }; playSeq(s, 2, 2, SND_GENERAL); }
  void playNotify()   { const Step s[2] = { { 1175, 50 }, { 1568, 85 } }; playSeq(s, 2, 3, SND_NOTIF); }
  void playTimerEnd() { const Step s[4] = { { 1319, 95 }, { 1568, 95 }, { 2093, 180 }, { 0, 140 } }; playSeq(s, 4, 4, SND_GENERAL); }
  void playReminder() { const Step s[5] = { { 880, 80 }, { 1109, 80 }, { 1319, 80 }, { 1760, 160 }, { 0, 140 } }; playSeq(s, 5, 4, SND_GENERAL); }
  void playAlarm()    { const Step s[4] = { { 2200, 110 }, { 0, 50 }, { 2600, 130 }, { 0, 110 } }; playSeq(s, 4, 5, SND_GENERAL); }
  // Find My Key alert must NEVER be muted by any sound setting
  void playFindKey()  { const Step s[4] = { { 2850, 110 }, { 0, 40 }, { 3400, 110 }, { 0, 60 } }; playSeq(s, 4, 6, SND_ALWAYS); }
}

enum ActiveAlertType : uint8_t { ALERT_NONE = 0, ALERT_FIND_KEY, ALERT_REMINDER, ALERT_ALARM };
ActiveAlertType activeAlert = ALERT_NONE;
uint32_t activeAlertUntilMs = 0;
char activeAlertTitle[24] = "";
char activeAlertBody[84] = "";
uint32_t lastCheckedMinId = 0xFFFFFFFFUL;

// ----------------------------------------------------------------------------
// Settings, Power & Display Helpers
// ----------------------------------------------------------------------------
void applyDisplaySettings() {
  static const uint8_t contrastLevels[3] = { 12, 110, 255 };
  uint8_t contrast = isDimmed ? 2 : contrastLevels[settings.brightness % 3];
  display.ssd1306_command(SSD1306_SETCONTRAST);
  display.ssd1306_command(contrast);
  display.setRotation(settings.flipScreen ? 2 : 0);
  display.invertDisplay(settings.invertOled);
}

void saveSettings() {
  prefs.begin("tinykey", false);
  prefs.putUChar("bright", settings.brightness);
  prefs.putBool("flip2", settings.flipScreen);
  prefs.putBool("invert", settings.invertOled);
  prefs.putUChar("sleep", settings.sleepMins);
  prefs.putBool("bleOn", settings.bleEnabled);
  prefs.putUChar("face", settings.faceStyle);
  prefs.putUChar("anim", settings.animStyle);
  prefs.putBool("u24h", settings.use24h);
  prefs.putShort("tzMin", settings.tzOffsetMin);
  prefs.putUChar("xGames", settings.extraGamesMask);
  prefs.putBool("almOn", settings.alarmEnabled);
  prefs.putUChar("almH", settings.alarmHour);
  prefs.putUChar("almM", settings.alarmMin);
  prefs.putBool("sndGame", settings.soundGames);
  prefs.putBool("sndNotif", settings.soundNotif);
  prefs.putBool("sndGen", settings.soundGeneral);
  prefs.end();
}

bool parseHHMM(const char* s, uint8_t& outH, uint8_t& outM) {
  if (!s) return false;
  while (*s == ' ') s++;
  if (strlen(s) < 4) return false;
  const char* colon = strchr(s, ':');
  if (!colon || colon == s) return false;
  int hh = atoi(s);
  int mm = atoi(colon + 1);
  if (hh < 0 || hh > 23 || mm < 0 || mm > 59) return false;
  outH = (uint8_t)hh;
  outM = (uint8_t)mm;
  return true;
}

void parseRemindersBlob(const char* blob) {
  reminderCount = 0;
  for (uint8_t i = 0; i < MAX_REMINDERS; i++) reminders[i].used = false;
  if (!blob || blob[0] == '\0') return;
  const char* p = blob;
  while (*p && reminderCount < MAX_REMINDERS) {
    const char* lineEnd = strchr(p, '\n');
    size_t len = lineEnd ? (size_t)(lineEnd - p) : strlen(p);
    if (len > 4) {
      char line[120];
      size_t copyLen = min(len, sizeof(line) - 1);
      memcpy(line, p, copyLen);
      line[copyLen] = '\0';
      char* sep1 = strchr(line, '|');
      char* sep2 = sep1 ? strchr(sep1 + 1, '|') : nullptr;
      if (sep1 && sep2) {
        ReminderItem& item = reminders[reminderCount];
        item.used = true;
        item.done = (line[0] == '1');
        *sep2 = '\0';
        strncpy(item.timeStr, sep1 + 1, sizeof(item.timeStr) - 1);
        item.timeStr[sizeof(item.timeStr) - 1] = '\0';
        strncpy(item.text, sep2 + 1, sizeof(item.text) - 1);
        item.text[sizeof(item.text) - 1] = '\0';
        reminderCount++;
      }
    }
    if (!lineEnd) break;
    p = lineEnd + 1;
  }
}

void serializeRemindersBlob(char* out, size_t outSize) {
  size_t pos = 0;
  out[0] = '\0';
  for (uint8_t i = 0; i < reminderCount; i++) {
    if (!reminders[i].used) continue;
    int n = snprintf(out + pos, outSize - pos, "%c|%s|%s\n",
                     reminders[i].done ? '1' : '0',
                     reminders[i].timeStr,
                     reminders[i].text);
    if (n <= 0 || pos + (size_t)n >= outSize) break;
    pos += (size_t)n;
  }
}

void saveReminders() {
  char buf[1024];
  serializeRemindersBlob(buf, sizeof(buf));
  prefs.begin("tinykey", false);
  prefs.putString("rems", buf);
  prefs.end();
}

void parseNotifsBlob(const char* blob) {
  notifCount = 0;
  for (uint8_t i = 0; i < MAX_NOTIFS; i++) notifs[i].used = false;
  if (!blob || blob[0] == '\0') return;
  const char* p = blob;
  while (*p && notifCount < MAX_NOTIFS) {
    const char* lineEnd = strchr(p, '\n');
    size_t len = lineEnd ? (size_t)(lineEnd - p) : strlen(p);
    if (len > 3) {
      char line[140];
      size_t copyLen = min(len, sizeof(line) - 1);
      memcpy(line, p, copyLen);
      line[copyLen] = '\0';
      char* sep1 = strchr(line, '|');
      char* sep2 = sep1 ? strchr(sep1 + 1, '|') : nullptr;
      if (sep1 && sep2) {
        NotifItem& item = notifs[notifCount];
        item.used = true;
        *sep1 = '\0';
        *sep2 = '\0';
        strncpy(item.app, line, sizeof(item.app) - 1);
        item.app[sizeof(item.app) - 1] = '\0';
        strncpy(item.title, sep1 + 1, sizeof(item.title) - 1);
        item.title[sizeof(item.title) - 1] = '\0';
        strncpy(item.body, sep2 + 1, sizeof(item.body) - 1);
        item.body[sizeof(item.body) - 1] = '\0';
        notifCount++;
      }
    }
    if (!lineEnd) break;
    p = lineEnd + 1;
  }
}

void saveCustomFace() {
  prefs.begin("tinykey", false);
  prefs.putBytes("cface", customFaceBuf, 1024);
  prefs.putBool("hasCF", true);
  prefs.end();
}

void loadPersistentData() {
  prefs.begin("tinykey", true);
  settings.brightness = prefs.getUChar("bright", 1);
  if (settings.brightness > 2) settings.brightness = 1;
  settings.flipScreen = prefs.getBool("flip2", DEFAULT_OLED_FLIP);
  settings.invertOled = prefs.getBool("invert", false);
  settings.sleepMins  = prefs.getUChar("sleep", 2);
  if (settings.sleepMins > 3) settings.sleepMins = 2;
  settings.bleEnabled = prefs.getBool("bleOn", false);
  settings.faceStyle  = prefs.getUChar("face", FACE_DIGITAL);
  if (settings.faceStyle >= FACE_STYLE_COUNT) settings.faceStyle = FACE_DIGITAL;
  settings.animStyle  = prefs.getUChar("anim", ANIM_NONE);
  if (settings.animStyle >= ANIM_STYLE_COUNT) settings.animStyle = ANIM_NONE;
  settings.use24h     = prefs.getBool("u24h", false);
  settings.tzOffsetMin = prefs.getShort("tzMin", 330);
  settings.extraGamesMask = prefs.getUChar("xGames", 0);
  settings.alarmEnabled = prefs.getBool("almOn", false);
  settings.alarmHour = prefs.getUChar("almH", 7);
  if (settings.alarmHour > 23) settings.alarmHour = 7;
  settings.alarmMin = prefs.getUChar("almM", 0);
  if (settings.alarmMin > 59) settings.alarmMin = 0;
  bool legacySnd = prefs.getBool("sndOn", true);
  settings.soundGames   = prefs.getBool("sndGame", legacySnd);
  settings.soundNotif   = prefs.getBool("sndNotif", legacySnd);
  settings.soundGeneral = prefs.getBool("sndGen", legacySnd);

  hasCustomFace = prefs.getBool("hasCF", false);
  if (hasCustomFace) {
    size_t got = prefs.getBytes("cface", customFaceBuf, 1024);
    if (got != 1024) hasCustomFace = false;
  }

  String rems = prefs.getString("rems", "0|09:00|Connect TinyKey App\n");
  parseRemindersBlob(rems.c_str());

  for (uint8_t i = 0; i < GAME_COUNT; i++) {
    highScores[i] = prefs.getUShort(GAMES[i].nvsKey, 0);
  }
  prefs.end();
}

uint8_t getVisibleGameIds(uint8_t outIds[GAME_COUNT]) {
  uint8_t cnt = 0;
  for (uint8_t i = 0; i < BASE_GAME_COUNT; i++) outIds[cnt++] = i;
  for (uint8_t b = 0; b < 4; b++) {
    if (settings.extraGamesMask & (1 << b)) outIds[cnt++] = BASE_GAME_COUNT + b;
  }
  return cnt;
}

uint16_t crc16Ccitt(const uint8_t* data, size_t len) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < len; i++) {
    crc ^= (uint16_t)data[i] << 8;
    for (uint8_t j = 0; j < 8; j++) {
      crc = (crc & 0x8000) ? ((crc << 1) ^ 0x1021) : (crc << 1);
    }
  }
  return crc;
}

// ----------------------------------------------------------------------------
// Dual-Mode Bonded BLE Subsystem (HID Media/Shutter + TinyKey Sync GATT)
// ----------------------------------------------------------------------------
namespace TinyKeyBLE {
  constexpr const char* SVC_UUID   = "7a500001-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_TIME    = "7a500002-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_FACE    = "7a500003-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_IMG     = "7a500004-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_REM     = "7a500005-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_GAMES   = "7a500006-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_CMD     = "7a500007-1155-4a22-9b10-778899aabbcc";
  constexpr const char* CH_NOTIF   = "7a500008-1155-4a22-9b10-778899aabbcc";

  // Standard Consumer Control HID Report Map (Report ID 1: 16-bit Consumer Usage)
  static const uint8_t HID_CONSUMER_MAP[] = {
    0x05, 0x0C,        // Usage Page (Consumer)
    0x09, 0x01,        // Usage (Consumer Control)
    0xA1, 0x01,        // Collection (Application)
    0x85, 0x01,        //   Report ID (1)
    0x15, 0x00,        //   Logical Minimum (0)
    0x26, 0xFF, 0x03,  //   Logical Maximum (1023)
    0x19, 0x00,        //   Usage Minimum (0)
    0x2A, 0xFF, 0x03,  //   Usage Maximum (1023)
    0x75, 0x10,        //   Report Size (16)
    0x95, 0x01,        //   Report Count (1)
    0x81, 0x00,        //   Input (Data, Array, Absolute)
    0xC0               // End Collection
  };

  bool initialized = false;
  bool advertisingActive = false;
  bool finderRssiStream = false;
  uint32_t lastRssiReqMs = 0;
  volatile bool pendingRssiSend = false;
  volatile int8_t stagedPeerRssi = 0;
#if defined(CONFIG_BLUEDROID_ENABLED)
  esp_bd_addr_t peerBda = { 0 };
  bool hasPeerBda = false;
#endif
  BLEServer* pServer = nullptr;
  BLEHIDDevice* pHid = nullptr;
  BLECharacteristic* pInputConsumer = nullptr;
  BLECharacteristic* pCharTime = nullptr;
  BLECharacteristic* pCharFace = nullptr;
  BLECharacteristic* pCharImg = nullptr;
  BLECharacteristic* pCharRem = nullptr;
  BLECharacteristic* pCharGames = nullptr;
  BLECharacteristic* pCharCmd = nullptr;
  BLECharacteristic* pCharNotif = nullptr;

  class ServerCb : public BLEServerCallbacks {
#if defined(CONFIG_BLUEDROID_ENABLED)
    void onConnect(BLEServer* s, esp_ble_gatts_cb_param_t* param) override {
      memcpy(peerBda, param->connect.remote_bda, sizeof(esp_bd_addr_t));
      hasPeerBda = true;
      bleConnected = true;
    }
#else
    void onConnect(BLEServer* s) override {
      bleConnected = true;
    }
#endif
    void onDisconnect(BLEServer* s) override {
      bleConnected = false;
      finderRssiStream = false;
#if defined(CONFIG_BLUEDROID_ENABLED)
      hasPeerBda = false;
#endif
      if (settings.bleEnabled && advertisingActive) {
        s->startAdvertising();
      }
    }
  };

#if defined(CONFIG_BLUEDROID_ENABLED)
  void gapEventCb(esp_gap_ble_cb_event_t event, esp_ble_gap_cb_param_t* param) {
    if (event == ESP_GAP_BLE_READ_RSSI_COMPLETE_EVT &&
        param->read_rssi_cmpl.status == ESP_BT_STATUS_SUCCESS) {
      stagedPeerRssi = param->read_rssi_cmpl.rssi;
      pendingRssiSend = true;
    }
  }
#endif

  class TimeCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      if (c->getLength() >= 6) {
        const uint8_t* d = c->getData();
        uint32_t ep = (uint32_t)d[0] | ((uint32_t)d[1] << 8) | ((uint32_t)d[2] << 16) | ((uint32_t)d[3] << 24);
        int16_t tz = (int16_t)((uint16_t)d[4] | ((uint16_t)d[5] << 8));
        stagedEpoch = ep;
        stagedTzMin = tz;
        pendingTimeSync = true;
      }
    }
  };

  class FaceCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      if (c->getLength() >= 3) {
        const uint8_t* d = c->getData();
        if (d[0] < FACE_STYLE_COUNT) settings.faceStyle = d[0];
        if (d[1] < ANIM_STYLE_COUNT) settings.animStyle = d[1];
        settings.use24h = (d[2] & 0x01) != 0;
        if (c->getLength() >= 4) settings.extraGamesMask = d[3] & 0x0F;
        pendingFaceSave = true;
      }
    }
  };

  class ImgCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      size_t len = c->getLength();
      const uint8_t* d = c->getData();
      if (len < 1) return;
      uint8_t op = d[0];
      if (op == 0x01 && len >= 5) {
        imgRxExpectedLen = (uint16_t)d[1] | ((uint16_t)d[2] << 8);
        imgRxExpectedCrc = (uint16_t)d[3] | ((uint16_t)d[4] << 8);
        imgRxWritten = 0;
        memset(imgRxBuf, 0, sizeof(imgRxBuf));
      } else if (op == 0x02 && len >= 4) {
        uint16_t off = (uint16_t)d[1] | ((uint16_t)d[2] << 8);
        size_t pay = len - 3;
        if (off + pay <= sizeof(imgRxBuf)) {
          memcpy(imgRxBuf + off, d + 3, pay);
          if (off + pay > imgRxWritten) imgRxWritten = off + pay;
        }
      } else if (op == 0x03) {
        if (imgRxExpectedLen == 1024 && imgRxWritten == 1024 &&
            crc16Ccitt(imgRxBuf, 1024) == imgRxExpectedCrc) {
          pendingImgCommit = true;
        }
      }
    }
  };

  class RemCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      size_t len = min(c->getLength(), sizeof(remRxBuf) - 1);
      memcpy(remRxBuf, c->getData(), len);
      remRxBuf[len] = '\0';
      pendingRemSave = true;
    }
  };

  class GamesCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      if (c->getLength() >= 1) {
        settings.extraGamesMask = c->getData()[0] & 0x0F;
        pendingGamesSave = true;
      }
    }
  };

  class NotifCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      size_t len = min(c->getLength(), sizeof(notifRxBuf) - 1);
      memcpy(notifRxBuf, c->getData(), len);
      notifRxBuf[len] = '\0';
      pendingNotifSave = true;
    }
  };

  class CmdCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* c) override {
      size_t len = min(c->getLength(), sizeof(cmdRxBuf) - 1);
      memcpy(cmdRxBuf, c->getData(), len);
      cmdRxBuf[len] = '\0';
      pendingCmdRx = true;
    }
  };

  void syncCharacteristics() {
    if (!initialized) return;
    uint8_t fbuf[4] = { settings.faceStyle, settings.animStyle, (uint8_t)(settings.use24h ? 1 : 0), settings.extraGamesMask };
    pCharFace->setValue(fbuf, 4);
    pCharGames->setValue(&settings.extraGamesMask, 1);
    char rbuf[1024];
    serializeRemindersBlob(rbuf, sizeof(rbuf));
    pCharRem->setValue((const uint8_t*)rbuf, strlen(rbuf));
  }

  void notifyRemindersChanged() {
    if (!initialized || !bleConnected) return;
    char rbuf[1024];
    serializeRemindersBlob(rbuf, sizeof(rbuf));
    pCharRem->setValue((const uint8_t*)rbuf, strlen(rbuf));
    pCharRem->notify();
  }

  bool sendCommand(const char* cmd) {
    if (!initialized || !bleConnected || !pCharCmd) return false;
    pCharCmd->setValue((const uint8_t*)cmd, strlen(cmd));
    pCharCmd->notify();
    return true;
  }

  void beginOnce() {
    if (initialized) return;
    BLEDevice::init("TinyKey");
    BLEDevice::setMTU(256);
#if defined(CONFIG_BLUEDROID_ENABLED)
    BLEDevice::setCustomGapHandler(gapEventCb);
#endif

    BLESecurity* pSec = new BLESecurity();
    pSec->setAuthenticationMode(ESP_LE_AUTH_BOND);
    pSec->setCapability(ESP_IO_CAP_NONE);
    pSec->setInitEncryptionKey(ESP_BLE_ENC_KEY_MASK | ESP_BLE_ID_KEY_MASK);
    pSec->setRespEncryptionKey(ESP_BLE_ENC_KEY_MASK | ESP_BLE_ID_KEY_MASK);

    pServer = BLEDevice::createServer();
    pServer->setCallbacks(new ServerCb());

    // 1. Standard BLE HID Device FIRST so 0x180A/0x1812/0x180F keep their exact GATT handles
    //    (works system-wide even with TinyKey app closed, without breaking bonded HID_HOST caches).
    pHid = new BLEHIDDevice(pServer);
    pInputConsumer = pHid->inputReport(1);
    pHid->manufacturer()->setValue("TinyKey");
    pHid->pnp(0x02, 0xE502, 0xA111, 0x0110);
    pHid->hidInfo(0x00, 0x01);
    pHid->reportMap((uint8_t*)HID_CONSUMER_MAP, sizeof(HID_CONSUMER_MAP));
    pHid->setBatteryLevel(100);

    // 2. Custom TinyKey Sync Service SECOND, started BEFORE pServer->start() so NimBLE exposes all 6 services.
    BLEService* pSync = pServer->createService(BLEUUID(SVC_UUID), 32);
    pCharTime = pSync->createCharacteristic(CH_TIME, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    pCharTime->setCallbacks(new TimeCb());

    pCharFace = pSync->createCharacteristic(CH_FACE, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    pCharFace->setCallbacks(new FaceCb());

    pCharImg = pSync->createCharacteristic(CH_IMG, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    pCharImg->setCallbacks(new ImgCb());

    pCharRem = pSync->createCharacteristic(CH_REM, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_NOTIFY);
#if defined(CONFIG_BLUEDROID_ENABLED)
    pCharRem->addDescriptor(new BLE2902());
#endif
    pCharRem->setCallbacks(new RemCb());

    pCharGames = pSync->createCharacteristic(CH_GAMES, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    pCharGames->setCallbacks(new GamesCb());

    pCharCmd = pSync->createCharacteristic(
      CH_CMD,
      BLECharacteristic::PROPERTY_READ |
      BLECharacteristic::PROPERTY_WRITE |
      BLECharacteristic::PROPERTY_WRITE_NR |
      BLECharacteristic::PROPERTY_NOTIFY
    );
#if defined(CONFIG_BLUEDROID_ENABLED)
    pCharCmd->addDescriptor(new BLE2902());
#endif
    pCharCmd->setCallbacks(new CmdCb());

    pCharNotif = pSync->createCharacteristic(CH_NOTIF, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    pCharNotif->setCallbacks(new NotifCb());

    pHid->deviceInfo()->start();
    pHid->hidService()->start();
    pHid->batteryService()->start();
    pSync->start();
    pServer->start();

    BLEAdvertising* pAdv = BLEDevice::getAdvertising();
    pAdv->setAppearance(GENERIC_HID);
    pAdv->addServiceUUID(pHid->hidService()->getUUID());
    pAdv->addServiceUUID(pSync->getUUID());
    pAdv->setScanResponse(true);

    initialized = true;
    syncCharacteristics();
  }

  void setEnabled(bool en) {
    settings.bleEnabled = en;
    if (en) {
      beginOnce();
      syncCharacteristics();
      BLEDevice::startAdvertising();
      advertisingActive = true;
    } else {
      advertisingActive = false;
      if (initialized) {
        BLEDevice::getAdvertising()->stop();
        if (bleConnected && pServer) {
          pServer->disconnect(pServer->getConnId());
        }
      }
      bleConnected = false;
    }
  }

  bool sendConsumerKey(uint16_t usage) {
    if (!initialized || !bleConnected || !pInputConsumer) return false;
    uint8_t msg[2] = { (uint8_t)(usage & 0xFF), (uint8_t)((usage >> 8) & 0xFF) };
    pInputConsumer->setValue(msg, 2);
    pInputConsumer->notify();
    delay(25);
    uint8_t rel[2] = { 0, 0 };
    pInputConsumer->setValue(rel, 2);
    pInputConsumer->notify();
    return true;
  }
}

bool getLocalTimeParts(struct tm& outTm);

void triggerAlert(ActiveAlertType type, const char* title, const char* body, uint32_t durationMs) {
  activeAlert = type;
  activeAlertUntilMs = millis() + durationMs;
  strncpy(activeAlertTitle, title, sizeof(activeAlertTitle) - 1);
  activeAlertTitle[sizeof(activeAlertTitle) - 1] = '\0';
  strncpy(activeAlertBody, body ? body : "", sizeof(activeAlertBody) - 1);
  activeAlertBody[sizeof(activeAlertBody) - 1] = '\0';
  isDimmed = false;
  applyDisplaySettings();
  if (type == ALERT_FIND_KEY) Buzzer::playFindKey();
  else if (type == ALERT_ALARM) Buzzer::playAlarm();
  else if (type == ALERT_REMINDER) Buzzer::playReminder();
}

void dismissActiveAlert() {
  if (activeAlert == ALERT_FIND_KEY) {
    TinyKeyBLE::sendCommand("KEY_STOP");
  }
  activeAlert = ALERT_NONE;
  Buzzer::stop();
}

void checkScheduledAlerts(bool forceWakeWindow) {
  time_t nowSec = time(nullptr);
  if (nowSec < 1700000000L) return;
  time_t localSec = nowSec + (time_t)settings.tzOffsetMin * 60;
  uint32_t minId = (uint32_t)(localSec / 60);
  if (!forceWakeWindow && minId == lastCheckedMinId) return;
  lastCheckedMinId = minId;

  struct tm tinfo;
  gmtime_r(&localSec, &tinfo);
  int32_t curMinDay = (int32_t)tinfo.tm_hour * 60 + tinfo.tm_min;

  auto matchesMinute = [&](uint8_t hh, uint8_t mm) -> bool {
    int32_t tgt = (int32_t)hh * 60 + mm;
    if (!forceWakeWindow) return curMinDay == tgt;
    int32_t diff = abs(curMinDay - tgt);
    return diff <= 1 || diff >= 1439;
  };

  if (settings.alarmEnabled && matchesMinute(settings.alarmHour, settings.alarmMin)) {
    char msg[32];
    snprintf(msg, sizeof(msg), "Time %02u:%02u", settings.alarmHour, settings.alarmMin);
    triggerAlert(ALERT_ALARM, "ALARM!", msg, 30000UL);
    return;
  }

  for (uint8_t i = 0; i < reminderCount; i++) {
    if (!reminders[i].used || reminders[i].done) continue;
    uint8_t rh = 0, rm = 0;
    if (parseHHMM(reminders[i].timeStr, rh, rm) && matchesMinute(rh, rm)) {
      char hdr[24];
      snprintf(hdr, sizeof(hdr), "REM %02u:%02u", rh, rm);
      triggerAlert(ALERT_REMINDER, hdr, reminders[i].text, 25000UL);
      return;
    }
  }
}

void processPendingBleUpdates() {
  if (pendingTimeSync) {
    pendingTimeSync = false;
    struct timeval tv;
    tv.tv_sec = (time_t)stagedEpoch;
    tv.tv_usec = 0;
    settimeofday(&tv, nullptr);
    settings.tzOffsetMin = stagedTzMin;
    saveSettings();
  }
  if (pendingFaceSave) {
    pendingFaceSave = false;
    saveSettings();
  }
  if (pendingImgCommit) {
    pendingImgCommit = false;
    memcpy(customFaceBuf, imgRxBuf, 1024);
    hasCustomFace = true;
    saveCustomFace();
    if (settings.faceStyle != FACE_CUSTOM_IMG && settings.faceStyle != FACE_CUSTOM_CLOCK) {
      settings.faceStyle = FACE_CUSTOM_CLOCK;
      saveSettings();
    }
  }
  if (pendingRemSave) {
    pendingRemSave = false;
    parseRemindersBlob(remRxBuf);
    saveReminders();
    if (reminderCursor >= reminderCount) reminderCursor = 0;
  }
  if (pendingNotifSave) {
    pendingNotifSave = false;
    parseNotifsBlob(notifRxBuf);
    if (notifCursor >= notifCount) notifCursor = 0;
    if (notifCount > 0) {
      char curKey[128];
      snprintf(curKey, sizeof(curKey), "%s|%s|%s", notifs[0].app, notifs[0].title, notifs[0].body);
      if (strcmp(curKey, prevTopNotifKey) != 0) {
        strncpy(prevTopNotifKey, curKey, sizeof(prevTopNotifKey) - 1);
        prevTopNotifKey[sizeof(prevTopNotifKey) - 1] = '\0';
        Buzzer::playNotify();
      }
    } else {
      prevTopNotifKey[0] = '\0';
    }
  }
  if (pendingGamesSave) {
    pendingGamesSave = false;
    saveSettings();
  }
  if (pendingCmdRx) {
    pendingCmdRx = false;
    if (strcmp(cmdRxBuf, "KEY_RING") == 0) {
      triggerAlert(ALERT_FIND_KEY, "FIND TINYKEY!", "Press A/B to stop", 30000UL);
    } else if (strcmp(cmdRxBuf, "KEY_STOP") == 0) {
      if (activeAlert == ALERT_FIND_KEY) {
        activeAlert = ALERT_NONE;
        Buzzer::stop();
      }
    } else if (strcmp(cmdRxBuf, "RSSI_ON") == 0) {
      TinyKeyBLE::finderRssiStream = true;
      TinyKeyBLE::lastRssiReqMs = 0;
    } else if (strcmp(cmdRxBuf, "RSSI_OFF") == 0) {
      TinyKeyBLE::finderRssiStream = false;
    }
  }
}

void updateFinderTelemetry() {
  if (!TinyKeyBLE::finderRssiStream || !bleConnected) return;
  uint32_t now = millis();
  if (now - TinyKeyBLE::lastRssiReqMs >= 220UL) {
    TinyKeyBLE::lastRssiReqMs = now;
#if defined(CONFIG_BLUEDROID_ENABLED)
    if (TinyKeyBLE::hasPeerBda) {
      esp_ble_gap_read_rssi(TinyKeyBLE::peerBda);
    }
#elif defined(CONFIG_NIMBLE_ENABLED)
    if (TinyKeyBLE::pServer) {
      int8_t r = 0;
      if (ble_gap_conn_rssi(TinyKeyBLE::pServer->getConnId(), &r) == 0) {
        TinyKeyBLE::stagedPeerRssi = r;
        TinyKeyBLE::pendingRssiSend = true;
      }
    }
#endif
  }
  if (TinyKeyBLE::pendingRssiSend) {
    TinyKeyBLE::pendingRssiSend = false;
    char rbuf[16];
    snprintf(rbuf, sizeof(rbuf), "RSSI:%d", (int)TinyKeyBLE::stagedPeerRssi);
    TinyKeyBLE::sendCommand(rbuf);
  }
}

void saveHighScore(uint8_t gameId, uint16_t score) {
  if (score > highScores[gameId]) {
    highScores[gameId] = score;
    lastGameNewBest = true;
    prefs.begin("tinykey", false);
    prefs.putUShort(GAMES[gameId].nvsKey, score);
    prefs.end();
  } else {
    lastGameNewBest = false;
  }
}

void clearAllHighScores() {
  prefs.begin("tinykey", false);
  for (uint8_t i = 0; i < GAME_COUNT; i++) {
    highScores[i] = 0;
    prefs.putUShort(GAMES[i].nvsKey, 0);
  }
  prefs.end();
}

uint64_t computeNextWakeSleepUs() {
  struct tm tinfo;
  if (!getLocalTimeParts(tinfo)) return 0;
  int32_t nowSecDay = (int32_t)tinfo.tm_hour * 3600L + (int32_t)tinfo.tm_min * 60L + tinfo.tm_sec;
  int32_t minDiff = 86401L;
  auto checkTarget = [&](uint8_t hh, uint8_t mm) {
    if (hh > 23 || mm > 59) return;
    int32_t tgt = (int32_t)hh * 3600L + (int32_t)mm * 60L;
    int32_t diff = tgt - nowSecDay;
    if (diff <= 3) diff += 86400L;
    if (diff < minDiff) minDiff = diff;
  };
  if (settings.alarmEnabled) checkTarget(settings.alarmHour, settings.alarmMin);
  for (uint8_t i = 0; i < reminderCount; i++) {
    if (!reminders[i].used || reminders[i].done) continue;
    uint8_t rh = 0, rm = 0;
    if (parseHHMM(reminders[i].timeStr, rh, rm)) checkTarget(rh, rm);
  }
  if (minDiff <= 86400L) return (uint64_t)minDiff * 1000000ULL;
  return 0;
}

void enterDeepSleep() {
  Buzzer::stop();
  pinMode(PIN_BUZZER, OUTPUT);
  digitalWrite(PIN_BUZZER, LOW);

  uint64_t timerWakeUs = computeNextWakeSleepUs();

  display.clearDisplay();
  display.drawRoundRect(14, 14, 100, 36, 4, SSD1306_WHITE);
  display.setTextColor(SSD1306_WHITE);
  display.setTextSize(1);
  display.setCursor(34, 21);
  display.print(F("SLEEPING..."));
  display.setCursor(22, 34);
  display.print(timerWakeUs > 0 ? F("A / Timer wakes") : F("Press A to wake"));
  display.display();
  delay(650);

  while (digitalRead(PIN_BTN_A) == LOW) delay(20);
  delay(50);

  display.ssd1306_command(SSD1306_DISPLAYOFF);

  gpio_num_t wakePin = (gpio_num_t)PIN_BTN_A;
  rtc_gpio_init(wakePin);
  rtc_gpio_set_direction(wakePin, RTC_GPIO_MODE_INPUT_ONLY);
  rtc_gpio_pullup_dis(wakePin);
  rtc_gpio_pulldown_dis(wakePin);
  esp_sleep_enable_ext0_wakeup(wakePin, 0);
  if (timerWakeUs > 0) {
    esp_sleep_enable_timer_wakeup(timerWakeUs);
  }
  esp_deep_sleep_start();
}

void updatePowerManagement() {
  uint32_t idle = input.idleMs();
  bool shouldDim = (idle > 30000UL) && (activeAlert == ALERT_NONE);
  if (shouldDim != isDimmed) {
    isDimmed = shouldDim;
    applyDisplaySettings();
  }

  static const uint32_t sleepDurationsMs[4] = { 0, 60000UL, 180000UL, 300000UL };
  uint32_t limit = sleepDurationsMs[settings.sleepMins % 4];
  if (limit > 0 && idle >= limit && activeAlert == ALERT_NONE) enterDeepSleep();

#if HAS_BATTERY_DIVIDER
  uint32_t now = millis();
  if (now - lastBattReadMs > 2000 || lastBattReadMs == 0) {
    lastBattReadMs = now;
    uint32_t mv = analogReadMilliVolts(PIN_BATTERY);
    float v = (mv * 2.0f) / 1000.0f;
    filteredBatteryV = (filteredBatteryV * 0.8f) + (v * 0.2f);
  }
#endif
}

// ----------------------------------------------------------------------------
// Shared GUI Drawing Helpers
// ----------------------------------------------------------------------------
void drawTopStatusIcons() {
  int16_t rx = SCREEN_WIDTH;
  if (settings.bleEnabled) {
    rx = bleConnected ? 108 : 114;
    display.setTextSize(1);
    display.setTextColor(SSD1306_WHITE);
    display.setCursor(rx, 1);
    display.print(bleConnected ? F("BT*") : F("BT"));
  }
  if (notifCount > 0) {
    int16_t ix = rx - 12;
    if (ix < 0) ix = 0;
    display.drawRect(ix, 1, 9, 7, SSD1306_WHITE);
    display.drawLine(ix, 1, ix + 4, 4, SSD1306_WHITE);
    display.drawLine(ix + 8, 1, ix + 4, 4, SSD1306_WHITE);
  }
}

void drawStatusBar(const char* title) {
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(2, 1);
  display.print(title);
  drawTopStatusIcons();
  display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
}

void drawCleanMenuRow(uint8_t row, bool selected, const char* label, const char* rightTxt = nullptr) {
  int16_t ry = (int16_t)row * 16;
  if (selected) {
    display.fillRoundRect(2, ry + 1, 124, 14, 3, SSD1306_WHITE);
    display.setTextColor(SSD1306_BLACK);
  } else {
    display.setTextColor(SSD1306_WHITE);
  }
  display.setTextSize(1);
  display.setCursor(7, ry + 4);
  for (uint8_t i = 0; label[i] && i < 16; i++) {
    char ch = label[i];
    if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');
    display.print(ch);
  }
  if (rightTxt && rightTxt[0] != '\0') {
    int16_t rw = (int16_t)strlen(rightTxt) * 6;
    display.setCursor(122 - rw, ry + 4);
    for (uint8_t i = 0; rightTxt[i]; i++) {
      char ch = rightTxt[i];
      if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');
      display.print(ch);
    }
  }
}

void drawHintBar(const char* leftHint, const char* rightHint) {
  display.drawFastHLine(0, 53, SCREEN_WIDTH, SSD1306_WHITE);
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(2, 55);
  display.print(leftHint);
  if (rightHint && rightHint[0] != '\0') {
    int16_t rw = strlen(rightHint) * 6;
    display.setCursor(SCREEN_WIDTH - rw - 2, 55);
    display.print(rightHint);
  }
}

void drawCenteredText(const char* text, int16_t y, uint8_t size, uint16_t color) {
  display.setTextSize(size);
  display.setTextColor(color);
  int16_t w = (int16_t)strlen(text) * 6 * size;
  int16_t x = (SCREEN_WIDTH - w) / 2;
  if (x < 0) x = 0;
  display.setCursor(x, y);
  display.print(text);
}

void finishGame(uint8_t gameId, uint16_t score) {
  lastGameScore = score;
  saveHighScore(gameId, score);
  Buzzer::playGameOver();
  appState = STATE_GAME_OVER;
}

void drawGameHud(const char* label, uint16_t score, uint8_t gameId) {
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(2, 1);
  display.print(label);
  char buf[22];
  snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[gameId]);
  display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1);
  display.print(buf);
  display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
}

// ----------------------------------------------------------------------------
// GAME 1: SNAKE
// ----------------------------------------------------------------------------
namespace GameSnake {
  constexpr uint8_t CELL = 4, OX = 2, OY = 13, COLS = 31, ROWS = 12;
  constexpr uint16_t MAX_LEN = 200;
  int8_t sx[MAX_LEN], sy[MAX_LEN];
  uint16_t len, score;
  int8_t dirX, dirY, nextDirX, nextDirY, foodX, foodY;
  uint32_t lastStepMs;

  void spawnFood() {
    for (uint16_t t = 0; t < 250; t++) {
      int8_t fx = random(0, COLS), fy = random(0, ROWS);
      bool hit = false;
      for (uint16_t i = 0; i < len; i++) if (sx[i] == fx && sy[i] == fy) { hit = true; break; }
      if (!hit) { foodX = fx; foodY = fy; return; }
    }
    foodX = 2; foodY = 2;
  }

  void init() {
    len = 4;
    for (uint16_t i = 0; i < len; i++) { sx[i] = 10 - i; sy[i] = 6; }
    dirX = 1; dirY = 0; nextDirX = 1; nextDirY = 0; score = 0;
    lastStepMs = millis();
    spawnFood();
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.justPressed(BTN_UP) && dirY == 0)         { nextDirX = 0; nextDirY = -1; }
    else if (input.justPressed(BTN_DOWN) && dirY == 0)  { nextDirX = 0; nextDirY = 1;  }
    else if (input.justPressed(BTN_LEFT) && dirX == 0)  { nextDirX = -1; nextDirY = 0; }
    else if (input.justPressed(BTN_RIGHT) && dirX == 0) { nextDirX = 1; nextDirY = 0;  }

    uint16_t stepMs = (score < 160) ? (145 - (score / 2)) : 65;
    if (input.isHeld(BTN_A)) stepMs = 50;
    uint32_t now = millis();
    if (now - lastStepMs >= stepMs) {
      lastStepMs = now;
      dirX = nextDirX; dirY = nextDirY;
      int8_t nx = sx[0] + dirX, ny = sy[0] + dirY;
      if (nx < 0 || nx >= COLS || ny < 0 || ny >= ROWS) { finishGame(GAME_SNAKE, score); return; }
      bool ate = (nx == foodX && ny == foodY);
      uint16_t chk = ate ? len : (len - 1);
      for (uint16_t i = 0; i < chk; i++) if (sx[i] == nx && sy[i] == ny) { finishGame(GAME_SNAKE, score); return; }
      if (ate && len < MAX_LEN) { len++; score += 10; Buzzer::playScore(); }
      for (int i = len - 1; i > 0; i--) { sx[i] = sx[i - 1]; sy[i] = sy[i - 1]; }
      sx[0] = nx; sy[0] = ny;
      if (ate) spawnFood();
    }

    display.clearDisplay();
    drawGameHud("SNAKE", score, GAME_SNAKE);
    display.drawRect(1, 12, SCREEN_WIDTH - 2, SCREEN_HEIGHT - 14, SSD1306_WHITE);
    int16_t fx = OX + foodX * CELL, fy = OY + foodY * CELL;
    if ((millis() / 160) % 2 == 0) display.fillRect(fx + 1, fy + 1, CELL - 1, CELL - 1, SSD1306_WHITE);
    else                           display.drawRect(fx, fy, CELL, CELL, SSD1306_WHITE);
    for (uint16_t i = 0; i < len; i++) {
      int16_t px = OX + sx[i] * CELL, py = OY + sy[i] * CELL;
      if (i == 0) display.fillRect(px, py, CELL, CELL, SSD1306_WHITE);
      else        display.fillRect(px + 1, py + 1, CELL - 1, CELL - 1, SSD1306_WHITE);
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 2: TETRIS
// ----------------------------------------------------------------------------
namespace GameTetris {
  constexpr uint8_t COLS = 10, ROWS = 20, CELL = 3, OX = 49, OY = 2;
  static const uint16_t SHAPES[7][4] PROGMEM = {
    { 0x0F00, 0x2222, 0x00F0, 0x4444 }, { 0x6600, 0x6600, 0x6600, 0x6600 },
    { 0x4E00, 0x4640, 0x0E40, 0x4C40 }, { 0x6C00, 0x4620, 0x06C0, 0x8C40 },
    { 0xC600, 0x2640, 0x0C60, 0x4C80 }, { 0x8E00, 0x6440, 0x0E20, 0x44C0 },
    { 0x2E00, 0x4460, 0x0E80, 0xC440 }
  };
  uint8_t board[ROWS][COLS];
  int8_t curType, curRot, curX, curY, nextType;
  uint16_t score, linesCleared;
  uint32_t lastDropMs;

  bool cellMask(uint8_t t, uint8_t r, uint8_t row, uint8_t col) {
    uint16_t m = pgm_read_word(&SHAPES[t][r & 3]);
    return (m >> (15 - (row * 4 + col))) & 1;
  }

  bool fits(int8_t t, int8_t r, int8_t px, int8_t py) {
    for (uint8_t row = 0; row < 4; row++)
      for (uint8_t col = 0; col < 4; col++) {
        if (!cellMask(t, r, row, col)) continue;
        int8_t bx = px + col, by = py + row;
        if (bx < 0 || bx >= COLS || by >= ROWS) return false;
        if (by >= 0 && board[by][bx]) return false;
      }
    return true;
  }

  void spawnPiece() {
    curType = nextType; nextType = random(0, 7);
    curRot = 0; curX = 3; curY = -1;
    if (!fits(curType, curRot, curX, curY)) finishGame(GAME_TETRIS, score);
  }

  void lockPiece() {
    for (uint8_t r = 0; r < 4; r++)
      for (uint8_t c = 0; c < 4; c++)
        if (cellMask(curType, curRot, r, c) && curY + r >= 0 && curY + r < ROWS)
          board[curY + r][curX + c] = 1;

    uint8_t cleared = 0;
    for (int8_t r = ROWS - 1; r >= 0; r--) {
      bool full = true;
      for (uint8_t c = 0; c < COLS; c++) if (!board[r][c]) { full = false; break; }
      if (full) {
        cleared++;
        for (int8_t rr = r; rr > 0; rr--)
          for (uint8_t c = 0; c < COLS; c++) board[rr][c] = board[rr - 1][c];
        for (uint8_t c = 0; c < COLS; c++) board[0][c] = 0;
        r++;
      }
    }
    static const uint16_t pts[5] = { 0, 10, 25, 50, 100 };
    score += pts[min((int)cleared, 4)];
    if (cleared > 0) Buzzer::playScore();
    else Buzzer::playSfx(320, 18);
    linesCleared += cleared;
    spawnPiece();
  }

  void init() {
    memset(board, 0, sizeof(board));
    score = 0; linesCleared = 0; nextType = random(0, 7); lastDropMs = millis();
    spawnPiece();
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.repeatNav(BTN_LEFT) && fits(curType, curRot, curX - 1, curY)) curX--;
    if (input.repeatNav(BTN_RIGHT) && fits(curType, curRot, curX + 1, curY)) curX++;
    if (input.justPressed(BTN_A) || input.justPressed(BTN_UP)) {
      int8_t nr = (curRot + 1) & 3;
      if (fits(curType, nr, curX, curY)) curRot = nr;
      else if (fits(curType, nr, curX - 1, curY)) { curX--; curRot = nr; }
      else if (fits(curType, nr, curX + 1, curY)) { curX++; curRot = nr; }
    }
    uint8_t lv = 1 + (linesCleared / 8);
    uint16_t dropMs = input.isHeld(BTN_DOWN) ? 45 : max(120, 480 - (int)(lv - 1) * 45);
    if (millis() - lastDropMs >= dropMs) {
      lastDropMs = millis();
      if (fits(curType, curRot, curX, curY + 1)) curY++;
      else { lockPiece(); if (appState != STATE_PLAYING) return; }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    display.setCursor(2, 4);  display.print(F("TETRIS"));
    display.setCursor(2, 18); display.print(F("SCR"));
    display.setCursor(2, 27); display.print(score);
    display.setCursor(2, 40); display.print(F("LV:")); display.print(lv);
    display.setCursor(2, 54); display.print(F("B:Menu"));

    display.drawRect(OX - 1, OY - 1, COLS * CELL + 2, ROWS * CELL + 2, SSD1306_WHITE);
    for (uint8_t r = 0; r < ROWS; r++)
      for (uint8_t c = 0; c < COLS; c++)
        if (board[r][c]) display.fillRect(OX + c * CELL, OY + r * CELL, CELL - 1, CELL - 1, SSD1306_WHITE);
    for (uint8_t r = 0; r < 4; r++)
      for (uint8_t c = 0; c < 4; c++)
        if (cellMask(curType, curRot, r, c) && curY + r >= 0)
          display.fillRect(OX + (curX + c) * CELL, OY + (curY + r) * CELL, CELL - 1, CELL - 1, SSD1306_WHITE);

    display.setCursor(88, 4);  display.print(F("NEXT"));
    display.drawRect(88, 14, 16, 16, SSD1306_WHITE);
    for (uint8_t r = 0; r < 4; r++)
      for (uint8_t c = 0; c < 4; c++)
        if (cellMask(nextType, 0, r, c)) display.fillRect(90 + c * 3, 16 + r * 3, 2, 2, SSD1306_WHITE);
    display.setCursor(88, 36); display.print(F("BEST"));
    display.setCursor(88, 46); display.print(highScores[GAME_TETRIS]);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 3: PONG
// ----------------------------------------------------------------------------
namespace GamePong {
  constexpr uint8_t PAD_H = 12;
  float py, ay, bx, by, bvx, bvy;
  uint8_t lives;
  uint16_t score;

  void serve(int8_t dir) {
    bx = 64; by = 37;
    float spd = 2.0f + min((int)score / 40, 4) * 0.22f;
    bvx = dir * spd;
    bvy = (random(0, 2) == 0 ? 1.0f : -1.0f) * (0.9f + random(0, 6) * 0.1f);
  }

  void init() { py = 32; ay = 32; lives = 3; score = 0; serve(1); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    float pSpd = input.isHeld(BTN_A) ? 3.2f : 2.3f;
    if (input.isHeld(BTN_UP)) py -= pSpd;
    if (input.isHeld(BTN_DOWN)) py += pSpd;
    py = constrain(py, 13.0f, (float)(SCREEN_HEIGHT - PAD_H - 1));

    float aiSpd = 1.45f + min((int)score / 50, 5) * 0.16f;
    if (ay + PAD_H / 2.0f < by - 2) ay += aiSpd;
    else if (ay + PAD_H / 2.0f > by + 2) ay -= aiSpd;
    ay = constrain(ay, 13.0f, (float)(SCREEN_HEIGHT - PAD_H - 1));

    bx += bvx; by += bvy;
    if (by <= 13) { by = 13; bvy = fabs(bvy); }
    if (by >= SCREEN_HEIGHT - 3) { by = SCREEN_HEIGHT - 3; bvy = -fabs(bvy); }

    if (bvx < 0 && bx <= 7 && bx >= 3 && by >= py - 2 && by <= py + PAD_H + 2) {
      bvx = min(3.6f, fabs(bvx) * 1.03f);
      bvy = (((by - py) / PAD_H) * 2.0f - 1.0f) * 2.1f;
      bx = 7; score += 2; Buzzer::playSfx(920, 22);
    }
    if (bvx > 0 && bx >= 120 && bx <= 125 && by >= ay - 2 && by <= ay + PAD_H + 2) {
      bvx = -fabs(bvx);
      bvy = (((by - ay) / PAD_H) * 2.0f - 1.0f) * 2.0f;
      bx = 120; Buzzer::playSfx(660, 18);
    }

    if (bx < 0) {
      lives--; Buzzer::playHit();
      if (lives == 0) { finishGame(GAME_PONG, score); return; }
      serve(1);
    } else if (bx > SCREEN_WIDTH) {
      score += 20; Buzzer::playScore(); serve(-1);
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_PONG]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
    for (int16_t y = 14; y < SCREEN_HEIGHT; y += 6) display.drawFastVLine(64, y, 3, SSD1306_WHITE);
    display.fillRect(3, (int16_t)py, 3, PAD_H, SSD1306_WHITE);
    display.fillRect(122, (int16_t)ay, 3, PAD_H, SSD1306_WHITE);
    display.fillCircle((int16_t)bx, (int16_t)by, 2, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 4: FLAPPY
// ----------------------------------------------------------------------------
namespace GameFlappy {
  struct Pipe { float x; uint8_t gapY; bool scored; };
  Pipe pipes[3];
  float by, bvy;
  uint16_t score;

  void init() {
    by = 34; bvy = 0; score = 0;
    for (uint8_t i = 0; i < 3; i++) {
      pipes[i].x = SCREEN_WIDTH + 10 + i * 48;
      pipes[i].gapY = random(20, 40);
      pipes[i].scored = false;
    }
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.justPressed(BTN_A) || input.justPressed(BTN_UP)) { bvy = -2.65f; Buzzer::playJump(); }
    bvy = min(3.2f, bvy + 0.25f);
    by += bvy;
    if (by < 13 || by > 60) { finishGame(GAME_FLAPPY, score); return; }

    uint8_t gapH = (score < 30) ? (22 - score / 6) : 17;
    float spd = 1.45f + min((int)score, 40) * 0.02f;
    for (uint8_t i = 0; i < 3; i++) {
      pipes[i].x -= spd;
      if (!pipes[i].scored && pipes[i].x + 9 < 24) { pipes[i].scored = true; score++; Buzzer::playScore(); }
      if (pipes[i].x < -12) {
        float maxX = 0;
        for (uint8_t j = 0; j < 3; j++) if (pipes[j].x > maxX) maxX = pipes[j].x;
        pipes[i].x = maxX + 48;
        pipes[i].gapY = random(18, 60 - gapH);
        pipes[i].scored = false;
      }
      if (27 >= pipes[i].x && 21 <= pipes[i].x + 9 &&
          ((int16_t)by - 2 < pipes[i].gapY || (int16_t)by + 2 > pipes[i].gapY + gapH)) {
        finishGame(GAME_FLAPPY, score); return;
      }
    }

    display.clearDisplay();
    drawGameHud("FLAPPY", score, GAME_FLAPPY);
    display.drawFastHLine(0, 63, SCREEN_WIDTH, SSD1306_WHITE);
    for (uint8_t i = 0; i < 3; i++) {
      int16_t px = (int16_t)pipes[i].x, gy = pipes[i].gapY, botY = gy + gapH;
      if (gy > 12) display.fillRect(px, 12, 9, gy - 12, SSD1306_WHITE);
      if (botY < 63) display.fillRect(px, botY, 9, 63 - botY, SSD1306_WHITE);
    }
    display.fillCircle(24, (int16_t)by, 3, SSD1306_WHITE);
    display.drawPixel(25, (int16_t)by - 1, SSD1306_BLACK);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 5: INVADERS
// ----------------------------------------------------------------------------
namespace GameInvaders {
  constexpr uint8_t ROWS = 3, COLS = 8;
  struct Shot { float x, y; bool active; };
  bool alive[ROWS][COLS];
  float invX, invY, playerX;
  int8_t invDir;
  Shot pShots[2], eShots[3];
  uint8_t lives, wave;
  uint16_t score;
  uint32_t lastStepMs, lastFireMs;

  void resetWave() {
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) alive[r][c] = true;
    invX = 10; invY = 14; invDir = 1;
    for (uint8_t i = 0; i < 2; i++) pShots[i].active = false;
    for (uint8_t i = 0; i < 3; i++) eShots[i].active = false;
  }

  void init() { playerX = 60; lives = 3; wave = 1; score = 0; lastStepMs = millis(); lastFireMs = 0; resetWave(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_LEFT))  playerX -= 2.4f;
    if (input.isHeld(BTN_RIGHT)) playerX += 2.4f;
    playerX = constrain(playerX, 5.0f, (float)(SCREEN_WIDTH - 6));

    uint32_t now = millis();
    if (input.isHeld(BTN_A) && (now - lastFireMs >= 260)) {
      for (uint8_t i = 0; i < 2; i++) if (!pShots[i].active) {
        pShots[i].active = true; pShots[i].x = playerX; pShots[i].y = 57; lastFireMs = now; Buzzer::playShoot(); break;
      }
    }

    uint8_t cnt = 0; int16_t minX = 128, maxX = 0, maxY = 0;
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) {
      if (!alive[r][c]) continue;
      cnt++;
      int16_t ax = (int16_t)invX + c * 11, ay = (int16_t)invY + r * 7;
      minX = min(minX, ax); maxX = max(maxX, (int16_t)(ax + 7)); maxY = max(maxY, (int16_t)(ay + 5));
    }
    if (cnt == 0) { wave++; score += 50; Buzzer::playWin(); resetWave(); return; }

    uint16_t marchMs = max(70, (int)(cnt * 18) - (int)(wave - 1) * 35);
    if (now - lastStepMs >= marchMs) {
      lastStepMs = now;
      if ((invDir > 0 && maxX + 3 >= SCREEN_WIDTH - 2) || (invDir < 0 && minX - 3 <= 2)) { invDir = -invDir; invY += 3; }
      else invX += invDir * 3;
      if (maxY >= 56) { finishGame(GAME_INVADERS, score); return; }
      if (random(0, 10) < 3) {
        for (uint8_t s = 0; s < 3; s++) if (!eShots[s].active) {
          uint8_t c = random(0, COLS);
          for (int8_t r = ROWS - 1; r >= 0; r--) if (alive[r][c]) {
            eShots[s].active = true; eShots[s].x = invX + c * 11 + 3; eShots[s].y = invY + r * 7 + 5; break;
          }
          break;
        }
      }
    }

    for (uint8_t i = 0; i < 2; i++) {
      if (!pShots[i].active) continue;
      pShots[i].y -= 3.5f;
      if (pShots[i].y < 12) { pShots[i].active = false; continue; }
      bool hit = false;
      for (uint8_t r = 0; r < ROWS && !hit; r++) for (uint8_t c = 0; c < COLS && !hit; c++) {
        if (!alive[r][c]) continue;
        int16_t ax = (int16_t)invX + c * 11, ay = (int16_t)invY + r * 7;
        if (pShots[i].x >= ax && pShots[i].x <= ax + 7 && pShots[i].y >= ay && pShots[i].y <= ay + 5) {
          alive[r][c] = false; pShots[i].active = false; score += (ROWS - r) * 5; hit = true; Buzzer::playScore();
        }
      }
    }

    for (uint8_t i = 0; i < 3; i++) {
      if (!eShots[i].active) continue;
      eShots[i].y += 1.9f;
      if (eShots[i].y > SCREEN_HEIGHT) { eShots[i].active = false; continue; }
      if (fabs(eShots[i].x - playerX) <= 5 && eShots[i].y >= 57 && eShots[i].y <= 62) {
        eShots[i].active = false; lives--; Buzzer::playHit();
        if (lives == 0) { finishGame(GAME_INVADERS, score); return; }
      }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    display.setCursor(2, 1); display.print(F("W")); display.print(wave);
    for (uint8_t i = 0; i < lives; i++) display.fillRect(22 + i * 7, 2, 5, 4, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_INVADERS]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) if (alive[r][c]) {
      int16_t ax = (int16_t)invX + c * 11, ay = (int16_t)invY + r * 7;
      display.fillRect(ax + 1, ay, 5, 3, SSD1306_WHITE);
      display.drawPixel(ax, ay + 3, SSD1306_WHITE); display.drawPixel(ax + 6, ay + 3, SSD1306_WHITE);
      display.drawPixel(ax + 2, ay + 1, SSD1306_BLACK); display.drawPixel(ax + 4, ay + 1, SSD1306_BLACK);
    }
    for (uint8_t i = 0; i < 2; i++) if (pShots[i].active) display.drawFastVLine((int16_t)pShots[i].x, (int16_t)pShots[i].y, 4, SSD1306_WHITE);
    for (uint8_t i = 0; i < 3; i++) if (eShots[i].active) display.fillRect((int16_t)eShots[i].x - 1, (int16_t)eShots[i].y, 2, 3, SSD1306_WHITE);
    int16_t px = (int16_t)playerX;
    display.fillRect(px - 4, 59, 9, 3, SSD1306_WHITE);
    display.fillRect(px - 1, 57, 3, 2, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 6: STAR SHOT
// ----------------------------------------------------------------------------
namespace GameShooter {
  struct Bullet { float x, y; bool active; };
  struct Enemy  { float x, y, vx, vy; uint8_t hp, kind; bool active; };
  struct Spark  { float x, y, vx, vy; uint8_t life; };
  Bullet bullets[8]; Enemy enemies[10]; Spark sparks[14];
  uint8_t starX[16], starY[16];
  float px, py; uint8_t lives, invuln; uint16_t score;
  uint32_t lastShotMs, lastSpawnMs;

  void spawnSparks(float x, float y, uint8_t n) {
    for (uint8_t i = 0; i < 14 && n > 0; i++) if (sparks[i].life == 0) {
      sparks[i].x = x; sparks[i].y = y;
      sparks[i].vx = random(-25, 26) / 10.0f; sparks[i].vy = random(-25, 26) / 10.0f;
      sparks[i].life = random(6, 12); n--;
    }
  }

  void init() {
    px = 10; py = 36; lives = 3; invuln = 0; score = 0; lastShotMs = 0; lastSpawnMs = millis();
    for (uint8_t i = 0; i < 8; i++) bullets[i].active = false;
    for (uint8_t i = 0; i < 10; i++) enemies[i].active = false;
    for (uint8_t i = 0; i < 14; i++) sparks[i].life = 0;
    for (uint8_t i = 0; i < 16; i++) { starX[i] = random(0, 128); starY[i] = random(13, 63); }
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_UP)) py -= 2.0f; if (input.isHeld(BTN_DOWN)) py += 2.0f;
    if (input.isHeld(BTN_LEFT)) px -= 2.0f; if (input.isHeld(BTN_RIGHT)) px += 2.0f;
    px = constrain(px, 4.0f, 70.0f); py = constrain(py, 15.0f, 59.0f);

    uint32_t now = millis();
    if (input.isHeld(BTN_A) && now - lastShotMs >= 165) {
      for (uint8_t i = 0; i < 8; i++) if (!bullets[i].active) {
        bullets[i].active = true; bullets[i].x = px + 6; bullets[i].y = py; lastShotMs = now; Buzzer::playShoot(); break;
      }
    }
    uint16_t rate = (score < 400) ? (850 - score) : 420;
    if (now - lastSpawnMs >= rate) {
      lastSpawnMs = now;
      for (uint8_t i = 0; i < 10; i++) if (!enemies[i].active) {
        enemies[i].active = true; enemies[i].x = 132; enemies[i].y = random(16, 58);
        enemies[i].kind = (score > 80 && random(0, 4) == 0) ? 1 : 0;
        enemies[i].hp = enemies[i].kind ? 2 : 1;
        enemies[i].vx = -(1.1f + min((int)score, 400) / 350.0f + random(0, 5) * 0.12f);
        enemies[i].vy = enemies[i].kind ? ((random(0, 2) ? 1 : -1) * 0.65f) : 0;
        break;
      }
    }
    for (uint8_t i = 0; i < 16; i++) {
      uint8_t s = (i % 3) + 1;
      if (starX[i] < s) { starX[i] = 127; starY[i] = random(13, 63); } else starX[i] -= s;
    }
    for (uint8_t i = 0; i < 8; i++) if (bullets[i].active) { bullets[i].x += 4.5f; if (bullets[i].x > 130) bullets[i].active = false; }
    if (invuln > 0) invuln--;
    for (uint8_t i = 0; i < 10; i++) {
      if (!enemies[i].active) continue;
      enemies[i].x += enemies[i].vx; enemies[i].y += enemies[i].vy;
      if (enemies[i].y < 15 || enemies[i].y > 59) enemies[i].vy = -enemies[i].vy;
      if (enemies[i].x < -6) { enemies[i].active = false; continue; }
      for (uint8_t b = 0; b < 8; b++) if (bullets[b].active && fabs(bullets[b].x - enemies[i].x) < 6 && fabs(bullets[b].y - enemies[i].y) < 5) {
        bullets[b].active = false; enemies[i].hp--; spawnSparks(enemies[i].x, enemies[i].y, 4);
        if (enemies[i].hp == 0) { score += enemies[i].kind ? 20 : 10; spawnSparks(enemies[i].x, enemies[i].y, 6); enemies[i].active = false; Buzzer::playScore(); }
        break;
      }
      if (enemies[i].active && invuln == 0 && fabs(px - enemies[i].x) < 7 && fabs(py - enemies[i].y) < 6) {
        enemies[i].active = false; spawnSparks(px, py, 8); lives--; Buzzer::playHit(); invuln = 40;
        if (lives == 0) { finishGame(GAME_SHOOTER, score); return; }
      }
    }
    for (uint8_t i = 0; i < 14; i++) if (sparks[i].life > 0) { sparks[i].x += sparks[i].vx; sparks[i].y += sparks[i].vy; sparks[i].life--; }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t l = 0; l < lives; l++) display.fillTriangle(3 + l * 8, 7, 3 + l * 8, 1, 8 + l * 8, 4, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_SHOOTER]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
    for (uint8_t i = 0; i < 16; i++) display.drawPixel(starX[i], starY[i], SSD1306_WHITE);
    if (invuln == 0 || (invuln / 3) % 2 == 0) {
      int16_t ix = (int16_t)px, iy = (int16_t)py;
      display.fillTriangle(ix - 4, iy - 4, ix - 4, iy + 4, ix + 5, iy, SSD1306_WHITE);
      display.drawFastHLine(ix - 6, iy, 2, SSD1306_WHITE);
    }
    for (uint8_t i = 0; i < 8; i++) if (bullets[i].active) display.drawFastHLine((int16_t)bullets[i].x - 2, (int16_t)bullets[i].y, 5, SSD1306_WHITE);
    for (uint8_t i = 0; i < 10; i++) if (enemies[i].active) {
      int16_t ex = (int16_t)enemies[i].x, ey = (int16_t)enemies[i].y;
      if (enemies[i].kind == 0) display.fillTriangle(ex + 4, ey - 3, ex + 4, ey + 3, ex - 4, ey, SSD1306_WHITE);
      else { display.drawRect(ex - 4, ey - 4, 9, 9, SSD1306_WHITE); display.fillRect(ex - 2, ey - 2, 5, 5, SSD1306_WHITE); }
    }
    for (uint8_t i = 0; i < 14; i++) if (sparks[i].life > 0) display.drawPixel((int16_t)sparks[i].x, (int16_t)sparks[i].y, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 7: CYBER RUN
// ----------------------------------------------------------------------------
namespace GameRunner {
  constexpr int16_t GROUND_Y = 58, PLAYER_X = 16;
  struct Obstacle { float x; uint8_t w, h, yOff; bool active; };
  Obstacle obs[4];
  float py, vy, speed; bool onGround, ducking;
  uint16_t score, nextGap; uint32_t tick;

  void init() {
    py = GROUND_Y; vy = 0; onGround = true; ducking = false;
    score = 0; tick = 0; speed = 2.6f; nextGap = 45;
    for (uint8_t i = 0; i < 4; i++) obs[i].active = false;
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    tick++; if (tick % 4 == 0) score++;
    speed = 2.6f + min((int)score, 450) / 140.0f;
    ducking = input.isHeld(BTN_DOWN);
    if ((input.justPressed(BTN_A) || input.justPressed(BTN_UP)) && onGround) { vy = -5.6f; onGround = false; Buzzer::playJump(); }
    if (!onGround) {
      if (ducking && vy < 3.0f) vy += 0.9f;
      vy += 0.52f; py += vy;
      if (py >= GROUND_Y) { py = GROUND_Y; vy = 0; onGround = true; }
    }

    float rm = 0;
    for (uint8_t i = 0; i < 4; i++) if (obs[i].active && obs[i].x > rm) rm = obs[i].x;
    if (SCREEN_WIDTH - rm >= nextGap) {
      for (uint8_t i = 0; i < 4; i++) if (!obs[i].active) {
        obs[i].active = true; obs[i].x = 134; uint8_t r = random(0, 10);
        if (score > 60 && r >= 7) { obs[i].w = 10; obs[i].h = 6; obs[i].yOff = 11; }
        else if (r >= 4)           { obs[i].w = 11; obs[i].h = 10; obs[i].yOff = 0; }
        else                       { obs[i].w = 6;  obs[i].h = 13; obs[i].yOff = 0; }
        break;
      }
      nextGap = random(46, 86);
    }

    int16_t pH = (ducking && onGround) ? 7 : 13, pW = (ducking && onGround) ? 11 : 8, pTop = (int16_t)py - pH;
    for (uint8_t i = 0; i < 4; i++) {
      if (!obs[i].active) continue;
      obs[i].x -= speed;
      if (obs[i].x + obs[i].w < 0) { obs[i].active = false; continue; }
      int16_t oL = (int16_t)obs[i].x + 1, oR = (int16_t)obs[i].x + obs[i].w - 1;
      int16_t oB = GROUND_Y - obs[i].yOff, oT = oB - obs[i].h + 1;
      if (PLAYER_X + pW - 1 >= oL && PLAYER_X + 1 <= oR && (int16_t)py - 1 >= oT && pTop + 1 <= oB) {
        finishGame(GAME_RUNNER, score); return;
      }
    }

    display.clearDisplay();
    drawGameHud("RUN", score, GAME_RUNNER);
    display.drawFastHLine(0, GROUND_Y, SCREEN_WIDTH, SSD1306_WHITE);
    int16_t gOff = (int16_t)(tick * speed) % 16;
    for (int16_t gx = -gOff; gx < SCREEN_WIDTH; gx += 16) {
      display.drawFastHLine(gx, GROUND_Y + 2, 4, SSD1306_WHITE);
      display.drawPixel(gx + 9, GROUND_Y + 4, SSD1306_WHITE);
    }
    if (ducking && onGround) {
      display.fillRoundRect(PLAYER_X, (int16_t)py - 7, 11, 7, 2, SSD1306_WHITE);
      display.drawPixel(PLAYER_X + 8, (int16_t)py - 5, SSD1306_BLACK);
    } else {
      display.fillRoundRect(PLAYER_X, (int16_t)py - 13, 8, 10, 2, SSD1306_WHITE);
      display.drawPixel(PLAYER_X + 5, (int16_t)py - 11, SSD1306_BLACK);
      bool leg = !onGround || (tick / 4) % 2 == 0;
      display.drawFastVLine(PLAYER_X + 1, (int16_t)py - 3, leg ? 3 : 2, SSD1306_WHITE);
      display.drawFastVLine(PLAYER_X + 6, (int16_t)py - 3, leg ? 2 : 3, SSD1306_WHITE);
    }
    for (uint8_t i = 0; i < 4; i++) if (obs[i].active) {
      int16_t ox = (int16_t)obs[i].x, oB = GROUND_Y - obs[i].yOff;
      if (obs[i].yOff > 0) { display.fillRect(ox, oB - obs[i].h, obs[i].w, obs[i].h, SSD1306_WHITE); display.drawPixel(ox + 2, oB - 4, SSD1306_BLACK); }
      else display.fillRoundRect(ox, oB - obs[i].h, obs[i].w, obs[i].h, 1, SSD1306_WHITE);
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 8: BRICK OUT
// ----------------------------------------------------------------------------
namespace GameBreakout {
  constexpr uint8_t ROWS = 4, COLS = 10, BW = 11, BH = 4, PW = 24, PY = 59;
  bool bricks[ROWS][COLS];
  float padX, bx, by, bvx, bvy; bool launched;
  uint8_t lives, level; uint16_t score;

  void resetBricks() { for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) bricks[r][c] = true; }
  void resetBall() {
    launched = false; bx = padX + PW / 2.0f; by = PY - 3;
    float s = 1.6f + min((int)level, 4) * 0.25f;
    bvx = (random(0, 2) ? 1.0f : -1.0f) * s * 0.85f; bvy = -s;
  }
  void init() { padX = 52; lives = 3; level = 1; score = 0; resetBricks(); resetBall(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_LEFT)) padX -= 3.2f; if (input.isHeld(BTN_RIGHT)) padX += 3.2f;
    padX = constrain(padX, 1.0f, (float)(SCREEN_WIDTH - PW - 1));
    if (!launched) {
      bx = padX + PW / 2.0f; by = PY - 3;
      if (input.justPressed(BTN_A) || input.justPressed(BTN_UP)) launched = true;
    } else {
      bx += bvx; by += bvy;
      if (bx <= 2) { bx = 2; bvx = fabs(bvx); }
      if (bx >= 125) { bx = 125; bvx = -fabs(bvx); }
      if (by <= 13) { by = 13; bvy = fabs(bvy); }
      if (bvy > 0 && by >= PY - 2 && by <= PY + 2 && bx >= padX - 2 && bx <= padX + PW + 2) {
        float hit = ((bx - padX) / PW) * 2.0f - 1.0f, spd = sqrtf(bvx * bvx + bvy * bvy);
        bvx = hit * spd * 0.9f; if (fabs(bvx) < 0.4f) bvx = (hit >= 0) ? 0.5f : -0.5f;
        bvy = -sqrtf(max(0.8f, spd * spd - bvx * bvx)); by = PY - 3;
      }
      bool any = false, hitB = false;
      for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) {
        if (!bricks[r][c]) continue; any = true; if (hitB) continue;
        int16_t rx = 4 + c * (BW + 1), ry = 14 + r * (BH + 1);
        if (bx >= rx - 1 && bx <= rx + BW + 1 && by >= ry - 1 && by <= ry + BH + 1) {
          bricks[r][c] = false; score += (ROWS - r) * 5; bvy = -bvy; hitB = true; Buzzer::playScore();
        }
      }
      if (!any) { level++; score += 50; Buzzer::playWin(); resetBricks(); resetBall(); }
      if (by > 66) { lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_BREAKOUT, score); return; } resetBall(); }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    display.setCursor(2, 1); display.print(F("LV")); display.print(level);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(30 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_BREAKOUT]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) if (bricks[r][c]) {
      int16_t rx = 4 + c * (BW + 1), ry = 14 + r * (BH + 1);
      if (r % 2 == 0) display.fillRect(rx, ry, BW, BH, SSD1306_WHITE);
      else            display.drawRect(rx, ry, BW, BH, SSD1306_WHITE);
    }
    display.fillRoundRect((int16_t)padX, PY, PW, 3, 1, SSD1306_WHITE);
    display.fillCircle((int16_t)bx, (int16_t)by, 2, SSD1306_WHITE);
    if (!launched) drawCenteredText("A: SERVE", 42, 1, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 9: RACER
// ----------------------------------------------------------------------------
namespace GameRacer {
  struct Traffic { float y; uint8_t lane; bool active; };
  Traffic cars[4]; float px; uint8_t lives, invuln; uint16_t score; uint32_t roadOff, tick;

  void init() {
    px = 59; lives = 3; invuln = 0; score = 0; roadOff = 0; tick = 0;
    for (uint8_t i = 0; i < 4; i++) cars[i].active = false;
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_LEFT)) px -= 2.4f; if (input.isHeld(BTN_RIGHT)) px += 2.4f;
    px = constrain(px, 31.0f, 87.0f);
    bool boost = input.isHeld(BTN_A) || input.isHeld(BTN_UP);
    float spd = (1.8f + min((int)score, 400) / 180.0f) * (boost ? 1.55f : 1.0f);
    roadOff += (uint32_t)spd; tick++; if (tick % (boost ? 3 : 5) == 0) score++;

    float minY = 64;
    for (uint8_t i = 0; i < 4; i++) if (cars[i].active && cars[i].y < minY) minY = cars[i].y;
    if (minY > 20) for (uint8_t i = 0; i < 4; i++) if (!cars[i].active) {
      cars[i].active = true; cars[i].lane = random(0, 4); cars[i].y = -14; break;
    }

    if (invuln > 0) invuln--;
    for (uint8_t i = 0; i < 4; i++) {
      if (!cars[i].active) continue;
      cars[i].y += spd;
      if (cars[i].y > 68) { cars[i].active = false; continue; }
      int16_t cx = 33 + cars[i].lane * 18, cy = (int16_t)cars[i].y;
      if (invuln == 0 && fabs(px - cx) < 9 && fabs(49 - cy) < 12) {
        cars[i].active = false; lives--; Buzzer::playHit(); invuln = 40;
        if (lives == 0) { finishGame(GAME_RACER, score); return; }
      }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    display.setCursor(2, 4); display.print(F("RACE"));
    display.setCursor(2, 18); display.print(F("SCR")); display.setCursor(2, 28); display.print(score);
    display.setCursor(2, 44); display.print(F("HI"));  display.setCursor(2, 54); display.print(highScores[GAME_RACER]);
    display.setCursor(104, 4); display.print(F("LIFE"));
    for (uint8_t i = 0; i < lives; i++) display.fillRect(105 + i * 7, 15, 5, 8, SSD1306_WHITE);
    if (boost) { display.setCursor(104, 54); display.print(F("BST")); }

    display.drawFastVLine(28, 0, 64, SSD1306_WHITE);
    display.drawFastVLine(100, 0, 64, SSD1306_WHITE);
    for (uint8_t l = 1; l <= 3; l++)
      for (int16_t y = (roadOff % 12) - 12; y < 64; y += 12) display.drawFastVLine(28 + l * 18, y, 6, SSD1306_WHITE);
    for (uint8_t i = 0; i < 4; i++) if (cars[i].active) {
      int16_t cx = 33 + cars[i].lane * 18, cy = (int16_t)cars[i].y;
      display.drawRoundRect(cx, cy, 10, 13, 2, SSD1306_WHITE);
      display.fillRect(cx + 2, cy + 3, 6, 4, SSD1306_WHITE);
    }
    if (invuln == 0 || (invuln / 3) % 2 == 0) {
      int16_t ix = (int16_t)px;
      display.fillRoundRect(ix, 49, 10, 13, 2, SSD1306_WHITE);
      display.fillRect(ix + 2, 52, 6, 4, SSD1306_BLACK);
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 10: DODGER
// ----------------------------------------------------------------------------
namespace GameDodger {
  struct Drop { float x, y, vy; bool star, active; };
  Drop drops[10]; float px; uint8_t lives, invuln; uint16_t score; uint32_t lastSpawnMs;

  void init() {
    px = 60; lives = 3; invuln = 0; score = 0; lastSpawnMs = millis();
    for (uint8_t i = 0; i < 10; i++) drops[i].active = false;
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    float spd = input.isHeld(BTN_A) ? 4.0f : 2.5f;
    if (input.isHeld(BTN_LEFT)) px -= spd; if (input.isHeld(BTN_RIGHT)) px += spd;
    px = constrain(px, 4.0f, 123.0f);

    uint32_t now = millis();
    uint16_t rate = (score < 200) ? (380 - score) : 180;
    if (now - lastSpawnMs >= rate) {
      lastSpawnMs = now;
      for (uint8_t i = 0; i < 10; i++) if (!drops[i].active) {
        drops[i].active = true; drops[i].x = random(5, 123); drops[i].y = 13;
        drops[i].star = (random(0, 8) == 0);
        drops[i].vy = 1.3f + min((int)score, 250) / 140.0f + random(0, 5) * 0.12f;
        break;
      }
    }
    if (invuln > 0) invuln--;
    for (uint8_t i = 0; i < 10; i++) {
      if (!drops[i].active) continue;
      drops[i].y += drops[i].vy;
      if (drops[i].y > 66) { drops[i].active = false; if (!drops[i].star) score++; continue; }
      if (fabs(drops[i].x - px) < 7 && fabs(drops[i].y - 59) < 6) {
        drops[i].active = false;
        if (drops[i].star) { score += 15; Buzzer::playScore(); }
        else if (invuln == 0) { lives--; Buzzer::playHit(); invuln = 35; if (lives == 0) { finishGame(GAME_DODGER, score); return; } }
      }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_DODGER]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);
    for (uint8_t i = 0; i < 10; i++) if (drops[i].active) {
      int16_t dx = (int16_t)drops[i].x, dy = (int16_t)drops[i].y;
      if (drops[i].star) { display.drawFastHLine(dx - 2, dy, 5, SSD1306_WHITE); display.drawFastVLine(dx, dy - 2, 5, SSD1306_WHITE); }
      else display.fillCircle(dx, dy, 2, SSD1306_WHITE);
    }
    if (invuln == 0 || (invuln / 3) % 2 == 0) {
      int16_t ix = (int16_t)px; display.fillTriangle(ix, 55, ix - 4, 62, ix + 4, 62, SSD1306_WHITE);
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 11: 2048
// ----------------------------------------------------------------------------
namespace Game2048 {
  uint16_t grid[4][4]; uint16_t score;

  void spawnTile() {
    uint8_t eR[16], eC[16], cnt = 0;
    for (uint8_t r = 0; r < 4; r++) for (uint8_t c = 0; c < 4; c++)
      if (grid[r][c] == 0) { eR[cnt] = r; eC[cnt] = c; cnt++; }
    if (cnt > 0) { uint8_t p = random(0, cnt); grid[eR[p]][eC[p]] = (random(0, 10) == 0) ? 4 : 2; }
  }

  bool canMove() {
    for (uint8_t r = 0; r < 4; r++) for (uint8_t c = 0; c < 4; c++) {
      if (grid[r][c] == 0) return true;
      if (r < 3 && grid[r][c] == grid[r + 1][c]) return true;
      if (c < 3 && grid[r][c] == grid[r][c + 1]) return true;
    }
    return false;
  }

  bool slideLine(uint16_t line[4]) {
    uint16_t tmp[4] = { 0, 0, 0, 0 }, out[4] = { 0, 0, 0, 0 }; uint8_t idx = 0; bool ch = false;
    for (uint8_t i = 0; i < 4; i++) if (line[i]) tmp[idx++] = line[i];
    for (uint8_t i = 0; i < 3; i++) if (tmp[i] && tmp[i] == tmp[i + 1]) { tmp[i] *= 2; score += tmp[i]; Buzzer::playScore(); tmp[i + 1] = 0; i++; }
    idx = 0;
    for (uint8_t i = 0; i < 4; i++) if (tmp[i]) out[idx++] = tmp[i];
    for (uint8_t i = 0; i < 4; i++) { if (line[i] != out[i]) ch = true; line[i] = out[i]; }
    return ch;
  }

  bool applyMove(uint8_t dir) {
    bool moved = false; uint16_t line[4];
    for (uint8_t i = 0; i < 4; i++) {
      for (uint8_t j = 0; j < 4; j++)
        line[j] = (dir == 0) ? grid[j][i] : (dir == 1) ? grid[3 - j][i] : (dir == 2) ? grid[i][j] : grid[i][3 - j];
      if (slideLine(line)) moved = true;
      for (uint8_t j = 0; j < 4; j++) {
        if (dir == 0) grid[j][i] = line[j]; else if (dir == 1) grid[3 - j][i] = line[j];
        else if (dir == 2) grid[i][j] = line[j]; else grid[i][3 - j] = line[j];
      }
    }
    return moved;
  }

  void init() { memset(grid, 0, sizeof(grid)); score = 0; spawnTile(); spawnTile(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    int8_t dir = -1;
    if (input.justPressed(BTN_UP)) dir = 0; else if (input.justPressed(BTN_DOWN)) dir = 1;
    else if (input.justPressed(BTN_LEFT)) dir = 2; else if (input.justPressed(BTN_RIGHT)) dir = 3;
    if (dir >= 0 && applyMove((uint8_t)dir)) {
      spawnTile();
      if (!canMove()) { finishGame(GAME_2048, score); return; }
    }

    display.clearDisplay();
    drawGameHud("2048", score, GAME_2048);
    for (uint8_t r = 0; r < 4; r++) for (uint8_t c = 0; c < 4; c++) {
      int16_t x = 14 + c * 25, y = 14 + r * 12; uint16_t v = grid[r][c];
      if (v == 0) display.drawRect(x, y, 24, 11, SSD1306_WHITE);
      else {
        if (v >= 8) { display.fillRect(x, y, 24, 11, SSD1306_WHITE); display.setTextColor(SSD1306_BLACK); }
        else        { display.drawRect(x, y, 24, 11, SSD1306_WHITE); display.setTextColor(SSD1306_WHITE); }
        char buf[6]; snprintf(buf, sizeof(buf), "%u", v);
        display.setCursor(x + (24 - (int16_t)strlen(buf) * 6) / 2, y + 2); display.print(buf);
      }
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 12: MEMORY
// ----------------------------------------------------------------------------
namespace GameMemory {
  uint8_t seq[64], seqLen, userIdx, showStep;
  bool showing; int8_t flashDir, lastToneStep; uint32_t stepMs, flashUntil; uint16_t score;
  static const uint16_t PAD_FREQ[4] = { 523, 659, 784, 1047 };

  void startRound() {
    if (seqLen < 64) seq[seqLen++] = random(0, 4);
    showing = true; showStep = 0; lastToneStep = -1; stepMs = millis();
  }
  void init() { seqLen = 0; userIdx = 0; score = 0; flashDir = -1; lastToneStep = -1; flashUntil = 0; startRound(); }

  void drawPad(int16_t x, int16_t y, const char* lbl, bool lit) {
    if (lit) { display.fillRoundRect(x, y, 22, 13, 2, SSD1306_WHITE); display.setTextColor(SSD1306_BLACK); }
    else     { display.drawRoundRect(x, y, 22, 13, 2, SSD1306_WHITE); display.setTextColor(SSD1306_WHITE); }
    display.setCursor(x + 8, y + 3); display.print(lbl);
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    uint32_t now = millis(); int8_t lit = -1;
    if (showing) {
      uint32_t dt = now - stepMs;
      if (dt < 380) {
        lit = seq[showStep];
        if (lastToneStep != (int8_t)showStep) {
          lastToneStep = (int8_t)showStep;
          Buzzer::playSfx(PAD_FREQ[lit % 4], 160);
        }
      }
      else if (dt >= 520) { showStep++; stepMs = now; if (showStep >= seqLen) { showing = false; userIdx = 0; } }
    } else {
      if (now < flashUntil) lit = flashDir;
      int8_t p = -1;
      if (input.justPressed(BTN_UP)) p = 0; else if (input.justPressed(BTN_DOWN)) p = 1;
      else if (input.justPressed(BTN_LEFT)) p = 2; else if (input.justPressed(BTN_RIGHT)) p = 3;
      if (p >= 0) {
        flashDir = p; flashUntil = now + 180; lit = p;
        Buzzer::playSfx(PAD_FREQ[p], 90);
        if (p == seq[userIdx]) { userIdx++; if (userIdx >= seqLen) { score = seqLen * 10; Buzzer::playWin(); startRound(); } }
        else { finishGame(GAME_MEMORY, score); return; }
      }
    }
    display.clearDisplay();
    drawGameHud("MEMORY", score, GAME_MEMORY);
    drawPad(53, 15, "^", lit == 0); drawPad(53, 47, "v", lit == 1);
    drawPad(26, 31, "<", lit == 2); drawPad(80, 31, ">", lit == 3);
    drawCenteredText(showing ? "WATCH" : "TURN", 34, 1, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 13: FROGGER
// ----------------------------------------------------------------------------
namespace GameFrogger {
  struct Mover { float x, vx; uint8_t w; };
  Mover logs1[3], logs2[3], cars1[3], cars2[3];
  float fx; int8_t fRow;
  bool bays[4]; uint8_t lives, level; uint16_t score;
  static const int16_t rowY[7] = { 13, 21, 29, 37, 44, 51, 58 };
  static const int16_t bayX[4] = { 14, 42, 70, 98 };

  void resetFrog() { fx = 61; fRow = 6; }

  void resetStage() {
    for (uint8_t i = 0; i < 4; i++) bays[i] = false;
    float sp = 1.0f + (level - 1) * 0.2f;
    for (uint8_t i = 0; i < 3; i++) {
      logs1[i] = { i * 46.0f,  0.85f * sp, 22 };
      logs2[i] = { i * 48.0f, -1.05f * sp, 20 };
      cars1[i] = { i * 44.0f,  1.25f * sp, 12 };
      cars2[i] = { i * 46.0f, -1.45f * sp, 12 };
    }
    resetFrog();
  }

  void init() { lives = 3; level = 1; score = 0; resetStage(); }

  void updateLane(Mover m[3]) {
    for (uint8_t i = 0; i < 3; i++) {
      m[i].x += m[i].vx;
      if (m[i].vx > 0 && m[i].x > SCREEN_WIDTH + 6) m[i].x = -m[i].w - 6;
      if (m[i].vx < 0 && m[i].x + m[i].w < -6)      m[i].x = SCREEN_WIDTH + 6;
    }
  }

  void loseLife() {
    lives--; Buzzer::playHit();
    if (lives == 0) finishGame(GAME_FROGGER, score);
    else resetFrog();
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    updateLane(logs1); updateLane(logs2); updateLane(cars1); updateLane(cars2);

    if (input.justPressed(BTN_LEFT))  fx -= 8;
    if (input.justPressed(BTN_RIGHT)) fx += 8;
    if (input.justPressed(BTN_DOWN) && fRow < 6) fRow++;
    if (input.justPressed(BTN_UP) && fRow > 0) {
      if (fRow == 1) {
        for (uint8_t b = 0; b < 4; b++) {
          if (!bays[b] && fx + 5 >= bayX[b] && fx <= bayX[b] + 14) {
            bays[b] = true; score += 50; Buzzer::playScore();
            bool all = true;
            for (uint8_t k = 0; k < 4; k++) if (!bays[k]) all = false;
            if (all) { level++; score += 100; Buzzer::playWin(); resetStage(); return; }
            resetFrog(); return;
          }
        }
      } else {
        fRow--; score += 5; Buzzer::playJump();
      }
    }

    if (fRow == 1 || fRow == 2) {
      Mover* ln = (fRow == 1) ? logs1 : logs2;
      bool onLog = false;
      for (uint8_t i = 0; i < 3; i++) {
        if (fx + 4 >= ln[i].x && fx + 1 <= ln[i].x + ln[i].w) {
          fx += ln[i].vx; onLog = true; break;
        }
      }
      if (!onLog || fx < 0 || fx > SCREEN_WIDTH - 5) { loseLife(); return; }
    } else if (fRow == 4 || fRow == 5) {
      Mover* ln = (fRow == 4) ? cars1 : cars2;
      for (uint8_t i = 0; i < 3; i++) {
        if (fx + 4 >= ln[i].x && fx <= ln[i].x + ln[i].w) { loseLife(); return; }
      }
    }
    fx = constrain(fx, 1.0f, (float)(SCREEN_WIDTH - 6));

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_FROGGER]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    // Goal bays
    for (uint8_t b = 0; b < 4; b++) {
      if (bays[b]) display.fillRect(bayX[b], 12, 14, 7, SSD1306_WHITE);
      else         display.drawRect(bayX[b], 12, 14, 7, SSD1306_WHITE);
    }
    // Median & road dividers
    display.drawFastHLine(0, 36, SCREEN_WIDTH, SSD1306_WHITE);
    display.drawFastHLine(0, 42, SCREEN_WIDTH, SSD1306_WHITE);
    display.drawFastHLine(0, 57, SCREEN_WIDTH, SSD1306_WHITE);

    for (uint8_t i = 0; i < 3; i++) {
      display.fillRoundRect((int16_t)logs1[i].x, 21, logs1[i].w, 5, 1, SSD1306_WHITE);
      display.fillRoundRect((int16_t)logs2[i].x, 29, logs2[i].w, 5, 1, SSD1306_WHITE);
      display.drawRect((int16_t)cars1[i].x, 44, cars1[i].w, 5, SSD1306_WHITE);
      display.drawRect((int16_t)cars2[i].x, 51, cars2[i].w, 5, SSD1306_WHITE);
    }
    display.fillRect((int16_t)fx, rowY[fRow], 5, 5, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 14: ASTEROIDS
// ----------------------------------------------------------------------------
namespace GameAsteroids {
  struct Rock { float x, y, vx, vy; uint8_t r; bool active; };
  struct Bolt { float x, y, vx, vy; uint8_t ttl; };
  Rock rocks[12]; Bolt bolts[5];
  float sx, sy, svx, svy, ang;
  uint8_t lives, invuln, wave; uint16_t score; uint32_t lastShot;

  void spawnWave() {
    for (uint8_t i = 0; i < 12; i++) rocks[i].active = false;
    uint8_t n = min(8, 3 + (int)wave);
    for (uint8_t i = 0; i < n; i++) {
      rocks[i].active = true; rocks[i].r = 6;
      rocks[i].x = (i % 2 == 0) ? random(4, 30) : random(98, 124);
      rocks[i].y = random(15, 60);
      rocks[i].vx = (random(0, 2) ? 1 : -1) * (0.4f + random(0, 5) * 0.1f);
      rocks[i].vy = (random(0, 2) ? 1 : -1) * (0.4f + random(0, 5) * 0.1f);
    }
  }

  void init() {
    sx = 64; sy = 38; svx = 0; svy = 0; ang = -1.57f;
    lives = 3; invuln = 40; wave = 1; score = 0; lastShot = 0;
    for (uint8_t i = 0; i < 5; i++) bolts[i].ttl = 0;
    spawnWave();
  }

  void wrap(float& x, float& y) {
    if (x < 0) x += 128; if (x >= 128) x -= 128;
    if (y < 12) y = 63; if (y >= 64) y = 12;
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_LEFT))  ang -= 0.12f;
    if (input.isHeld(BTN_RIGHT)) ang += 0.12f;
    if (input.isHeld(BTN_UP)) { svx += cosf(ang) * 0.14f; svy += sinf(ang) * 0.14f; }
    svx *= 0.985f; svy *= 0.985f;
    sx += svx; sy += svy; wrap(sx, sy);

    uint32_t now = millis();
    if (input.isHeld(BTN_A) && now - lastShot >= 180) {
      for (uint8_t i = 0; i < 5; i++) if (bolts[i].ttl == 0) {
        bolts[i] = { sx + cosf(ang) * 5, sy + sinf(ang) * 5, cosf(ang) * 3.8f, sinf(ang) * 3.8f, 32 };
        lastShot = now; Buzzer::playShoot(); break;
      }
    }

    for (uint8_t i = 0; i < 5; i++) if (bolts[i].ttl > 0) {
      bolts[i].x += bolts[i].vx; bolts[i].y += bolts[i].vy;
      wrap(bolts[i].x, bolts[i].y); bolts[i].ttl--;
    }

    if (invuln > 0) invuln--;
    uint8_t activeCnt = 0;
    for (uint8_t i = 0; i < 12; i++) {
      if (!rocks[i].active) continue;
      activeCnt++;
      rocks[i].x += rocks[i].vx; rocks[i].y += rocks[i].vy;
      wrap(rocks[i].x, rocks[i].y);

      for (uint8_t b = 0; b < 5; b++) {
        if (bolts[b].ttl == 0) continue;
        float dx = bolts[b].x - rocks[i].x, dy = bolts[b].y - rocks[i].y;
        if (dx * dx + dy * dy <= (rocks[i].r + 2) * (rocks[i].r + 2)) {
          bolts[b].ttl = 0; score += (rocks[i].r > 4) ? 10 : 20; Buzzer::playScore();
          if (rocks[i].r > 4) {
            uint8_t spawned = 0;
            for (uint8_t k = 0; k < 12 && spawned < 2; k++) if (!rocks[k].active) {
              rocks[k].active = true; rocks[k].r = 3;
              rocks[k].x = rocks[i].x; rocks[k].y = rocks[i].y;
              rocks[k].vx = (spawned == 0 ? 1 : -1) * (0.7f + random(0, 4) * 0.15f);
              rocks[k].vy = (random(0, 2) ? 1 : -1) * (0.7f + random(0, 4) * 0.15f);
              spawned++;
            }
          }
          rocks[i].active = false;
          break;
        }
      }

      if (rocks[i].active && invuln == 0) {
        float dx = sx - rocks[i].x, dy = sy - rocks[i].y;
        if (dx * dx + dy * dy <= (rocks[i].r + 3) * (rocks[i].r + 3)) {
          lives--; Buzzer::playHit(); invuln = 45; sx = 64; sy = 38; svx = 0; svy = 0;
          if (lives == 0) { finishGame(GAME_ASTEROIDS, score); return; }
        }
      }
    }
    if (activeCnt == 0) { wave++; score += 50; Buzzer::playWin(); spawnWave(); }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_ASTEROIDS]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    for (uint8_t i = 0; i < 12; i++) if (rocks[i].active)
      display.drawCircle((int16_t)rocks[i].x, (int16_t)rocks[i].y, rocks[i].r, SSD1306_WHITE);
    for (uint8_t i = 0; i < 5; i++) if (bolts[i].ttl > 0)
      display.fillRect((int16_t)bolts[i].x, (int16_t)bolts[i].y, 2, 2, SSD1306_WHITE);
    if (invuln == 0 || (invuln / 3) % 2 == 0) {
      int16_t x1 = sx + cosf(ang) * 5, y1 = sy + sinf(ang) * 5;
      int16_t x2 = sx + cosf(ang + 2.4f) * 4, y2 = sy + sinf(ang + 2.4f) * 4;
      int16_t x3 = sx + cosf(ang - 2.4f) * 4, y3 = sy + sinf(ang - 2.4f) * 4;
      display.drawTriangle(x1, y1, x2, y2, x3, y3, SSD1306_WHITE);
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 15: HELI CAVE
// ----------------------------------------------------------------------------
namespace GameHeli {
  uint8_t ceilY[64], flrY[64];
  float hy, hvy, targetCenter;
  uint16_t score; uint32_t tick;

  void init() {
    hy = 36; hvy = 0; score = 0; tick = 0; targetCenter = 37;
    for (uint8_t i = 0; i < 64; i++) { ceilY[i] = 15; flrY[i] = 59; }
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    tick++; if (tick % 3 == 0) score++;
    if (input.isHeld(BTN_A) || input.isHeld(BTN_UP)) hvy -= 0.36f;
    else hvy += 0.26f;
    hvy = constrain(hvy, -2.5f, 2.5f);
    hy += hvy;

    for (uint8_t i = 0; i < 63; i++) { ceilY[i] = ceilY[i + 1]; flrY[i] = flrY[i + 1]; }
    targetCenter += random(-2, 3);
    uint8_t gap = (score < 200) ? (32 - score / 16) : 20;
    targetCenter = constrain(targetCenter, 14.0f + gap / 2.0f, 62.0f - gap / 2.0f);
    ceilY[63] = (uint8_t)(targetCenter - gap / 2.0f);
    flrY[63]  = (uint8_t)(targetCenter + gap / 2.0f);

    // Heli at col 11 (x = 22)
    if ((int16_t)hy - 2 <= ceilY[11] || (int16_t)hy + 2 >= flrY[11]) {
      finishGame(GAME_HELI, score); return;
    }

    display.clearDisplay();
    drawGameHud("HELI", score, GAME_HELI);
    for (uint8_t i = 0; i < 64; i++) {
      int16_t x = i * 2;
      if (ceilY[i] > 12) display.fillRect(x, 12, 2, ceilY[i] - 12, SSD1306_WHITE);
      if (flrY[i] < 64)  display.fillRect(x, flrY[i], 2, 64 - flrY[i], SSD1306_WHITE);
    }
    int16_t iy = (int16_t)hy;
    display.fillRoundRect(18, iy - 2, 8, 5, 1, SSD1306_WHITE);
    if (tick % 2 == 0) display.drawFastHLine(16, iy - 4, 12, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 16: WHACK-A-MOLE
// ----------------------------------------------------------------------------
namespace GameMole {
  int8_t activeHole; // -1 none, 0=UP, 1=DOWN, 2=LEFT, 3=RIGHT
  bool isBomb;
  uint8_t lives; uint16_t score;
  uint32_t holeUntilMs, nextAtMs;
  static const int16_t hx[4] = { 64, 64, 30, 98 };
  static const int16_t hy[4] = { 21, 53, 37, 37 };

  void scheduleNext(uint32_t now) {
    activeHole = -1;
    nextAtMs = now + random(180, 420);
  }

  void init() {
    lives = 3; score = 0; isBomb = false;
    scheduleNext(millis());
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    uint32_t now = millis();

    if (activeHole < 0 && now >= nextAtMs) {
      activeHole = random(0, 4);
      isBomb = (random(0, 5) == 0);
      uint16_t dur = (score < 200) ? (950 - score * 2) : 520;
      holeUntilMs = now + dur;
    } else if (activeHole >= 0) {
      if (now >= holeUntilMs) {
        if (!isBomb) { lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_MOLE, score); return; } }
        scheduleNext(now);
      } else {
        int8_t hit = -1;
        if (input.justPressed(BTN_UP)) hit = 0;
        else if (input.justPressed(BTN_DOWN)) hit = 1;
        else if (input.justPressed(BTN_LEFT)) hit = 2;
        else if (input.justPressed(BTN_RIGHT)) hit = 3;
        if (hit >= 0) {
          if (hit == activeHole) {
            if (isBomb) { lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_MOLE, score); return; } }
            else { score += 10; Buzzer::playScore(); }
            scheduleNext(now);
          } else {
            lives--; Buzzer::playHit();
            if (lives == 0) { finishGame(GAME_MOLE, score); return; }
          }
        }
      }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_MOLE]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    static const char* const lbl[4] = { "^", "v", "<", ">" };
    for (uint8_t i = 0; i < 4; i++) {
      display.drawCircle(hx[i], hy[i], 8, SSD1306_WHITE);
      if (i == activeHole) {
        if (isBomb) {
          display.drawLine(hx[i] - 4, hy[i] - 4, hx[i] + 4, hy[i] + 4, SSD1306_WHITE);
          display.drawLine(hx[i] + 4, hy[i] - 4, hx[i] - 4, hy[i] + 4, SSD1306_WHITE);
        } else {
          display.fillCircle(hx[i], hy[i], 5, SSD1306_WHITE);
        }
      } else {
        display.setCursor(hx[i] - 3, hy[i] - 3); display.print(lbl[i]);
      }
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 17: MINESWEEPER (A:Open, Short B:Flag, Long B:Pause)
// ----------------------------------------------------------------------------
namespace GameMines {
  constexpr uint8_t ROWS = 5, COLS = 8, CW = 11, CH = 9, OX = 20, OY = 15;
  bool mine[ROWS][COLS], firstClick, bLongFired;
  uint8_t state[ROWS][COLS]; // 0=hidden, 1=open, 2=flag
  uint8_t adj[ROWS][COLS];
  int8_t cx, cy; uint8_t mineCount; uint16_t score;

  void placeMines(int8_t safeR, int8_t safeC) {
    memset(mine, 0, sizeof(mine));
    memset(adj, 0, sizeof(adj));
    uint8_t placed = 0;
    while (placed < mineCount) {
      uint8_t r = random(0, ROWS), c = random(0, COLS);
      if ((r == safeR && c == safeC) || mine[r][c]) continue;
      mine[r][c] = true; placed++;
    }
    for (int8_t r = 0; r < ROWS; r++) for (int8_t c = 0; c < COLS; c++) {
      uint8_t cnt = 0;
      for (int8_t dr = -1; dr <= 1; dr++) for (int8_t dc = -1; dc <= 1; dc++) {
        int8_t nr = r + dr, nc = c + dc;
        if (nr >= 0 && nr < ROWS && nc >= 0 && nc < COLS && mine[nr][nc]) cnt++;
      }
      adj[r][c] = cnt;
    }
  }

  void newBoard(uint8_t mines) {
    mineCount = min((uint8_t)12, mines);
    memset(state, 0, sizeof(state));
    firstClick = true;
  }

  void init() { cx = 3; cy = 2; score = 0; bLongFired = false; newBoard(6); }

  void reveal(int8_t sr, int8_t sc) {
    if (firstClick) { placeMines(sr, sc); firstClick = false; }
    if (state[sr][sc] != 0) return;
    if (mine[sr][sc]) { finishGame(GAME_MINES, score); return; }

    int8_t qr[40], qc[40], head = 0, tail = 0;
    qr[tail] = sr; qc[tail] = sc; tail++;
    state[sr][sc] = 1; score += 5; Buzzer::playSfx(1050, 22);

    while (head < tail) {
      int8_t r = qr[head], c = qc[head]; head++;
      if (adj[r][c] != 0) continue;
      for (int8_t dr = -1; dr <= 1; dr++) for (int8_t dc = -1; dc <= 1; dc++) {
        int8_t nr = r + dr, nc = c + dc;
        if (nr >= 0 && nr < ROWS && nc >= 0 && nc < COLS && state[nr][nc] == 0 && !mine[nr][nc]) {
          state[nr][nc] = 1; score += 5;
          qr[tail] = nr; qc[tail] = nc; tail++;
        }
      }
    }

    uint16_t hiddenSafe = 0;
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++)
      if (!mine[r][c] && state[r][c] != 1) hiddenSafe++;
    if (hiddenSafe == 0) { score += 50; Buzzer::playWin(); newBoard(mineCount + 1); }
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) bLongFired = false;
    if (input.heldMs(BTN_B) >= 550 && !bLongFired) {
      bLongFired = true; pauseCursor = 0; appState = STATE_PAUSED; return;
    }
    if (input.justReleased(BTN_B) && !bLongFired) {
      if (state[cy][cx] == 0) state[cy][cx] = 2;
      else if (state[cy][cx] == 2) state[cy][cx] = 0;
    }

    if (input.repeatNav(BTN_UP) && cy > 0) cy--;
    if (input.repeatNav(BTN_DOWN) && cy < ROWS - 1) cy++;
    if (input.repeatNav(BTN_LEFT) && cx > 0) cx--;
    if (input.repeatNav(BTN_RIGHT) && cx < COLS - 1) cx++;
    if (input.justPressed(BTN_A)) { reveal(cy, cx); if (appState != STATE_PLAYING) return; }

    display.clearDisplay();
    drawGameHud("MINES", score, GAME_MINES);
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) {
      int16_t x = OX + c * CW, y = OY + r * CH;
      bool sel = (r == cy && c == cx);
      if (state[r][c] == 0) {
        display.fillRect(x + 1, y + 1, CW - 2, CH - 2, SSD1306_WHITE);
        if (sel) display.drawRect(x, y, CW, CH, SSD1306_WHITE);
      } else if (state[r][c] == 2) {
        display.drawRect(x + 1, y + 1, CW - 2, CH - 2, SSD1306_WHITE);
        display.setTextColor(SSD1306_WHITE); display.setCursor(x + 3, y + 1); display.print(F("F"));
        if (sel) display.drawRect(x, y, CW, CH, SSD1306_WHITE);
      } else {
        if (sel) display.drawRect(x, y, CW, CH, SSD1306_WHITE);
        if (adj[r][c] > 0) {
          display.setTextColor(SSD1306_WHITE); display.setCursor(x + 3, y + 1); display.print(adj[r][c]);
        } else {
          display.drawPixel(x + 5, y + 4, SSD1306_WHITE);
        }
      }
    }
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 18: COIN DASH (Maze Collector)
// ----------------------------------------------------------------------------
namespace GameCoinDash {
  constexpr uint8_t ROWS = 6, COLS = 16;
  static const uint16_t MAZE[ROWS] = {
    0b0000010000100000,
    0b0110010110100110,
    0b0000000000000000,
    0b0101101111011010,
    0b0000000110000000,
    0b0011000000001100
  };
  bool coins[ROWS][COLS];
  int8_t pr, pc, gR[2], gC[2];
  uint8_t lives, level; uint16_t score; uint32_t lastMove, lastGhost;

  bool isWall(int8_t r, int8_t c) {
    if (r < 0 || r >= ROWS || c < 0 || c >= COLS) return true;
    return (MAZE[r] >> (15 - c)) & 1;
  }

  void resetBoard() {
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) coins[r][c] = !isWall(r, c);
    pr = 0; pc = 0; coins[0][0] = false;
    gR[0] = 2; gC[0] = 15; gR[1] = 5; gC[1] = 8;
  }
  void init() { lives = 3; level = 1; score = 0; lastMove = 0; lastGhost = 0; resetBoard(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    uint32_t now = millis();
    if (now - lastMove >= 115) {
      int8_t nr = pr, nc = pc;
      if (input.isHeld(BTN_UP)) nr--; else if (input.isHeld(BTN_DOWN)) nr++;
      else if (input.isHeld(BTN_LEFT)) nc--; else if (input.isHeld(BTN_RIGHT)) nc++;
      if ((nr != pr || nc != pc) && !isWall(nr, nc)) {
        pr = nr; pc = nc; lastMove = now;
        if (coins[pr][pc]) { coins[pr][pc] = false; score += 5; Buzzer::playScore(); }
      }
    }

    uint16_t gRate = max(160, 320 - (int)(level - 1) * 30);
    if (now - lastGhost >= gRate) {
      lastGhost = now;
      for (uint8_t g = 0; g < 2; g++) {
        int8_t dr[4] = { -1, 1, 0, 0 }, dc[4] = { 0, 0, -1, 1 };
        int8_t bestR = gR[g], bestC = gC[g]; int bestD = 999;
        for (uint8_t d = 0; d < 4; d++) {
          int8_t nr = gR[g] + dr[d], nc = gC[g] + dc[d];
          if (isWall(nr, nc)) continue;
          int dist = abs(nr - pr) + abs(nc - pc) + random(0, 3);
          if (dist < bestD) { bestD = dist; bestR = nr; bestC = nc; }
        }
        gR[g] = bestR; gC[g] = bestC;
      }
    }

    for (uint8_t g = 0; g < 2; g++) if (gR[g] == pr && gC[g] == pc) {
      lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_COINDASH, score); return; }
      pr = 0; pc = 0; gR[0] = 2; gC[0] = 15; gR[1] = 5; gC[1] = 8;
    }

    bool any = false;
    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) if (coins[r][c]) any = true;
    if (!any) { level++; score += 100; Buzzer::playWin(); resetBoard(); }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 7, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_COINDASH]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    for (uint8_t r = 0; r < ROWS; r++) for (uint8_t c = 0; c < COLS; c++) {
      int16_t x = c * 8, y = 14 + r * 8;
      if (isWall(r, c)) display.fillRect(x, y, 7, 7, SSD1306_WHITE);
      else if (coins[r][c]) display.drawPixel(x + 3, y + 3, SSD1306_WHITE);
    }
    display.fillCircle(pc * 8 + 3, 14 + pr * 8 + 3, 3, SSD1306_WHITE);
    for (uint8_t g = 0; g < 2; g++) display.drawRect(gC[g] * 8 + 1, 14 + gR[g] * 8 + 1, 6, 6, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 19: SNIPER (Target Range)
// ----------------------------------------------------------------------------
namespace GameTarget {
  struct Target { float x, y; uint8_t r; uint16_t ttl; bool active; };
  Target t[3]; float cx, cy; uint8_t lives; uint16_t score; uint32_t lastSpawn;

  void init() {
    cx = 64; cy = 38; lives = 5; score = 0; lastSpawn = 0;
    for (uint8_t i = 0; i < 3; i++) t[i].active = false;
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.isHeld(BTN_UP)) cy -= 2.8f; if (input.isHeld(BTN_DOWN)) cy += 2.8f;
    if (input.isHeld(BTN_LEFT)) cx -= 2.8f; if (input.isHeld(BTN_RIGHT)) cx += 2.8f;
    cx = constrain(cx, 6.0f, 121.0f); cy = constrain(cy, 15.0f, 59.0f);

    uint32_t now = millis();
    if (now - lastSpawn >= max(360, 820 - (int)score * 2)) {
      lastSpawn = now;
      for (uint8_t i = 0; i < 3; i++) if (!t[i].active) {
        t[i].active = true; t[i].x = random(12, 116); t[i].y = random(20, 56);
        t[i].r = random(5, 8); t[i].ttl = max(45, 95 - (int)score / 6);
        break;
      }
    }

    if (input.justPressed(BTN_A)) {
      bool hitAny = false;
      for (uint8_t i = 0; i < 3; i++) if (t[i].active) {
        float dx = cx - t[i].x, dy = cy - t[i].y;
        if (dx * dx + dy * dy <= (t[i].r + 2) * (t[i].r + 2)) {
          score += (dx * dx + dy * dy <= 9) ? 20 : 10;
          t[i].active = false; hitAny = true; Buzzer::playScore(); break;
        }
      }
      if (!hitAny) { lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_TARGET, score); return; } }
    }

    for (uint8_t i = 0; i < 3; i++) if (t[i].active) {
      t[i].ttl--;
      if (t[i].ttl == 0) { t[i].active = false; lives--; Buzzer::playHit(); if (lives == 0) { finishGame(GAME_TARGET, score); return; } }
    }

    display.clearDisplay();
    display.setTextSize(1); display.setTextColor(SSD1306_WHITE);
    for (uint8_t i = 0; i < lives; i++) display.fillCircle(5 + i * 6, 4, 2, SSD1306_WHITE);
    char buf[20]; snprintf(buf, sizeof(buf), "S:%u HI:%u", score, highScores[GAME_TARGET]);
    display.setCursor(SCREEN_WIDTH - (int16_t)strlen(buf) * 6 - 2, 1); display.print(buf);
    display.drawFastHLine(0, 11, SCREEN_WIDTH, SSD1306_WHITE);

    for (uint8_t i = 0; i < 3; i++) if (t[i].active) {
      display.drawCircle((int16_t)t[i].x, (int16_t)t[i].y, t[i].r, SSD1306_WHITE);
      display.fillCircle((int16_t)t[i].x, (int16_t)t[i].y, 2, SSD1306_WHITE);
    }
    int16_t ix = (int16_t)cx, iy = (int16_t)cy;
    display.drawCircle(ix, iy, 5, SSD1306_WHITE);
    display.drawFastHLine(ix - 7, iy, 15, SSD1306_WHITE);
    display.drawFastVLine(ix, iy - 7, 15, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// GAME 20: STACKER
// ----------------------------------------------------------------------------
namespace GameStack {
  constexpr uint8_t MAX_ROWS = 12;
  int16_t rowX[MAX_ROWS], rowW[MAX_ROWS];
  uint8_t curRow, level;
  float curX, vx; int16_t curW;
  uint16_t score;

  void setupRow() {
    curX = 14;
    float spd = 1.6f + curRow * 0.18f + (level - 1) * 0.4f;
    vx = (curRow % 2 == 0) ? spd : -spd;
    if (vx < 0) curX = 114 - curW;
  }

  void init() {
    level = 1; score = 0; curRow = 0; curW = 36;
    for (uint8_t i = 0; i < MAX_ROWS; i++) rowW[i] = 0;
    setupRow();
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }

    curX += vx;
    if (curX <= 14) { curX = 14; vx = fabs(vx); }
    if (curX + curW >= 114) { curX = 114 - curW; vx = -fabs(vx); }

    if (input.justPressed(BTN_A) || input.justPressed(BTN_UP)) {
      int16_t x = (int16_t)curX;
      if (curRow == 0) {
        rowX[0] = x; rowW[0] = curW; score += 10; Buzzer::playScore(); curRow++; setupRow();
      } else {
        int16_t prevL = rowX[curRow - 1], prevR = prevL + rowW[curRow - 1];
        int16_t newL = max(x, prevL), newR = min((int16_t)(x + curW), prevR);
        int16_t newW = newR - newL;
        if (newW <= 0) { finishGame(GAME_STACK, score); return; }
        score += (newW == curW) ? 25 : 10; Buzzer::playScore();
        rowX[curRow] = newL; rowW[curRow] = newW; curW = newW;
        curRow++;
        if (curRow >= MAX_ROWS) {
          level++; score += 100; Buzzer::playWin(); curRow = 0;
          curW = max((int16_t)10, curW);
          for (uint8_t i = 0; i < MAX_ROWS; i++) rowW[i] = 0;
        }
        setupRow();
      }
    }

    display.clearDisplay();
    drawGameHud("STACK", score, GAME_STACK);
    display.drawRect(13, 13, 102, 50, SSD1306_WHITE);
    for (uint8_t i = 0; i < curRow; i++) {
      display.fillRect(rowX[i], 58 - i * 4, rowW[i], 3, SSD1306_WHITE);
    }
    display.fillRect((int16_t)curX, 58 - curRow * 4, curW, 3, SSD1306_WHITE);
    display.display();
  }
}

// ----------------------------------------------------------------------------
// BONUS GAMES 21-24 (Unlockable via TinyKey App)
// ----------------------------------------------------------------------------
namespace GameTicTacToe {
  uint8_t board[9]; // 0=empty, 1=X, 2=O
  uint8_t cur;
  uint16_t score;
  uint8_t roundState; // 0=play, 1=win, 2=draw

  uint8_t checkWin() {
    static const uint8_t lines[8][3] = {
      {0,1,2},{3,4,5},{6,7,8},{0,3,6},{1,4,7},{2,5,8},{0,4,8},{2,4,6}
    };
    for (uint8_t i = 0; i < 8; i++) {
      uint8_t a = board[lines[i][0]];
      if (a != 0 && a == board[lines[i][1]] && a == board[lines[i][2]]) return a;
    }
    return 0;
  }

  void resetBoard() {
    memset(board, 0, sizeof(board));
    cur = 4;
    roundState = 0;
  }

  void init() { score = 0; resetBoard(); }

  void aiMove() {
    for (uint8_t who = 2; who >= 1; who--) {
      for (uint8_t i = 0; i < 9; i++) {
        if (board[i] != 0) continue;
        board[i] = who;
        if (checkWin() == who) { board[i] = 2; return; }
        board[i] = 0;
      }
    }
    if (board[4] == 0) { board[4] = 2; return; }
    for (uint8_t i = 0; i < 9; i++) if (board[i] == 0) { board[i] = 2; return; }
  }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (roundState == 0) {
      if (input.justPressed(BTN_UP) && cur >= 3) cur -= 3;
      if (input.justPressed(BTN_DOWN) && cur <= 5) cur += 3;
      if (input.justPressed(BTN_LEFT) && (cur % 3) > 0) cur--;
      if (input.justPressed(BTN_RIGHT) && (cur % 3) < 2) cur++;
      if (input.justPressed(BTN_A) && board[cur] == 0) {
        board[cur] = 1;
        uint8_t w = checkWin();
        if (w == 1) { score += 50; Buzzer::playWin(); roundState = 1; }
        else {
          bool full = true;
          for (uint8_t i = 0; i < 9; i++) if (board[i] == 0) full = false;
          if (full) { score += 10; Buzzer::playSfx(740, 35); roundState = 2; }
          else {
            aiMove();
            if (checkWin() == 2) { finishGame(GAME_TICTACTOE, score); return; }
            full = true;
            for (uint8_t i = 0; i < 9; i++) if (board[i] == 0) full = false;
            if (full) { score += 10; Buzzer::playSfx(740, 35); roundState = 2; }
            else Buzzer::playSfx(820, 22);
          }
        }
      }
    } else if (input.justPressed(BTN_A)) {
      resetBoard();
    }

    display.clearDisplay();
    drawGameHud("TTT", score, GAME_TICTACTOE);
    for (uint8_t r = 0; r < 3; r++) for (uint8_t c = 0; c < 3; c++) {
      uint8_t idx = r * 3 + c;
      int16_t x = 40 + c * 16, y = 14 + r * 16;
      display.drawRect(x, y, 15, 15, SSD1306_WHITE);
      if (idx == cur && roundState == 0) display.drawRect(x + 1, y + 1, 13, 13, SSD1306_WHITE);
      if (board[idx] == 1) {
        display.drawLine(x + 3, y + 3, x + 11, y + 11, SSD1306_WHITE);
        display.drawLine(x + 11, y + 3, x + 3, y + 11, SSD1306_WHITE);
      } else if (board[idx] == 2) {
        display.drawCircle(x + 7, y + 7, 4, SSD1306_WHITE);
      }
    }
    if (roundState != 0) drawCenteredText(roundState == 1 ? "WIN! A:NEXT" : "DRAW A:NEXT", 55, 1, SSD1306_WHITE);
    display.display();
  }
}

namespace GameBlackjack {
  uint8_t pSum, dSum, pAces, dAces;
  uint16_t chips;
  uint8_t phase; // 0=player, 1=win, 2=lose, 3=push

  uint8_t drawCard(uint8_t& aces) {
    uint8_t v = random(1, 14);
    if (v >= 10) return 10;
    if (v == 1) { aces++; return 11; }
    return v;
  }

  void dealHand() {
    pSum = 0; dSum = 0; pAces = 0; dAces = 0; phase = 0;
    pSum += drawCard(pAces); pSum += drawCard(pAces);
    if (pSum > 21 && pAces > 0) { pSum -= 10; pAces--; }
    dSum += drawCard(dAces);
  }

  void init() { chips = 100; dealHand(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (phase == 0) {
      if (input.justPressed(BTN_UP)) {
        pSum += drawCard(pAces);
        while (pSum > 21 && pAces > 0) { pSum -= 10; pAces--; }
        if (pSum > 21) {
          phase = 2; Buzzer::playHit();
          if (chips <= 20) { finishGame(GAME_BLACKJACK, 0); return; }
          chips -= 20;
        } else {
          Buzzer::playSfx(880, 24);
        }
      } else if (input.justPressed(BTN_DOWN)) {
        while (dSum < 17) {
          dSum += drawCard(dAces);
          while (dSum > 21 && dAces > 0) { dSum -= 10; dAces--; }
        }
        if (dSum > 21 || pSum > dSum) { phase = 1; chips += 20; Buzzer::playWin(); }
        else if (pSum == dSum) { phase = 3; Buzzer::playSfx(700, 35); }
        else {
          phase = 2; Buzzer::playHit();
          if (chips <= 20) { finishGame(GAME_BLACKJACK, 0); return; }
          chips -= 20;
        }
      }
    } else if (input.justPressed(BTN_A)) {
      if (chips > highScores[GAME_BLACKJACK]) saveHighScore(GAME_BLACKJACK, chips);
      dealHand();
    }

    display.clearDisplay();
    drawGameHud("21", chips, GAME_BLACKJACK);
    char b1[20], b2[20];
    snprintf(b1, sizeof(b1), "DEALER: %u", dSum);
    snprintf(b2, sizeof(b2), "YOU:    %u", pSum);
    display.setCursor(10, 18); display.print(b1);
    display.setCursor(10, 30); display.print(b2);
    if (phase == 0) drawCenteredText("UP:HIT  DN:STAND", 50, 1, SSD1306_WHITE);
    else drawCenteredText(phase == 1 ? "WIN! A:DEAL" : phase == 3 ? "PUSH A:DEAL" : "BUST A:DEAL", 50, 1, SSD1306_WHITE);
    display.display();
  }
}

namespace GameReaction {
  uint8_t roundIdx, state; // 0=wait, 1=flash, 2=result
  uint32_t targetMs, flashAtMs, reactMs;
  uint16_t score;

  void nextRound() {
    state = 0;
    targetMs = millis() + random(900, 2600);
  }
  void init() { roundIdx = 0; score = 0; nextRound(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    uint32_t now = millis();
    if (state == 0) {
      if (input.justPressed(BTN_A)) { state = 2; reactMs = 999; Buzzer::playHit(); }
      else if (now >= targetMs) { state = 1; flashAtMs = now; Buzzer::playSfx(1560, 45); }
    } else if (state == 1) {
      if (input.justPressed(BTN_A)) {
        reactMs = now - flashAtMs;
        if (reactMs < 600) { score += (uint16_t)(600 - reactMs) / 5; Buzzer::playScore(); }
        state = 2;
      }
    } else if (input.justPressed(BTN_A)) {
      roundIdx++;
      if (roundIdx >= 5) { finishGame(GAME_REACTION, score); return; }
      nextRound();
    }

    display.clearDisplay();
    if (state == 1) {
      display.fillScreen(SSD1306_WHITE);
      drawCenteredText("PRESS A!", 26, 2, SSD1306_BLACK);
    } else {
      drawGameHud("REACT", score, GAME_REACTION);
      if (state == 0) {
        drawCenteredText("WAIT FOR FLASH...", 30, 1, SSD1306_WHITE);
      } else {
        char buf[20];
        if (reactMs >= 999) snprintf(buf, sizeof(buf), "TOO EARLY!");
        else snprintf(buf, sizeof(buf), "%lums", (unsigned long)reactMs);
        drawCenteredText(buf, 26, 2, SSD1306_WHITE);
        drawCenteredText("A:NEXT ROUND", 50, 1, SSD1306_WHITE);
      }
    }
    display.display();
  }
}

namespace GameHangman {
  static const char* const WORDS[10] = {
    "APPLE", "PIXEL", "ROBOT", "SPACE", "LOGIC",
    "LASER", "SHELL", "QUEST", "FLAME", "CLOUD"
  };
  const char* word;
  bool guessed[26];
  uint8_t wrong, sel;
  uint16_t score;

  void nextWord() {
    word = WORDS[random(0, 10)];
    memset(guessed, 0, sizeof(guessed));
    wrong = 0; sel = 0;
  }
  void init() { score = 0; nextWord(); }

  void updateAndDraw() {
    if (input.justPressed(BTN_B)) { pauseCursor = 0; appState = STATE_PAUSED; return; }
    if (input.repeatNav(BTN_LEFT))  sel = (sel == 0) ? 25 : sel - 1;
    if (input.repeatNav(BTN_RIGHT)) sel = (sel + 1) % 26;
    if (input.justPressed(BTN_A) && !guessed[sel]) {
      guessed[sel] = true;
      char ch = 'A' + sel;
      bool found = false;
      for (uint8_t i = 0; i < 5; i++) if (word[i] == ch) found = true;
      if (!found) {
        wrong++; Buzzer::playHit();
        if (wrong >= 6) { finishGame(GAME_HANGMAN, score); return; }
      } else {
        bool solved = true;
        for (uint8_t i = 0; i < 5; i++) if (!guessed[word[i] - 'A']) solved = false;
        if (solved) { score += 50; Buzzer::playWin(); nextWord(); }
        else Buzzer::playSfx(1050, 26);
      }
    }

    display.clearDisplay();
    drawGameHud("WORD", score, GAME_HANGMAN);
    char disp[12];
    for (uint8_t i = 0; i < 5; i++) {
      disp[i * 2] = guessed[word[i] - 'A'] ? word[i] : '_';
      disp[i * 2 + 1] = ' ';
    }
    disp[9] = '\0';
    drawCenteredText(disp, 18, 2, SSD1306_WHITE);

    char wbuf[16];
    snprintf(wbuf, sizeof(wbuf), "MISS: %u/6", wrong);
    display.setCursor(4, 38); display.print(wbuf);

    char lbuf[10];
    snprintf(lbuf, sizeof(lbuf), "< %c >", 'A' + sel);
    drawCenteredText(lbuf, 50, 1, SSD1306_WHITE);
    display.display();
  }
}

void startGame(uint8_t id) {
  activeGame = id;
  switch (id) {
    case GAME_SNAKE:     GameSnake::init(); break;
    case GAME_TETRIS:    GameTetris::init(); break;
    case GAME_PONG:      GamePong::init(); break;
    case GAME_FLAPPY:    GameFlappy::init(); break;
    case GAME_INVADERS:  GameInvaders::init(); break;
    case GAME_SHOOTER:   GameShooter::init(); break;
    case GAME_RUNNER:    GameRunner::init(); break;
    case GAME_BREAKOUT:  GameBreakout::init(); break;
    case GAME_RACER:     GameRacer::init(); break;
    case GAME_DODGER:    GameDodger::init(); break;
    case GAME_2048:      Game2048::init(); break;
    case GAME_MEMORY:    GameMemory::init(); break;
    case GAME_FROGGER:   GameFrogger::init(); break;
    case GAME_ASTEROIDS: GameAsteroids::init(); break;
    case GAME_HELI:      GameHeli::init(); break;
    case GAME_MOLE:      GameMole::init(); break;
    case GAME_MINES:     GameMines::init(); break;
    case GAME_COINDASH:  GameCoinDash::init(); break;
    case GAME_TARGET:    GameTarget::init(); break;
    case GAME_STACK:     GameStack::init(); break;
    case GAME_TICTACTOE: GameTicTacToe::init(); break;
    case GAME_BLACKJACK: GameBlackjack::init(); break;
    case GAME_REACTION:  GameReaction::init(); break;
    case GAME_HANGMAN:   GameHangman::init(); break;
  }
  appState = STATE_PLAYING;
}

// ----------------------------------------------------------------------------
// Home Watch Faces & Animations
// ----------------------------------------------------------------------------
bool getLocalTimeParts(struct tm& outTm) {
  time_t nowSec = time(nullptr);
  if (nowSec < 1700000000L) return false;
  time_t localSec = nowSec + (time_t)settings.tzOffsetMin * 60;
  gmtime_r(&localSec, &outTm);
  return true;
}

void drawHomeAnimation(uint8_t anim) {
  uint32_t t = millis();
  if (anim == ANIM_STARS) {
    static const uint8_t sx[8] = { 8, 22, 108, 120, 14, 114, 46, 82 };
    static const uint8_t sy[8] = { 16, 54, 15, 52, 34, 31, 13, 13 };
    for (uint8_t i = 0; i < 8; i++) {
      if (((t / 240) + i) % 3 != 0) display.drawPixel(sx[i], sy[i], SSD1306_WHITE);
    }
  } else if (anim == ANIM_BOUNCE) {
    int16_t bx = 6 + abs((int16_t)((t / 25) % 230) - 115);
    int16_t by = 14 + abs((int16_t)((t / 35) % 90) - 45);
    display.fillCircle(bx, by, 2, SSD1306_WHITE);
  } else if (anim == ANIM_MATRIX) {
    for (uint8_t c = 0; c < 8; c++) {
      int16_t x = 6 + c * 16;
      int16_t y = 12 + ((t / 45 + c * 19) % 50);
      display.drawFastVLine(x, y, 4, SSD1306_WHITE);
    }
  } else if (anim == ANIM_SPARK) {
    uint8_t ph = (t / 150) % 4;
    display.fillTriangle(116, 58, 122, 58, 119, 49 - ph, SSD1306_WHITE);
  } else if (anim == ANIM_SNOW) {
    for (uint8_t i = 0; i < 12; i++) {
      int16_t x = (i * 11 + ((t / 120 + i * 3) % 7)) % 126 + 1;
      int16_t y = (t / 60 + i * 17) % 60 + 2;
      display.drawPixel(x, y, SSD1306_WHITE);
    }
  } else if (anim == ANIM_WAVE) {
    for (int16_t x = 4; x < 124; x += 3) {
      int16_t y = 59 + (int16_t)(sinf((x * 0.14f) + (t * 0.006f)) * 3.0f);
      display.drawPixel(x, y, SSD1306_WHITE);
    }
  } else if (anim == ANIM_FIREWORKS) {
    uint8_t ph = (t / 140) % 8;
    int16_t cx = ((t / 1120) % 2 == 0) ? 18 : 110;
    int16_t cy = 22;
    for (uint8_t k = 0; k < 8; k++) {
      float a = k * (PI / 4.0f);
      int16_t px = cx + (int16_t)(cosf(a) * (ph + 2));
      int16_t py = cy + (int16_t)(sinf(a) * (ph + 2));
      display.drawPixel(px, py, SSD1306_WHITE);
    }
  } else if (anim == ANIM_SCANLINE) {
    int16_t sx = (t / 22) % 128;
    display.drawFastVLine(sx, 60, 3, SSD1306_WHITE);
    if (sx >= 3) display.drawPixel(sx - 3, 61, SSD1306_WHITE);
  } else if (anim == ANIM_PULSE) {
    uint8_t beat = (t / 90) % 16;
    static const int8_t ecg[16] = { 0, 0, 0, -2, 1, -6, 4, -1, 0, 0, -2, -1, 0, 0, 0, 0 };
    for (uint8_t i = 0; i < 15; i++) {
      int16_t x0 = 4 + i * 2;
      int16_t y0 = 56 + ecg[(beat + i) % 16];
      int16_t y1 = 56 + ecg[(beat + i + 1) % 16];
      display.drawLine(x0, y0, x0 + 2, y1, SSD1306_WHITE);
    }
  } else if (anim == ANIM_BLOOM) {
    uint8_t stage = (t / 280) % 4;
    static const uint8_t fx[2] = { 16, 112 };
    static const uint8_t fy[2] = { 50, 22 };
    for (uint8_t f = 0; f < 2; f++) {
      int16_t cx = fx[f], cy = fy[f];
      display.drawFastVLine(cx, cy + 2, 8, SSD1306_WHITE);
      display.fillCircle(cx, cy, 1, SSD1306_WHITE);
      uint8_t r = stage + 2;
      for (uint8_t p = 0; p < (stage >= 1 ? 5 : 2); p++) {
        float a = p * (2.0f * PI / 5.0f) - PI / 2.0f;
        display.drawCircle(cx + (int16_t)(cosf(a) * r), cy + (int16_t)(sinf(a) * r), 1 + (stage / 2), SSD1306_WHITE);
      }
    }
  } else if (anim == ANIM_LEAVES) {
    for (uint8_t i = 0; i < 6; i++) {
      int16_t y = 12 + ((t / 70 + i * 11) % 50);
      int16_t x = (12 + i * 21 + (int16_t)(sinf((y * 0.18f) + i) * 6.0f)) % 124;
      display.drawLine(x, y, x + 2, y + 2, SSD1306_WHITE);
      display.drawPixel(x + 1, y + 2, SSD1306_WHITE);
    }
  }
}

void formatTimeStr(const struct tm& tmVal, bool hasTime, char* out, size_t len, bool withSec) {
  if (!hasTime) {
    snprintf(out, len, withSec ? "--:--:--" : "--:--");
    return;
  }
  int h = tmVal.tm_hour;
  if (!settings.use24h) {
    h = h % 12;
    if (h == 0) h = 12;
  }
  if (withSec) snprintf(out, len, "%02d:%02d:%02d", h, tmVal.tm_min, tmVal.tm_sec);
  else         snprintf(out, len, "%02d:%02d", h, tmVal.tm_min);
}

void handleHome() {
  if (input.anyArrowJustPressed()) {
    appState = STATE_MAIN_MENU;
    return;
  }
  if (input.justPressed(BTN_A)) {
    appState = STATE_GAME_SELECT;
    return;
  }

  struct tm tinfo;
  bool hasTime = getLocalTimeParts(tinfo);
  char hm[10], dateBuf[16];
  formatTimeStr(tinfo, hasTime, hm, sizeof(hm), false);
  if (hasTime) {
    static const char* const days[7] = { "SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT" };
    static const char* const mons[12] = { "JAN","FEB","MAR","APR","MAY","JUN","JUL","AUG","SEP","OCT","NOV","DEC" };
    snprintf(dateBuf, sizeof(dateBuf), "%s %s %d", days[tinfo.tm_wday % 7], mons[tinfo.tm_mon % 12], tinfo.tm_mday);
  } else {
    snprintf(dateBuf, sizeof(dateBuf), settings.bleEnabled ? "SYNC VIA APP" : "TINYKEY");
  }

  display.clearDisplay();

  if (settings.faceStyle == FACE_CUSTOM_IMG || settings.faceStyle == FACE_CUSTOM_CLOCK) {
    if (hasCustomFace) {
      display.drawBitmap(0, 0, customFaceBuf, 128, 64, SSD1306_WHITE);
    } else {
      display.drawRoundRect(10, 14, 108, 36, 4, SSD1306_WHITE);
      drawCenteredText("NO CUSTOM FACE", 28, 1, SSD1306_WHITE);
    }
    if (settings.faceStyle == FACE_CUSTOM_CLOCK) {
      display.fillRoundRect(82, 48, 44, 14, 3, SSD1306_BLACK);
      display.drawRoundRect(82, 48, 44, 14, 3, SSD1306_WHITE);
      display.setTextSize(1);
      display.setTextColor(SSD1306_WHITE);
      display.setCursor(89, 51);
      display.print(hm);
    }
    drawHomeAnimation(settings.animStyle);
    display.display();
    return;
  }

  if (settings.faceStyle == FACE_MINIMAL) {
    drawCenteredText(hm, 21, 3, SSD1306_WHITE);
    drawHomeAnimation(settings.animStyle);
    display.display();
    return;
  }

  // Top Status Bar for built-in watch faces (no battery indicator)
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(2, 1);
  display.print(dateBuf);
  drawTopStatusIcons();

  if (settings.faceStyle == FACE_DIGITAL) {
    drawCenteredText(hm, 22, 3, SSD1306_WHITE);
    if (hasTime && !settings.use24h) {
      display.setTextSize(1);
      display.setCursor(110, 24);
      display.print(tinfo.tm_hour >= 12 ? F("PM") : F("AM"));
    }
  } else if (settings.faceStyle == FACE_ANALOG) {
    const int16_t cx = 36, cy = 37, r = 23;
    display.drawCircle(cx, cy, r, SSD1306_WHITE);
    for (uint8_t k = 0; k < 12; k++) {
      float a = k * (2.0f * PI / 12.0f) - PI / 2.0f;
      display.drawPixel(cx + cosf(a) * (r - 2), cy + sinf(a) * (r - 2), SSD1306_WHITE);
    }
    if (hasTime) {
      float ah = ((tinfo.tm_hour % 12) + tinfo.tm_min / 60.0f) * (2.0f * PI / 12.0f) - PI / 2.0f;
      float am = tinfo.tm_min * (2.0f * PI / 60.0f) - PI / 2.0f;
      float as = tinfo.tm_sec * (2.0f * PI / 60.0f) - PI / 2.0f;
      display.drawLine(cx, cy, cx + cosf(ah) * 12, cy + sinf(ah) * 12, SSD1306_WHITE);
      display.drawLine(cx, cy, cx + cosf(am) * 18, cy + sinf(am) * 18, SSD1306_WHITE);
      display.drawLine(cx, cy, cx + cosf(as) * 20, cy + sinf(as) * 20, SSD1306_WHITE);
    }
    display.setTextSize(1);
    display.setCursor(70, 24); display.print(hm);
    display.setCursor(70, 38); display.print(F("TINYKEY"));
  } else if (settings.faceStyle == FACE_FLIP) {
    char hh[4], mm[4];
    if (hasTime) {
      int h = tinfo.tm_hour;
      if (!settings.use24h) { h = h % 12; if (h == 0) h = 12; }
      snprintf(hh, sizeof(hh), "%02d", h);
      snprintf(mm, sizeof(mm), "%02d", tinfo.tm_min);
    } else {
      strcpy(hh, "--"); strcpy(mm, "--");
    }
    display.drawRoundRect(16, 17, 42, 34, 4, SSD1306_WHITE);
    display.drawRoundRect(70, 17, 42, 34, 4, SSD1306_WHITE);
    display.drawFastHLine(16, 34, 42, SSD1306_WHITE);
    display.drawFastHLine(70, 34, 42, SSD1306_WHITE);
    display.setTextSize(2);
    display.setCursor(25, 27); display.print(hh);
    display.setCursor(79, 27); display.print(mm);
  } else if (settings.faceStyle == FACE_SECONDS) {
    display.setTextSize(2);
    display.setCursor(8, 22);
    display.print(hm);
    char ss[5];
    snprintf(ss, sizeof(ss), hasTime ? ":%02d" : ":--", hasTime ? tinfo.tm_sec : 0);
    display.setCursor(74, 22);
    display.print(ss);
    display.drawRect(8, 46, 112, 6, SSD1306_WHITE);
    if (hasTime) {
      int16_t pw = (int16_t)((tinfo.tm_sec * 108) / 59);
      if (pw > 0) display.fillRect(10, 48, pw, 2, SSD1306_WHITE);
    }
  } else if (settings.faceStyle == FACE_BINARY) {
    int h = hasTime ? (settings.use24h ? tinfo.tm_hour : ((tinfo.tm_hour % 12) == 0 ? 12 : (tinfo.tm_hour % 12))) : 0;
    int m = hasTime ? tinfo.tm_min : 0;
    uint8_t digits[4] = { (uint8_t)(h / 10), (uint8_t)(h % 10), (uint8_t)(m / 10), (uint8_t)(m % 10) };
    for (uint8_t col = 0; col < 4; col++) {
      int16_t cx = 16 + col * 14 + (col >= 2 ? 6 : 0);
      for (uint8_t bit = 0; bit < 4; bit++) {
        int16_t cy = 50 - bit * 10;
        if (hasTime && ((digits[col] >> bit) & 1)) display.fillCircle(cx, cy, 3, SSD1306_WHITE);
        else display.drawCircle(cx, cy, 3, SSD1306_WHITE);
      }
    }
    display.setTextSize(1);
    display.setCursor(82, 26); display.print(hm);
    display.setCursor(82, 38); display.print(F("BCD"));
  } else if (settings.faceStyle == FACE_RADAR) {
    const int16_t cx = 34, cy = 37;
    display.drawCircle(cx, cy, 22, SSD1306_WHITE);
    display.drawCircle(cx, cy, 13, SSD1306_WHITE);
    display.drawCircle(cx, cy, 5, SSD1306_WHITE);
    float sweep = ((millis() % 2400UL) / 2400.0f) * 2.0f * PI - PI / 2.0f;
    display.drawLine(cx, cy, cx + cosf(sweep) * 21, cy + sinf(sweep) * 21, SSD1306_WHITE);
    display.setTextSize(2);
    display.setCursor(64, 24);
    display.print(hm);
  } else if (settings.faceStyle == FACE_STACKED) {
    char hh[4], mm[4];
    int h = hasTime ? (settings.use24h ? tinfo.tm_hour : ((tinfo.tm_hour % 12) == 0 ? 12 : (tinfo.tm_hour % 12))) : 0;
    if (hasTime) { snprintf(hh, sizeof(hh), "%02d", h); snprintf(mm, sizeof(mm), "%02d", tinfo.tm_min); }
    else { strcpy(hh, "--"); strcpy(mm, "--"); }
    display.setTextSize(3);
    display.setCursor(18, 12); display.print(hh);
    display.setCursor(18, 38); display.print(mm);
    display.drawRoundRect(68, 16, 52, 42, 4, SSD1306_WHITE);
    display.setTextSize(1);
    display.setCursor(74, 24); display.print(F("TINYKEY"));
    display.setCursor(74, 38); display.print(hasTime ? (settings.use24h ? F("24H") : (tinfo.tm_hour >= 12 ? F("PM") : F("AM"))) : F("SYNC"));
  } else if (settings.faceStyle == FACE_NUMERALS) {
    char hh[4], mm[4];
    int h = hasTime ? (settings.use24h ? tinfo.tm_hour : ((tinfo.tm_hour % 12) == 0 ? 12 : (tinfo.tm_hour % 12))) : 0;
    if (hasTime) { snprintf(hh, sizeof(hh), "%02d", h); snprintf(mm, sizeof(mm), "%02d", tinfo.tm_min); }
    else { strcpy(hh, "--"); strcpy(mm, "--"); }
    display.fillRoundRect(14, 12, 100, 24, 3, SSD1306_WHITE);
    display.drawRoundRect(14, 37, 100, 24, 3, SSD1306_WHITE);
    drawCenteredText(hh, 17, 2, SSD1306_BLACK);
    drawCenteredText(mm, 41, 2, SSD1306_WHITE);
  } else if (settings.faceStyle == FACE_CALIFORNIA) {
    const int16_t cx = 34, cy = 37, r = 23;
    display.drawCircle(cx, cy, r, SSD1306_WHITE);
    display.setTextSize(1);
    display.setCursor(cx - 5, cy - r + 2); display.print(F("12"));
    display.setCursor(cx - 2, cy + r - 9); display.print(F("6"));
    display.setCursor(cx + r - 7, cy - 3); display.print(F("3"));
    display.setCursor(cx - r + 3, cy - 3); display.print(F("9"));
    if (hasTime) {
      float ah = ((tinfo.tm_hour % 12) + tinfo.tm_min / 60.0f) * (2.0f * PI / 12.0f) - PI / 2.0f;
      float am = tinfo.tm_min * (2.0f * PI / 60.0f) - PI / 2.0f;
      display.drawLine(cx, cy, cx + cosf(ah) * 10, cy + sinf(ah) * 10, SSD1306_WHITE);
      display.drawLine(cx, cy, cx + cosf(am) * 14, cy + sinf(am) * 14, SSD1306_WHITE);
    }
    display.setCursor(66, 26); display.print(hm);
    display.setCursor(66, 40); display.print(F("CALIF"));
  } else if (settings.faceStyle == FACE_MODULAR) {
    display.setTextSize(2);
    display.setCursor(8, 16); display.print(hm);
    display.drawRoundRect(4, 39, 38, 22, 3, SSD1306_WHITE);
    display.drawRoundRect(45, 39, 38, 22, 3, SSD1306_WHITE);
    display.drawRoundRect(86, 39, 38, 22, 3, SSD1306_WHITE);
    display.setTextSize(1);
    display.setCursor(9, 43); display.print(F("REM"));
    display.setCursor(18, 52); display.print(reminderCount);
    display.setCursor(50, 43); display.print(F("MSG"));
    display.setCursor(59, 52); display.print(notifCount);
    display.setCursor(92, 43); display.print(F("BLE"));
    display.setCursor(94, 52); display.print(bleConnected ? F("OK") : F("--"));
  } else if (settings.faceStyle == FACE_RINGS) {
    const int16_t cx = 34, cy = 37;
    uint8_t hSteps = hasTime ? ((tinfo.tm_hour % 12) * 3 + 4) : 12;
    uint8_t mSteps = hasTime ? ((tinfo.tm_min * 36) / 60 + 2) : 18;
    uint8_t sSteps = hasTime ? ((tinfo.tm_sec * 36) / 60 + 2) : 24;
    auto drawRing = [&](int16_t rad, uint8_t steps) {
      for (uint8_t k = 0; k < steps; k++) {
        float a = k * (2.0f * PI / 36.0f) - PI / 2.0f;
        display.drawPixel(cx + (int16_t)(cosf(a) * rad), cy + (int16_t)(sinf(a) * rad), SSD1306_WHITE);
      }
    };
    drawRing(22, hSteps);
    drawRing(16, mSteps);
    drawRing(10, sSteps);
    display.setTextSize(2);
    display.setCursor(64, 24); display.print(hm);
    display.setTextSize(1);
    display.setCursor(64, 44); display.print(F("RINGS"));
  } else if (settings.faceStyle == FACE_SOLAR) {
    display.drawFastHLine(8, 36, 112, SSD1306_WHITE);
    for (int16_t x = 10; x <= 118; x += 4) {
      float nx = (x - 64.0f) / 54.0f;
      int16_t sy = 36 - (int16_t)((1.0f - nx * nx) * 18.0f);
      display.drawPixel(x, sy, SSD1306_WHITE);
    }
    float prog = hasTime ? ((tinfo.tm_hour * 60 + tinfo.tm_min) / 1440.0f) : 0.5f;
    float nx = prog * 2.0f - 1.0f;
    int16_t sx = 10 + (int16_t)(prog * 108.0f);
    int16_t sy = 36 - (int16_t)((1.0f - nx * nx) * 18.0f);
    display.fillCircle(sx, sy, 3, SSD1306_WHITE);
    drawCenteredText(hm, 42, 2, SSD1306_WHITE);
  } else { // FACE_CLASSIC
    display.drawRoundRect(12, 16, 104, 38, 5, SSD1306_WHITE);
    display.drawRoundRect(14, 18, 100, 34, 4, SSD1306_WHITE);
    drawCenteredText("TINYKEY", 24, 2, SSD1306_WHITE);
    drawCenteredText(hm, 42, 1, SSD1306_WHITE);
  }

  drawHomeAnimation(settings.animStyle);
  display.display();
}

// ----------------------------------------------------------------------------
// New Companion Features: Reminders, Music Ctrl, Camera Shutter, Student Tools
// ----------------------------------------------------------------------------
// Shared scrollable full-text popup for Reminders & App Notifications
void drawScrollableTextPopup(const char* headerTxt, const char* bodyTxt, uint8_t& scrollLine) {
  constexpr uint8_t MAX_LINES = 10;
  constexpr uint8_t CHARS_PER_LINE = 18;
  char lines[MAX_LINES][CHARS_PER_LINE + 1];
  uint8_t lineCount = 0;

  const char* p = bodyTxt;
  while (*p && lineCount < MAX_LINES) {
    size_t len = strlen(p);
    size_t take = min(len, (size_t)CHARS_PER_LINE);
    if (take < len) {
      size_t spacePos = take;
      while (spacePos > 4 && p[spacePos] != ' ') spacePos--;
      if (p[spacePos] == ' ') take = spacePos;
    }
    memcpy(lines[lineCount], p, take);
    lines[lineCount][take] = '\0';
    lineCount++;
    p += take;
    while (*p == ' ') p++;
  }
  if (lineCount == 0) { strcpy(lines[0], "(EMPTY)"); lineCount = 1; }
  uint8_t maxScroll = (lineCount > 4) ? (lineCount - 4) : 0;
  if (scrollLine > maxScroll) scrollLine = maxScroll;

  display.fillRect(2, 2, 124, 60, SSD1306_BLACK);
  display.drawRoundRect(2, 2, 124, 60, 4, SSD1306_WHITE);
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(6, 5);
  display.print(headerTxt);
  display.drawFastHLine(4, 15, 120, SSD1306_WHITE);

  for (uint8_t r = 0; r < 4; r++) {
    uint8_t li = scrollLine + r;
    if (li >= lineCount) break;
    display.setCursor(6, 18 + r * 10);
    display.print(lines[li]);
  }
  if (scrollLine > 0) {
    display.setCursor(118, 18); display.print(F("^"));
  }
  if (scrollLine < maxScroll) {
    display.setCursor(118, 48); display.print(F("v"));
  }
}

void handleReminders() {
  static bool remPopupOpen = false;
  static uint8_t remScrollLine = 0;

  if (remPopupOpen) {
    if (reminderCount == 0 || input.justPressed(BTN_LEFT) || input.justPressed(BTN_B)) {
      remPopupOpen = false;
      return;
    }
    if (input.repeatNav(BTN_UP) && remScrollLine > 0) remScrollLine--;
    if (input.repeatNav(BTN_DOWN)) remScrollLine++;
    if (input.justPressed(BTN_A)) {
      reminders[reminderCursor].done = !reminders[reminderCursor].done;
      saveReminders();
      TinyKeyBLE::notifyRemindersChanged();
    }
    display.clearDisplay();
    char hdr[20];
    snprintf(hdr, sizeof(hdr), "%s %s", reminders[reminderCursor].done ? "[X]" : "[ ]", reminders[reminderCursor].timeStr);
    drawScrollableTextPopup(hdr, reminders[reminderCursor].text, remScrollLine);
    display.display();
    return;
  }

  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }
  if (reminderCount > 0) {
    if (input.repeatNav(BTN_UP))   reminderCursor = (reminderCursor == 0) ? (reminderCount - 1) : (reminderCursor - 1);
    if (input.repeatNav(BTN_DOWN)) reminderCursor = (reminderCursor + 1) % reminderCount;
    if (input.justPressed(BTN_RIGHT)) { remPopupOpen = true; remScrollLine = 0; return; }
    if (input.justPressed(BTN_A)) {
      reminders[reminderCursor].done = !reminders[reminderCursor].done;
      saveReminders();
      TinyKeyBLE::notifyRemindersChanged();
    }
  }

  display.clearDisplay();
  if (reminderCount == 0) {
    drawCenteredText("NO REMINDERS", 22, 1, SSD1306_WHITE);
    drawCenteredText("SYNC IN TINYKEY APP", 36, 1, SSD1306_WHITE);
  } else {
    uint8_t topIdx = (reminderCursor >= 4) ? (reminderCursor - 3) : 0;
    for (uint8_t row = 0; row < 4; row++) {
      uint8_t idx = topIdx + row;
      if (idx >= reminderCount) break;
      char rowTxt[22];
      snprintf(rowTxt, sizeof(rowTxt), "%s%s", reminders[idx].done ? "[X] " : "[ ] ", reminders[idx].text);
      drawCleanMenuRow(row, idx == reminderCursor, rowTxt);
    }
  }
  display.display();
}

void handleNotifications() {
  static bool notifPopupOpen = false;
  static uint8_t notifScrollLine = 0;

  if (notifPopupOpen) {
    if (notifCount == 0 || input.justPressed(BTN_LEFT) || input.justPressed(BTN_B)) {
      notifPopupOpen = false;
      return;
    }
    if (input.repeatNav(BTN_UP) && notifScrollLine > 0) notifScrollLine--;
    if (input.repeatNav(BTN_DOWN)) notifScrollLine++;
    if (input.justPressed(BTN_A)) {
      for (uint8_t i = notifCursor; i + 1 < notifCount; i++) notifs[i] = notifs[i + 1];
      if (notifCount > 0) notifCount--;
      if (notifCursor >= notifCount && notifCount > 0) notifCursor = notifCount - 1;
      notifPopupOpen = false;
      return;
    }
    display.clearDisplay();
    char hdr[20];
    snprintf(hdr, sizeof(hdr), "%.10s", notifs[notifCursor].app);
    char fullMsg[112];
    snprintf(fullMsg, sizeof(fullMsg), "%s: %s", notifs[notifCursor].title, notifs[notifCursor].body);
    drawScrollableTextPopup(hdr, fullMsg, notifScrollLine);
    display.display();
    return;
  }

  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }
  if (notifCount > 0) {
    if (input.repeatNav(BTN_UP))   notifCursor = (notifCursor == 0) ? (notifCount - 1) : (notifCursor - 1);
    if (input.repeatNav(BTN_DOWN)) notifCursor = (notifCursor + 1) % notifCount;
    if (input.justPressed(BTN_RIGHT)) { notifPopupOpen = true; notifScrollLine = 0; return; }
    if (input.justPressed(BTN_A)) {
      for (uint8_t i = notifCursor; i + 1 < notifCount; i++) notifs[i] = notifs[i + 1];
      if (notifCount > 0) notifCount--;
      if (notifCursor >= notifCount && notifCount > 0) notifCursor = notifCount - 1;
    }
  }

  display.clearDisplay();
  if (notifCount == 0) {
    drawCenteredText("NO NOTIFICATIONS", 22, 1, SSD1306_WHITE);
    drawCenteredText("ENABLE IN TINYKEY APP", 36, 1, SSD1306_WHITE);
  } else {
    uint8_t topIdx = (notifCursor >= 4) ? (notifCursor - 3) : 0;
    for (uint8_t row = 0; row < 4; row++) {
      uint8_t idx = topIdx + row;
      if (idx >= notifCount) break;
      char rowTxt[22];
      snprintf(rowTxt, sizeof(rowTxt), "%.5s: %s", notifs[idx].app, notifs[idx].title);
      drawCleanMenuRow(row, idx == notifCursor, rowTxt);
    }
  }
  display.display();
}

void handleFindPhone() {
  static bool ringing = false;
  static uint32_t ringStartMs = 0;
  if (input.justPressed(BTN_B)) {
    if (ringing) { TinyKeyBLE::sendCommand("STOP"); ringing = false; }
    appState = STATE_MAIN_MENU;
    return;
  }
  if (!settings.bleEnabled) {
    TinyKeyBLE::setEnabled(true);
    saveSettings();
  }
  if (input.justPressed(BTN_A)) {
    if (!ringing) {
      if (TinyKeyBLE::sendCommand("RING")) {
        ringing = true;
        ringStartMs = millis();
      }
    } else {
      TinyKeyBLE::sendCommand("STOP");
      ringing = false;
    }
  }
  if (ringing && millis() - ringStartMs > 20000UL) ringing = false;

  display.clearDisplay();
  // Bell graphic centered
  int16_t dx = (ringing && ((millis() / 120) % 2 == 0)) ? 2 : 0;
  display.fillCircle(64 + dx, 20, 9, SSD1306_WHITE);
  display.fillRect(54 + dx, 20, 20, 8, SSD1306_WHITE);
  display.drawFastHLine(52 + dx, 28, 24, SSD1306_WHITE);
  display.fillCircle(64 + dx, 31, 2, SSD1306_WHITE);
  drawCenteredText(bleConnected ? (ringing ? "RINGING PHONE!" : "A: RING PHONE") : "CONNECT APP", 44, 1, SSD1306_WHITE);
  display.display();
}

void handleMusicControl() {
  static const char* lastAction = "READY";
  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }

  if (!settings.bleEnabled) {
    TinyKeyBLE::setEnabled(true);
    saveSettings();
  }

  if (input.repeatNav(BTN_UP))      { lastAction = TinyKeyBLE::sendConsumerKey(0x00E9) ? "VOL+" : "NOT PAIRED"; }
  if (input.repeatNav(BTN_DOWN))    { lastAction = TinyKeyBLE::sendConsumerKey(0x00EA) ? "VOL-" : "NOT PAIRED"; }
  if (input.justPressed(BTN_RIGHT)) { lastAction = TinyKeyBLE::sendConsumerKey(0x00B5) ? "NEXT" : "NOT PAIRED"; }
  if (input.justPressed(BTN_LEFT))  { lastAction = TinyKeyBLE::sendConsumerKey(0x00B6) ? "PREV" : "NOT PAIRED"; }
  if (input.justPressed(BTN_A))     { lastAction = TinyKeyBLE::sendConsumerKey(0x00CD) ? "PLAY/PAUSE" : "NOT PAIRED"; }

  display.clearDisplay();
  uint8_t sz = (strlen(lastAction) <= 10) ? 2 : 1;
  int16_t y = (sz == 2) ? 24 : 28;
  drawCenteredText(lastAction, y, sz, SSD1306_WHITE);
  display.display();
}

void handleCameraShutter() {
  static uint16_t shots = 0;
  static uint32_t flashUntil = 0;
  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }

  if (!settings.bleEnabled) {
    TinyKeyBLE::setEnabled(true);
    saveSettings();
  }

  if (input.justPressed(BTN_A)) {
    if (TinyKeyBLE::sendConsumerKey(0x00E9)) { // Volume Up triggers Android Camera shutter
      shots++;
      flashUntil = millis() + 250;
      Buzzer::playShutter();
    }
  }

  display.clearDisplay();
  drawStatusBar("CAMERA KEY");
  if (millis() < flashUntil) {
    display.fillRoundRect(44, 18, 40, 22, 4, SSD1306_WHITE);
  } else {
    display.drawRoundRect(44, 18, 40, 22, 4, SSD1306_WHITE);
    display.fillRect(56, 15, 16, 3, SSD1306_WHITE);
    display.drawCircle(64, 29, 7, SSD1306_WHITE);
  }
  char buf[20];
  snprintf(buf, sizeof(buf), bleConnected ? "Shots: %u" : "Pair 'TinyKey'", shots);
  drawCenteredText(buf, 43, 1, SSD1306_WHITE);
  drawHintBar("B:Back", "A:Snap");
  display.display();
}

namespace StudentTools {
  bool swRunning = false;
  uint32_t swAccumMs = 0, swStartMs = 0, swLapMs = 0;

  bool tmRunning = false;
  uint32_t tmSetSec = 1500; // default 25:00 Pomodoro
  uint32_t tmRemMs = 1500000UL;
  uint32_t tmLastTickMs = 0;
  bool tmAlarm = false;
}

void handleUtilitiesMenu() {
  constexpr uint8_t UTIL_COUNT = 3;
  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }
  if (input.repeatNav(BTN_UP))   utilCursor = (utilCursor == 0) ? (UTIL_COUNT - 1) : (utilCursor - 1);
  if (input.repeatNav(BTN_DOWN)) utilCursor = (utilCursor + 1) % UTIL_COUNT;
  if (input.justPressed(BTN_A)) {
    if (utilCursor == 0) appState = STATE_STOPWATCH;
    else if (utilCursor == 1) appState = STATE_TIMER;
    else appState = STATE_ALARM;
    return;
  }

  display.clearDisplay();
  char almRight[8];
  if (settings.alarmEnabled) snprintf(almRight, sizeof(almRight), "%02u:%02u", settings.alarmHour, settings.alarmMin);
  else strcpy(almRight, "OFF");
  const char* opts[UTIL_COUNT] = { "STOPWATCH", "CUSTOM TIMER", "ALARM" };
  const char* rTxt[UTIL_COUNT] = { "", "", almRight };
  for (uint8_t i = 0; i < UTIL_COUNT; i++) {
    drawCleanMenuRow(i, i == utilCursor, opts[i], rTxt[i]);
  }
  display.display();
}

void handleAlarm() {
  static uint8_t field = 0; // 0 = hour, 1 = min
  if (input.justPressed(BTN_B)) {
    saveSettings();
    appState = STATE_UTILITIES;
    return;
  }
  if (input.justPressed(BTN_LEFT) || input.justPressed(BTN_RIGHT)) {
    field = 1 - field;
  }
  if (input.repeatNav(BTN_UP)) {
    if (field == 0) settings.alarmHour = (settings.alarmHour + 1) % 24;
    else settings.alarmMin = (settings.alarmMin + 1) % 60;
    saveSettings();
  }
  if (input.repeatNav(BTN_DOWN)) {
    if (field == 0) settings.alarmHour = (settings.alarmHour + 23) % 24;
    else settings.alarmMin = (settings.alarmMin + 59) % 60;
    saveSettings();
  }
  if (input.justPressed(BTN_A)) {
    settings.alarmEnabled = !settings.alarmEnabled;
    saveSettings();
    Buzzer::playGeneralSfx(settings.alarmEnabled ? 1100 : 600, 35);
  }

  display.clearDisplay();
  drawStatusBar("ALARM");
  char tbuf[8];
  snprintf(tbuf, sizeof(tbuf), "%02u:%02u", settings.alarmHour, settings.alarmMin);
  drawCenteredText(tbuf, 17, 2, SSD1306_WHITE);
  // Highlight active HH or MM field with underline
  int16_t ulX = (field == 0) ? 34 : 70;
  display.fillRect(ulX, 34, 24, 2, SSD1306_WHITE);

  if (settings.alarmEnabled) {
    display.fillRoundRect(34, 39, 60, 11, 3, SSD1306_WHITE);
    drawCenteredText("ALARM ON", 41, 1, SSD1306_BLACK);
  } else {
    display.drawRoundRect(34, 39, 60, 11, 3, SSD1306_WHITE);
    drawCenteredText("ALARM OFF", 41, 1, SSD1306_WHITE);
  }
  drawHintBar("L/R:HrMn U/D", "A:On/Off");
  display.display();
}

void handleStopwatch() {
  using namespace StudentTools;
  if (input.justPressed(BTN_B)) { appState = STATE_UTILITIES; return; }
  if (input.justPressed(BTN_A)) {
    if (swRunning) { swAccumMs += millis() - swStartMs; swRunning = false; }
    else           { swStartMs = millis(); swRunning = true; }
  }
  if (input.heldMs(BTN_A) > 1000) {
    swRunning = false; swAccumMs = 0; swLapMs = 0;
  }
  uint32_t total = swAccumMs + (swRunning ? (millis() - swStartMs) : 0);
  if (input.justPressed(BTN_UP) || input.justPressed(BTN_DOWN)) swLapMs = total;

  uint32_t mins = total / 60000UL;
  uint32_t secs = (total / 1000UL) % 60;
  uint32_t cs   = (total / 10UL) % 100;

  display.clearDisplay();
  drawStatusBar("STOPWATCH");
  char tbuf[16];
  snprintf(tbuf, sizeof(tbuf), "%02lu:%02lu.%02lu", (unsigned long)mins, (unsigned long)secs, (unsigned long)cs);
  drawCenteredText(tbuf, 20, 2, SSD1306_WHITE);

  if (swLapMs > 0) {
    char lbuf[20];
    snprintf(lbuf, sizeof(lbuf), "LAP %02lu:%02lu.%02lu",
             (unsigned long)(swLapMs / 60000UL),
             (unsigned long)((swLapMs / 1000UL) % 60),
             (unsigned long)((swLapMs / 10UL) % 100));
    drawCenteredText(lbuf, 42, 1, SSD1306_WHITE);
  } else {
    drawCenteredText(swRunning ? "UP:Lap  HoldA:Rst" : "A:Start  HoldA:Rst", 42, 1, SSD1306_WHITE);
  }
  drawHintBar("B:Back", swRunning ? "A:Pause" : "A:Start");
  display.display();
}

void handleTimer() {
  using namespace StudentTools;
  if (input.justPressed(BTN_B)) { tmAlarm = false; Buzzer::stop(); appState = STATE_UTILITIES; return; }

  uint32_t now = millis();
  if (tmRunning) {
    uint32_t dt = now - tmLastTickMs;
    tmLastTickMs = now;
    if (dt >= tmRemMs) {
      tmRemMs = 0; tmRunning = false; tmAlarm = true;
      Buzzer::playTimerEnd();
    } else {
      tmRemMs -= dt;
    }
  }
  if (tmAlarm && !Buzzer::isBusy()) {
    Buzzer::playTimerEnd();
  }

  if (!tmRunning && !tmAlarm) {
    if (input.repeatNav(BTN_UP))   tmSetSec = min((uint32_t)5940, tmSetSec + 60);
    if (input.repeatNav(BTN_DOWN)) tmSetSec = (tmSetSec >= 60) ? (tmSetSec - 60) : 10;
    if (input.justPressed(BTN_RIGHT)) { // cycle presets 5m -> 10m -> 25m -> 1m
      if (tmSetSec < 300) tmSetSec = 300;
      else if (tmSetSec < 600) tmSetSec = 600;
      else if (tmSetSec < 1500) tmSetSec = 1500;
      else tmSetSec = 60;
    }
    if (input.justPressed(BTN_LEFT)) {
      tmSetSec = (tmSetSec > 10) ? (tmSetSec - 10) : 10;
    }
    tmRemMs = tmSetSec * 1000UL;
  }

  if (input.justPressed(BTN_A)) {
    if (tmAlarm) { tmAlarm = false; Buzzer::stop(); tmRemMs = tmSetSec * 1000UL; }
    else { tmRunning = !tmRunning; tmLastTickMs = now; }
  }
  if (input.heldMs(BTN_A) > 1000) {
    tmRunning = false; tmAlarm = false; Buzzer::stop(); tmRemMs = tmSetSec * 1000UL;
  }

  display.clearDisplay();
  if (tmAlarm && (now / 250) % 2 == 0) {
    display.fillScreen(SSD1306_WHITE);
    drawCenteredText("TIME UP!", 24, 2, SSD1306_BLACK);
  } else {
    drawStatusBar("TIMER");
    uint32_t secLeft = (tmRemMs + 999) / 1000;
    char tbuf[12];
    snprintf(tbuf, sizeof(tbuf), "%02lu:%02lu", (unsigned long)(secLeft / 60), (unsigned long)(secLeft % 60));
    drawCenteredText(tbuf, 20, 2, SSD1306_WHITE);
    drawCenteredText(tmRunning ? "Hold A:Reset" : "U/D:+/-1m R:Preset", 42, 1, SSD1306_WHITE);
  }
  drawHintBar("B:Back", tmRunning ? "A:Pause" : "A:Start");
  display.display();
}

// ----------------------------------------------------------------------------
// Updated Main Menu, Game Select, High Scores, Settings
// ----------------------------------------------------------------------------
void handleMainMenu() {
  constexpr uint8_t MENU_COUNT = 12;
  static const char* const items[MENU_COUNT] = {
    "GAMES",
    "REMINDERS",
    "NOTIFS",
    "FIND PHONE",
    "MUSIC CTRL",
    "CAMERA KEY",
    "TOOLS",
    "BLUETOOTH",
    "HIGH SCORES",
    "SETTINGS",
    "BTN TEST",
    "SLEEP"
  };

  if (input.justPressed(BTN_B)) {
    appState = STATE_HOME;
    return;
  }
  if (input.repeatNav(BTN_UP)) {
    mainMenuCursor = (mainMenuCursor == 0) ? (MENU_COUNT - 1) : (mainMenuCursor - 1);
  } else if (input.repeatNav(BTN_DOWN)) {
    mainMenuCursor = (mainMenuCursor + 1) % MENU_COUNT;
  } else if (input.justPressed(BTN_A) || input.justPressed(BTN_RIGHT)) {
    switch (mainMenuCursor) {
      case 0: appState = STATE_GAME_SELECT; break;
      case 1: reminderCursor = 0; appState = STATE_REMINDERS; break;
      case 2: notifCursor = 0; appState = STATE_NOTIFS; break;
      case 3: appState = STATE_FIND_PHONE; break;
      case 4: appState = STATE_MUSIC; break;
      case 5: appState = STATE_CAMERA; break;
      case 6: utilCursor = 0; appState = STATE_UTILITIES; break;
      case 7:
        TinyKeyBLE::setEnabled(!settings.bleEnabled);
        saveSettings();
        break;
      case 8: appState = STATE_HIGH_SCORES; break;
      case 9: settingsCursor = 0; appState = STATE_SETTINGS; break;
      case 10: appState = STATE_CONTROLS_TEST; break;
      case 11: enterDeepSleep(); break;
    }
    return;
  }

  uint8_t topIdx = (mainMenuCursor >= 4) ? (mainMenuCursor - 3) : 0;

  display.clearDisplay();
  uint8_t visIds[GAME_COUNT];
  uint8_t visGames = getVisibleGameIds(visIds);

  for (uint8_t row = 0; row < 4; row++) {
    uint8_t idx = topIdx + row;
    if (idx >= MENU_COUNT) break;
    char rightBuf[8] = "";
    if (idx == 0) {
      snprintf(rightBuf, sizeof(rightBuf), "%u", visGames);
    } else if (idx == 2 && notifCount > 0) {
      snprintf(rightBuf, sizeof(rightBuf), "%u", notifCount);
    } else if (idx == 7) {
      strcpy(rightBuf, settings.bleEnabled ? (bleConnected ? "CONN" : "ON") : "OFF");
    }
    drawCleanMenuRow(row, idx == mainMenuCursor, items[idx], rightBuf);
  }
  display.display();
}

void handleGameSelect() {
  uint8_t visIds[GAME_COUNT];
  uint8_t visCount = getVisibleGameIds(visIds);
  if (gameSelectCursor >= visCount) gameSelectCursor = 0;

  if (input.justPressed(BTN_B)) {
    appState = STATE_MAIN_MENU;
    return;
  }
  if (input.repeatNav(BTN_UP)) {
    gameSelectCursor = (gameSelectCursor == 0) ? (visCount - 1) : (gameSelectCursor - 1);
  } else if (input.repeatNav(BTN_DOWN)) {
    gameSelectCursor = (gameSelectCursor + 1) % visCount;
  } else if (input.repeatNav(BTN_LEFT)) {
    gameSelectCursor = (gameSelectCursor >= 4) ? (gameSelectCursor - 4) : 0;
  } else if (input.repeatNav(BTN_RIGHT)) {
    gameSelectCursor = min((int)visCount - 1, (int)gameSelectCursor + 4);
  } else if (input.justPressed(BTN_A)) {
    startGame(visIds[gameSelectCursor]);
    return;
  }

  uint8_t topIdx = (gameSelectCursor >= 4) ? (gameSelectCursor - 3) : 0;

  display.clearDisplay();
  for (uint8_t row = 0; row < 4; row++) {
    uint8_t pos = topIdx + row;
    if (pos >= visCount) break;
    uint8_t id = visIds[pos];
    char hsBuf[10];
    snprintf(hsBuf, sizeof(hsBuf), "%u", highScores[id]);
    drawCleanMenuRow(row, pos == gameSelectCursor, GAMES[id].title, hsBuf);
  }
  display.display();
}

void handleHighScores() {
  uint8_t visIds[GAME_COUNT];
  uint8_t visCount = getVisibleGameIds(visIds);
  if (scoresCursor >= visCount) scoresCursor = 0;

  if (input.justPressed(BTN_B)) { appState = STATE_MAIN_MENU; return; }
  if (input.repeatNav(BTN_UP))   scoresCursor = (scoresCursor == 0) ? (visCount - 1) : (scoresCursor - 1);
  if (input.repeatNav(BTN_DOWN)) scoresCursor = (scoresCursor + 1) % visCount;
  if (input.repeatNav(BTN_LEFT))  scoresCursor = (scoresCursor >= 4) ? (scoresCursor - 4) : 0;
  if (input.repeatNav(BTN_RIGHT)) scoresCursor = min((int)visCount - 1, (int)scoresCursor + 4);
  if (input.heldMs(BTN_A) > 1200) clearAllHighScores();

  uint8_t topIdx = (scoresCursor >= 4) ? (scoresCursor - 3) : 0;

  display.clearDisplay();
  for (uint8_t row = 0; row < 4; row++) {
    uint8_t pos = topIdx + row;
    if (pos >= visCount) break;
    uint8_t id = visIds[pos];
    char buf[10];
    snprintf(buf, sizeof(buf), "%u", highScores[id]);
    drawCleanMenuRow(row, pos == scoresCursor, GAMES[id].title, buf);
  }
  display.display();
}

void handleSettings() {
  constexpr uint8_t SET_COUNT = 10;
  if (input.justPressed(BTN_B)) {
    saveSettings();
    appState = STATE_MAIN_MENU;
    return;
  }
  if (input.repeatNav(BTN_UP)) {
    settingsCursor = (settingsCursor == 0) ? (SET_COUNT - 1) : (settingsCursor - 1);
  } else if (input.repeatNav(BTN_DOWN)) {
    settingsCursor = (settingsCursor + 1) % SET_COUNT;
  }

  int8_t delta = 0;
  if (input.justPressed(BTN_A) || input.justPressed(BTN_RIGHT)) delta = 1;
  else if (input.justPressed(BTN_LEFT)) delta = -1;

  if (delta != 0) {
    switch (settingsCursor) {
      case 0: settings.faceStyle    = (settings.faceStyle + FACE_STYLE_COUNT + delta) % FACE_STYLE_COUNT; break;
      case 1: settings.animStyle    = (settings.animStyle + ANIM_STYLE_COUNT + delta) % ANIM_STYLE_COUNT; break;
      case 2: settings.use24h       = !settings.use24h; break;
      case 3: settings.brightness   = (settings.brightness + 3 + delta) % 3; break;
      case 4: settings.flipScreen   = !settings.flipScreen; break;
      case 5: settings.invertOled   = !settings.invertOled; break;
      case 6: settings.sleepMins    = (settings.sleepMins + 4 + delta) % 4; break;
      case 7: settings.soundGames   = !settings.soundGames; Buzzer::playGeneralSfx(settings.soundGames ? 1050 : 620, 28); break;
      case 8: settings.soundNotif   = !settings.soundNotif; Buzzer::playGeneralSfx(settings.soundNotif ? 1050 : 620, 28); break;
      case 9: settings.soundGeneral = !settings.soundGeneral; if (settings.soundGeneral) Buzzer::playGeneralSfx(1050, 28); break;
    }
    applyDisplaySettings();
    saveSettings();
    TinyKeyBLE::syncCharacteristics();
  }

  static const char* const faceTxt[FACE_STYLE_COUNT] = { "DIGITAL", "ANALOG", "FLIP", "CLASSIC", "CUSTOM", "CUST+CLK", "SECONDS", "BINARY", "RADAR", "MINIMAL", "STACKED", "NUMERALS", "CALIF", "MODULAR", "RINGS", "SOLAR" };
  static const char* const animTxt[ANIM_STYLE_COUNT] = { "NONE", "STARS", "BOUNCE", "MATRIX", "SPARK", "SNOW", "WAVE", "FIREWRK", "SCAN", "PULSE", "BLOOM", "LEAVES" };
  static const char* const brightTxt[3] = { "LOW", "MED", "HIGH" };
  static const char* const sleepTxt[4]  = { "OFF", "1M", "3M", "5M" };
  const char* labels[SET_COUNT] = {
    "WATCHFACE", "HOME ANIM", "24H CLOCK", "BRIGHT", "FLIP 180",
    "INVERT", "AUTOSLEEP", "GAME SFX", "NOTIF SND", "GEN SOUND"
  };
  const char* values[SET_COUNT] = {
    faceTxt[settings.faceStyle],
    animTxt[settings.animStyle],
    settings.use24h ? "ON" : "OFF",
    brightTxt[settings.brightness],
    settings.flipScreen ? "ON" : "OFF",
    settings.invertOled ? "ON" : "OFF",
    sleepTxt[settings.sleepMins],
    settings.soundGames ? "ON" : "OFF",
    settings.soundNotif ? "ON" : "OFF",
    settings.soundGeneral ? "ON" : "OFF"
  };

  uint8_t topIdx = (settingsCursor >= 4) ? (settingsCursor - 3) : 0;

  display.clearDisplay();
  for (uint8_t row = 0; row < 4; row++) {
    uint8_t i = topIdx + row;
    if (i >= SET_COUNT) break;
    drawCleanMenuRow(row, i == settingsCursor, labels[i], values[i]);
  }
  display.display();
}

void handleControlsTest() {
  if (input.heldMs(BTN_B) >= 550) {
    appState = STATE_MAIN_MENU;
    return;
  }

  display.clearDisplay();
  drawStatusBar("BUTTON TEST");

  if (input.isHeld(BTN_UP))    display.fillRect(28, 17, 10, 9, SSD1306_WHITE);
  else                         display.drawRect(28, 17, 10, 9, SSD1306_WHITE);
  if (input.isHeld(BTN_DOWN))  display.fillRect(28, 37, 10, 9, SSD1306_WHITE);
  else                         display.drawRect(28, 37, 10, 9, SSD1306_WHITE);
  if (input.isHeld(BTN_LEFT))  display.fillRect(17, 27, 10, 9, SSD1306_WHITE);
  else                         display.drawRect(17, 27, 10, 9, SSD1306_WHITE);
  if (input.isHeld(BTN_RIGHT)) display.fillRect(39, 27, 10, 9, SSD1306_WHITE);
  else                         display.drawRect(39, 27, 10, 9, SSD1306_WHITE);
  display.drawRect(28, 27, 10, 9, SSD1306_WHITE);

  if (input.isHeld(BTN_B)) { display.fillCircle(78, 37, 8, SSD1306_WHITE); display.setTextColor(SSD1306_BLACK); }
  else                     { display.drawCircle(78, 37, 8, SSD1306_WHITE); display.setTextColor(SSD1306_WHITE); }
  display.setCursor(75, 34); display.print(F("B"));

  if (input.isHeld(BTN_A)) { display.fillCircle(100, 27, 8, SSD1306_WHITE); display.setTextColor(SSD1306_BLACK); }
  else                     { display.drawCircle(100, 27, 8, SSD1306_WHITE); display.setTextColor(SSD1306_WHITE); }
  display.setCursor(97, 24); display.print(F("A"));

  drawHintBar("Hold B:Back", "Test all 6");
  display.display();
}

void handlePauseMenu() {
  if (input.justPressed(BTN_B)) {
    appState = STATE_PLAYING;
    return;
  }
  if (input.repeatNav(BTN_UP)) {
    pauseCursor = (pauseCursor == 0) ? 2 : (pauseCursor - 1);
  } else if (input.repeatNav(BTN_DOWN)) {
    pauseCursor = (pauseCursor + 1) % 3;
  } else if (input.justPressed(BTN_A)) {
    if (pauseCursor == 0) appState = STATE_PLAYING;
    else if (pauseCursor == 1) startGame(activeGame);
    else appState = STATE_GAME_SELECT;
    return;
  }

  static const char* const opts[3] = { "RESUME", "RESTART", "QUIT" };

  display.clearDisplay();
  for (uint8_t i = 0; i < 3; i++) {
    drawCleanMenuRow(i, i == pauseCursor, opts[i]);
  }
  display.display();
}

void handleGameOver() {
  if (input.justPressed(BTN_B)) {
    appState = STATE_GAME_SELECT;
    return;
  }
  if (input.justPressed(BTN_A)) {
    startGame(activeGame);
    return;
  }

  display.clearDisplay();
  display.drawRoundRect(8, 4, 112, 46, 4, SSD1306_WHITE);
  drawCenteredText("GAME OVER", 9, 1, SSD1306_WHITE);

  char buf[24];
  snprintf(buf, sizeof(buf), "SCORE: %u", lastGameScore);
  drawCenteredText(buf, 22, 1, SSD1306_WHITE);

  if (lastGameNewBest) {
    display.fillRoundRect(24, 34, 80, 11, 2, SSD1306_WHITE);
    drawCenteredText("NEW BEST!", 36, 1, SSD1306_BLACK);
  } else {
    snprintf(buf, sizeof(buf), "BEST: %u", highScores[activeGame]);
    drawCenteredText(buf, 35, 1, SSD1306_WHITE);
  }

  drawHintBar("B:Menu", "A:Retry");
  display.display();
}

// ----------------------------------------------------------------------------
// Arduino Setup & Main Loop
// ----------------------------------------------------------------------------
void setup() {
  input.begin();
  loadPersistentData();
  Buzzer::begin();

  Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL);
  Wire.setClock(400000);

  if (!display.begin(SSD1306_SWITCHCAPVCC, OLED_ADDRESS)) {
    while (true) delay(500);
  }

#if HAS_BATTERY_DIVIDER
  analogReadResolution(12);
  filteredBatteryV = (analogReadMilliVolts(PIN_BATTERY) * 2.0f) / 1000.0f;
#endif

  randomSeed((uint32_t)esp_random());
  applyDisplaySettings();

  if (settings.bleEnabled) {
    TinyKeyBLE::setEnabled(true);
  }

  esp_sleep_wakeup_cause_t wakeCause = esp_sleep_get_wakeup_cause();
  if (wakeCause == ESP_SLEEP_WAKEUP_EXT0) {
    uint32_t waitStart = millis();
    while (digitalRead(PIN_BTN_A) == LOW && (millis() - waitStart < 800)) delay(15);
  } else if (wakeCause == ESP_SLEEP_WAKEUP_TIMER) {
    checkScheduledAlerts(true);
  }

  appState = STATE_HOME;
}

void drawActiveAlertOverlay() {
  uint32_t now = millis();
  bool inv = ((now / 280) % 2) == 0;
  display.clearDisplay();
  if (inv) {
    display.fillRoundRect(4, 4, 120, 56, 5, SSD1306_WHITE);
    display.setTextColor(SSD1306_BLACK);
  } else {
    display.drawRoundRect(4, 4, 120, 56, 5, SSD1306_WHITE);
    display.setTextColor(SSD1306_WHITE);
  }
  drawCenteredText(activeAlertTitle, 11, 1, inv ? SSD1306_BLACK : SSD1306_WHITE);
  char line[20];
  strncpy(line, activeAlertBody, 18);
  line[18] = '\0';
  drawCenteredText(line, 27, 1, inv ? SSD1306_BLACK : SSD1306_WHITE);
  drawCenteredText("A / B: STOP", 45, 1, inv ? SSD1306_BLACK : SSD1306_WHITE);
  display.display();
}

void loop() {
  static uint32_t lastFrameMs = 0;
  uint32_t now = millis();
  if (now - lastFrameMs < FRAME_INTERVAL_MS) {
    Buzzer::update();
    delay(1);
    return;
  }
  lastFrameMs = now;

  Buzzer::update();
  processPendingBleUpdates();
  updateFinderTelemetry();
  checkScheduledAlerts(false);
  input.update();
  updatePowerManagement();

  if (activeAlert != ALERT_NONE) {
    if (!Buzzer::isBusy()) {
      if (activeAlert == ALERT_FIND_KEY) Buzzer::playFindKey();
      else if (activeAlert == ALERT_ALARM) Buzzer::playAlarm();
      else if (activeAlert == ALERT_REMINDER) Buzzer::playReminder();
    }
    if (input.justPressed(BTN_A) || input.justPressed(BTN_B) || (int32_t)(now - activeAlertUntilMs) >= 0) {
      dismissActiveAlert();
    } else {
      drawActiveAlertOverlay();
      return;
    }
  }

  switch (appState) {
    case STATE_HOME:          handleHome(); break;
    case STATE_MAIN_MENU:     handleMainMenu(); break;
    case STATE_GAME_SELECT:   handleGameSelect(); break;
    case STATE_REMINDERS:     handleReminders(); break;
    case STATE_NOTIFS:        handleNotifications(); break;
    case STATE_FIND_PHONE:    handleFindPhone(); break;
    case STATE_MUSIC:         handleMusicControl(); break;
    case STATE_CAMERA:        handleCameraShutter(); break;
    case STATE_UTILITIES:     handleUtilitiesMenu(); break;
    case STATE_STOPWATCH:     handleStopwatch(); break;
    case STATE_TIMER:         handleTimer(); break;
    case STATE_ALARM:         handleAlarm(); break;
    case STATE_HIGH_SCORES:   handleHighScores(); break;
    case STATE_SETTINGS:      handleSettings(); break;
    case STATE_CONTROLS_TEST: handleControlsTest(); break;
    case STATE_PAUSED:        handlePauseMenu(); break;
    case STATE_GAME_OVER:     handleGameOver(); break;
    case STATE_PLAYING:
      switch (activeGame) {
        case GAME_SNAKE:     GameSnake::updateAndDraw(); break;
        case GAME_TETRIS:    GameTetris::updateAndDraw(); break;
        case GAME_PONG:      GamePong::updateAndDraw(); break;
        case GAME_FLAPPY:    GameFlappy::updateAndDraw(); break;
        case GAME_INVADERS:  GameInvaders::updateAndDraw(); break;
        case GAME_SHOOTER:   GameShooter::updateAndDraw(); break;
        case GAME_RUNNER:    GameRunner::updateAndDraw(); break;
        case GAME_BREAKOUT:  GameBreakout::updateAndDraw(); break;
        case GAME_RACER:     GameRacer::updateAndDraw(); break;
        case GAME_DODGER:    GameDodger::updateAndDraw(); break;
        case GAME_2048:      Game2048::updateAndDraw(); break;
        case GAME_MEMORY:    GameMemory::updateAndDraw(); break;
        case GAME_FROGGER:   GameFrogger::updateAndDraw(); break;
        case GAME_ASTEROIDS: GameAsteroids::updateAndDraw(); break;
        case GAME_HELI:      GameHeli::updateAndDraw(); break;
        case GAME_MOLE:      GameMole::updateAndDraw(); break;
        case GAME_MINES:     GameMines::updateAndDraw(); break;
        case GAME_COINDASH:  GameCoinDash::updateAndDraw(); break;
        case GAME_TARGET:    GameTarget::updateAndDraw(); break;
        case GAME_STACK:     GameStack::updateAndDraw(); break;
        case GAME_TICTACTOE: GameTicTacToe::updateAndDraw(); break;
        case GAME_BLACKJACK: GameBlackjack::updateAndDraw(); break;
        case GAME_REACTION:  GameReaction::updateAndDraw(); break;
        case GAME_HANGMAN:   GameHangman::updateAndDraw(); break;
      }
      break;
  }
}
