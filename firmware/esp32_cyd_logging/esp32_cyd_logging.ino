#include <Arduino.h>
#include <AnimatedGIF.h>
#include <DHT.h>
#include <HTTPClient.h>
#include <Preferences.h>
#include <SD.h>
#include <SPI.h>
#include <WebServer.h>
#include <WiFi.h>
#include <ESPmDNS.h>
#include <limits.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <sys/time.h>
#include <time.h>
#include "LGFX_CYD.h"
#include "thai_labels.h"
#include "wifi_config.h"

// --- ตั้งค่าฮาร์ดแวร์ ---
#define DHTPIN  27   // ช่อง Expansion IO2: GND, IO22, IO27 (DATA), 3.3V
#define DHTTYPE DHT22
#define SD_CS   5    // ช่อง MicroSD (TF): CS=IO5, MOSI=IO23, CLK=IO18, MISO=IO19

// ขา RGB LED ด้านหลังบอร์ด (Active-Low: HIGH = ปิดไฟ)
static const int RGB_LED_R = 4;
static const int RGB_LED_G = 16;
static const int RGB_LED_B = 17;

// --- Config เวลา ---
static const unsigned long SAMPLE_INTERVAL_MS   = 2500;
static const unsigned long HEARTBEAT_TIMEOUT    = 12000;
static const unsigned long WIFI_RETRY_MS        = 15000;
static const unsigned long OFFLINE_WIFI_RETRY_MS = 10000;
static const float TEMP_HYST                    = 0.2f;
static const char* OFFLINE_QUEUE_PATH           = "/offline_queue.csv";
static const uint16_t MAX_OFFLINE_QUEUE_RECORDS = 720;
static const uint8_t OFFLINE_SYNC_BATCH_SIZE    = 24;
static const int64_t MIN_VALID_EPOCH            = 1700000000LL;

// --- ขนาดและตำแหน่ง 3 โซนบนจอแนวนอน 320x240 ---
static const int Z1_X = 8,   Z1_Y = 8,   Z1_W = 176, Z1_H = 224; // ซ้าย: การ์ตูน GIF
static const int Z1_IN_X = Z1_X + 4;
static const int Z1_IN_Y = Z1_Y + 4;
static const int Z1_IN_W = Z1_W - 8; // 168 px
static const int Z1_IN_H = Z1_H - 8; // 216 px

static const int Z2_X = 190, Z2_Y = 8,   Z2_W = 122, Z2_H = 109; // ขวาบน: อุณหภูมิ
static const int Z3_X = 190, Z3_Y = 123, Z3_W = 122, Z3_H = 109; // ขวาล่าง: ความชื้น + pc

// --- ออบเจ็กต์หลัก ---
DHT dht(DHTPIN, DHTTYPE);
LGFX lcd;
LGFX_Sprite rightCard(&lcd); // Sprite 122x109 (~26.6 KB) ใช้สลับวาดโซน 2 และ 3
AnimatedGIF gif;
Preferences prefs;
SPIClass sdSpi(SPI3_HOST);
WebServer server(80);

enum class DisplayMode : uint8_t {
  ON = 0,
  BL_OFF = 1,
  SLEEP = 2
};

enum class TempMood : uint8_t {
  NONE = 0,
  COLD = 1,
  COMFY = 2,
  HOT = 3
};

// --- สถานะเซนเซอร์ ---
float currentT = NAN;
float currentH = NAN;
float minT = NAN, maxT = NAN;
float minH = NAN, maxH = NAN;
bool sensorError = false;
bool hasValidReading = false;

// --- Dirty-flag cache สำหรับลดการวาดโซน 2 และ 3 ซ้ำ ---
long lastT10 = LONG_MIN, lastMinT10 = LONG_MIN, lastMaxT10 = LONG_MIN;
long lastH10 = LONG_MIN, lastMinH10 = LONG_MIN, lastMaxH10 = LONG_MIN;
int lastErrFlag = -1;
int lastPcFlag = -1;
int lastValidFlag = -1;

// --- สถานะการเชื่อมต่อและจอ ---
unsigned long lastSampleTime = 0;
unsigned long lastHeartbeatTime = 0;
unsigned long lastWifiOkTime = 0;
unsigned long lastWifiRetryMs = 0;
bool isLoggingMode = false;
bool isWifiLinked = false;
bool wasWifiConnected = false;
bool rightCardReady = false;

DisplayMode displayMode = DisplayMode::ON;
uint8_t brightnessPct = 80;

// --- เกณฑ์อุณหภูมิและไฟล์ GIF/สไลด์โชว์ประจำสถานะ (บันทึกใน NVS) ---
static const uint8_t MAX_MOOD_MEDIA = 48;
float tempColdMax = 30.0f;
float tempHotMin  = 33.0f;
char gifPathCold[64]  = "/cold.gif";
char gifPathComfy[64] = "/comfy.gif";
char gifPathHot[64]   = "/hot.gif";
bool coldUseFolder    = true;
bool comfyUseFolder   = true;
bool hotUseFolder     = true;
char pcUrl[96]        = DEFAULT_PC_URL;
uint16_t slideIntervalSec = 8;
bool slideShuffle = false;
bool scheduleEnabled = false;
uint16_t scheduleSleepMin = 0;   // 00:00
uint16_t scheduleWakeMin  = 540; // 09:00
int8_t lastScheduleState  = -1;
unsigned long lastScheduleCheckMs = 0;

// --- สถานะ SD Card และสื่อ (GIF + JPG) ---
bool sdReady = false;
bool gifOpen = false;
bool activeMediaIsJpg = false;
TempMood activeMood = TempMood::NONE;
File gifFile;
int gifOffsetX = Z1_IN_X;
int gifOffsetY = Z1_IN_Y;
int gifW = 0;
int gifH = 0;
unsigned long nextGifFrameMs = 0;
uint16_t gifLineBuf[Z1_IN_W];

char moodPlaylist[MAX_MOOD_MEDIA][64];
uint8_t moodPlaylistCount = 0;
uint8_t moodPlaylistIdx = 0;
unsigned long lastSlideSwitchMs = 0;

char pathFallbackCold[64]  = "";
char pathFallbackComfy[64] = "";
char pathFallbackHot[64]   = "";
char pathAny[64]           = "";

// --- สถานะอัปโหลดไฟล์ GIF ผ่าน HTTP ---
File uploadFile;
char uploadTargetPath[64] = "";
bool uploadActive = false;
bool uploadOk = false;
size_t uploadBytes = 0;
uint8_t uploadHdr[6];
uint8_t uploadHdrLen = 0;

// บัฟเฟอร์คำสั่ง Serial
char serialBuf[220];
uint16_t serialIdx = 0;

// --- บัฟเฟอร์เก็บข้อมูลค้างคืนลง SD Card ---
double offlineTempSum = 0.0;
double offlineHumSum = 0.0;
uint32_t offlineSampleCount = 0;
int64_t offlineBucketHour = -1;
uint32_t pendingOfflineCount = 0;
uint8_t wifiFailStreak = 0;
bool pcOfflineDetected = false;
unsigned long lastOfflineProbeMs = 0;
bool ntpStarted = false;
bool mdnsStarted = false;

// --- สี UI ---
static const uint32_t COL_BG       = 0x0F172A;
static const uint32_t COL_CARD     = 0x1E293B;
static const uint32_t COL_BORDER   = 0x475569;
static const uint32_t COL_TEXT     = 0xF8FAFC;
static const uint32_t COL_MUTED    = 0xE2E8F0;
static const uint32_t COL_SUBTLE   = 0x94A3B8;
static const uint32_t COL_BLUE     = 0x38BDF8;
static const uint32_t COL_EMERALD  = 0x34D399;
static const uint32_t COL_AMBER    = 0xFBBF24;
static const uint32_t COL_ERR_TEXT = 0xFCA5A5;

uint8_t clampBrightness(int pct) {
  if (pct < 1) return 1;
  if (pct > 100) return 100;
  return static_cast<uint8_t>(pct);
}

uint8_t pctToPwm(uint8_t pct) {
  if (pct == 0) return 0;
  uint8_t clamped = clampBrightness(pct);
  return static_cast<uint8_t>(8 + ((static_cast<uint16_t>(clamped - 1) * 247) / 99));
}

long toTenths(float v) {
  return isnan(v) ? LONG_MIN : lroundf(v * 10.0f);
}

bool isPcConnected() {
  return isLoggingMode || isWifiLinked;
}

const char* modeToStr(DisplayMode m) {
  switch (m) {
    case DisplayMode::BL_OFF: return "backlight_off";
    case DisplayMode::SLEEP:  return "sleep";
    default:                  return "on";
  }
}

const char* moodToStr(TempMood m) {
  switch (m) {
    case TempMood::COLD:  return "cold";
    case TempMood::HOT:   return "hot";
    case TempMood::COMFY: return "comfy";
    default:              return "none";
  }
}

bool endsWithIgnoreCase(const char* str, const char* suffix) {
  size_t slen = strlen(str);
  size_t suflen = strlen(suffix);
  if (slen < suflen) return false;
  for (size_t i = 0; i < suflen; i++) {
    if (tolower(static_cast<unsigned char>(str[slen - suflen + i])) !=
        tolower(static_cast<unsigned char>(suffix[i]))) {
      return false;
    }
  }
  return true;
}

bool isJpgExt(const char* str) {
  return endsWithIgnoreCase(str, ".jpg") || endsWithIgnoreCase(str, ".jpeg");
}

bool isMediaExt(const char* str) {
  return endsWithIgnoreCase(str, ".gif") || isJpgExt(str);
}

bool sanitizeMediaPath(const char* raw, char* out, size_t outSize) {
  if (!raw || raw[0] == '\0' || strstr(raw, "..") != nullptr) return false;
  char tmp[64];
  if (raw[0] == '/') {
    snprintf(tmp, sizeof(tmp), "%s", raw);
  } else {
    snprintf(tmp, sizeof(tmp), "/%s", raw);
  }
  if (!isMediaExt(tmp)) return false;
  snprintf(out, outSize, "%s", tmp);
  return true;
}

bool sanitizeGifPath(const char* raw, char* out, size_t outSize) {
  return sanitizeMediaPath(raw, out, outSize);
}

bool sanitizeUploadBasename(const char* raw, char* out, size_t outSize) {
  if (!raw || raw[0] == '\0') return false;
  size_t j = 0;
  for (size_t i = 0; raw[i] != '\0' && j + 1 < outSize; i++) {
    char c = raw[i];
    if (isalnum(static_cast<unsigned char>(c)) || c == '_' || c == '-' || c == '.') {
      out[j++] = c;
    } else {
      out[j++] = '_';
    }
  }
  out[j] = '\0';
  if (j < 5 || !isMediaExt(out)) return false;
  return true;
}

// ============================================================
// ส่วนจัดการ SD Card + AnimatedGIF Callback
// ============================================================
void* gifOpenFile(const char* fname, int32_t* pSize) {
  gifFile = SD.open(fname, FILE_READ);
  if (gifFile) {
    *pSize = gifFile.size();
    return static_cast<void*>(&gifFile);
  }
  return nullptr;
}

void gifCloseFile(void* pHandle) {
  File* f = static_cast<File*>(pHandle);
  if (f && *f) {
    f->close();
  }
}

int32_t gifReadFile(GIFFILE* pFile, uint8_t* pBuf, int32_t iLen) {
  File* f = static_cast<File*>(pFile->fHandle);
  if (!f || !*f) return 0;
  int32_t bytesToRead = iLen;
  // ป้องกัน ESP32 SD.h seek(0) ค้างเมื่ออ่านจนถึงไบต์สุดท้ายของไฟล์
  if ((pFile->iSize - pFile->iPos) < bytesToRead) {
    bytesToRead = pFile->iSize - pFile->iPos - 1;
  }
  if (bytesToRead <= 0) return 0;
  int32_t bytesRead = f->read(pBuf, bytesToRead);
  pFile->iPos = f->position();
  return bytesRead;
}

int32_t gifSeekFile(GIFFILE* pFile, int32_t iPosition) {
  File* f = static_cast<File*>(pFile->fHandle);
  if (!f || !*f) return 0;
  f->seek(iPosition);
  pFile->iPos = f->position();
  return pFile->iPos;
}

void GIFDraw(GIFDRAW* pDraw) {
  if (displayMode != DisplayMode::ON || uploadActive) return;

  int y = gifOffsetY + pDraw->iY + pDraw->y;
  if (y < Z1_IN_Y || y >= Z1_IN_Y + Z1_IN_H) return;

  int xStart = gifOffsetX + pDraw->iX;
  int width = pDraw->iWidth;
  if (width <= 0) return;

  int srcSkip = 0;
  if (xStart < Z1_IN_X) {
    srcSkip = Z1_IN_X - xStart;
    xStart = Z1_IN_X;
    width -= srcSkip;
  }
  if (xStart + width > Z1_IN_X + Z1_IN_W) {
    width = (Z1_IN_X + Z1_IN_W) - xStart;
  }
  if (width <= 0 || width > Z1_IN_W) return;

  uint8_t* s = pDraw->pPixels + srcSkip;
  uint16_t* usPalette = pDraw->pPalette;

  if (pDraw->ucDisposalMethod == 2) {
    for (int x = 0; x < width; x++) {
      if (s[x] == pDraw->ucTransparent) s[x] = pDraw->ucBackground;
    }
    pDraw->ucHasTransparency = 0;
  }

  if (pDraw->ucHasTransparency) {
    uint8_t ucTransparent = pDraw->ucTransparent;
    int x = 0;
    while (x < width) {
      while (x < width && s[x] == ucTransparent) {
        x++;
      }
      if (x >= width) break;
      int runStart = x;
      int count = 0;
      while (x < width && s[x] != ucTransparent && count < Z1_IN_W) {
        gifLineBuf[count++] = usPalette[s[x++]];
      }
      if (count > 0) {
        lcd.startWrite();
        lcd.setAddrWindow(xStart + runStart, y, count, 1);
        lcd.writePixels(gifLineBuf, count, true);
        lcd.endWrite();
      }
    }
  } else {
    for (int x = 0; x < width; x++) {
      gifLineBuf[x] = usPalette[s[x]];
    }
    lcd.startWrite();
    lcd.setAddrWindow(xStart, y, width, 1);
    lcd.writePixels(gifLineBuf, width, true);
    lcd.endWrite();
  }
}

void scanSdDirForFallbacks(const char* dirPath) {
  File dir = SD.open(dirPath);
  if (!dir || !dir.isDirectory()) return;

  while (true) {
    File entry = dir.openNextFile();
    if (!entry) break;
    if (!entry.isDirectory()) {
      const char* rawName = entry.name();
      const char* slash = strrchr(rawName, '/');
      const char* base = slash ? slash + 1 : rawName;
      if (base[0] != '.' && endsWithIgnoreCase(base, ".gif")) {
        char fullPath[64];
        if (strcmp(dirPath, "/") == 0) {
          snprintf(fullPath, sizeof(fullPath), "/%s", base);
        } else {
          snprintf(fullPath, sizeof(fullPath), "%s/%s", dirPath, base);
        }
        if (strcasecmp(base, "cold.gif") == 0 && pathFallbackCold[0] == '\0') {
          snprintf(pathFallbackCold, sizeof(pathFallbackCold), "%s", fullPath);
        } else if ((strcasecmp(base, "comfy.gif") == 0 || strcasecmp(base, "normal.gif") == 0) && pathFallbackComfy[0] == '\0') {
          snprintf(pathFallbackComfy, sizeof(pathFallbackComfy), "%s", fullPath);
        } else if (strcasecmp(base, "hot.gif") == 0 && pathFallbackHot[0] == '\0') {
          snprintf(pathFallbackHot, sizeof(pathFallbackHot), "%s", fullPath);
        }
        if (pathAny[0] == '\0') {
          snprintf(pathAny, sizeof(pathAny), "%s", fullPath);
        }
      }
    }
    entry.close();
  }
  dir.close();
}

void scanSdGifFiles() {
  pathFallbackCold[0]  = '\0';
  pathFallbackComfy[0] = '\0';
  pathFallbackHot[0]   = '\0';
  pathAny[0]           = '\0';
  scanSdDirForFallbacks("/");
  scanSdDirForFallbacks("/gifs");
}

const char* getGifPathForMood(TempMood mood) {
  const char* selected = nullptr;
  const char* fallback = nullptr;
  switch (mood) {
    case TempMood::COLD:
      selected = gifPathCold;
      fallback = pathFallbackCold;
      break;
    case TempMood::COMFY:
      selected = gifPathComfy;
      fallback = pathFallbackComfy;
      break;
    case TempMood::HOT:
      selected = gifPathHot;
      fallback = pathFallbackHot;
      break;
    default:
      break;
  }

  if (selected && selected[0] != '\0' && SD.exists(selected)) {
    return selected;
  }
  if (fallback && fallback[0] != '\0' && SD.exists(fallback)) {
    return fallback;
  }
  if (pathFallbackComfy[0] != '\0' && SD.exists(pathFallbackComfy)) {
    return pathFallbackComfy;
  }
  if (pathAny[0] != '\0' && SD.exists(pathAny)) {
    return pathAny;
  }
  return nullptr;
}

TempMood computeMood(float t) {
  if (isnan(t)) return (activeMood == TempMood::NONE) ? TempMood::COMFY : activeMood;

  switch (activeMood) {
    case TempMood::COLD:
      if (t > tempHotMin) return TempMood::HOT;
      if (t >= tempColdMax) return TempMood::COMFY;
      return TempMood::COLD;

    case TempMood::COMFY:
      if (t < (tempColdMax - TEMP_HYST)) return TempMood::COLD;
      if (t > tempHotMin) return TempMood::HOT;
      return TempMood::COMFY;

    case TempMood::HOT:
      if (t < (tempColdMax - TEMP_HYST)) return TempMood::COLD;
      if (t <= (tempHotMin - TEMP_HYST)) return TempMood::COMFY;
      return TempMood::HOT;

    case TempMood::NONE:
    default:
      if (t < tempColdMax) return TempMood::COLD;
      if (t > tempHotMin) return TempMood::HOT;
      return TempMood::COMFY;
  }
}

void drawZone1Fallback(TempMood mood) {
  if (displayMode != DisplayMode::ON) return;
  lcd.fillRect(Z1_IN_X, Z1_IN_Y, Z1_IN_W, Z1_IN_H, COL_CARD);

  const char* label = "COMFY";
  uint32_t accent = COL_EMERALD;
  if (mood == TempMood::COLD) { label = "COLD"; accent = COL_BLUE; }
  else if (mood == TempMood::HOT) { label = "HOT"; accent = COL_AMBER; }

  lcd.setTextDatum(lgfx::middle_center);
  lcd.setTextSize(3);
  lcd.setTextColor(accent, COL_CARD);
  lcd.drawString(label, Z1_X + Z1_W / 2, Z1_Y + Z1_H / 2 - 14);

  lcd.setTextSize(1);
  lcd.setTextColor(COL_MUTED, COL_CARD);
  if (!sdReady) {
    lcd.drawString("No SD Card", Z1_X + Z1_W / 2, Z1_Y + Z1_H / 2 + 22);
  } else {
    lcd.drawString("Upload Media from PC", Z1_X + Z1_W / 2, Z1_Y + Z1_H / 2 + 22);
  }
}

const char* moodFolderPath(TempMood mood) {
  switch (mood) {
    case TempMood::COLD: return "/cold";
    case TempMood::HOT:  return "/hot";
    default:             return "/comfy";
  }
}

bool useFolderForMood(TempMood mood) {
  switch (mood) {
    case TempMood::COLD: return coldUseFolder;
    case TempMood::HOT:  return hotUseFolder;
    default:             return comfyUseFolder;
  }
}

void loadMoodPlaylist(TempMood mood) {
  moodPlaylistCount = 0;
  moodPlaylistIdx = 0;
  if (!sdReady) return;

  const char* dirPath = moodFolderPath(mood);
  File dir = SD.open(dirPath);
  if (!dir || !dir.isDirectory()) {
    if (dir) dir.close();
    return;
  }

  while (moodPlaylistCount < MAX_MOOD_MEDIA) {
    File entry = dir.openNextFile();
    if (!entry) break;
    if (!entry.isDirectory()) {
      const char* rawName = entry.name();
      const char* slash = strrchr(rawName, '/');
      const char* base = slash ? slash + 1 : rawName;
      if (base[0] != '.' && base[0] != '_' && isMediaExt(base)) {
        snprintf(moodPlaylist[moodPlaylistCount], sizeof(moodPlaylist[0]), "%s/%s", dirPath, base);
        moodPlaylistCount++;
      }
    }
    entry.close();
  }
  dir.close();

  // Sort alphabetically for deterministic playlist order
  for (uint8_t i = 0; i + 1 < moodPlaylistCount; i++) {
    for (uint8_t j = i + 1; j < moodPlaylistCount; j++) {
      if (strcmp(moodPlaylist[i], moodPlaylist[j]) > 0) {
        char tmp[64];
        memcpy(tmp, moodPlaylist[i], sizeof(tmp));
        memcpy(moodPlaylist[i], moodPlaylist[j], sizeof(tmp));
        memcpy(moodPlaylist[j], tmp, sizeof(tmp));
      }
    }
  }
}

bool playMediaFile(const char* path, TempMood mood) {
  if (gifOpen) {
    gif.close();
    gifOpen = false;
  }
  activeMediaIsJpg = false;

  if (displayMode != DisplayMode::ON) {
    return false;
  }

  lcd.fillRect(Z1_IN_X, Z1_IN_Y, Z1_IN_W, Z1_IN_H, COL_CARD);

  if (!path || !sdReady || uploadActive) {
    drawZone1Fallback(mood);
    return false;
  }

  if (isJpgExt(path)) {
    File f = SD.open(path, FILE_READ);
    if (!f) {
      drawZone1Fallback(mood);
      return false;
    }
    size_t sz = f.size();
    if (sz < 16 || sz > 131072) {
      f.close();
      drawZone1Fallback(mood);
      return false;
    }
    uint8_t* jpgBuf = static_cast<uint8_t*>(malloc(sz));
    if (!jpgBuf) {
      f.close();
      drawZone1Fallback(mood);
      return false;
    }
    size_t totalRead = 0;
    while (totalRead < sz) {
      size_t toRead = sz - totalRead;
      if (toRead > 2048) toRead = 2048;
      int n = f.read(jpgBuf + totalRead, toRead);
      if (n <= 0) break;
      totalRead += static_cast<size_t>(n);
    }
    f.close();

    bool ok = false;
    if (totalRead > 16) {
      ok = lcd.drawJpg(
        jpgBuf, totalRead,
        Z1_IN_X, Z1_IN_Y,
        Z1_IN_W, Z1_IN_H,
        0, 0, 1.0f, 1.0f, lgfx::datum_t::middle_center
      );
    }
    free(jpgBuf);

    if (ok) {
      activeMediaIsJpg = true;
      return true;
    }
    drawZone1Fallback(mood);
    return false;
  }

  if (gif.open(path, gifOpenFile, gifCloseFile, gifReadFile, gifSeekFile, GIFDraw)) {
    gifW = gif.getCanvasWidth();
    gifH = gif.getCanvasHeight();
    gifOffsetX = Z1_IN_X + (Z1_IN_W - gifW) / 2;
    gifOffsetY = Z1_IN_Y + (Z1_IN_H - gifH) / 2;
    gifOpen = true;
    nextGifFrameMs = 0;
    return true;
  }

  drawZone1Fallback(mood);
  return false;
}

void openGifForMood(TempMood mood) {
  if (gifOpen) {
    gif.close();
    gifOpen = false;
  }
  activeMediaIsJpg = false;
  moodPlaylistCount = 0;
  moodPlaylistIdx = 0;
  activeMood = mood;

  if (displayMode != DisplayMode::ON) {
    return;
  }

  if (!sdReady || uploadActive) {
    drawZone1Fallback(mood);
    return;
  }

  if (useFolderForMood(mood)) {
    loadMoodPlaylist(mood);
    if (moodPlaylistCount > 0) {
      moodPlaylistIdx = (slideShuffle && moodPlaylistCount > 1)
                          ? static_cast<uint8_t>(esp_random() % moodPlaylistCount)
                          : 0;
      lastSlideSwitchMs = millis();
      playMediaFile(moodPlaylist[moodPlaylistIdx], mood);
      return;
    }
  }

  const char* path = getGifPathForMood(mood);
  playMediaFile(path, mood);
}

bool pauseGifForSd() {
  if (!gifOpen) return false;
  gif.close();
  gifOpen = false;
  return true;
}

void resumeGifAfterSd(bool wasOpen) {
  if (wasOpen && displayMode == DisplayMode::ON && !uploadActive) {
    openGifForMood(activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
  }
}

// ============================================================
// ส่วนวาดหน้าจอ 3 โซน (ภาษาไทย + สัญลักษณ์องศา + Dirty Redraw)
// ============================================================
void drawStaticLayout() {
  if (displayMode != DisplayMode::ON) return;
  lcd.fillScreen(COL_BG);

  lcd.fillRoundRect(Z1_X, Z1_Y, Z1_W, Z1_H, 10, COL_CARD);
  lcd.drawRoundRect(Z1_X, Z1_Y, Z1_W, Z1_H, 10, COL_BORDER);

  lcd.fillRoundRect(Z2_X, Z2_Y, Z2_W, Z2_H, 10, COL_CARD);
  lcd.drawRoundRect(Z2_X, Z2_Y, Z2_W, Z2_H, 10, COL_BORDER);

  lcd.fillRoundRect(Z3_X, Z3_Y, Z3_W, Z3_H, 10, COL_CARD);
  lcd.drawRoundRect(Z3_X, Z3_Y, Z3_W, Z3_H, 10, COL_BORDER);
}

void drawRightCardTemp(LovyanGFX& g, int ox, int oy) {
  g.fillRoundRect(ox, oy, Z2_W, Z2_H, 10, COL_CARD);
  g.drawRoundRect(ox, oy, Z2_W, Z2_H, 10, sensorError ? COL_ERR_TEXT : COL_BORDER);
  g.fillRoundRect(ox + 8, oy + 9, 4, 15, 2, COL_BLUE);

  drawThaiBitmap(g, ox + 16, oy + 7, THAI_LABEL_TEMP, COL_MUTED, COL_CARD);

  char valBuf[16];
  if (sensorError) {
    snprintf(valBuf, sizeof(valBuf), "ERR");
  } else if (hasValidReading && !isnan(currentT)) {
    snprintf(valBuf, sizeof(valBuf), "%.1f", currentT);
  } else {
    snprintf(valBuf, sizeof(valBuf), "--.-");
  }

  g.setTextDatum(lgfx::middle_center);
  g.setTextSize(3);
  g.setTextColor(sensorError ? COL_ERR_TEXT : COL_TEXT, COL_CARD);
  g.drawString(valBuf, ox + 48, oy + 56);

  g.drawCircle(ox + 95, oy + 44, 2, COL_BLUE);
  g.setTextSize(2);
  g.setTextColor(COL_BLUE, COL_CARD);
  g.drawString("C", ox + 106, oy + 51);

  char mmBuf[24];
  if (hasValidReading && !isnan(minT) && !isnan(maxT)) {
    snprintf(mmBuf, sizeof(mmBuf), "%.1f - %.1f", minT, maxT);
  } else {
    snprintf(mmBuf, sizeof(mmBuf), "--.- / --.-");
  }
  g.setTextDatum(lgfx::middle_center);
  g.setTextSize(1);
  g.setTextColor(COL_SUBTLE, COL_CARD);
  g.drawString(mmBuf, ox + Z2_W / 2, oy + 92);
}

void drawRightCardHumid(LovyanGFX& g, int ox, int oy) {
  g.fillRoundRect(ox, oy, Z3_W, Z3_H, 10, COL_CARD);
  g.drawRoundRect(ox, oy, Z3_W, Z3_H, 10, sensorError ? COL_ERR_TEXT : COL_BORDER);
  g.fillRoundRect(ox + 8, oy + 9, 4, 15, 2, COL_EMERALD);

  drawThaiBitmap(g, ox + 16, oy + 7, THAI_LABEL_HUMID, COL_MUTED, COL_CARD);

  char valBuf[16];
  if (sensorError) {
    snprintf(valBuf, sizeof(valBuf), "ERR");
  } else if (hasValidReading && !isnan(currentH)) {
    snprintf(valBuf, sizeof(valBuf), "%.1f", currentH);
  } else {
    snprintf(valBuf, sizeof(valBuf), "--.-");
  }

  g.setTextDatum(lgfx::middle_center);
  g.setTextSize(3);
  g.setTextColor(sensorError ? COL_ERR_TEXT : COL_TEXT, COL_CARD);
  g.drawString(valBuf, ox + 50, oy + 56);

  g.setTextSize(2);
  g.setTextColor(COL_EMERALD, COL_CARD);
  g.drawString("%", ox + 104, oy + 51);

  char mmBuf[24];
  if (hasValidReading && !isnan(minH) && !isnan(maxH)) {
    snprintf(mmBuf, sizeof(mmBuf), "%.1f - %.1f", minH, maxH);
  } else {
    snprintf(mmBuf, sizeof(mmBuf), "--.- / --.-");
  }
  g.setTextDatum(lgfx::middle_left);
  g.setTextSize(1);
  g.setTextColor(COL_SUBTLE, COL_CARD);
  g.drawString(mmBuf, ox + 10, oy + 92);

  // แสดงข้อความ "pc" เล็กๆ มุมขวาล่างเมื่อเชื่อมต่อกับคอม (USB หรือ WiFi)
  if (isPcConnected()) {
    g.setTextDatum(lgfx::middle_right);
    g.setTextSize(1);
    g.setTextColor(COL_SUBTLE, COL_CARD);
    g.drawString("pc", ox + Z3_W - 10, oy + 92);
  }
}

void redrawRightCards(bool force = false) {
  if (displayMode != DisplayMode::ON) return;

  long t10    = toTenths(currentT);
  long minT10 = toTenths(minT);
  long maxT10 = toTenths(maxT);
  long h10    = toTenths(currentH);
  long minH10 = toTenths(minH);
  long maxH10 = toTenths(maxH);
  int errFlag = sensorError ? 1 : 0;
  int pcFlag  = isPcConnected() ? 1 : 0;
  int valFlag = hasValidReading ? 1 : 0;

  bool tempDirty = force || (t10 != lastT10) || (minT10 != lastMinT10) ||
                   (maxT10 != lastMaxT10) || (errFlag != lastErrFlag) || (valFlag != lastValidFlag);
  bool humDirty  = force || (h10 != lastH10) || (minH10 != lastMinH10) ||
                   (maxH10 != lastMaxH10) || (errFlag != lastErrFlag) || (valFlag != lastValidFlag) ||
                   (pcFlag != lastPcFlag);

  if (tempDirty) {
    if (rightCardReady) {
      rightCard.fillScreen(COL_BG);
      drawRightCardTemp(rightCard, 0, 0);
      rightCard.pushSprite(Z2_X, Z2_Y);
    } else {
      drawRightCardTemp(lcd, Z2_X, Z2_Y);
    }
    lastT10 = t10;
    lastMinT10 = minT10;
    lastMaxT10 = maxT10;
  }

  if (humDirty) {
    if (rightCardReady) {
      rightCard.fillScreen(COL_BG);
      drawRightCardHumid(rightCard, 0, 0);
      rightCard.pushSprite(Z3_X, Z3_Y);
    } else {
      drawRightCardHumid(lcd, Z3_X, Z3_Y);
    }
    lastH10 = h10;
    lastMinH10 = minH10;
    lastMaxH10 = maxH10;
    lastPcFlag = pcFlag;
  }

  lastErrFlag = errFlag;
  lastValidFlag = valFlag;
}

void redrawAll() {
  if (displayMode != DisplayMode::ON) return;
  drawStaticLayout();
  redrawRightCards(true);
  openGifForMood(activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
}

// --- ควบคุมพลังงานและความสว่างหน้าจอ ---
void setDisplayOn() {
  bool wasOff = (displayMode != DisplayMode::ON);
  if (displayMode == DisplayMode::SLEEP) {
    lcd.wakeup();
    delay(120);
  }
  displayMode = DisplayMode::ON;
  lcd.setBrightness(pctToPwm(brightnessPct));
  if (wasOff) {
    redrawAll();
  }
}

void setBacklightOff() {
  if (displayMode == DisplayMode::SLEEP) {
    lcd.wakeup();
    delay(50);
  }
  if (gifOpen) {
    gif.close();
    gifOpen = false;
  }
  displayMode = DisplayMode::BL_OFF;
  lcd.setBrightness(0);
}

void setDisplaySleep() {
  if (gifOpen) {
    gif.close();
    gifOpen = false;
  }
  displayMode = DisplayMode::SLEEP;
  lcd.setBrightness(0);
  lcd.sleep();
}

void setBrightnessPercent(uint8_t pct) {
  uint8_t clamped = clampBrightness(pct);
  if (clamped != brightnessPct) {
    brightnessPct = clamped;
    prefs.putUChar("bright", brightnessPct);
  }
  if (displayMode == DisplayMode::ON) {
    lcd.setBrightness(pctToPwm(brightnessPct));
  }
}

void applyThresholds(float coldMax, float hotMin) {
  if (isnan(coldMax) || isnan(hotMin)) return;
  if (hotMin < coldMax + 0.5f) {
    hotMin = coldMax + 0.5f;
  }
  bool changed = (fabsf(coldMax - tempColdMax) > 0.05f) || (fabsf(hotMin - tempHotMin) > 0.05f);
  if (changed) {
    tempColdMax = coldMax;
    tempHotMin = hotMin;
    prefs.putFloat("cold_max", tempColdMax);
    prefs.putFloat("hot_min", tempHotMin);
    if (hasValidReading && !isnan(currentT)) {
      TempMood newMood = computeMood(currentT);
      if (newMood != activeMood) {
        openGifForMood(newMood);
      }
    }
  }
}

void applyMediaSelections(
  const char* coldP, const char* comfyP, const char* hotP,
  bool hasColdFld, bool coldFld,
  bool hasComfyFld, bool comfyFld,
  bool hasHotFld, bool hotFld
) {
  bool reloadActive = false;
  TempMood effMood = (activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
  char clean[64];

  if (coldP && sanitizeGifPath(coldP, clean, sizeof(clean)) && strcmp(clean, gifPathCold) != 0) {
    snprintf(gifPathCold, sizeof(gifPathCold), "%s", clean);
    prefs.putString("cold_gif", gifPathCold);
    if (effMood == TempMood::COLD) reloadActive = true;
  }
  if (comfyP && sanitizeGifPath(comfyP, clean, sizeof(clean)) && strcmp(clean, gifPathComfy) != 0) {
    snprintf(gifPathComfy, sizeof(gifPathComfy), "%s", clean);
    prefs.putString("comfy_gif", gifPathComfy);
    if (effMood == TempMood::COMFY) reloadActive = true;
  }
  if (hotP && sanitizeGifPath(hotP, clean, sizeof(clean)) && strcmp(clean, gifPathHot) != 0) {
    snprintf(gifPathHot, sizeof(gifPathHot), "%s", clean);
    prefs.putString("hot_gif", gifPathHot);
    if (effMood == TempMood::HOT) reloadActive = true;
  }

  if (hasColdFld && coldFld != coldUseFolder) {
    coldUseFolder = coldFld;
    prefs.putBool("cold_fld", coldUseFolder);
    if (effMood == TempMood::COLD) reloadActive = true;
  }
  if (hasComfyFld && comfyFld != comfyUseFolder) {
    comfyUseFolder = comfyFld;
    prefs.putBool("comfy_fld", comfyUseFolder);
    if (effMood == TempMood::COMFY) reloadActive = true;
  }
  if (hasHotFld && hotFld != hotUseFolder) {
    hotUseFolder = hotFld;
    prefs.putBool("hot_fld", hotUseFolder);
    if (effMood == TempMood::HOT) reloadActive = true;
  }

  if (reloadActive) {
    openGifForMood(effMood);
  }
}

void applyGifSlots(const char* coldP, const char* comfyP, const char* hotP) {
  applyMediaSelections(coldP, comfyP, hotP, false, false, false, false, false, false);
}

// ============================================================
// ซิงค์เวลา (NTP + PC Fallback) & คิวบันทึกค้างคืนบน SD Card
// ============================================================
bool isClockValid() {
  return static_cast<int64_t>(time(nullptr)) >= MIN_VALID_EPOCH;
}

void startNtpIfNeeded() {
  if (!ntpStarted && WiFi.status() == WL_CONNECTED) {
    configTime(7 * 3600, 0, "pool.ntp.org", "time.google.com", "time.nist.gov");
    ntpStarted = true;
  }
}

void startMdnsIfNeeded() {
  if (!mdnsStarted && WiFi.status() == WL_CONNECTED) {
    if (MDNS.begin("cyd-temp")) {
      MDNS.addService("http", "tcp", 80);
      mdnsStarted = true;
    }
  }
}

void syncSystemClock(int64_t epoch) {
  if (epoch < MIN_VALID_EPOCH) return;
  int64_t now = static_cast<int64_t>(time(nullptr));
  if (!isClockValid() || llabs(epoch - now) > 30) {
    struct timeval tv = { static_cast<time_t>(epoch), 0 };
    settimeofday(&tv, nullptr);
  }
}

uint32_t countOfflineQueueRecords() {
  if (!sdReady || !SD.exists(OFFLINE_QUEUE_PATH)) return 0;
  bool gifWasOpen = pauseGifForSd();
  File f = SD.open(OFFLINE_QUEUE_PATH, FILE_READ);
  uint32_t count = 0;
  if (f) {
    while (f.available()) {
      String line = f.readStringUntil('\n');
      line.trim();
      if (line.length() == 0) continue;
      int c1 = line.indexOf(',');
      if (c1 <= 0) continue;
      int64_t ep = strtoll(line.substring(0, c1).c_str(), nullptr, 10);
      if (ep >= MIN_VALID_EPOCH) count++;
    }
    f.close();
  }
  resumeGifAfterSd(gifWasOpen);
  return count;
}

bool appendOfflineRecordToSd(int64_t hourEpoch, float avgT, float avgH) {
  if (!sdReady || uploadActive || pendingOfflineCount >= MAX_OFFLINE_QUEUE_RECORDS) return false;
  bool gifWasOpen = pauseGifForSd();
  bool ok = false;
  File f = SD.open(OFFLINE_QUEUE_PATH, FILE_APPEND);
  if (f) {
    char line[48];
    int n = snprintf(line, sizeof(line), "%lld,%.2f,%.2f\n",
                     static_cast<long long>(hourEpoch), avgT, avgH);
    if (n > 0) {
      size_t written = f.write(reinterpret_cast<const uint8_t*>(line), static_cast<size_t>(n));
      f.flush();
      ok = (written == static_cast<size_t>(n));
      if (ok) pendingOfflineCount++;
    }
    f.close();
  }
  resumeGifAfterSd(gifWasOpen);
  return ok;
}

void flushCompletedOfflineBucketIfNeeded(int64_t curHour) {
  if (offlineBucketHour >= 0 && curHour > offlineBucketHour) {
    if (offlineSampleCount > 0 && (curHour - offlineBucketHour) <= 24) {
      float avgT = static_cast<float>(offlineTempSum / static_cast<double>(offlineSampleCount));
      float avgH = static_cast<float>(offlineHumSum / static_cast<double>(offlineSampleCount));
      appendOfflineRecordToSd((offlineBucketHour + 1) * 3600, avgT, avgH);
    }
    offlineTempSum = 0.0;
    offlineHumSum = 0.0;
    offlineSampleCount = 0;
    offlineBucketHour = curHour;
  }
}

void accumulateOfflineSample(float t, float h) {
  if (!isClockValid()) return;
  int64_t curHour = static_cast<int64_t>(time(nullptr)) / 3600;
  if (offlineBucketHour < 0) {
    offlineBucketHour = curHour;
  } else {
    flushCompletedOfflineBucketIfNeeded(curHour);
  }
  offlineTempSum += static_cast<double>(t);
  offlineHumSum += static_cast<double>(h);
  offlineSampleCount++;
}

bool hasPendingOfflineSync() {
  return pendingOfflineCount > 0 || (pcOfflineDetected && offlineSampleCount > 0);
}

// ============================================================
// JSON Parsing & HTTP Server Endpoints (Port 80)
// ============================================================
bool extractJsonString(const String& body, const char* key, char* out, size_t outSize) {
  String pat = String("\"") + key + "\"";
  int kpos = body.indexOf(pat);
  if (kpos < 0) return false;
  int colon = body.indexOf(':', kpos + pat.length());
  if (colon < 0) return false;
  int i = colon + 1;
  while (i < static_cast<int>(body.length()) && (body[i] == ' ' || body[i] == '\t')) i++;
  if (i >= static_cast<int>(body.length()) || body[i] != '"') return false;
  i++;
  int endq = body.indexOf('"', i);
  if (endq < 0) return false;
  String val = body.substring(i, endq);
  snprintf(out, outSize, "%s", val.c_str());
  return true;
}

bool extractJsonFloat(const String& body, const char* key, float* out) {
  String pat = String("\"") + key + "\"";
  int kpos = body.indexOf(pat);
  if (kpos < 0) return false;
  int colon = body.indexOf(':', kpos + pat.length());
  if (colon < 0) return false;
  int i = colon + 1;
  while (i < static_cast<int>(body.length()) && (body[i] == ' ' || body[i] == '\t')) i++;
  if (i >= static_cast<int>(body.length())) return false;
  if (body[i] == 'n' || body[i] == '"') return false;
  *out = body.substring(i).toFloat();
  return true;
}

bool extractJsonInt64(const String& body, const char* key, int64_t* out) {
  String pat = String("\"") + key + "\"";
  int kpos = body.indexOf(pat);
  if (kpos < 0) return false;
  int colon = body.indexOf(':', kpos + pat.length());
  if (colon < 0) return false;
  int i = colon + 1;
  while (i < static_cast<int>(body.length()) && (body[i] == ' ' || body[i] == '\t')) i++;
  if (i >= static_cast<int>(body.length())) return false;
  if (!isdigit(static_cast<unsigned char>(body[i])) && body[i] != '-') return false;
  *out = strtoll(body.c_str() + i, nullptr, 10);
  return true;
}

bool extractJsonBool(const String& body, const char* key, bool* out) {
  String pat = String("\"") + key + "\"";
  int kpos = body.indexOf(pat);
  if (kpos < 0) return false;
  int colon = body.indexOf(':', kpos + pat.length());
  if (colon < 0) return false;
  int i = colon + 1;
  while (i < static_cast<int>(body.length()) && (body[i] == ' ' || body[i] == '\t')) i++;
  if (body.startsWith("true", i)) { *out = true; return true; }
  if (body.startsWith("false", i)) { *out = false; return true; }
  return false;
}

void applySlideshowSettings(uint16_t sec, bool shuffle) {
  if (sec < 3) sec = 3;
  if (sec > 120) sec = 120;
  if (sec != slideIntervalSec) {
    slideIntervalSec = sec;
    prefs.putUShort("slide_sec", slideIntervalSec);
  }
  if (shuffle != slideShuffle) {
    slideShuffle = shuffle;
    prefs.putBool("slide_shuf", slideShuffle);
  }
}

void applyScheduleSettings(bool en, uint16_t sleepM, uint16_t wakeM) {
  if (sleepM >= 1440) sleepM = 0;
  if (wakeM >= 1440) wakeM = 540;
  bool changed = (en != scheduleEnabled) || (sleepM != scheduleSleepMin) || (wakeM != scheduleWakeMin);
  if (changed) {
    scheduleEnabled = en;
    scheduleSleepMin = sleepM;
    scheduleWakeMin = wakeM;
    prefs.putBool("sched_en", scheduleEnabled);
    prefs.putUShort("sched_off_m", scheduleSleepMin);
    prefs.putUShort("sched_on_m", scheduleWakeMin);
    lastScheduleState = -1;
    lastScheduleCheckMs = 0;
  }
}

void checkDisplaySchedule() {
  if (!scheduleEnabled || !isClockValid()) return;
  unsigned long nowMs = millis();
  if (lastScheduleState != -1 && (nowMs - lastScheduleCheckMs < 15000)) return;
  lastScheduleCheckMs = nowMs;

  int64_t localSec = static_cast<int64_t>(time(nullptr)) + 7 * 3600;
  uint16_t nowMin = static_cast<uint16_t>((localSec / 60) % 1440);

  bool inSleep = false;
  if (scheduleSleepMin < scheduleWakeMin) {
    inSleep = (nowMin >= scheduleSleepMin && nowMin < scheduleWakeMin);
  } else if (scheduleSleepMin > scheduleWakeMin) {
    inSleep = (nowMin >= scheduleSleepMin || nowMin < scheduleWakeMin);
  }

  int8_t curState = inSleep ? 1 : 0;
  if (lastScheduleState == -1) {
    lastScheduleState = curState;
    if (inSleep && displayMode != DisplayMode::SLEEP) {
      setDisplaySleep();
    }
  } else if (curState != lastScheduleState) {
    lastScheduleState = curState;
    if (inSleep) {
      setDisplaySleep();
    } else {
      setDisplayOn();
    }
  }
}

void applyConfigJson(const String& body, bool allowModeChange = true) {
  char strBuf[96];
  float f1 = NAN, f2 = NAN;
  int64_t srvTime = 0;

  if (extractJsonInt64(body, "server_time", &srvTime)) {
    syncSystemClock(srvTime);
  }
  if (extractJsonFloat(body, "brightness", &f1)) {
    setBrightnessPercent(clampBrightness(static_cast<int>(lroundf(f1))));
  }
  if (allowModeChange && extractJsonString(body, "mode", strBuf, sizeof(strBuf))) {
    if (strcmp(strBuf, "on") == 0) setDisplayOn();
    else if (strcmp(strBuf, "backlight_off") == 0) setBacklightOff();
    else if (strcmp(strBuf, "sleep") == 0) setDisplaySleep();
  }
  float newCold = tempColdMax;
  float newHot = tempHotMin;
  bool hasThr = false;
  if (extractJsonFloat(body, "cold_max", &f1)) { newCold = f1; hasThr = true; }
  if (extractJsonFloat(body, "hot_min", &f2)) { newHot = f2; hasThr = true; }
  if (hasThr) {
    applyThresholds(newCold, newHot);
  }

  char coldBuf[64] = "";
  char comfyBuf[64] = "";
  char hotBuf[64] = "";
  bool hasCold = extractJsonString(body, "cold_gif", coldBuf, sizeof(coldBuf));
  bool hasComfy = extractJsonString(body, "comfy_gif", comfyBuf, sizeof(comfyBuf));
  bool hasHot = extractJsonString(body, "hot_gif", hotBuf, sizeof(hotBuf));
  bool coldFld = coldUseFolder;
  bool comfyFld = comfyUseFolder;
  bool hotFld = hotUseFolder;
  bool hasColdFld = extractJsonBool(body, "cold_use_folder", &coldFld);
  bool hasComfyFld = extractJsonBool(body, "comfy_use_folder", &comfyFld);
  bool hasHotFld = extractJsonBool(body, "hot_use_folder", &hotFld);
  if (hasCold || hasComfy || hasHot || hasColdFld || hasComfyFld || hasHotFld) {
    applyMediaSelections(
      hasCold ? coldBuf : nullptr,
      hasComfy ? comfyBuf : nullptr,
      hasHot ? hotBuf : nullptr,
      hasColdFld, coldFld,
      hasComfyFld, comfyFld,
      hasHotFld, hotFld
    );
  }

  uint16_t newSec = slideIntervalSec;
  bool newShuf = slideShuffle;
  bool hasSlide = false;
  int64_t sec64 = 0;
  bool bVal = false;
  if (extractJsonInt64(body, "slide_sec", &sec64)) {
    newSec = static_cast<uint16_t>(sec64 < 3 ? 3 : (sec64 > 120 ? 120 : sec64));
    hasSlide = true;
  }
  if (extractJsonBool(body, "slide_shuffle", &bVal)) {
    newShuf = bVal;
    hasSlide = true;
  }
  if (hasSlide) {
    applySlideshowSettings(newSec, newShuf);
  }

  bool newSchedEn = scheduleEnabled;
  uint16_t newSleepM = scheduleSleepMin;
  uint16_t newWakeM = scheduleWakeMin;
  bool hasSched = false;
  if (extractJsonBool(body, "schedule_enabled", &bVal)) {
    newSchedEn = bVal;
    hasSched = true;
  }
  if (extractJsonInt64(body, "sleep_min", &sec64)) {
    if (sec64 >= 0 && sec64 < 1440) {
      newSleepM = static_cast<uint16_t>(sec64);
      hasSched = true;
    }
  }
  if (extractJsonInt64(body, "wake_min", &sec64)) {
    if (sec64 >= 0 && sec64 < 1440) {
      newWakeM = static_cast<uint16_t>(sec64);
      hasSched = true;
    }
  }
  if (hasSched) {
    applyScheduleSettings(newSchedEn, newSleepM, newWakeM);
  }

  if (extractJsonString(body, "pc_url", strBuf, sizeof(strBuf))) {
    if (strncmp(strBuf, "http://", 7) == 0 && strcmp(strBuf, pcUrl) != 0) {
      snprintf(pcUrl, sizeof(pcUrl), "%s", strBuf);
      prefs.putString("pc_url", pcUrl);
    }
  }
}

String buildStatusJson() {
  String ipStr = (WiFi.status() == WL_CONNECTED) ? WiFi.localIP().toString() : "";
  long rssi = (WiFi.status() == WL_CONNECTED) ? WiFi.RSSI() : 0;
  char buf[1152];
  char tBuf[16], hBuf[16];
  char minTBuf[16], maxTBuf[16], minHBuf[16], maxHBuf[16];
  if (hasValidReading && !sensorError && !isnan(currentT)) snprintf(tBuf, sizeof(tBuf), "%.1f", currentT);
  else snprintf(tBuf, sizeof(tBuf), "null");
  if (hasValidReading && !sensorError && !isnan(currentH)) snprintf(hBuf, sizeof(hBuf), "%.1f", currentH);
  else snprintf(hBuf, sizeof(hBuf), "null");

  if (hasValidReading && !isnan(minT)) snprintf(minTBuf, sizeof(minTBuf), "%.1f", minT);
  else snprintf(minTBuf, sizeof(minTBuf), "null");
  if (hasValidReading && !isnan(maxT)) snprintf(maxTBuf, sizeof(maxTBuf), "%.1f", maxT);
  else snprintf(maxTBuf, sizeof(maxTBuf), "null");
  if (hasValidReading && !isnan(minH)) snprintf(minHBuf, sizeof(minHBuf), "%.1f", minH);
  else snprintf(minHBuf, sizeof(minHBuf), "null");
  if (hasValidReading && !isnan(maxH)) snprintf(maxHBuf, sizeof(maxHBuf), "%.1f", maxH);
  else snprintf(maxHBuf, sizeof(maxHBuf), "null");

  snprintf(buf, sizeof(buf),
    "{\"ip\":\"%s\",\"rssi\":%ld,\"sd_ready\":%s,\"mode\":\"%s\",\"brightness\":%u,"
    "\"cold_max\":%.1f,\"hot_min\":%.1f,\"cold_gif\":\"%s\",\"comfy_gif\":\"%s\",\"hot_gif\":\"%s\","
    "\"cold_use_folder\":%s,\"comfy_use_folder\":%s,\"hot_use_folder\":%s,"
    "\"active_mood\":\"%s\",\"temp\":%s,\"hum\":%s,\"min_t\":%s,\"max_t\":%s,\"min_h\":%s,\"max_h\":%s,"
    "\"pc_connected\":%s,\"sensor_error\":%s,\"has_valid_reading\":%s,"
    "\"clock_valid\":%s,\"pending_offline\":%lu,"
    "\"slide_sec\":%u,\"slide_shuffle\":%s,\"schedule_enabled\":%s,\"sleep_min\":%u,\"wake_min\":%u}",
    ipStr.c_str(), rssi, sdReady ? "true" : "false", modeToStr(displayMode), brightnessPct,
    tempColdMax, tempHotMin, gifPathCold, gifPathComfy, gifPathHot,
    coldUseFolder ? "true" : "false", comfyUseFolder ? "true" : "false", hotUseFolder ? "true" : "false",
    moodToStr(activeMood), tBuf, hBuf, minTBuf, maxTBuf, minHBuf, maxHBuf,
    isPcConnected() ? "true" : "false", sensorError ? "true" : "false", hasValidReading ? "true" : "false",
    isClockValid() ? "true" : "false",
    static_cast<unsigned long>(pendingOfflineCount),
    static_cast<unsigned int>(slideIntervalSec), slideShuffle ? "true" : "false",
    scheduleEnabled ? "true" : "false",
    static_cast<unsigned int>(scheduleSleepMin), static_cast<unsigned int>(scheduleWakeMin));
  return String(buf);
}

void appendGifsJsonFromDir(const char* dirPath, String& json, bool& first) {
  File dir = SD.open(dirPath);
  if (!dir || !dir.isDirectory()) return;

  while (true) {
    File entry = dir.openNextFile();
    if (!entry) break;
    if (!entry.isDirectory()) {
      const char* rawName = entry.name();
      const char* slash = strrchr(rawName, '/');
      const char* base = slash ? slash + 1 : rawName;
      if (base[0] != '.' && base[0] != '_' && isMediaExt(base)) {
        char fullPath[64];
        if (strcmp(dirPath, "/") == 0) snprintf(fullPath, sizeof(fullPath), "/%s", base);
        else snprintf(fullPath, sizeof(fullPath), "%s/%s", dirPath, base);

        if (!first) json += ",";
        first = false;
        json += "{\"path\":\"";
        json += fullPath;
        json += "\",\"size\":";
        json += String(static_cast<unsigned long>(entry.size()));
        json += "}";
      }
    }
    entry.close();
  }
  dir.close();
}

const char* sanitizeUploadFolder(const String& raw) {
  if (raw == "cold") return "/cold";
  if (raw == "comfy") return "/comfy";
  if (raw == "hot") return "/hot";
  return "/gifs";
}

void setupHttpServer() {
  server.on("/api/status", HTTP_GET, []() {
    server.send(200, "application/json", buildStatusJson());
  });

  server.on("/api/gifs", HTTP_GET, []() {
    if (!sdReady) {
      server.send(503, "application/json", "{\"error\":\"SD card not ready\",\"items\":[]}");
      return;
    }
    String json = "[";
    bool first = true;
    appendGifsJsonFromDir("/", json, first);
    appendGifsJsonFromDir("/gifs", json, first);
    appendGifsJsonFromDir("/cold", json, first);
    appendGifsJsonFromDir("/comfy", json, first);
    appendGifsJsonFromDir("/hot", json, first);
    json += "]";
    server.send(200, "application/json", json);
  });

  server.on("/api/config", HTTP_POST, []() {
    if (server.arg("source") != "mobile") {
      lastWifiOkTime = millis();
      if (!isWifiLinked) {
        isWifiLinked = true;
        redrawRightCards();
      }
    }
    if (server.hasArg("plain")) {
      applyConfigJson(server.arg("plain"));
    }
    server.send(200, "application/json", buildStatusJson());
  });

  server.on("/api/minmax/reset", HTTP_POST, []() {
    if (hasValidReading && !sensorError && !isnan(currentT) && !isnan(currentH)) {
      minT = maxT = currentT;
      minH = maxH = currentH;
    } else {
      minT = maxT = NAN;
      minH = maxH = NAN;
    }
    redrawRightCards(true);
    server.send(200, "application/json", buildStatusJson());
  });

  server.on("/api/gif/file", HTTP_GET, []() {
    if (!sdReady || uploadActive) {
      server.send(503, "text/plain", "SD busy");
      return;
    }
    String p = server.arg("path");
    char clean[64];
    if (!sanitizeMediaPath(p.c_str(), clean, sizeof(clean))) {
      server.send(400, "text/plain", "Invalid path");
      return;
    }
    bool gifWasOpen = pauseGifForSd();
    File f = SD.open(clean, FILE_READ);
    if (!f || f.isDirectory()) {
      if (f) f.close();
      resumeGifAfterSd(gifWasOpen);
      server.send(404, "text/plain", "Not found");
      return;
    }
    const char* ct = isJpgExt(clean) ? "image/jpeg" : "image/gif";
    server.streamFile(f, ct);
    f.close();
    resumeGifAfterSd(gifWasOpen);
  });

  server.on("/api/gif/delete", HTTP_POST, []() {
    if (!sdReady) {
      server.send(503, "application/json", "{\"error\":\"SD card not ready\"}");
      return;
    }
    String p = server.arg("path");
    char clean[64];
    if (!sanitizeMediaPath(p.c_str(), clean, sizeof(clean))) {
      server.send(400, "application/json", "{\"error\":\"Invalid media path\"}");
      return;
    }
    if (strchr(clean + 1, '/') == nullptr) {
      server.send(403, "application/json", "{\"error\":\"System default GIF is protected\"}");
      return;
    }
    TempMood effMood = (activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
    const char* activeDir = moodFolderPath(effMood);
    bool inActiveFolder = strncmp(clean, activeDir, strlen(activeDir)) == 0 && clean[strlen(activeDir)] == '/';
    bool wasActive = (useFolderForMood(effMood) && inActiveFolder) ||
                     (effMood == TempMood::COLD && strcmp(clean, gifPathCold) == 0) ||
                     (effMood == TempMood::COMFY && strcmp(clean, gifPathComfy) == 0) ||
                     (effMood == TempMood::HOT && strcmp(clean, gifPathHot) == 0);
    if (wasActive && gifOpen) {
      gif.close();
      gifOpen = false;
    }
    bool ok = SD.remove(clean);
    scanSdGifFiles();
    if (wasActive) {
      openGifForMood(effMood);
    }
    server.send(ok ? 200 : 404, "application/json", ok ? "{\"ok\":true}" : "{\"error\":\"Delete failed\"}");
  });

  server.on("/api/gif/upload", HTTP_POST,
    []() {
      if (uploadOk) {
        String resp = String("{\"ok\":true,\"path\":\"") + uploadTargetPath + "\",\"size\":" + String(static_cast<unsigned long>(uploadBytes)) + "}";
        server.send(200, "application/json", resp);
      } else {
        server.send(400, "application/json", "{\"ok\":false,\"error\":\"Invalid or failed media upload\"}");
      }
    },
    []() {
      HTTPUpload& upload = server.upload();
      if (upload.status == UPLOAD_FILE_START) {
        uploadActive = true;
        uploadOk = false;
        uploadBytes = 0;
        uploadHdrLen = 0;
        uploadTargetPath[0] = '\0';

        if (gifOpen) {
          gif.close();
          gifOpen = false;
        }

        if (!sdReady) return;
        const char* folderDir = sanitizeUploadFolder(server.hasArg("folder") ? server.arg("folder") : String("gifs"));
        if (!SD.exists(folderDir)) {
          SD.mkdir(folderDir);
        }

        String nameArg = server.hasArg("name") ? server.arg("name") : upload.filename;
        char safeBase[48];
        if (!sanitizeUploadBasename(nameArg.c_str(), safeBase, sizeof(safeBase))) {
          return;
        }
        snprintf(uploadTargetPath, sizeof(uploadTargetPath), "%s/%s", folderDir, safeBase);
        SD.remove("/_upload.tmp");
        uploadFile = SD.open("/_upload.tmp", FILE_WRITE);
      } else if (upload.status == UPLOAD_FILE_WRITE) {
        if (uploadFile && upload.currentSize > 0) {
          for (size_t i = 0; i < upload.currentSize && uploadHdrLen < 6; i++) {
            uploadHdr[uploadHdrLen++] = upload.buf[i];
          }
          size_t written = uploadFile.write(upload.buf, upload.currentSize);
          uploadBytes += written;
        }
      } else if (upload.status == UPLOAD_FILE_END) {
        if (uploadFile) {
          uploadFile.close();
        }
        bool isGif = (uploadHdrLen >= 6) && (memcmp(uploadHdr, "GIF8", 4) == 0);
        bool isJpg = (uploadHdrLen >= 3) && (uploadHdr[0] == 0xFF && uploadHdr[1] == 0xD8 && uploadHdr[2] == 0xFF);
        bool extOk = isGif ? endsWithIgnoreCase(uploadTargetPath, ".gif") : isJpgExt(uploadTargetPath);
        if ((isGif || isJpg) && extOk && uploadBytes > 10 && uploadTargetPath[0] != '\0') {
          if (SD.exists(uploadTargetPath)) {
            SD.remove(uploadTargetPath);
          }
          if (SD.rename("/_upload.tmp", uploadTargetPath)) {
            uploadOk = true;
          } else {
            SD.remove("/_upload.tmp");
          }
        } else {
          SD.remove("/_upload.tmp");
        }
        uploadActive = false;
        scanSdGifFiles();
        openGifForMood(activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
      } else if (upload.status == UPLOAD_FILE_ABORTED) {
        if (uploadFile) {
          uploadFile.close();
        }
        SD.remove("/_upload.tmp");
        uploadActive = false;
        uploadOk = false;
        openGifForMood(activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
      }
    }
  );

  server.begin();
}

// ============================================================
// การสื่อสารกับ PC (USB Serial + WiFi HTTP Push)
// ============================================================
void sendToPC(float t, float h) {
  Serial.print("RAW_T:");
  Serial.print(t, 1);
  Serial.print(",RAW_H:");
  Serial.println(h, 1);
}

bool pushToPcViaWifi(float t, float h) {
  if (WiFi.status() != WL_CONNECTED || pcUrl[0] == '\0' || uploadActive) return false;

  HTTPClient http;
  http.setTimeout(800);
  String url = String(pcUrl) + "/api/ingest";
  if (!http.begin(url)) return false;
  http.addHeader("Content-Type", "application/json");

  String ipStr = WiFi.localIP().toString();
  char payload[160];
  snprintf(payload, sizeof(payload),
           "{\"temperature\":%.1f,\"humidity\":%.1f,\"ip\":\"%s\"}",
           t, h, ipStr.c_str());

  int code = http.POST(payload);
  bool ok = false;
  if (code == 200) {
    String resp = http.getString();
    lastWifiOkTime = millis();
    if (!isWifiLinked) {
      isWifiLinked = true;
      redrawRightCards();
    }
    applyConfigJson(resp, false);
    ok = true;
  }
  http.end();
  return ok;
}

bool syncOfflineQueueToPc() {
  if (WiFi.status() != WL_CONNECTED || pcUrl[0] == '\0' || uploadActive) return false;

  if (isClockValid()) {
    int64_t curHour = static_cast<int64_t>(time(nullptr)) / 3600;
    flushCompletedOfflineBucketIfNeeded(curHour);
  }

  struct OfflineRec {
    int64_t epoch;
    float t;
    float h;
  };

  bool gifWasOpen = pauseGifForSd();
  bool hasFile = sdReady && SD.exists(OFFLINE_QUEUE_PATH);
  size_t fileOffset = 0;
  bool doneFile = !hasFile;
  String lastResp = "";
  String ipStr = WiFi.localIP().toString();

  do {
    OfflineRec batch[OFFLINE_SYNC_BATCH_SIZE];
    uint8_t batchCount = 0;
    size_t nextOffset = fileOffset;

    if (hasFile && !doneFile) {
      File f = SD.open(OFFLINE_QUEUE_PATH, FILE_READ);
      if (!f) {
        doneFile = true;
      } else {
        if (fileOffset > 0) f.seek(fileOffset);
        while (f.available() && batchCount < OFFLINE_SYNC_BATCH_SIZE) {
          String line = f.readStringUntil('\n');
          line.trim();
          if (line.length() == 0) continue;
          int c1 = line.indexOf(',');
          int c2 = (c1 > 0) ? line.indexOf(',', c1 + 1) : -1;
          if (c1 <= 0 || c2 <= c1 + 1) continue;
          int64_t ep = strtoll(line.substring(0, c1).c_str(), nullptr, 10);
          float tv = line.substring(c1 + 1, c2).toFloat();
          float hv = line.substring(c2 + 1).toFloat();
          if (ep >= MIN_VALID_EPOCH && !isnan(tv) && !isnan(hv)) {
            batch[batchCount].epoch = ep;
            batch[batchCount].t = tv;
            batch[batchCount].h = hv;
            batchCount++;
          }
        }
        nextOffset = f.position();
        doneFile = !f.available();
        f.close();
      }
    }

    bool includePartial = doneFile && offlineSampleCount > 0 && isClockValid() &&
                          (static_cast<int64_t>(time(nullptr)) / 3600 == offlineBucketHour);

    if (batchCount == 0 && !includePartial) {
      if (doneFile) break;
      fileOffset = nextOffset;
      continue;
    }

    String payload;
    payload.reserve(1600);
    payload += "{\"records\":[";
    for (uint8_t i = 0; i < batchCount; i++) {
      if (i > 0) payload += ",";
      char item[72];
      snprintf(item, sizeof(item), "{\"epoch\":%lld,\"temperature\":%.2f,\"humidity\":%.2f}",
               static_cast<long long>(batch[i].epoch), batch[i].t, batch[i].h);
      payload += item;
    }
    payload += "],\"ip\":\"";
    payload += ipStr;
    payload += "\"";
    if (includePartial) {
      float avgT = static_cast<float>(offlineTempSum / static_cast<double>(offlineSampleCount));
      float avgH = static_cast<float>(offlineHumSum / static_cast<double>(offlineSampleCount));
      char pBuf[96];
      snprintf(pBuf, sizeof(pBuf),
               ",\"partial\":{\"temperature\":%.2f,\"humidity\":%.2f,\"count\":%lu}",
               avgT, avgH, static_cast<unsigned long>(offlineSampleCount));
      payload += pBuf;
    }
    payload += "}";

    HTTPClient http;
    http.setTimeout(3000);
    String url = String(pcUrl) + "/api/ingest/batch";
    if (!http.begin(url)) {
      resumeGifAfterSd(gifWasOpen);
      return false;
    }
    http.addHeader("Content-Type", "application/json");
    int code = http.POST(payload);
    String resp = (code == 200) ? http.getString() : "";
    http.end();

    if (code != 200 || resp.indexOf("\"ok\":true") < 0) {
      resumeGifAfterSd(gifWasOpen);
      return false;
    }

    lastResp = resp;
    fileOffset = nextOffset;
  } while (!doneFile);

  if (sdReady && SD.exists(OFFLINE_QUEUE_PATH)) {
    SD.remove(OFFLINE_QUEUE_PATH);
  }
  pendingOfflineCount = 0;
  offlineTempSum = 0.0;
  offlineHumSum = 0.0;
  offlineSampleCount = 0;
  offlineBucketHour = -1;
  wifiFailStreak = 0;
  pcOfflineDetected = false;

  lastWifiOkTime = millis();
  if (!isWifiLinked) {
    isWifiLinked = true;
  }
  if (lastResp.length() > 0) {
    applyConfigJson(lastResp, false);
  }
  resumeGifAfterSd(gifWasOpen);
  redrawRightCards();
  return true;
}

void markPcActive(bool announceIp) {
  lastHeartbeatTime = millis();
  if (!isLoggingMode) {
    isLoggingMode = true;
    redrawRightCards();
  }
  if (announceIp && WiFi.status() == WL_CONNECTED) {
    Serial.printf("WIFI_IP:%s\n", WiFi.localIP().toString().c_str());
  }
}

void handleSerialCommand(const char* cmd) {
  bool wasLogging = isLoggingMode;
  markPcActive(!wasLogging);

  if (strcmp(cmd, "S") == 0) {
    if (WiFi.status() == WL_CONNECTED) {
      Serial.printf("WIFI_IP:%s\n", WiFi.localIP().toString().c_str());
    }
    return;
  }
  if (strcmp(cmd, "P") == 0) {
    return;
  }
  if (strncmp(cmd, "B:", 2) == 0) {
    setBrightnessPercent(clampBrightness(atoi(cmd + 2)));
  } else if (strcmp(cmd, "D:ON") == 0) {
    setDisplayOn();
  } else if (strcmp(cmd, "D:BL_OFF") == 0) {
    setBacklightOff();
  } else if (strcmp(cmd, "D:SLEEP") == 0) {
    setDisplaySleep();
  } else if (strncmp(cmd, "TIME:", 5) == 0) {
    syncSystemClock(strtoll(cmd + 5, nullptr, 10));
  } else if (strncmp(cmd, "PC_URL:", 7) == 0) {
    const char* u = cmd + 7;
    if (strncmp(u, "http://", 7) == 0 && strcmp(u, pcUrl) != 0) {
      snprintf(pcUrl, sizeof(pcUrl), "%s", u);
      prefs.putString("pc_url", pcUrl);
    }
  } else if (strncmp(cmd, "T:", 2) == 0) {
    const char* comma = strchr(cmd + 2, ',');
    if (comma) {
      float cold = atof(cmd + 2);
      float hot = atof(comma + 1);
      applyThresholds(cold, hot);
    }
  } else if (strncmp(cmd, "F:", 2) == 0) {
    int c = 1, m = 1, h = 1;
    if (sscanf(cmd + 2, "%d,%d,%d", &c, &m, &h) == 3) {
      applyMediaSelections(nullptr, nullptr, nullptr, true, c != 0, true, m != 0, true, h != 0);
    }
  } else if (strncmp(cmd, "G:", 2) == 0) {
    char copy[200];
    snprintf(copy, sizeof(copy), "%s", cmd + 2);
    char* p1 = copy;
    char* p2 = strchr(p1, '|');
    if (p2) {
      *p2++ = '\0';
      char* p3 = strchr(p2, '|');
      if (p3) {
        *p3++ = '\0';
        applyGifSlots(p1, p2, p3);
      }
    }
  }
}

void checkSerialConnection() {
  if (isLoggingMode && (millis() - lastHeartbeatTime > HEARTBEAT_TIMEOUT)) {
    isLoggingMode = false;
    redrawRightCards();
  }
  if (isWifiLinked && (millis() - lastWifiOkTime > HEARTBEAT_TIMEOUT)) {
    isWifiLinked = false;
    redrawRightCards();
  }

  while (Serial.available() > 0) {
    char c = static_cast<char>(Serial.read());

    if (serialIdx == 0 && (c == 'S' || c == 'P')) {
      markPcActive(c == 'S');
      continue;
    }

    if (c == '\n' || c == '\r') {
      if (serialIdx > 0) {
        serialBuf[serialIdx] = '\0';
        handleSerialCommand(serialBuf);
        serialIdx = 0;
      }
    } else if (serialIdx < sizeof(serialBuf) - 1) {
      serialBuf[serialIdx++] = c;
    } else {
      serialIdx = 0;
    }
  }
}

void maintainWifi() {
  bool nowConn = (WiFi.status() == WL_CONNECTED);
  if (nowConn && !wasWifiConnected) {
    wasWifiConnected = true;
    startNtpIfNeeded();
    startMdnsIfNeeded();
    Serial.printf("WIFI_IP:%s\n", WiFi.localIP().toString().c_str());
  } else if (!nowConn) {
    wasWifiConnected = false;
    if (millis() - lastWifiRetryMs >= WIFI_RETRY_MS) {
      lastWifiRetryMs = millis();
      WiFi.reconnect();
    }
  }
}

void stepSlideshow() {
  if (displayMode != DisplayMode::ON || uploadActive || !sdReady) return;
  if (moodPlaylistCount <= 1) return;

  unsigned long now = millis();
  if (now - lastSlideSwitchMs < static_cast<unsigned long>(slideIntervalSec) * 1000UL) return;
  lastSlideSwitchMs = now;

  if (slideShuffle) {
    uint8_t nextIdx = static_cast<uint8_t>(esp_random() % moodPlaylistCount);
    if (nextIdx == moodPlaylistIdx) {
      nextIdx = (moodPlaylistIdx + 1) % moodPlaylistCount;
    }
    moodPlaylistIdx = nextIdx;
  } else {
    moodPlaylistIdx = (moodPlaylistIdx + 1) % moodPlaylistCount;
  }

  playMediaFile(moodPlaylist[moodPlaylistIdx], activeMood == TempMood::NONE ? TempMood::COMFY : activeMood);
}

void stepGifAnimation() {
  if (displayMode != DisplayMode::ON || !gifOpen || uploadActive) return;

  unsigned long now = millis();
  if (now < nextGifFrameMs) return;

  int frameDelayMs = 0;
  int res = gif.playFrame(false, &frameDelayMs);
  if (res == 0) {
    gif.reset();
    res = gif.playFrame(false, &frameDelayMs);
  }
  if (res < 0) {
    gif.close();
    gifOpen = false;
    drawZone1Fallback(activeMood);
    return;
  }

  if (frameDelayMs < 30) frameDelayMs = 80;
  nextGifFrameMs = now + static_cast<unsigned long>(frameDelayMs);
}

void setup() {
  Serial.begin(9600);

  // ปิดไฟ RGB ด้านหลังบอร์ดไว้เสมอ (Active-Low)
  pinMode(RGB_LED_R, OUTPUT);
  pinMode(RGB_LED_G, OUTPUT);
  pinMode(RGB_LED_B, OUTPUT);
  digitalWrite(RGB_LED_R, HIGH);
  digitalWrite(RGB_LED_G, HIGH);
  digitalWrite(RGB_LED_B, HIGH);

  // โหลดค่าที่บันทึกไว้ใน NVS และเปิดจอ ON เสมอเมื่อบูตเครื่องใหม่
  prefs.begin("cyd_disp", false);
  brightnessPct = clampBrightness(prefs.getUChar("bright", 80));
  tempColdMax   = prefs.getFloat("cold_max", 30.0f);
  tempHotMin    = prefs.getFloat("hot_min", 33.0f);
  if (tempHotMin < tempColdMax + 0.5f) tempHotMin = tempColdMax + 0.5f;
  slideIntervalSec = prefs.getUShort("slide_sec", 8);
  if (slideIntervalSec < 3 || slideIntervalSec > 120) slideIntervalSec = 8;
  slideShuffle  = prefs.getBool("slide_shuf", false);
  scheduleEnabled = prefs.getBool("sched_en", false);
  scheduleSleepMin = prefs.getUShort("sched_off_m", 0);
  scheduleWakeMin  = prefs.getUShort("sched_on_m", 540);
  if (scheduleSleepMin >= 1440) scheduleSleepMin = 0;
  if (scheduleWakeMin >= 1440) scheduleWakeMin = 540;

  String sCold  = prefs.getString("cold_gif", "/cold.gif");
  String sComfy = prefs.getString("comfy_gif", "/comfy.gif");
  String sHot   = prefs.getString("hot_gif", "/hot.gif");
  coldUseFolder  = prefs.getBool("cold_fld", true);
  comfyUseFolder = prefs.getBool("comfy_fld", true);
  hotUseFolder   = prefs.getBool("hot_fld", true);
  String sPc    = prefs.getString("pc_url", DEFAULT_PC_URL);
  snprintf(gifPathCold, sizeof(gifPathCold), "%s", sCold.c_str());
  snprintf(gifPathComfy, sizeof(gifPathComfy), "%s", sComfy.c_str());
  snprintf(gifPathHot, sizeof(gifPathHot), "%s", sHot.c_str());
  snprintf(pcUrl, sizeof(pcUrl), "%s", sPc.c_str());

  displayMode = DisplayMode::ON;

  lcd.init();
  lcd.setRotation(5);
  lcd.setBrightness(pctToPwm(brightnessPct));

  rightCard.setColorDepth(16);
  rightCardReady = rightCard.createSprite(Z2_W, Z2_H);

  // เริ่มต้น SD Card บน SPI3_HOST / VSPI (18, 19, 23, CS=5)
  sdSpi.begin(18, 19, 23, SD_CS);
  const uint32_t sdFreqs[] = { 10000000, 4000000, 1000000 };
  for (uint32_t freq : sdFreqs) {
    sdReady = SD.begin(SD_CS, sdSpi, freq);
    if (sdReady) break;
  }
  if (sdReady) {
    scanSdGifFiles();
    pendingOfflineCount = countOfflineQueueRecords();
  }

  gif.begin(LITTLE_ENDIAN_PIXELS);
  dht.begin();

  drawStaticLayout();
  redrawRightCards(true);

  // เชื่อมต่อ WiFi (รอสูงสุด 8 วินาทีตอนบูตเพื่อให้ได้ IP ทันที)
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  unsigned long wifiWaitStart = millis();
  while (WiFi.status() != WL_CONNECTED && (millis() - wifiWaitStart < 8000)) {
    delay(200);
  }
  if (WiFi.status() == WL_CONNECTED) {
    wasWifiConnected = true;
    startNtpIfNeeded();
    startMdnsIfNeeded();
    Serial.printf("WIFI_IP:%s\n", WiFi.localIP().toString().c_str());
  }
  lastWifiRetryMs = millis();

  setupHttpServer();

  float t = dht.readTemperature();
  float h = dht.readHumidity();
  if (!isnan(t) && !isnan(h)) {
    currentT = t;
    currentH = h;
    minT = maxT = t;
    minH = maxH = h;
    hasValidReading = true;
    sensorError = false;
  } else {
    sensorError = true;
  }

  redrawRightCards(true);
  openGifForMood(computeMood(currentT));
  lastSampleTime = millis();
}

void loop() {
  checkSerialConnection();
  maintainWifi();
  server.handleClient();
  checkDisplaySchedule();
  stepSlideshow();
  stepGifAnimation();

  if (!uploadActive && (millis() - lastSampleTime >= SAMPLE_INTERVAL_MS)) {
    lastSampleTime = millis();

    float h = dht.readHumidity();
    float t = dht.readTemperature();

    if (isnan(h) || isnan(t)) {
      sensorError = true;
      redrawRightCards();
    } else {
      sensorError = false;
      currentT = t;
      currentH = h;

      if (!hasValidReading) {
        minT = maxT = t;
        minH = maxH = h;
        hasValidReading = true;
      } else {
        if (t < minT) minT = t;
        if (t > maxT) maxT = t;
        if (h < minH) minH = h;
        if (h > maxH) maxH = h;
      }

      redrawRightCards();

      TempMood newMood = computeMood(t);
      if (newMood != activeMood) {
        openGifForMood(newMood);
      }

      unsigned long nowMs = millis();
      bool delivered = false;

      if (hasPendingOfflineSync()) {
        bool allowSync = !pcOfflineDetected || isLoggingMode ||
                         (nowMs - lastOfflineProbeMs >= OFFLINE_WIFI_RETRY_MS);
        bool synced = false;
        if (allowSync) {
          lastOfflineProbeMs = nowMs;
          synced = syncOfflineQueueToPc();
        }
        if (synced) {
          if (isLoggingMode) {
            sendToPC(t, h);
            delivered = true;
          } else {
            delivered = pushToPcViaWifi(t, h);
          }
        } else if (isLoggingMode) {
          sendToPC(t, h);
          delivered = true;
        }
      } else if (isLoggingMode) {
        sendToPC(t, h);
        delivered = true;
      } else {
        if (!pcOfflineDetected || (nowMs - lastOfflineProbeMs >= OFFLINE_WIFI_RETRY_MS)) {
          lastOfflineProbeMs = nowMs;
          delivered = pushToPcViaWifi(t, h);
        }
      }

      if (delivered) {
        wifiFailStreak = 0;
        pcOfflineDetected = false;
        if (pendingOfflineCount == 0 && offlineSampleCount > 0) {
          offlineTempSum = 0.0;
          offlineHumSum = 0.0;
          offlineSampleCount = 0;
          offlineBucketHour = -1;
        }
      } else {
        if (wifiFailStreak < 255) wifiFailStreak++;
        if (wifiFailStreak >= 3) pcOfflineDetected = true;
        accumulateOfflineSample(t, h);
      }
    }
  }

  if (Serial.available() == 0 && !uploadActive) {
    if (displayMode != DisplayMode::ON) {
      delay(5);
    } else if (!gifOpen || (static_cast<long>(nextGifFrameMs - millis()) > 2)) {
      delay(1);
    }
  }
}
