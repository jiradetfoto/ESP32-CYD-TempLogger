#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use chrono::{DateTime, Duration, Local, TimeZone, Timelike};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use serialport::SerialPortType;
use std::collections::VecDeque;
use std::fs::{self, OpenOptions};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::UdpSocket;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::{Duration as StdDuration, Instant, SystemTime, UNIX_EPOCH};
use tiny_http::{Header, Method, Response, Server, StatusCode};
use tray_icon::menu::{Menu, MenuEvent, MenuId, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};
use windows_sys::Win32::Foundation::{CloseHandle, GetLastError, ERROR_ALREADY_EXISTS, HANDLE};
use windows_sys::Win32::System::Threading::CreateMutexW;
use winit::application::ApplicationHandler;
use winit::event::WindowEvent;
use winit::event_loop::{ActiveEventLoop, ControlFlow, EventLoop, EventLoopProxy};
use winit::window::WindowId;

const BAUD_RATE: u32 = 9600;
const PHONEBOX_URL: &str = "http://127.0.0.1:8765";
const DASHBOARD_BIND: &str = "0.0.0.0:5000";
const DASHBOARD_URL: &str = "http://127.0.0.1:5000";
const PUSH_INTERVAL: StdDuration = StdDuration::from_secs(3);
const TOOLTIP_INTERVAL: StdDuration = StdDuration::from_secs(3);
const PUSH_TTL_SECS: u64 = 60;
const ROLLING_WINDOW: StdDuration = StdDuration::from_secs(600);
const MAX_LOG_BYTES: u64 = 512 * 1024;
const MAX_BUFFER_CAP: usize = 10_000;
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const DEFAULT_BRIGHTNESS: u8 = 80;
const DEFAULT_COLD_MAX: f32 = 30.0;
const DEFAULT_HOT_MIN: f32 = 33.0;
const WIFI_TIMEOUT: StdDuration = StdDuration::from_secs(12);
const MAX_GIF_UPLOAD_BYTES: usize = 8 * 1024 * 1024;
const ZONE1_MAX_W: u16 = 168;
const ZONE1_MAX_H: u16 = 216;

const ARDUINO_IDENTIFIERS: &[&str] = &[
    "arduino",
    "ch340",
    "usb serial",
    "usb-serial",
    "ftdi",
    "cp210",
];
const ARDUINO_VIDS: &[u16] = &[0x1A86, 0x2341, 0x2A03, 0x0403, 0x10C4];

type RollingSample = (Instant, DateTime<Local>, f64, f64);
type RollingBuffer = Arc<Mutex<VecDeque<RollingSample>>>;

struct AppPaths {
    db: PathBuf,
    icon: PathBuf,
    log: PathBuf,
    index_html: PathBuf,
    display_config: PathBuf,
    gifs_dir: PathBuf,
}

impl AppPaths {
    fn from_exe() -> Self {
        let base = std::env::current_exe()
            .ok()
            .and_then(|p| p.parent().map(Path::to_path_buf))
            .unwrap_or_else(|| PathBuf::from("."));
        Self {
            db: base.join("sensor_log.db"),
            icon: base.join("icons8.ico"),
            log: base.join("error.log"),
            index_html: base.join("templates").join("index.html"),
            display_config: base.join("display_config.json"),
            gifs_dir: base.join("gifs"),
        }
    }
}

struct SingleInstance {
    handle: HANDLE,
}

impl SingleInstance {
    fn acquire(name: &str) -> Option<Self> {
        let wide: Vec<u16> = name.encode_utf16().chain(std::iter::once(0)).collect();
        let handle = unsafe { CreateMutexW(std::ptr::null(), 0, wide.as_ptr()) };
        if handle.is_null() {
            return None;
        }
        if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
            unsafe { CloseHandle(handle) };
            return None;
        }
        Some(Self { handle })
    }
}

impl Drop for SingleInstance {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            unsafe { CloseHandle(self.handle) };
        }
    }
}

#[derive(Clone)]
struct Logger {
    path: PathBuf,
    lock: Arc<Mutex<()>>,
}

impl Logger {
    fn new(path: PathBuf) -> Self {
        Self {
            path,
            lock: Arc::new(Mutex::new(())),
        }
    }

    fn log(&self, level: &str, msg: &str) {
        let Ok(_guard) = self.lock.lock() else {
            return;
        };
        if let Ok(meta) = fs::metadata(&self.path) {
            if meta.len() >= MAX_LOG_BYTES {
                let mut backup = self.path.clone();
                backup.set_extension("log.1");
                let _ = fs::rename(&self.path, backup);
            }
        }
        if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(&self.path) {
            let now = Local::now().format("%Y-%m-%d %H:%M:%S");
            let _ = writeln!(file, "{now} [{level}] {msg}");
        }
    }
}

#[derive(Debug, Serialize, PartialEq)]
struct CurrentResponse {
    temperature: Option<f64>,
    humidity: Option<f64>,
    timestamp: Option<String>,
}

#[derive(Debug, Serialize, PartialEq)]
struct DataPoint {
    timestamp: String,
    temperature: f64,
    humidity: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    min_temp: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    max_temp: Option<f64>,
}

#[derive(Debug, Serialize, PartialEq)]
struct TempPoint {
    temp: f64,
    time: String,
}

#[derive(Debug, Serialize, PartialEq)]
struct RangeStats {
    max: Option<TempPoint>,
    min: Option<TempPoint>,
}

#[derive(Debug, Serialize, PartialEq)]
struct StatsResponse {
    today: RangeStats,
    month: RangeStats,
    all_time: RangeStats,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
enum DisplayMode {
    On,
    BacklightOff,
    Sleep,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct GifMetadata {
    sd_path: String,
    display_name: String,
    width: u16,
    height: u16,
    size_bytes: u64,
}

fn default_true() -> bool {
    true
}
fn default_brightness() -> u8 {
    DEFAULT_BRIGHTNESS
}
fn default_cold_max() -> f32 {
    DEFAULT_COLD_MAX
}
fn default_hot_min() -> f32 {
    DEFAULT_HOT_MIN
}
fn default_cold_gif() -> String {
    "/cold.gif".to_string()
}
fn default_comfy_gif() -> String {
    "/comfy.gif".to_string()
}
fn default_hot_gif() -> String {
    "/hot.gif".to_string()
}
fn default_slide_sec() -> u16 {
    8
}
fn default_wake_min() -> u16 {
    540
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
struct PersistedDisplayConfig {
    #[serde(default = "default_brightness")]
    brightness: u8,
    #[serde(default = "default_cold_max")]
    cold_max: f32,
    #[serde(default = "default_hot_min")]
    hot_min: f32,
    #[serde(default = "default_cold_gif")]
    cold_gif: String,
    #[serde(default = "default_comfy_gif")]
    comfy_gif: String,
    #[serde(default = "default_hot_gif")]
    hot_gif: String,
    #[serde(default = "default_true")]
    cold_use_folder: bool,
    #[serde(default = "default_true")]
    comfy_use_folder: bool,
    #[serde(default = "default_true")]
    hot_use_folder: bool,
    #[serde(default = "default_slide_sec")]
    slide_sec: u16,
    #[serde(default)]
    slide_shuffle: bool,
    #[serde(default)]
    schedule_enabled: bool,
    #[serde(default)]
    sleep_min: u16,
    #[serde(default = "default_wake_min")]
    wake_min: u16,
    #[serde(default)]
    usb_serial_enabled: bool,
    esp_ip: Option<String>,
    gifs: Vec<GifMetadata>,
}

impl Default for PersistedDisplayConfig {
    fn default() -> Self {
        Self {
            brightness: DEFAULT_BRIGHTNESS,
            cold_max: DEFAULT_COLD_MAX,
            hot_min: DEFAULT_HOT_MIN,
            cold_gif: default_cold_gif(),
            comfy_gif: default_comfy_gif(),
            hot_gif: default_hot_gif(),
            cold_use_folder: true,
            comfy_use_folder: true,
            hot_use_folder: true,
            slide_sec: default_slide_sec(),
            slide_shuffle: false,
            schedule_enabled: false,
            sleep_min: 0,
            wake_min: default_wake_min(),
            usb_serial_enabled: false,
            esp_ip: None,
            gifs: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, PartialEq)]
struct DisplayState {
    mode: DisplayMode,
    brightness: u8,
    connected: bool,
    usb_connected: bool,
    wifi_connected: bool,
    esp_ip: Option<String>,
    cold_max: f32,
    hot_min: f32,
    cold_gif: String,
    comfy_gif: String,
    hot_gif: String,
    cold_use_folder: bool,
    comfy_use_folder: bool,
    hot_use_folder: bool,
    slide_sec: u16,
    slide_shuffle: bool,
    schedule_enabled: bool,
    sleep_min: u16,
    wake_min: u16,
    usb_serial_enabled: bool,
    last_offline_sync_count: usize,
    last_offline_sync_at: Option<String>,
}

fn current_unix_epoch() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Clone)]
struct BoardRuntime {
    state: DisplayState,
    gifs: Vec<GifMetadata>,
    wifi_last_seen: Option<Instant>,
}

impl BoardRuntime {
    fn from_config(cfg: PersistedDisplayConfig) -> Self {
        let (cold_max, hot_min) = normalize_thresholds(cfg.cold_max, cfg.hot_min);
        Self {
            state: DisplayState {
                mode: DisplayMode::On,
                brightness: clamp_brightness(cfg.brightness),
                connected: false,
                usb_connected: false,
                wifi_connected: false,
                esp_ip: cfg.esp_ip,
                cold_max,
                hot_min,
                cold_gif: sanitize_gif_path(&cfg.cold_gif).unwrap_or_else(default_cold_gif),
                comfy_gif: sanitize_gif_path(&cfg.comfy_gif).unwrap_or_else(default_comfy_gif),
                hot_gif: sanitize_gif_path(&cfg.hot_gif).unwrap_or_else(default_hot_gif),
                cold_use_folder: cfg.cold_use_folder,
                comfy_use_folder: cfg.comfy_use_folder,
                hot_use_folder: cfg.hot_use_folder,
                slide_sec: cfg.slide_sec.clamp(3, 120),
                slide_shuffle: cfg.slide_shuffle,
                schedule_enabled: cfg.schedule_enabled,
                sleep_min: cfg.sleep_min.min(1439),
                wake_min: cfg.wake_min.min(1439),
                usb_serial_enabled: cfg.usb_serial_enabled,
                last_offline_sync_count: 0,
                last_offline_sync_at: None,
            },
            gifs: cfg.gifs,
            wifi_last_seen: None,
        }
    }

    fn snapshot(&mut self) -> DisplayState {
        let wifi_ok = self
            .wifi_last_seen
            .map(|t| t.elapsed() < WIFI_TIMEOUT)
            .unwrap_or(false);
        self.state.wifi_connected = wifi_ok;
        self.state.connected = self.state.usb_connected || wifi_ok;
        self.state.clone()
    }

    fn to_persisted(&self) -> PersistedDisplayConfig {
        PersistedDisplayConfig {
            brightness: self.state.brightness,
            cold_max: self.state.cold_max,
            hot_min: self.state.hot_min,
            cold_gif: self.state.cold_gif.clone(),
            comfy_gif: self.state.comfy_gif.clone(),
            hot_gif: self.state.hot_gif.clone(),
            cold_use_folder: self.state.cold_use_folder,
            comfy_use_folder: self.state.comfy_use_folder,
            hot_use_folder: self.state.hot_use_folder,
            slide_sec: self.state.slide_sec,
            slide_shuffle: self.state.slide_shuffle,
            schedule_enabled: self.state.schedule_enabled,
            sleep_min: self.state.sleep_min,
            wake_min: self.state.wake_min,
            usb_serial_enabled: self.state.usb_serial_enabled,
            esp_ip: self.state.esp_ip.clone(),
            gifs: self.gifs.clone(),
        }
    }
}

type SharedBoard = Arc<Mutex<BoardRuntime>>;

#[derive(Debug, Deserialize)]
struct DisplayUpdateRequest {
    mode: Option<DisplayMode>,
    brightness: Option<u8>,
    cold_max: Option<f32>,
    hot_min: Option<f32>,
    cold_gif: Option<String>,
    comfy_gif: Option<String>,
    hot_gif: Option<String>,
    cold_use_folder: Option<bool>,
    comfy_use_folder: Option<bool>,
    hot_use_folder: Option<bool>,
    slide_sec: Option<u16>,
    slide_shuffle: Option<bool>,
    schedule_enabled: Option<bool>,
    sleep_min: Option<u16>,
    wake_min: Option<u16>,
}

#[derive(Debug, Deserialize)]
struct IngestRequest {
    temperature: f64,
    humidity: f64,
    ip: Option<String>,
}

#[derive(Debug, Serialize)]
struct IngestResponse {
    #[serde(flatten)]
    state: DisplayState,
    server_time: i64,
}

#[derive(Debug, Deserialize)]
struct OfflineRecord {
    epoch: i64,
    temperature: f64,
    humidity: f64,
}

#[derive(Debug, Deserialize)]
struct PartialHourSamples {
    temperature: f64,
    humidity: f64,
    count: usize,
}

#[derive(Debug, Deserialize)]
struct BatchIngestRequest {
    records: Vec<OfflineRecord>,
    partial: Option<PartialHourSamples>,
    ip: Option<String>,
}

#[derive(Debug, Serialize)]
struct BatchIngestResponse {
    ok: bool,
    inserted: usize,
    skipped: usize,
    server_time: i64,
    #[serde(flatten)]
    state: DisplayState,
}

#[derive(Debug, Deserialize)]
struct EspGifEntry {
    path: String,
    size: u64,
}

#[derive(Debug, Deserialize)]
struct DeleteGifRequest {
    sd_path: String,
}

#[derive(Debug, Deserialize)]
struct DeleteBatchRequest {
    sd_paths: Vec<String>,
}

#[derive(Debug, Serialize)]
struct GifListItem {
    sd_path: String,
    folder: String,
    display_name: String,
    width: Option<u16>,
    height: Option<u16>,
    size_bytes: u64,
    has_preview: bool,
    oversized: bool,
}

#[derive(Debug, Serialize)]
struct GifListResponse {
    esp_ip: Option<String>,
    wifi_connected: bool,
    items: Vec<GifListItem>,
}

#[derive(Debug, Clone, PartialEq)]
enum DisplayCommand {
    SetMode(DisplayMode),
    SetBrightness(u8),
    UpdateBoard(DisplayUpdateRequestData),
}

#[derive(Debug, Clone, PartialEq)]
struct DisplayUpdateRequestData {
    mode: Option<DisplayMode>,
    brightness: Option<u8>,
    cold_max: Option<f32>,
    hot_min: Option<f32>,
    cold_gif: Option<String>,
    comfy_gif: Option<String>,
    hot_gif: Option<String>,
    cold_use_folder: Option<bool>,
    comfy_use_folder: Option<bool>,
    hot_use_folder: Option<bool>,
    slide_sec: Option<u16>,
    slide_shuffle: Option<bool>,
    schedule_enabled: Option<bool>,
    sleep_min: Option<u16>,
    wake_min: Option<u16>,
}

fn clamp_brightness(brightness: u8) -> u8 {
    brightness.clamp(1, 100)
}

fn normalize_thresholds(cold_max: f32, hot_min: f32) -> (f32, f32) {
    let cold = if cold_max.is_finite() {
        (cold_max.clamp(-20.0, 75.0) * 10.0).round() / 10.0
    } else {
        DEFAULT_COLD_MAX
    };
    let mut hot = if hot_min.is_finite() {
        (hot_min.clamp(-19.0, 80.0) * 10.0).round() / 10.0
    } else {
        DEFAULT_HOT_MIN
    };
    if hot < cold + 0.5 {
        hot = ((cold + 0.5) * 10.0).round() / 10.0;
    }
    (cold, hot)
}

fn sanitize_gif_path(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.contains("..") || trimmed.contains('\\') {
        return None;
    }
    let with_slash = if trimmed.starts_with('/') {
        trimmed.to_string()
    } else {
        format!("/{trimmed}")
    };
    let lower = with_slash.to_ascii_lowercase();
    if !lower.ends_with(".gif") && !lower.ends_with(".jpg") && !lower.ends_with(".jpeg") {
        return None;
    }
    Some(with_slash)
}

fn folder_from_sd_path(sd_path: &str) -> String {
    if sd_path.starts_with("/cold/") {
        "cold".to_string()
    } else if sd_path.starts_with("/comfy/") {
        "comfy".to_string()
    } else if sd_path.starts_with("/hot/") {
        "hot".to_string()
    } else if sd_path.starts_with("/gifs/") {
        "gifs".to_string()
    } else {
        "root".to_string()
    }
}

fn sanitize_upload_folder(raw: Option<&str>) -> &'static str {
    match raw.map(str::trim) {
        Some("cold") => "cold",
        Some("comfy") => "comfy",
        Some("hot") => "hot",
        _ => "gifs",
    }
}

fn category_prefixes(folder: &str) -> (&'static str, &'static str) {
    match folder {
        "cold" => ("cold", "หนาว"),
        "comfy" => ("comfy", "สบาย"),
        "hot" => ("hot", "ร้อน"),
        _ => ("gif", "GIF"),
    }
}

fn friendly_default_display_name(sd_path: &str) -> String {
    match sd_path.to_ascii_lowercase().as_str() {
        "/cold.gif" => "GIF มาตรฐาน (หนาว)".to_string(),
        "/comfy.gif" | "/normal.gif" => "GIF มาตรฐาน (สบาย)".to_string(),
        "/hot.gif" => "GIF มาตรฐาน (ร้อน)".to_string(),
        _ => sd_path.to_string(),
    }
}

fn preview_cache_path(gifs_dir: &Path, sd_path: &str) -> Option<PathBuf> {
    let clean = sanitize_gif_path(sd_path)?;
    let basename = clean.rsplit('/').next().unwrap_or("");
    if basename.is_empty() {
        return None;
    }
    if folder_from_sd_path(&clean) == "root" {
        Some(gifs_dir.join(format!("__root_{basename}")))
    } else {
        Some(gifs_dir.join(basename))
    }
}

fn extract_sequence_num(name: &str, prefix: &str) -> Option<u32> {
    let base = name.rsplit('/').next().unwrap_or(name);
    let stem = base.rsplit_once('.').map(|(s, _)| s).unwrap_or(base);
    let rest = stem.strip_prefix(prefix)?.strip_prefix('_')?;
    rest.parse::<u32>().ok()
}

fn next_auto_media_names(
    folder: &str,
    ext: &str,
    existing_gifs: &[GifMetadata],
    sd_paths: &[String],
    local_dir: &Path,
) -> (String, String) {
    let (ascii_prefix, thai_prefix) = category_prefixes(folder);
    let folder_prefix = format!("/{folder}/");
    let mut max_num = 0u32;

    for m in existing_gifs {
        if m.sd_path.starts_with(&folder_prefix) {
            if let Some(n) = extract_sequence_num(&m.sd_path, ascii_prefix) {
                max_num = max_num.max(n);
            }
        }
    }
    for p in sd_paths {
        if p.starts_with(&folder_prefix) {
            if let Some(n) = extract_sequence_num(p, ascii_prefix) {
                max_num = max_num.max(n);
            }
        }
    }

    let mut next_num = max_num + 1;
    loop {
        let candidate_sd = format!("{ascii_prefix}_{next_num:02}.{ext}");
        let candidate_full = format!("/{folder}/{candidate_sd}");
        let exists_in_meta = existing_gifs.iter().any(|m| m.sd_path == candidate_full);
        let exists_in_sd = sd_paths.iter().any(|p| p == &candidate_full);
        let exists_local = local_dir.join(&candidate_sd).exists();
        if !exists_in_meta && !exists_in_sd && !exists_local {
            let display_name = format!("{thai_prefix}_{next_num:02}.{ext}");
            return (candidate_sd, display_name);
        }
        next_num += 1;
    }
}

fn load_board_config(path: &Path) -> PersistedDisplayConfig {
    let Ok(text) = fs::read_to_string(path) else {
        return PersistedDisplayConfig::default();
    };
    let Ok(mut cfg) = serde_json::from_str::<PersistedDisplayConfig>(&text) else {
        return PersistedDisplayConfig::default();
    };
    cfg.brightness = clamp_brightness(cfg.brightness);
    cfg.slide_sec = cfg.slide_sec.clamp(3, 120);
    cfg.sleep_min = cfg.sleep_min.min(1439);
    cfg.wake_min = cfg.wake_min.min(1439);
    let (c, h) = normalize_thresholds(cfg.cold_max, cfg.hot_min);
    cfg.cold_max = c;
    cfg.hot_min = h;
    cfg
}

fn save_board_config(path: &Path, cfg: &PersistedDisplayConfig) -> std::io::Result<()> {
    let json = serde_json::to_string_pretty(cfg).unwrap_or_else(|_| "{}".to_string());
    fs::write(path, json)
}

fn format_display_sync_commands(mode: DisplayMode, brightness: u8) -> Vec<String> {
    let b = clamp_brightness(brightness);
    match mode {
        DisplayMode::On => vec!["D:ON\n".to_string(), format!("B:{b}\n")],
        DisplayMode::BacklightOff => vec![format!("B:{b}\n"), "D:BL_OFF\n".to_string()],
        DisplayMode::Sleep => vec![format!("B:{b}\n"), "D:SLEEP\n".to_string()],
    }
}

fn format_full_sync_commands(state: &DisplayState, pc_url: Option<&str>) -> Vec<String> {
    let mut cmds = format_display_sync_commands(state.mode, state.brightness);
    if let Some(url) = pc_url {
        cmds.push(format!("PC_URL:{url}\n"));
    }
    cmds.push(format!("T:{:.1},{:.1}\n", state.cold_max, state.hot_min));
    cmds.push(format!(
        "G:{}|{}|{}\n",
        state.cold_gif, state.comfy_gif, state.hot_gif
    ));
    cmds.push(format!(
        "F:{},{},{}\n",
        u8::from(state.cold_use_folder),
        u8::from(state.comfy_use_folder),
        u8::from(state.hot_use_folder)
    ));
    cmds.push(format!("TIME:{}\n", current_unix_epoch()));
    cmds
}

fn push_config_to_esp_wifi(esp_ip: &str, state: &DisplayState, logger: &Logger) {
    let url = format!("http://{esp_ip}/api/config");
    #[derive(Serialize)]
    struct WifiConfigBody<'a> {
        mode: DisplayMode,
        brightness: u8,
        cold_max: f32,
        hot_min: f32,
        cold_gif: &'a str,
        comfy_gif: &'a str,
        hot_gif: &'a str,
        cold_use_folder: bool,
        comfy_use_folder: bool,
        hot_use_folder: bool,
        slide_sec: u16,
        slide_shuffle: bool,
        schedule_enabled: bool,
        sleep_min: u16,
        wake_min: u16,
        server_time: i64,
    }
    let body = serde_json::to_string(&WifiConfigBody {
        mode: state.mode,
        brightness: state.brightness,
        cold_max: state.cold_max,
        hot_min: state.hot_min,
        cold_gif: &state.cold_gif,
        comfy_gif: &state.comfy_gif,
        hot_gif: &state.hot_gif,
        cold_use_folder: state.cold_use_folder,
        comfy_use_folder: state.comfy_use_folder,
        hot_use_folder: state.hot_use_folder,
        slide_sec: state.slide_sec,
        slide_shuffle: state.slide_shuffle,
        schedule_enabled: state.schedule_enabled,
        sleep_min: state.sleep_min,
        wake_min: state.wake_min,
        server_time: current_unix_epoch(),
    })
    .unwrap_or_default();

    let logger = logger.clone();
    thread::spawn(move || {
        let agent = ureq::AgentBuilder::new()
            .timeout(StdDuration::from_millis(1500))
            .build();
        if let Err(e) = agent
            .post(&url)
            .set("Content-Type", "application/json")
            .send_string(&body)
        {
            logger.log("WARN", &format!("WiFi config push to {url} failed: {e}"));
        }
    });
}

fn apply_display_command(
    runtime: &mut BoardRuntime,
    cmd: DisplayCommand,
    config_path: &Path,
    logger: &Logger,
) -> (Vec<String>, bool) {
    let mut persist_needed = false;
    let mut lines = Vec::new();

    match cmd {
        DisplayCommand::SetMode(mode) => {
            runtime.state.mode = mode;
            match mode {
                DisplayMode::On => {
                    lines.push("D:ON\n".to_string());
                    lines.push(format!("B:{}\n", runtime.state.brightness));
                }
                DisplayMode::BacklightOff => lines.push("D:BL_OFF\n".to_string()),
                DisplayMode::Sleep => lines.push("D:SLEEP\n".to_string()),
            }
        }
        DisplayCommand::SetBrightness(b) => {
            let clamped = clamp_brightness(b);
            if clamped != runtime.state.brightness {
                runtime.state.brightness = clamped;
                persist_needed = true;
            }
            if runtime.state.mode != DisplayMode::On {
                runtime.state.mode = DisplayMode::On;
                lines.push("D:ON\n".to_string());
            }
            lines.push(format!("B:{clamped}\n"));
        }
        DisplayCommand::UpdateBoard(req) => {
            if let Some(b) = req.brightness {
                let clamped = clamp_brightness(b);
                if clamped != runtime.state.brightness {
                    runtime.state.brightness = clamped;
                    persist_needed = true;
                }
            }
            if let Some(m) = req.mode {
                runtime.state.mode = m;
                match m {
                    DisplayMode::On => {
                        lines.push("D:ON\n".to_string());
                        lines.push(format!("B:{}\n", runtime.state.brightness));
                    }
                    DisplayMode::BacklightOff => lines.push("D:BL_OFF\n".to_string()),
                    DisplayMode::Sleep => lines.push("D:SLEEP\n".to_string()),
                }
            } else if req.brightness.is_some() {
                if runtime.state.mode != DisplayMode::On {
                    runtime.state.mode = DisplayMode::On;
                    lines.push("D:ON\n".to_string());
                }
                lines.push(format!("B:{}\n", runtime.state.brightness));
            }

            if req.cold_max.is_some() || req.hot_min.is_some() {
                let c_in = req.cold_max.unwrap_or(runtime.state.cold_max);
                let h_in = req.hot_min.unwrap_or(runtime.state.hot_min);
                let (c, h) = normalize_thresholds(c_in, h_in);
                if (c - runtime.state.cold_max).abs() > 0.01
                    || (h - runtime.state.hot_min).abs() > 0.01
                {
                    runtime.state.cold_max = c;
                    runtime.state.hot_min = h;
                    persist_needed = true;
                }
                lines.push(format!("T:{c:.1},{h:.1}\n"));
            }

            let mut gif_changed = false;
            if let Some(ref cg) = req.cold_gif {
                if let Some(clean) = sanitize_gif_path(cg) {
                    if clean != runtime.state.cold_gif {
                        runtime.state.cold_gif = clean;
                        persist_needed = true;
                    }
                    gif_changed = true;
                }
            }
            if let Some(ref mg) = req.comfy_gif {
                if let Some(clean) = sanitize_gif_path(mg) {
                    if clean != runtime.state.comfy_gif {
                        runtime.state.comfy_gif = clean;
                        persist_needed = true;
                    }
                    gif_changed = true;
                }
            }
            if let Some(ref hg) = req.hot_gif {
                if let Some(clean) = sanitize_gif_path(hg) {
                    if clean != runtime.state.hot_gif {
                        runtime.state.hot_gif = clean;
                        persist_needed = true;
                    }
                    gif_changed = true;
                }
            }
            if gif_changed {
                lines.push(format!(
                    "G:{}|{}|{}\n",
                    runtime.state.cold_gif, runtime.state.comfy_gif, runtime.state.hot_gif
                ));
            }
            let mut folder_mode_changed = false;
            if let Some(cf) = req.cold_use_folder {
                if cf != runtime.state.cold_use_folder {
                    runtime.state.cold_use_folder = cf;
                    persist_needed = true;
                    folder_mode_changed = true;
                }
            }
            if let Some(mf) = req.comfy_use_folder {
                if mf != runtime.state.comfy_use_folder {
                    runtime.state.comfy_use_folder = mf;
                    persist_needed = true;
                    folder_mode_changed = true;
                }
            }
            if let Some(hf) = req.hot_use_folder {
                if hf != runtime.state.hot_use_folder {
                    runtime.state.hot_use_folder = hf;
                    persist_needed = true;
                    folder_mode_changed = true;
                }
            }
            if folder_mode_changed {
                lines.push(format!(
                    "F:{},{},{}\n",
                    u8::from(runtime.state.cold_use_folder),
                    u8::from(runtime.state.comfy_use_folder),
                    u8::from(runtime.state.hot_use_folder)
                ));
            }
            if let Some(sec) = req.slide_sec {
                let clamped = sec.clamp(3, 120);
                if clamped != runtime.state.slide_sec {
                    runtime.state.slide_sec = clamped;
                    persist_needed = true;
                }
            }
            if let Some(shuf) = req.slide_shuffle {
                if shuf != runtime.state.slide_shuffle {
                    runtime.state.slide_shuffle = shuf;
                    persist_needed = true;
                }
            }
            if let Some(en) = req.schedule_enabled {
                if en != runtime.state.schedule_enabled {
                    runtime.state.schedule_enabled = en;
                    persist_needed = true;
                }
            }
            if let Some(sm) = req.sleep_min {
                let clamped = sm.min(1439);
                if clamped != runtime.state.sleep_min {
                    runtime.state.sleep_min = clamped;
                    persist_needed = true;
                }
            }
            if let Some(wm) = req.wake_min {
                let clamped = wm.min(1439);
                if clamped != runtime.state.wake_min {
                    runtime.state.wake_min = clamped;
                    persist_needed = true;
                }
            }
        }
    }

    if persist_needed {
        if let Err(e) = save_board_config(config_path, &runtime.to_persisted()) {
            logger.log("WARN", &format!("Failed to save display config: {e}"));
        }
    }
    let wifi_push = runtime.state.esp_ip.is_some();
    (lines, wifi_push)
}

fn dispatch_display_command(
    board: &SharedBoard,
    serial_tx: &mpsc::Sender<Vec<String>>,
    config_path: &Path,
    logger: &Logger,
    cmd: DisplayCommand,
) -> Result<DisplayState, String> {
    let (snapshot, lines, esp_ip_opt) = {
        let mut guard = board
            .lock()
            .map_err(|e| format!("display state lock error: {e}"))?;
        let (lines, wifi_push) = apply_display_command(&mut guard, cmd, config_path, logger);
        let snap = guard.snapshot();
        let ip = if wifi_push { snap.esp_ip.clone() } else { None };
        (snap, lines, ip)
    };
    if !lines.is_empty() {
        let _ = serial_tx.send(lines);
    }
    if let Some(ip) = esp_ip_opt {
        push_config_to_esp_wifi(&ip, &snapshot, logger);
    }
    Ok(snapshot)
}

fn parse_gif_dimensions(bytes: &[u8]) -> Option<(u16, u16)> {
    if bytes.len() < 10 {
        return None;
    }
    if &bytes[0..6] != b"GIF87a" && &bytes[0..6] != b"GIF89a" {
        return None;
    }
    let w = u16::from_le_bytes([bytes[6], bytes[7]]);
    let h = u16::from_le_bytes([bytes[8], bytes[9]]);
    if w == 0 || h == 0 {
        return None;
    }
    Some((w, h))
}

fn downsample_rgba(src: &[u8], sw: u16, sh: u16, dw: u16, dh: u16) -> Vec<u8> {
    let sw_u = sw as usize;
    let sh_u = sh as usize;
    let dw_u = dw as usize;
    let dh_u = dh as usize;
    let mut dst = vec![0u8; dw_u * dh_u * 4];
    let scale_x = sw_u as f64 / dw_u as f64;
    let scale_y = sh_u as f64 / dh_u as f64;

    for dy in 0..dh_u {
        let y0 = ((dy as f64) * scale_y).floor() as usize;
        let y1 = (((dy + 1) as f64) * scale_y).ceil() as usize;
        let y1 = y1.min(sh_u).max(y0 + 1);
        for dx in 0..dw_u {
            let x0 = ((dx as f64) * scale_x).floor() as usize;
            let x1 = (((dx + 1) as f64) * scale_x).ceil() as usize;
            let x1 = x1.min(sw_u).max(x0 + 1);

            let mut r_sum = 0u32;
            let mut g_sum = 0u32;
            let mut b_sum = 0u32;
            let mut count = 0u32;

            for sy in y0..y1 {
                let row_off = sy * sw_u;
                for sx in x0..x1 {
                    let idx = (row_off + sx) * 4;
                    r_sum += src[idx] as u32;
                    g_sum += src[idx + 1] as u32;
                    b_sum += src[idx + 2] as u32;
                    count += 1;
                }
            }

            let out_idx = (dy * dw_u + dx) * 4;
            dst[out_idx] = (r_sum / count) as u8;
            dst[out_idx + 1] = (g_sum / count) as u8;
            dst[out_idx + 2] = (b_sum / count) as u8;
            dst[out_idx + 3] = 255;
        }
    }
    dst
}

fn resize_gif_if_needed(
    bytes: &[u8],
    max_w: u16,
    max_h: u16,
) -> Result<(Vec<u8>, u16, u16, bool), String> {
    let (src_w, src_h) =
        parse_gif_dimensions(bytes).ok_or_else(|| "Invalid GIF header".to_string())?;
    if src_w <= max_w && src_h <= max_h {
        return Ok((bytes.to_vec(), src_w, src_h, false));
    }

    let scale = (max_w as f64 / src_w as f64).min(max_h as f64 / src_h as f64);
    let dst_w = ((src_w as f64 * scale).round() as u16).clamp(1, max_w);
    let dst_h = ((src_h as f64 * scale).round() as u16).clamp(1, max_h);

    let mut opts = gif::DecodeOptions::new();
    opts.set_color_output(gif::ColorOutput::RGBA);
    let mut decoder = opts
        .read_info(std::io::Cursor::new(bytes))
        .map_err(|e| format!("GIF decode init failed: {e}"))?;

    let cw = decoder.width().max(src_w) as usize;
    let ch = decoder.height().max(src_h) as usize;
    let bg_rgba: [u8; 4] = [0x1E, 0x29, 0x3B, 0xFF];
    let mut canvas = vec![0u8; cw * ch * 4];
    for px in canvas.chunks_exact_mut(4) {
        px.copy_from_slice(&bg_rgba);
    }

    let mut out_bytes = Vec::new();
    {
        let mut encoder = gif::Encoder::new(&mut out_bytes, dst_w, dst_h, &[])
            .map_err(|e| format!("GIF encode init failed: {e}"))?;
        encoder
            .set_repeat(gif::Repeat::Infinite)
            .map_err(|e| format!("GIF repeat failed: {e}"))?;

        while let Some(frame) = decoder
            .read_next_frame()
            .map_err(|e| format!("GIF frame decode failed: {e}"))?
        {
            let prev_snapshot = if frame.dispose == gif::DisposalMethod::Previous {
                Some(canvas.clone())
            } else {
                None
            };

            let fw = frame.width as usize;
            let fh = frame.height as usize;
            let fl = frame.left as usize;
            let ft = frame.top as usize;

            for fy in 0..fh {
                let cy = ft + fy;
                if cy >= ch {
                    break;
                }
                for fx in 0..fw {
                    let cx = fl + fx;
                    if cx >= cw {
                        break;
                    }
                    let sidx = (fy * fw + fx) * 4;
                    let didx = (cy * cw + cx) * 4;
                    let a = frame.buffer[sidx + 3] as u32;
                    if a == 255 {
                        canvas[didx] = frame.buffer[sidx];
                        canvas[didx + 1] = frame.buffer[sidx + 1];
                        canvas[didx + 2] = frame.buffer[sidx + 2];
                    } else if a > 0 {
                        let inv = 255 - a;
                        canvas[didx] = ((frame.buffer[sidx] as u32 * a + canvas[didx] as u32 * inv) / 255) as u8;
                        canvas[didx + 1] = ((frame.buffer[sidx + 1] as u32 * a + canvas[didx + 1] as u32 * inv) / 255) as u8;
                        canvas[didx + 2] = ((frame.buffer[sidx + 2] as u32 * a + canvas[didx + 2] as u32 * inv) / 255) as u8;
                    }
                }
            }

            let mut dst_rgba = downsample_rgba(&canvas, cw as u16, ch as u16, dst_w, dst_h);
            let mut out_frame = gif::Frame::from_rgba_speed(dst_w, dst_h, &mut dst_rgba, 10);
            out_frame.delay = frame.delay.max(3);
            out_frame.dispose = gif::DisposalMethod::Keep;
            encoder
                .write_frame(&out_frame)
                .map_err(|e| format!("GIF frame encode failed: {e}"))?;

            if frame.dispose == gif::DisposalMethod::Background {
                for fy in 0..fh {
                    let cy = ft + fy;
                    if cy >= ch {
                        break;
                    }
                    for fx in 0..fw {
                        let cx = fl + fx;
                        if cx >= cw {
                            break;
                        }
                        let didx = (cy * cw + cx) * 4;
                        canvas[didx..didx + 4].copy_from_slice(&bg_rgba);
                    }
                }
            } else if let Some(prev) = prev_snapshot {
                canvas = prev;
            }
        }
    }

    Ok((out_bytes, dst_w, dst_h, true))
}

fn make_safe_sd_gif_name(stamp: u64) -> String {
    format!("g_{stamp}.gif")
}

fn make_safe_sd_jpg_name(stamp: u64) -> String {
    format!("m_{stamp}.jpg")
}

/// Inspect JPEG SOF markers to extract (width, height, is_baseline_sof0).
fn parse_jpeg_baseline_dimensions(bytes: &[u8]) -> Option<(u16, u16, bool)> {
    if bytes.len() < 4 || bytes[0] != 0xFF || bytes[1] != 0xD8 {
        return None;
    }
    let mut i = 2usize;
    while i + 3 < bytes.len() {
        while i < bytes.len() && bytes[i] != 0xFF {
            i += 1;
        }
        while i < bytes.len() && bytes[i] == 0xFF {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        let marker = bytes[i];
        i += 1;
        if marker == 0xD9 || marker == 0xDA {
            break;
        }
        if marker == 0x00 || marker == 0x01 || (0xD0..=0xD7).contains(&marker) {
            continue;
        }
        if i + 1 >= bytes.len() {
            break;
        }
        let seg_len = u16::from_be_bytes([bytes[i], bytes[i + 1]]) as usize;
        if seg_len < 2 || i + seg_len > bytes.len() {
            break;
        }
        if matches!(marker, 0xC0 | 0xC1 | 0xC2 | 0xC3 | 0xC5 | 0xC6 | 0xC7 | 0xC9 | 0xCA | 0xCB | 0xCD | 0xCE | 0xCF) {
            if seg_len >= 7 {
                let h = u16::from_be_bytes([bytes[i + 3], bytes[i + 4]]);
                let w = u16::from_be_bytes([bytes[i + 5], bytes[i + 6]]);
                if w > 0 && h > 0 {
                    return Some((w, h, marker == 0xC0));
                }
            }
            return None;
        }
        i += seg_len;
    }
    None
}

/// Decode JPEG/PNG/WebP and ensure Baseline JPEG fitting within max_w x max_h.
fn prepare_baseline_jpeg_if_needed(
    bytes: &[u8],
    max_w: u16,
    max_h: u16,
) -> Result<(Vec<u8>, u16, u16, bool), String> {
    if let Some((w, h, is_baseline)) = parse_jpeg_baseline_dimensions(bytes) {
        if is_baseline && w <= max_w && h <= max_h {
            return Ok((bytes.to_vec(), w, h, false));
        }
    }

    let img = image::load_from_memory(bytes).map_err(|e| format!("Image decode failed: {e}"))?;
    let (sw, sh) = (img.width(), img.height());
    if sw == 0 || sh == 0 {
        return Err("Invalid image dimensions".to_string());
    }

    let resized_img = if sw > max_w as u32 || sh > max_h as u32 {
        img.resize(max_w as u32, max_h as u32, image::imageops::FilterType::Lanczos3)
    } else {
        img
    };

    let (dw, dh) = (resized_img.width() as u16, resized_img.height() as u16);
    let mut rgb = image::RgbImage::from_pixel(dw as u32, dh as u32, image::Rgb([0x1E, 0x29, 0x3B]));
    let rgba = resized_img.to_rgba8();
    for (x, y, px) in rgba.enumerate_pixels() {
        let a = px[3] as u32;
        if a == 255 {
            rgb.put_pixel(x, y, image::Rgb([px[0], px[1], px[2]]));
        } else if a > 0 {
            let inv = 255 - a;
            let bg = rgb.get_pixel(x, y);
            let r = ((px[0] as u32 * a + bg[0] as u32 * inv) / 255) as u8;
            let g = ((px[1] as u32 * a + bg[1] as u32 * inv) / 255) as u8;
            let b = ((px[2] as u32 * a + bg[2] as u32 * inv) / 255) as u8;
            rgb.put_pixel(x, y, image::Rgb([r, g, b]));
        }
    }

    let mut out = Vec::new();
    let mut encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 90);
    encoder
        .encode_image(&image::DynamicImage::ImageRgb8(rgb))
        .map_err(|e| format!("JPEG encode failed: {e}"))?;

    Ok((out, dw, dh, sw > max_w as u32 || sh > max_h as u32))
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

fn build_multipart_media_body(
    boundary: &str,
    filename: &str,
    content_type: &str,
    bytes: &[u8],
) -> Vec<u8> {
    let mut out = Vec::with_capacity(bytes.len() + 256);
    let header = format!(
        "--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{filename}\"\r\nContent-Type: {content_type}\r\n\r\n"
    );
    out.extend_from_slice(header.as_bytes());
    out.extend_from_slice(bytes);
    out.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());
    out
}

fn build_multipart_gif_body(boundary: &str, filename: &str, bytes: &[u8]) -> Vec<u8> {
    build_multipart_media_body(boundary, filename, "image/gif", bytes)
}

fn detect_lan_ipv4() -> Option<String> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    if socket.connect("192.168.0.1:80").is_err() {
        socket.connect("8.8.8.8:80").ok()?;
    }
    let ip = socket.local_addr().ok()?.ip();
    if ip.is_loopback() {
        return None;
    }
    Some(ip.to_string())
}

fn open_db(db_path: &Path) -> rusqlite::Result<Connection> {
    let conn = Connection::open(db_path)?;
    conn.busy_timeout(StdDuration::from_secs(5))?;
    Ok(conn)
}

fn init_db(db_path: &Path) -> rusqlite::Result<()> {
    let conn = open_db(db_path)?;
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS sensor_data (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            timestamp TEXT NOT NULL,
            temperature REAL NOT NULL,
            humidity REAL NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_sensor_ts_temp ON sensor_data(timestamp, temperature);
        CREATE INDEX IF NOT EXISTS idx_sensor_temp ON sensor_data(temperature, timestamp);",
    )
}

fn insert_to_db(db_path: &Path, timestamp: &str, temperature: f64, humidity: f64) -> rusqlite::Result<()> {
    let conn = open_db(db_path)?;
    conn.execute(
        "INSERT INTO sensor_data (timestamp, temperature, humidity) VALUES (?1, ?2, ?3)",
        params![timestamp, temperature, humidity],
    )?;
    Ok(())
}

fn epoch_to_hour_timestamp(epoch: i64) -> Option<String> {
    if epoch < 1_700_000_000 {
        return None;
    }
    let dt = Local.timestamp_opt(epoch, 0).single()?;
    Some(dt.format("%Y-%m-%d %H:00:00").to_string())
}

fn insert_hourly_if_missing(
    conn: &Connection,
    timestamp: &str,
    temperature: f64,
    humidity: f64,
) -> rusqlite::Result<bool> {
    let exists: Option<i64> = conn
        .query_row(
            "SELECT 1 FROM sensor_data WHERE timestamp = ?1 LIMIT 1",
            params![timestamp],
            |row| row.get(0),
        )
        .optional()?;
    if exists.is_some() {
        return Ok(false);
    }
    conn.execute(
        "INSERT INTO sensor_data (timestamp, temperature, humidity) VALUES (?1, ?2, ?3)",
        params![timestamp, temperature, humidity],
    )?;
    Ok(true)
}

fn insert_if_missing_to_db(
    db_path: &Path,
    timestamp: &str,
    temperature: f64,
    humidity: f64,
) -> rusqlite::Result<bool> {
    let conn = open_db(db_path)?;
    insert_hourly_if_missing(&conn, timestamp, temperature, humidity)
}

fn insert_offline_batch(
    db_path: &Path,
    records: &[OfflineRecord],
) -> rusqlite::Result<(usize, usize)> {
    let conn = open_db(db_path)?;
    let tx = conn.unchecked_transaction()?;
    let mut inserted = 0usize;
    let mut skipped = 0usize;
    for r in records {
        if !r.temperature.is_finite()
            || !(-50.0..=100.0).contains(&r.temperature)
            || !r.humidity.is_finite()
            || !(0.0..=100.0).contains(&r.humidity)
        {
            skipped += 1;
            continue;
        }
        let Some(ts) = epoch_to_hour_timestamp(r.epoch) else {
            skipped += 1;
            continue;
        };
        if insert_hourly_if_missing(&tx, &ts, r.temperature, r.humidity)? {
            inserted += 1;
        } else {
            skipped += 1;
        }
    }
    tx.commit()?;
    Ok((inserted, skipped))
}

fn fetch_recent_data(db_path: &Path) -> rusqlite::Result<Vec<DataPoint>> {
    let conn = open_db(db_path)?;
    let mut stmt = conn.prepare(
        "SELECT timestamp, temperature, humidity FROM sensor_data ORDER BY timestamp DESC, id DESC LIMIT 24",
    )?;
    let mut rows = stmt
        .query_map([], |row| {
            Ok(DataPoint {
                timestamp: row.get(0)?,
                temperature: row.get(1)?,
                humidity: row.get(2)?,
                min_temp: None,
                max_temp: None,
            })
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    rows.reverse();
    Ok(rows)
}

/// Fetch daily averages (with min/max temperature) over the past `days` days.
fn fetch_daily_data(
    db_path: &Path,
    days: i64,
    now: DateTime<Local>,
) -> rusqlite::Result<Vec<DataPoint>> {
    let conn = open_db(db_path)?;
    let cutoff = (now - Duration::days((days - 1).max(0)))
        .format("%Y-%m-%d 00:00:00")
        .to_string();
    let mut stmt = conn.prepare(
        "SELECT substr(timestamp, 1, 10) AS day,
                AVG(temperature) AS avg_t,
                AVG(humidity) AS avg_h,
                MIN(temperature) AS min_t,
                MAX(temperature) AS max_t
         FROM sensor_data
         WHERE timestamp >= ?1
         GROUP BY day
         ORDER BY day ASC",
    )?;
    let rows = stmt
        .query_map(params![cutoff], |row| {
            Ok(DataPoint {
                timestamp: row.get(0)?,
                temperature: row.get(1)?,
                humidity: row.get(2)?,
                min_temp: Some(row.get(3)?),
                max_temp: Some(row.get(4)?),
            })
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(rows)
}

fn build_csv_export(db_path: &Path, range: &str, now: DateTime<Local>) -> rusqlite::Result<String> {
    let mut out = String::from("\u{FEFF}");
    match range {
        "7d" | "30d" => {
            let days = if range == "30d" { 30 } else { 7 };
            let rows = fetch_daily_data(db_path, days, now)?;
            out.push_str("date,avg_temp_c,min_temp_c,max_temp_c,avg_humidity_pct\r\n");
            for r in rows {
                let min_t = r.min_temp.unwrap_or(r.temperature);
                let max_t = r.max_temp.unwrap_or(r.temperature);
                out.push_str(&format!(
                    "{},{:.2},{:.2},{:.2},{:.2}\r\n",
                    r.timestamp, r.temperature, min_t, max_t, r.humidity
                ));
            }
        }
        "all" => {
            let conn = open_db(db_path)?;
            let mut stmt = conn.prepare(
                "SELECT timestamp, temperature, humidity FROM sensor_data ORDER BY timestamp ASC, id ASC",
            )?;
            let mut rows = stmt.query([])?;
            out.push_str("timestamp,temperature_c,humidity_pct\r\n");
            while let Some(row) = rows.next()? {
                let ts: String = row.get(0)?;
                let t: f64 = row.get(1)?;
                let h: f64 = row.get(2)?;
                out.push_str(&format!("{ts},{t:.2},{h:.2}\r\n"));
            }
        }
        _ => {
            let rows = fetch_recent_data(db_path)?;
            out.push_str("timestamp,temperature_c,humidity_pct\r\n");
            for r in rows {
                out.push_str(&format!(
                    "{},{:.2},{:.2}\r\n",
                    r.timestamp, r.temperature, r.humidity
                ));
            }
        }
    }
    Ok(out)
}

fn fetch_max_min(conn: &Connection, prefix: Option<&str>) -> rusqlite::Result<RangeStats> {
    let (max_row, min_row) = if let Some(p) = prefix {
        let end_bound = format!("{p}\u{ffff}");
        let max_row = conn
            .query_row(
                "SELECT timestamp, temperature FROM sensor_data WHERE timestamp >= ?1 AND timestamp <= ?2 ORDER BY temperature DESC LIMIT 1",
                params![p, end_bound],
                |row| Ok(TempPoint { time: row.get(0)?, temp: row.get(1)? }),
            )
            .optional()?;
        let min_row = conn
            .query_row(
                "SELECT timestamp, temperature FROM sensor_data WHERE timestamp >= ?1 AND timestamp <= ?2 ORDER BY temperature ASC LIMIT 1",
                params![p, end_bound],
                |row| Ok(TempPoint { time: row.get(0)?, temp: row.get(1)? }),
            )
            .optional()?;
        (max_row, min_row)
    } else {
        let max_row = conn
            .query_row(
                "SELECT timestamp, temperature FROM sensor_data ORDER BY temperature DESC LIMIT 1",
                [],
                |row| Ok(TempPoint { time: row.get(0)?, temp: row.get(1)? }),
            )
            .optional()?;
        let min_row = conn
            .query_row(
                "SELECT timestamp, temperature FROM sensor_data ORDER BY temperature ASC LIMIT 1",
                [],
                |row| Ok(TempPoint { time: row.get(0)?, temp: row.get(1)? }),
            )
            .optional()?;
        (max_row, min_row)
    };
    Ok(RangeStats {
        max: max_row,
        min: min_row,
    })
}

fn fetch_stats(db_path: &Path, now: DateTime<Local>) -> rusqlite::Result<StatsResponse> {
    let conn = open_db(db_path)?;
    let today_str = now.format("%Y-%m-%d").to_string();
    let month_str = now.format("%Y-%m").to_string();
    Ok(StatsResponse {
        today: fetch_max_min(&conn, Some(&today_str))?,
        month: fetch_max_min(&conn, Some(&month_str))?,
        all_time: fetch_max_min(&conn, None)?,
    })
}

fn prune_and_push_rolling(
    buf: &mut VecDeque<RollingSample>,
    now_inst: Instant,
    now_local: DateTime<Local>,
    temp: f64,
    hum: f64,
) {
    while let Some(front) = buf.front() {
        if now_inst.saturating_duration_since(front.0) > ROLLING_WINDOW {
            buf.pop_front();
        } else {
            break;
        }
    }
    buf.push_back((now_inst, now_local, temp, hum));
}

fn compute_current_snapshot(buf: &mut VecDeque<RollingSample>, now_inst: Instant) -> CurrentResponse {
    while let Some(front) = buf.front() {
        if now_inst.saturating_duration_since(front.0) > ROLLING_WINDOW {
            buf.pop_front();
        } else {
            break;
        }
    }
    let Some(latest) = buf.back() else {
        return CurrentResponse {
            temperature: None,
            humidity: None,
            timestamp: None,
        };
    };
    let count = buf.len() as f64;
    let avg_t = buf.iter().map(|s| s.2).sum::<f64>() / count;
    let avg_h = buf.iter().map(|s| s.3).sum::<f64>() / count;
    CurrentResponse {
        temperature: Some(avg_t),
        humidity: Some(avg_h),
        timestamp: Some(latest.1.format("%Y-%m-%d %H:%M:%S").to_string()),
    }
}

fn find_arduino_port() -> Option<String> {
    let ports = serialport::available_ports().ok()?;
    for p in ports {
        let (vid_match, desc) = match &p.port_type {
            SerialPortType::UsbPort(info) => {
                let vid_match = ARDUINO_VIDS.contains(&info.vid);
                let text = format!(
                    "{} {} {}",
                    info.manufacturer.as_deref().unwrap_or(""),
                    info.product.as_deref().unwrap_or(""),
                    p.port_name
                )
                .to_lowercase();
                (vid_match, text)
            }
            _ => (false, p.port_name.to_lowercase()),
        };
        if vid_match || ARDUINO_IDENTIFIERS.iter().any(|id| desc.contains(id)) {
            return Some(p.port_name);
        }
    }
    None
}

fn parse_raw_line(line: &str) -> Option<(f64, f64)> {
    let trimmed = line.trim();
    if !trimmed.starts_with("RAW_T:") {
        return None;
    }
    let mut parts = trimmed.split(',');
    let t_str = parts.next()?.split(':').nth(1)?;
    let h_str = parts.next()?.split(':').nth(1)?;
    let temp = t_str.trim().parse::<f64>().ok()?;
    let hum = h_str.trim().parse::<f64>().ok()?;
    if temp.is_finite() && hum.is_finite() {
        Some((temp, hum))
    } else {
        None
    }
}

fn sleep_interruptible(stop: &AtomicBool, total: StdDuration) -> bool {
    let mut elapsed = StdDuration::ZERO;
    let step = StdDuration::from_millis(100);
    while elapsed < total {
        if stop.load(Ordering::Relaxed) {
            return false;
        }
        let chunk = (total - elapsed).min(step);
        thread::sleep(chunk);
        elapsed += chunk;
    }
    !stop.load(Ordering::Relaxed)
}

fn phonebox_push_worker(rx: mpsc::Receiver<(f64, f64)>, stop: Arc<AtomicBool>, logger: Logger) {
    let agent = ureq::AgentBuilder::new()
        .timeout(StdDuration::from_secs(3))
        .build();
    let temp_url = format!("{PHONEBOX_URL}/api/push/dht22_temp?ttl={PUSH_TTL_SECS}");
    let hum_url = format!("{PHONEBOX_URL}/api/push/dht22_hum?ttl={PUSH_TTL_SECS}");
    let mut last_push = Instant::now() - PUSH_INTERVAL;
    let mut pending: Option<(f64, f64)> = None;
    let mut was_unreachable = false;

    while !stop.load(Ordering::Relaxed) {
        let wait = if pending.is_some() {
            PUSH_INTERVAL
                .saturating_sub(last_push.elapsed())
                .min(StdDuration::from_millis(250))
        } else {
            StdDuration::from_millis(500)
        };

        if wait.is_zero() {
            if let Ok(newer) = rx.try_recv() {
                pending = Some(newer);
            }
        } else if let Ok(sample) = rx.recv_timeout(wait) {
            pending = Some(sample);
        }

        while let Ok(newer) = rx.try_recv() {
            pending = Some(newer);
        }

        if let Some((temp, hum)) = pending {
            if last_push.elapsed() < PUSH_INTERVAL {
                continue;
            }
            pending = None;
            last_push = Instant::now();

            let temp_body = format!("{temp:.1}");
            let hum_body = format!("{hum:.1}");
            let t_res = agent
                .post(&temp_url)
                .set("Content-Type", "application/json")
                .send_string(&temp_body);
            let h_res = agent
                .post(&hum_url)
                .set("Content-Type", "application/json")
                .send_string(&hum_body);

            match (t_res, h_res) {
                (Ok(_), Ok(_)) => was_unreachable = false,
                (r1, r2) => {
                    if !was_unreachable {
                        if let Err(e) = r1 {
                            logger.log("WARN", &format!("PhoneBox temp push failed: {e}"));
                        }
                        if let Err(e) = r2 {
                            logger.log("WARN", &format!("PhoneBox hum push failed: {e}"));
                        }
                        was_unreachable = true;
                    }
                }
            }
        }
    }
}

fn record_sensor_sample(
    temp: f64,
    hum: f64,
    data_buffer: &Arc<Mutex<Vec<(f64, f64)>>>,
    rolling_buffer: &RollingBuffer,
    push_tx: &mpsc::Sender<(f64, f64)>,
    proxy: &EventLoopProxy<UserEvent>,
    last_tooltip: &mut Instant,
) {
    if let Ok(mut buf) = data_buffer.lock() {
        if buf.len() >= MAX_BUFFER_CAP {
            buf.remove(0);
        }
        buf.push((temp, hum));
    }
    if let Ok(mut rbuf) = rolling_buffer.lock() {
        prune_and_push_rolling(&mut rbuf, Instant::now(), Local::now(), temp, hum);
    }
    let _ = push_tx.send((temp, hum));
    if last_tooltip.elapsed() >= TOOLTIP_INTERVAL {
        *last_tooltip = Instant::now();
        let _ = proxy.send_event(UserEvent::Tooltip(format!(
            "DHT22: {temp:.1}°C | {hum:.1}%"
        )));
    }
}

fn sensor_worker(
    db_path: PathBuf,
    display_config_path: PathBuf,
    data_buffer: Arc<Mutex<Vec<(f64, f64)>>>,
    rolling_buffer: RollingBuffer,
    board: SharedBoard,
    serial_rx: mpsc::Receiver<Vec<String>>,
    push_tx: mpsc::Sender<(f64, f64)>,
    proxy: EventLoopProxy<UserEvent>,
    stop: Arc<AtomicBool>,
    logger: Logger,
) {
    if let Err(e) = init_db(&db_path) {
        logger.log("ERROR", &format!("Database initialization error: {e}"));
    }

    let mut last_tooltip = Instant::now() - TOOLTIP_INTERVAL;

    while !stop.load(Ordering::Relaxed) {
        while serial_rx.try_recv().is_ok() {}

        let usb_enabled = board
            .lock()
            .map(|rt| rt.state.usb_serial_enabled)
            .unwrap_or(false);
        if !usb_enabled {
            if !sleep_interruptible(&stop, StdDuration::from_secs(2)) {
                return;
            }
            continue;
        }

        let Some(port_name) = find_arduino_port() else {
            if !sleep_interruptible(&stop, StdDuration::from_secs(5)) {
                return;
            }
            continue;
        };

        let port = match serialport::new(&port_name, BAUD_RATE)
            .dtr_on_open(true)
            .timeout(StdDuration::from_millis(100))
            .open()
        {
            Ok(p) => p,
            Err(e) => {
                logger.log("WARN", &format!("Failed to open serial port {port_name}: {e}"));
                if !sleep_interruptible(&stop, StdDuration::from_secs(2)) {
                    return;
                }
                continue;
            }
        };

        // Wait for Arduino / ESP32 auto-reset after DTR assertion
        if !sleep_interruptible(&stop, StdDuration::from_secs(2)) {
            return;
        }

        let mut reader = BufReader::new(port);
        if let Err(e) = reader.get_mut().write_all(b"S") {
            logger.log("WARN", &format!("Serial write 'S' failed on {port_name}: {e}"));
            if !sleep_interruptible(&stop, StdDuration::from_secs(2)) {
                return;
            }
            continue;
        }

        // Discard any commands queued before connect; sync directly from authoritative BoardRuntime
        while serial_rx.try_recv().is_ok() {}
        let pc_url = detect_lan_ipv4().map(|ip| format!("http://{ip}:5000"));
        let sync_lines = if let Ok(mut rt) = board.lock() {
            rt.state.usb_connected = true;
            let snap = rt.snapshot();
            format_full_sync_commands(&snap, pc_url.as_deref())
        } else {
            Vec::new()
        };
        let mut sync_failed = false;
        for line in sync_lines {
            if let Err(e) = reader.get_mut().write_all(line.as_bytes()) {
                logger.log("WARN", &format!("Display sync failed on {port_name}: {e}"));
                sync_failed = true;
                break;
            }
        }
        let _ = reader.get_mut().flush();
        if sync_failed {
            if let Ok(mut rt) = board.lock() {
                rt.state.usb_connected = false;
                let _ = rt.snapshot();
            }
            continue;
        }

        let mut last_hb = Instant::now();
        let mut raw_buf = Vec::with_capacity(128);

        while !stop.load(Ordering::Relaxed) {
            let mut write_failed = false;
            while let Ok(lines) = serial_rx.try_recv() {
                for line in lines {
                    if let Err(e) = reader.get_mut().write_all(line.as_bytes()) {
                        logger.log("WARN", &format!("Display command write failed on {port_name}: {e}"));
                        write_failed = true;
                        break;
                    }
                }
                if write_failed {
                    break;
                }
            }
            if write_failed {
                break;
            }
            let _ = reader.get_mut().flush();

            if last_hb.elapsed() >= StdDuration::from_secs(5) {
                if let Err(e) = reader.get_mut().write_all(b"P") {
                    logger.log("WARN", &format!("Serial heartbeat failed on {port_name}: {e}"));
                    break;
                }
                last_hb = Instant::now();
            }

            raw_buf.clear();
            match reader.read_until(b'\n', &mut raw_buf) {
                Ok(0) => break,
                Ok(_) => {
                    if raw_buf.len() > 4096 {
                        raw_buf.clear();
                        continue;
                    }
                    let line = String::from_utf8_lossy(&raw_buf);
                    let trimmed = line.trim();
                    if let Some(ip) = trimmed.strip_prefix("WIFI_IP:") {
                        let ip = ip.trim();
                        if !ip.is_empty() && ip != "0.0.0.0" {
                            if let Ok(mut rt) = board.lock() {
                                if rt.state.esp_ip.as_deref() != Some(ip) {
                                    rt.state.esp_ip = Some(ip.to_string());
                                    let _ = save_board_config(&display_config_path, &rt.to_persisted());
                                }
                            }
                        }
                    } else if let Some((temp, hum)) = parse_raw_line(&line) {
                        record_sensor_sample(
                            temp,
                            hum,
                            &data_buffer,
                            &rolling_buffer,
                            &push_tx,
                            &proxy,
                            &mut last_tooltip,
                        );
                    }
                }
                Err(ref e) if e.kind() == std::io::ErrorKind::TimedOut => continue,
                Err(e) => {
                    logger.log("WARN", &format!("Serial read error on {port_name}: {e}"));
                    break;
                }
            }
        }

        if let Ok(mut rt) = board.lock() {
            rt.state.usb_connected = false;
            let _ = rt.snapshot();
        }
    }
}

fn average_and_save_worker(
    db_path: PathBuf,
    data_buffer: Arc<Mutex<Vec<(f64, f64)>>>,
    stop: Arc<AtomicBool>,
    logger: Logger,
) {
    while !stop.load(Ordering::Relaxed) {
        let now = Local::now();
        let next_hour = (now + Duration::hours(1))
            .with_minute(0)
            .and_then(|t| t.with_second(0))
            .and_then(|t| t.with_nanosecond(0))
            .unwrap_or_else(|| now + Duration::hours(1));

        while !stop.load(Ordering::Relaxed) {
            let current = Local::now();
            if current >= next_hour {
                break;
            }
            let remaining_ms = (next_hour - current).num_milliseconds().clamp(10, 1000) as u64;
            thread::sleep(StdDuration::from_millis(remaining_ms));
        }

        if stop.load(Ordering::Relaxed) {
            return;
        }

        let samples = {
            let Ok(mut buf) = data_buffer.lock() else {
                continue;
            };
            if buf.is_empty() {
                continue;
            }
            std::mem::take(&mut *buf)
        };

        let count = samples.len() as f64;
        let avg_t = samples.iter().map(|(t, _)| *t).sum::<f64>() / count;
        let avg_h = samples.iter().map(|(_, h)| *h).sum::<f64>() / count;
        let timestamp = next_hour.format("%Y-%m-%d %H:00:00").to_string();

        if let Err(e) = insert_if_missing_to_db(&db_path, &timestamp, avg_t, avg_h) {
            logger.log("ERROR", &format!("Database write failed: {e}"));
            if let Ok(mut buf) = data_buffer.lock() {
                let mut combined = samples;
                combined.extend(buf.drain(..));
                if combined.len() > MAX_BUFFER_CAP {
                    let drop_count = combined.len() - MAX_BUFFER_CAP;
                    combined.drain(..drop_count);
                }
                *buf = combined;
            }
        }
    }
}

fn make_header(name: &[u8], value: &[u8]) -> Header {
    Header::from_bytes(name, value).expect("valid HTTP header")
}

fn json_response<T: Serialize>(status: u16, body: &T) -> Response<std::io::Cursor<Vec<u8>>> {
    let bytes = serde_json::to_vec(body).unwrap_or_else(|_| b"{}".to_vec());
    Response::from_data(bytes)
        .with_status_code(StatusCode(status))
        .with_header(make_header(b"Content-Type", b"application/json; charset=utf-8"))
        .with_header(make_header(b"Cache-Control", b"no-cache"))
}

fn error_json_response(err: &str) -> Response<std::io::Cursor<Vec<u8>>> {
    #[derive(Serialize)]
    struct ErrBody<'a> {
        error: &'a str,
    }
    json_response(500, &ErrBody { error: err })
}

fn find_header_value(request: &tiny_http::Request, name: &str) -> Option<String> {
    request
        .headers()
        .iter()
        .find(|h| h.field.as_str().as_str().eq_ignore_ascii_case(name))
        .map(|h| h.value.as_str().to_string())
}

fn find_query_param(full_url: &str, key: &str) -> Option<String> {
    let query = full_url.split('?').nth(1)?;
    for pair in query.split('&') {
        let mut kv = pair.splitn(2, '=');
        if kv.next() == Some(key) {
            return Some(percent_decode(kv.next().unwrap_or("")));
        }
    }
    None
}

fn delete_media_items(
    board: &SharedBoard,
    paths: &AppPaths,
    serial_tx: &mpsc::Sender<Vec<String>>,
    logger: &Logger,
    raw_paths: &[String],
) -> usize {
    let clean_paths: Vec<String> = raw_paths
        .iter()
        .take(100)
        .filter_map(|p| sanitize_gif_path(p))
        .filter(|p| folder_from_sd_path(p) != "root")
        .collect();
    if clean_paths.is_empty() {
        return 0;
    }

    let esp_ip = board.lock().ok().and_then(|rt| rt.state.esp_ip.clone());
    let agent = ureq::AgentBuilder::new()
        .timeout(StdDuration::from_secs(5))
        .build();

    for clean_path in &clean_paths {
        if let Some(ref ip) = esp_ip {
            let del_url = format!("http://{ip}/api/gif/delete?path={clean_path}");
            let _ = agent.post(&del_url).send_string("");
        }
        if let Some(cache_file) = preview_cache_path(&paths.gifs_dir, clean_path) {
            let _ = fs::remove_file(cache_file);
        }
    }

    let mut slot_reset = false;
    if let Ok(mut rt) = board.lock() {
        for clean_path in &clean_paths {
            rt.gifs.retain(|m| &m.sd_path != clean_path);
            if &rt.state.cold_gif == clean_path {
                rt.state.cold_gif = default_cold_gif();
                slot_reset = true;
            }
            if &rt.state.comfy_gif == clean_path {
                rt.state.comfy_gif = default_comfy_gif();
                slot_reset = true;
            }
            if &rt.state.hot_gif == clean_path {
                rt.state.hot_gif = default_hot_gif();
                slot_reset = true;
            }
        }
        let _ = save_board_config(&paths.display_config, &rt.to_persisted());
    }

    if slot_reset {
        if let Ok(mut rt) = board.lock() {
            let snap = rt.snapshot();
            let _ = serial_tx.send(vec![format!(
                "G:{}|{}|{}\n",
                snap.cold_gif, snap.comfy_gif, snap.hot_gif
            )]);
            if let Some(ip) = snap.esp_ip.as_deref() {
                push_config_to_esp_wifi(ip, &snap, logger);
            }
        }
    }
    clean_paths.len()
}

fn web_server_worker(
    server: Arc<Server>,
    paths: AppPaths,
    data_buffer: Arc<Mutex<Vec<(f64, f64)>>>,
    rolling_buffer: RollingBuffer,
    board: SharedBoard,
    serial_tx: mpsc::Sender<Vec<String>>,
    push_tx: mpsc::Sender<(f64, f64)>,
    proxy: EventLoopProxy<UserEvent>,
    stop: Arc<AtomicBool>,
    logger: Logger,
) {
    let mut last_wifi_tooltip = Instant::now() - TOOLTIP_INTERVAL;

    while !stop.load(Ordering::Relaxed) {
        let mut request = match server.recv() {
            Ok(req) => req,
            Err(_) => {
                if stop.load(Ordering::Relaxed) {
                    break;
                }
                continue;
            }
        };

        let full_url = request.url().to_string();
        let route = full_url.split('?').next().unwrap_or("/").to_string();
        match (request.method(), route.as_str()) {
            (&Method::Get, "/") => match fs::read(&paths.index_html) {
                Ok(html) => {
                    let resp = Response::from_data(html)
                        .with_status_code(StatusCode(200))
                        .with_header(make_header(b"Content-Type", b"text/html; charset=utf-8"))
                        .with_header(make_header(b"Cache-Control", b"no-cache"));
                    let _ = request.respond(resp);
                }
                Err(e) => {
                    let msg = format!("Failed to load templates/index.html: {e}");
                    logger.log("ERROR", &msg);
                    let _ = request.respond(
                        Response::from_string(msg).with_status_code(StatusCode(500)),
                    );
                }
            },
            (&Method::Get, "/api/current") => {
                let snapshot = match rolling_buffer.lock() {
                    Ok(mut buf) => compute_current_snapshot(&mut buf, Instant::now()),
                    Err(e) => {
                        let msg = format!("/api/current lock error: {e}");
                        logger.log("ERROR", &msg);
                        let _ = request.respond(error_json_response(&msg));
                        continue;
                    }
                };
                let _ = request.respond(json_response(200, &snapshot));
            }
            (&Method::Get, "/api/data") => {
                let range = find_query_param(&full_url, "range").unwrap_or_else(|| "24h".to_string());
                let res = match range.as_str() {
                    "7d" => fetch_daily_data(&paths.db, 7, Local::now()),
                    "30d" => fetch_daily_data(&paths.db, 30, Local::now()),
                    _ => fetch_recent_data(&paths.db),
                };
                match res {
                    Ok(data) => {
                        let _ = request.respond(json_response(200, &data));
                    }
                    Err(e) => {
                        let msg = format!("/api/data error: {e}");
                        logger.log("ERROR", &msg);
                        let _ = request.respond(error_json_response(&msg));
                    }
                }
            },
            (&Method::Get, "/api/export") => {
                let range = find_query_param(&full_url, "range").unwrap_or_else(|| "24h".to_string());
                let safe_range = match range.as_str() {
                    "7d" | "30d" | "all" => range.as_str(),
                    _ => "24h",
                };
                match build_csv_export(&paths.db, safe_range, Local::now()) {
                    Ok(csv) => {
                        let disp = format!("attachment; filename=\"dht22_{safe_range}.csv\"");
                        let resp = Response::from_string(csv)
                            .with_status_code(StatusCode(200))
                            .with_header(make_header(b"Content-Type", b"text/csv; charset=utf-8"))
                            .with_header(make_header(b"Content-Disposition", disp.as_bytes()))
                            .with_header(make_header(b"Cache-Control", b"no-cache"));
                        let _ = request.respond(resp);
                    }
                    Err(e) => {
                        let msg = format!("/api/export error: {e}");
                        logger.log("ERROR", &msg);
                        let _ = request.respond(error_json_response(&msg));
                    }
                }
            },
            (&Method::Get, "/api/stats") => match fetch_stats(&paths.db, Local::now()) {
                Ok(stats) => {
                    let _ = request.respond(json_response(200, &stats));
                }
                Err(e) => {
                    let msg = format!("/api/stats error: {e}");
                    logger.log("ERROR", &msg);
                    let _ = request.respond(error_json_response(&msg));
                }
            },
            (&Method::Get, "/api/display") => match board.lock() {
                Ok(mut rt) => {
                    let snap = rt.snapshot();
                    let _ = request.respond(json_response(200, &snap));
                }
                Err(e) => {
                    let msg = format!("/api/display lock error: {e}");
                    logger.log("ERROR", &msg);
                    let _ = request.respond(error_json_response(&msg));
                }
            },
            (&Method::Post, "/api/display") => {
                let mut body = String::new();
                if let Err(e) = request.as_reader().take(8192).read_to_string(&mut body) {
                    let _ = request.respond(error_json_response(&format!("Read body error: {e}")));
                    continue;
                }
                let Ok(req) = serde_json::from_str::<DisplayUpdateRequest>(&body) else {
                    let _ = request.respond(
                        Response::from_string("Invalid JSON body").with_status_code(StatusCode(400)),
                    );
                    continue;
                };
                if req.mode.is_none()
                    && req.brightness.is_none()
                    && req.cold_max.is_none()
                    && req.hot_min.is_none()
                    && req.cold_gif.is_none()
                    && req.comfy_gif.is_none()
                    && req.hot_gif.is_none()
                    && req.cold_use_folder.is_none()
                    && req.comfy_use_folder.is_none()
                    && req.hot_use_folder.is_none()
                    && req.slide_sec.is_none()
                    && req.slide_shuffle.is_none()
                    && req.schedule_enabled.is_none()
                    && req.sleep_min.is_none()
                    && req.wake_min.is_none()
                {
                    let _ = request.respond(
                        Response::from_string("Empty update request").with_status_code(StatusCode(400)),
                    );
                    continue;
                }
                let cmd = DisplayCommand::UpdateBoard(DisplayUpdateRequestData {
                    mode: req.mode,
                    brightness: req.brightness,
                    cold_max: req.cold_max,
                    hot_min: req.hot_min,
                    cold_gif: req.cold_gif,
                    comfy_gif: req.comfy_gif,
                    hot_gif: req.hot_gif,
                    cold_use_folder: req.cold_use_folder,
                    comfy_use_folder: req.comfy_use_folder,
                    hot_use_folder: req.hot_use_folder,
                    slide_sec: req.slide_sec,
                    slide_shuffle: req.slide_shuffle,
                    schedule_enabled: req.schedule_enabled,
                    sleep_min: req.sleep_min,
                    wake_min: req.wake_min,
                });
                match dispatch_display_command(
                    &board,
                    &serial_tx,
                    &paths.display_config,
                    &logger,
                    cmd,
                ) {
                    Ok(snapshot) => {
                        let _ = request.respond(json_response(200, &snapshot));
                    }
                    Err(msg) => {
                        logger.log("ERROR", &msg);
                        let _ = request.respond(error_json_response(&msg));
                    }
                }
            },
            (&Method::Post, "/api/ingest") => {
                let mut body = String::new();
                if let Err(e) = request.as_reader().take(4096).read_to_string(&mut body) {
                    let _ = request.respond(error_json_response(&format!("Read body error: {e}")));
                    continue;
                }
                let Ok(req) = serde_json::from_str::<IngestRequest>(&body) else {
                    let _ = request.respond(
                        Response::from_string("Invalid JSON body").with_status_code(StatusCode(400)),
                    );
                    continue;
                };
                if !req.temperature.is_finite() || !req.humidity.is_finite() {
                    let _ = request.respond(
                        Response::from_string("Invalid sensor reading").with_status_code(StatusCode(400)),
                    );
                    continue;
                }

                let (snap, ip_changed) = match board.lock() {
                    Ok(mut rt) => {
                        rt.wifi_last_seen = Some(Instant::now());
                        let mut changed = false;
                        if let Some(ref ip) = req.ip {
                            let ip_trim = ip.trim();
                            if !ip_trim.is_empty()
                                && ip_trim != "0.0.0.0"
                                && rt.state.esp_ip.as_deref() != Some(ip_trim)
                            {
                                rt.state.esp_ip = Some(ip_trim.to_string());
                                changed = true;
                            }
                        }
                        if changed {
                            let _ = save_board_config(&paths.display_config, &rt.to_persisted());
                        }
                        let should_record = !rt.state.usb_connected;
                        let snap = rt.snapshot();
                        (snap, should_record)
                    }
                    Err(e) => {
                        let _ = request.respond(error_json_response(&format!("Board lock error: {e}")));
                        continue;
                    }
                };

                if ip_changed {
                    record_sensor_sample(
                        req.temperature,
                        req.humidity,
                        &data_buffer,
                        &rolling_buffer,
                        &push_tx,
                        &proxy,
                        &mut last_wifi_tooltip,
                    );
                }

                let _ = request.respond(json_response(
                    200,
                    &IngestResponse {
                        state: snap,
                        server_time: current_unix_epoch(),
                    },
                ));
            },
            (&Method::Post, "/api/ingest/batch") => {
                let mut body = String::new();
                if let Err(e) = request.as_reader().take(65536).read_to_string(&mut body) {
                    let _ = request.respond(error_json_response(&format!("Read body error: {e}")));
                    continue;
                }
                let Ok(req) = serde_json::from_str::<BatchIngestRequest>(&body) else {
                    let _ = request.respond(
                        Response::from_string("Invalid JSON body").with_status_code(StatusCode(400)),
                    );
                    continue;
                };

                let (inserted, skipped) = match insert_offline_batch(&paths.db, &req.records) {
                    Ok(res) => res,
                    Err(e) => {
                        let msg = format!("Offline batch DB insert failed: {e}");
                        logger.log("ERROR", &msg);
                        let _ = request.respond(error_json_response(&msg));
                        continue;
                    }
                };

                let mut partial_count = 0usize;
                if let Some(ref p) = req.partial {
                    if p.count > 0
                        && p.temperature.is_finite()
                        && (-50.0..=100.0).contains(&p.temperature)
                        && p.humidity.is_finite()
                        && (0.0..=100.0).contains(&p.humidity)
                    {
                        partial_count = p.count.min(1500);
                        if let Ok(mut buf) = data_buffer.lock() {
                            for _ in 0..partial_count {
                                buf.push((p.temperature, p.humidity));
                            }
                            if buf.len() > MAX_BUFFER_CAP {
                                let drop_n = buf.len() - MAX_BUFFER_CAP;
                                buf.drain(..drop_n);
                            }
                        }
                    }
                }

                let snap = match board.lock() {
                    Ok(mut rt) => {
                        rt.wifi_last_seen = Some(Instant::now());
                        let mut changed = false;
                        if let Some(ref ip) = req.ip {
                            let ip_trim = ip.trim();
                            if !ip_trim.is_empty()
                                && ip_trim != "0.0.0.0"
                                && rt.state.esp_ip.as_deref() != Some(ip_trim)
                            {
                                rt.state.esp_ip = Some(ip_trim.to_string());
                                changed = true;
                            }
                        }
                        if inserted > 0 {
                            rt.state.last_offline_sync_count = inserted;
                            rt.state.last_offline_sync_at =
                                Some(Local::now().format("%Y-%m-%d %H:%M:%S").to_string());
                        }
                        if changed {
                            let _ = save_board_config(&paths.display_config, &rt.to_persisted());
                        }
                        rt.snapshot()
                    }
                    Err(e) => {
                        let _ = request
                            .respond(error_json_response(&format!("Board lock error: {e}")));
                        continue;
                    }
                };

                if inserted > 0 || partial_count > 0 {
                    logger.log(
                        "INFO",
                        &format!(
                            "Synced {inserted} offline hourly records from ESP32 SD card ({skipped} skipped, partial={partial_count})"
                        ),
                    );
                }

                let _ = request.respond(json_response(
                    200,
                    &BatchIngestResponse {
                        ok: true,
                        inserted,
                        skipped,
                        server_time: current_unix_epoch(),
                        state: snap,
                    },
                ));
            },
            (&Method::Get, "/api/gifs") => {
                let (esp_ip, wifi_connected, meta_list) = match board.lock() {
                    Ok(mut rt) => {
                        let snap = rt.snapshot();
                        (snap.esp_ip, snap.wifi_connected, rt.gifs.clone())
                    }
                    Err(e) => {
                        let _ = request.respond(error_json_response(&format!("Lock error: {e}")));
                        continue;
                    }
                };

                let mut sd_entries: Vec<EspGifEntry> = Vec::new();
                let mut sd_reachable = false;
                if let Some(ref ip) = esp_ip {
                    let url = format!("http://{ip}/api/gifs");
                    let agent = ureq::AgentBuilder::new()
                        .timeout(StdDuration::from_millis(1500))
                        .build();
                    if let Ok(resp) = agent.get(&url).call() {
                        if let Ok(text) = resp.into_string() {
                            if let Ok(parsed) = serde_json::from_str::<Vec<EspGifEntry>>(&text) {
                                sd_entries = parsed;
                                sd_reachable = true;
                            }
                        }
                    }
                }

                let mut items = Vec::new();
                if sd_reachable {
                    for entry in sd_entries {
                        let meta = meta_list.iter().find(|m| m.sd_path == entry.path);
                        let local_cached = preview_cache_path(&paths.gifs_dir, &entry.path)
                            .map(|p| p.exists())
                            .unwrap_or(false);
                        let (w, h) = meta.map(|m| (Some(m.width), Some(m.height))).unwrap_or((None, None));
                        let oversized = match (w, h) {
                            (Some(ww), Some(hh)) => ww > 168 || hh > 216,
                            _ => false,
                        };
                        items.push(GifListItem {
                            sd_path: entry.path.clone(),
                            folder: folder_from_sd_path(&entry.path),
                            display_name: meta
                                .map(|m| m.display_name.clone())
                                .unwrap_or_else(|| friendly_default_display_name(&entry.path)),
                            width: w,
                            height: h,
                            size_bytes: entry.size,
                            has_preview: local_cached || sd_reachable,
                            oversized,
                        });
                    }
                } else {
                    for m in &meta_list {
                        let has_preview = preview_cache_path(&paths.gifs_dir, &m.sd_path)
                            .map(|p| p.exists())
                            .unwrap_or(false);
                        items.push(GifListItem {
                            sd_path: m.sd_path.clone(),
                            folder: folder_from_sd_path(&m.sd_path),
                            display_name: m.display_name.clone(),
                            width: Some(m.width),
                            height: Some(m.height),
                            size_bytes: m.size_bytes,
                            has_preview,
                            oversized: m.width > 168 || m.height > 216,
                        });
                    }
                }

                let _ = request.respond(json_response(
                    200,
                    &GifListResponse {
                        esp_ip,
                        wifi_connected: wifi_connected || sd_reachable,
                        items,
                    },
                ));
            },
            (&Method::Get, "/api/gifs/preview") => {
                if let Some(raw_path) = find_query_param(&full_url, "path") {
                    let Some(clean_path) = sanitize_gif_path(&raw_path) else {
                        let _ = request.respond(Response::from_string("Invalid path").with_status_code(StatusCode(400)));
                        continue;
                    };
                    let Some(cache_path) = preview_cache_path(&paths.gifs_dir, &clean_path) else {
                        let _ = request.respond(Response::from_string("Invalid path").with_status_code(StatusCode(400)));
                        continue;
                    };
                    let lower = clean_path.to_ascii_lowercase();
                    let content_type: &[u8] = if lower.ends_with(".gif") {
                        b"image/gif"
                    } else {
                        b"image/jpeg"
                    };
                    if let Ok(bytes) = fs::read(&cache_path) {
                        let resp = Response::from_data(bytes)
                            .with_status_code(StatusCode(200))
                            .with_header(make_header(b"Content-Type", content_type))
                            .with_header(make_header(b"Cache-Control", b"max-age=3600"));
                        let _ = request.respond(resp);
                        continue;
                    }

                    let (esp_ip, root_has_meta) = match board.lock() {
                        Ok(rt) => (
                            rt.state.esp_ip.clone(),
                            rt.gifs.iter().any(|m| m.sd_path == clean_path),
                        ),
                        Err(_) => (None, false),
                    };

                    let mut fetched: Option<Vec<u8>> = None;
                    if let Some(ref ip) = esp_ip {
                        let url = format!("http://{ip}/api/gif/file?path={clean_path}");
                        let agent = ureq::AgentBuilder::new()
                            .timeout(StdDuration::from_millis(3500))
                            .build();
                        if let Ok(resp) = agent.get(&url).call() {
                            let mut buf = Vec::new();
                            if resp
                                .into_reader()
                                .take((MAX_GIF_UPLOAD_BYTES + 1) as u64)
                                .read_to_end(&mut buf)
                                .is_ok()
                                && buf.len() <= MAX_GIF_UPLOAD_BYTES
                            {
                                let valid_gif = buf.len() >= 6
                                    && (&buf[0..6] == b"GIF87a" || &buf[0..6] == b"GIF89a");
                                let valid_jpg = buf.len() >= 3
                                    && buf[0] == 0xFF
                                    && buf[1] == 0xD8
                                    && buf[2] == 0xFF;
                                if valid_gif || valid_jpg {
                                    let _ = fs::create_dir_all(&paths.gifs_dir);
                                    let _ = fs::write(&cache_path, &buf);
                                    fetched = Some(buf);
                                }
                            }
                        }
                    }

                    if let Some(bytes) = fetched {
                        let resp = Response::from_data(bytes)
                            .with_status_code(StatusCode(200))
                            .with_header(make_header(b"Content-Type", content_type))
                            .with_header(make_header(b"Cache-Control", b"max-age=3600"));
                        let _ = request.respond(resp);
                        continue;
                    }

                    if folder_from_sd_path(&clean_path) == "root" && !root_has_meta {
                        if let Some(basename) = clean_path.rsplit('/').next() {
                            let fallback_path = paths.gifs_dir.join(basename);
                            if let Ok(bytes) = fs::read(&fallback_path) {
                                let resp = Response::from_data(bytes)
                                    .with_status_code(StatusCode(200))
                                    .with_header(make_header(b"Content-Type", content_type))
                                    .with_header(make_header(b"Cache-Control", b"max-age=3600"));
                                let _ = request.respond(resp);
                                continue;
                            }
                        }
                    }

                    let _ = request.respond(Response::from_string("Not Found").with_status_code(StatusCode(404)));
                    continue;
                }

                let Some(name) = find_query_param(&full_url, "name") else {
                    let _ = request.respond(Response::from_string("Missing name").with_status_code(StatusCode(400)));
                    continue;
                };
                let lower = name.to_ascii_lowercase();
                if name.contains('/') || name.contains('\\') || name.contains("..")
                    || (!lower.ends_with(".gif") && !lower.ends_with(".jpg") && !lower.ends_with(".jpeg"))
                {
                    let _ = request.respond(Response::from_string("Invalid name").with_status_code(StatusCode(400)));
                    continue;
                }
                let content_type: &[u8] = if lower.ends_with(".gif") {
                    b"image/gif"
                } else {
                    b"image/jpeg"
                };
                let file_path = paths.gifs_dir.join(&name);
                match fs::read(&file_path) {
                    Ok(bytes) => {
                        let resp = Response::from_data(bytes)
                            .with_status_code(StatusCode(200))
                            .with_header(make_header(b"Content-Type", content_type))
                            .with_header(make_header(b"Cache-Control", b"max-age=3600"));
                        let _ = request.respond(resp);
                    }
                    Err(_) => {
                        let _ = request.respond(Response::from_string("Not Found").with_status_code(StatusCode(404)));
                    }
                }
            },
            (&Method::Post, "/api/gifs/upload") => {
                let esp_ip = match board.lock() {
                    Ok(rt) => rt.state.esp_ip.clone(),
                    Err(e) => {
                        let _ = request.respond(error_json_response(&format!("Lock error: {e}")));
                        continue;
                    }
                };
                let Some(ip) = esp_ip else {
                    let _ = request.respond(
                        Response::from_string("ยังไม่ทราบ IP ของบอร์ด ESP32 (กรุณารอบอร์ดเชื่อม WiFi)")
                            .with_status_code(StatusCode(503)),
                    );
                    continue;
                };

                let folder_param = find_query_param(&full_url, "folder");
                let folder = sanitize_upload_folder(folder_param.as_deref());

                let mut raw_bytes = Vec::new();
                if let Err(e) = request
                    .as_reader()
                    .take((MAX_GIF_UPLOAD_BYTES + 1) as u64)
                    .read_to_end(&mut raw_bytes)
                {
                    let _ = request.respond(error_json_response(&format!("Read upload error: {e}")));
                    continue;
                }
                if raw_bytes.len() > MAX_GIF_UPLOAD_BYTES {
                    let _ = request.respond(
                        Response::from_string("ไฟล์ใหญ่เกิน 8 MB").with_status_code(StatusCode(413)),
                    );
                    continue;
                }

                let is_gif_hdr = raw_bytes.len() >= 6
                    && (&raw_bytes[0..6] == b"GIF87a" || &raw_bytes[0..6] == b"GIF89a");

                let stamp = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .map(|d| d.as_millis() as u64)
                    .unwrap_or(1);

                let (final_bytes, width, height, ext, content_type) = if is_gif_hdr {
                    match resize_gif_if_needed(&raw_bytes, ZONE1_MAX_W, ZONE1_MAX_H) {
                        Ok((b, w, h, _)) => (b, w, h, "gif", "image/gif"),
                        Err(e) => {
                            let _ = request.respond(
                                Response::from_string(format!("ไฟล์ GIF ไม่ถูกต้อง: {e}"))
                                    .with_status_code(StatusCode(400)),
                            );
                            continue;
                        }
                    }
                } else {
                    match prepare_baseline_jpeg_if_needed(&raw_bytes, ZONE1_MAX_W, ZONE1_MAX_H) {
                        Ok((b, w, h, _)) => (b, w, h, "jpg", "image/jpeg"),
                        Err(e) => {
                            let _ = request.respond(
                                Response::from_string(format!("ไฟล์ภาพไม่ถูกต้อง: {e}"))
                                    .with_status_code(StatusCode(400)),
                            );
                            continue;
                        }
                    }
                };

                let agent = ureq::AgentBuilder::new()
                    .timeout(StdDuration::from_secs(20))
                    .build();
                let sd_paths: Vec<String> = ureq::AgentBuilder::new()
                    .timeout(StdDuration::from_millis(1200))
                    .build()
                    .get(&format!("http://{ip}/api/gifs"))
                    .call()
                    .ok()
                    .and_then(|r| r.into_string().ok())
                    .and_then(|t| serde_json::from_str::<Vec<EspGifEntry>>(&t).ok())
                    .map(|list| list.into_iter().map(|e| e.path).collect())
                    .unwrap_or_default();

                let (safe_name, display_name) = match board.lock() {
                    Ok(rt) => next_auto_media_names(folder, ext, &rt.gifs, &sd_paths, &paths.gifs_dir),
                    Err(e) => {
                        let _ = request.respond(error_json_response(&format!("Lock error: {e}")));
                        continue;
                    }
                };

                let sd_path = format!("/{folder}/{safe_name}");
                let boundary = format!("----DHT22MediaBoundary{stamp}");
                let multipart = build_multipart_media_body(&boundary, &safe_name, content_type, &final_bytes);
                let upload_url = format!("http://{ip}/api/gif/upload?folder={folder}&name={safe_name}");
                let res = agent
                    .post(&upload_url)
                    .set("Content-Type", &format!("multipart/form-data; boundary={boundary}"))
                    .send_bytes(&multipart);

                if let Err(e) = res {
                    let msg = format!("ส่งไฟล์เข้า ESP32 ({ip}) ไม่สำเร็จ: {e}");
                    logger.log("WARN", &msg);
                    let _ = request.respond(error_json_response(&msg));
                    continue;
                }

                let _ = fs::create_dir_all(&paths.gifs_dir);
                let _ = fs::write(paths.gifs_dir.join(&safe_name), &final_bytes);

                let meta = GifMetadata {
                    sd_path: sd_path.clone(),
                    display_name: display_name.clone(),
                    width,
                    height,
                    size_bytes: final_bytes.len() as u64,
                };
                if let Ok(mut rt) = board.lock() {
                    rt.gifs.retain(|m| m.sd_path != sd_path);
                    rt.gifs.push(meta);
                    let _ = save_board_config(&paths.display_config, &rt.to_persisted());
                }

                let _ = request.respond(json_response(
                    200,
                    &GifListItem {
                        sd_path,
                        folder: folder.to_string(),
                        display_name,
                        width: Some(width),
                        height: Some(height),
                        size_bytes: final_bytes.len() as u64,
                        has_preview: true,
                        oversized: width > ZONE1_MAX_W || height > ZONE1_MAX_H,
                    },
                ));
            },
            (&Method::Get, "/api/board/status") => {
                let esp_ip = board.lock().ok().and_then(|rt| rt.state.esp_ip.clone());
                let mut online = false;
                let mut raw_body = None;
                if let Some(ref ip) = esp_ip {
                    let url = format!("http://{ip}/api/status");
                    let agent = ureq::AgentBuilder::new()
                        .timeout(StdDuration::from_millis(1200))
                        .build();
                    if let Ok(resp) = agent.get(&url).call() {
                        if let Ok(text) = resp.into_string() {
                            online = true;
                            raw_body = Some(text);
                        }
                    }
                }
                if let Some(json_str) = raw_body {
                    let resp = Response::from_string(json_str)
                        .with_status_code(StatusCode(200))
                        .with_header(make_header(b"Content-Type", b"application/json; charset=utf-8"))
                        .with_header(make_header(b"Cache-Control", b"no-cache"));
                    let _ = request.respond(resp);
                } else {
                    #[derive(Serialize)]
                    struct OfflineBoardStatus {
                        online: bool,
                    }
                    let _ = request.respond(json_response(200, &OfflineBoardStatus { online }));
                }
            },
            (&Method::Post, "/api/gifs/delete") => {
                let mut body = String::new();
                if let Err(e) = request.as_reader().take(2048).read_to_string(&mut body) {
                    let _ = request.respond(error_json_response(&format!("Read body error: {e}")));
                    continue;
                }
                let Ok(req) = serde_json::from_str::<DeleteGifRequest>(&body) else {
                    let _ = request.respond(Response::from_string("Invalid JSON").with_status_code(StatusCode(400)));
                    continue;
                };
                if sanitize_gif_path(&req.sd_path).is_none() {
                    let _ = request.respond(Response::from_string("Invalid path").with_status_code(StatusCode(400)));
                    continue;
                }
                let deleted = delete_media_items(&board, &paths, &serial_tx, &logger, &[req.sd_path]);
                #[derive(Serialize)]
                struct OkResp {
                    ok: bool,
                    deleted: usize,
                }
                let _ = request.respond(json_response(200, &OkResp { ok: deleted > 0, deleted }));
            },
            (&Method::Post, "/api/gifs/delete_batch") => {
                let mut body = String::new();
                if let Err(e) = request.as_reader().take(16384).read_to_string(&mut body) {
                    let _ = request.respond(error_json_response(&format!("Read body error: {e}")));
                    continue;
                }
                let Ok(req) = serde_json::from_str::<DeleteBatchRequest>(&body) else {
                    let _ = request.respond(Response::from_string("Invalid JSON").with_status_code(StatusCode(400)));
                    continue;
                };
                let deleted = delete_media_items(&board, &paths, &serial_tx, &logger, &req.sd_paths);
                #[derive(Serialize)]
                struct BatchDeleteResp {
                    ok: bool,
                    deleted: usize,
                }
                let _ = request.respond(json_response(200, &BatchDeleteResp { ok: true, deleted }));
            },
            (&Method::Get, _) | (&Method::Post, _) => {
                let _ = request.respond(
                    Response::from_string("Not Found").with_status_code(StatusCode(404)),
                );
            }
            _ => {
                let _ = request.respond(
                    Response::from_string("Method Not Allowed").with_status_code(StatusCode(405)),
                );
            }
        }
    }
}

fn load_tray_icon(path: &Path) -> Icon {
    if let Ok(icon) = Icon::from_path(path, Some((32, 32))) {
        return icon;
    }
    if let Ok(icon) = Icon::from_path(path, None) {
        return icon;
    }
    let rgba = [0u8, 128, 0, 255].repeat(32 * 32);
    Icon::from_rgba(rgba, 32, 32).expect("fallback icon")
}

fn open_dashboard_in_browser(logger: &Logger) {
    if let Err(e) = Command::new("cmd")
        .args(["/C", "start", "", DASHBOARD_URL])
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
    {
        logger.log("WARN", &format!("Failed to open dashboard URL: {e}"));
    }
}

#[derive(Debug)]
enum UserEvent {
    Menu(MenuEvent),
    Tooltip(String),
}

struct TrayApp {
    open_id: MenuId,
    disp_on_id: MenuId,
    disp_bl_off_id: MenuId,
    disp_sleep_id: MenuId,
    bright_ids: Vec<(MenuId, u8)>,
    exit_id: MenuId,
    board: SharedBoard,
    serial_tx: mpsc::Sender<Vec<String>>,
    display_config: PathBuf,
    stop: Arc<AtomicBool>,
    server: Option<Arc<Server>>,
    icon_path: PathBuf,
    logger: Logger,
    tray: Option<TrayIcon>,
    menu: Option<Menu>,
}

impl ApplicationHandler<UserEvent> for TrayApp {
    fn resumed(&mut self, _event_loop: &ActiveEventLoop) {
        if self.tray.is_some() {
            return;
        }
        if let Some(menu) = self.menu.take() {
            match TrayIconBuilder::new()
                .with_menu(Box::new(menu))
                .with_tooltip("DHT22 Data Logger (PhoneBox + Web)")
                .with_icon(load_tray_icon(&self.icon_path))
                .build()
            {
                Ok(tray) => self.tray = Some(tray),
                Err(e) => self.logger.log("WARN", &format!("Tray icon init failed: {e}")),
            }
        }
    }

    fn user_event(&mut self, event_loop: &ActiveEventLoop, event: UserEvent) {
        match event {
            UserEvent::Menu(menu_ev) => {
                if menu_ev.id == self.open_id {
                    open_dashboard_in_browser(&self.logger);
                } else if menu_ev.id == self.disp_on_id {
                    let _ = dispatch_display_command(
                        &self.board,
                        &self.serial_tx,
                        &self.display_config,
                        &self.logger,
                        DisplayCommand::SetMode(DisplayMode::On),
                    );
                } else if menu_ev.id == self.disp_bl_off_id {
                    let _ = dispatch_display_command(
                        &self.board,
                        &self.serial_tx,
                        &self.display_config,
                        &self.logger,
                        DisplayCommand::SetMode(DisplayMode::BacklightOff),
                    );
                } else if menu_ev.id == self.disp_sleep_id {
                    let _ = dispatch_display_command(
                        &self.board,
                        &self.serial_tx,
                        &self.display_config,
                        &self.logger,
                        DisplayCommand::SetMode(DisplayMode::Sleep),
                    );
                } else if let Some((_, pct)) =
                    self.bright_ids.iter().find(|(id, _)| *id == menu_ev.id)
                {
                    let _ = dispatch_display_command(
                        &self.board,
                        &self.serial_tx,
                        &self.display_config,
                        &self.logger,
                        DisplayCommand::SetBrightness(*pct),
                    );
                } else if menu_ev.id == self.exit_id {
                    self.stop.store(true, Ordering::Relaxed);
                    if let Some(server) = &self.server {
                        server.unblock();
                    }
                    self.tray.take();
                    event_loop.exit();
                }
            }
            UserEvent::Tooltip(tip) => {
                if let Some(tray) = &self.tray {
                    let _ = tray.set_tooltip(Some(&tip));
                }
            }
        }
    }

    fn window_event(&mut self, _event_loop: &ActiveEventLoop, _id: WindowId, _event: WindowEvent) {}
}

fn main() {
    let Some(_instance) = SingleInstance::acquire("Local\\DHT22_DataLogger_SingleInstance") else {
        return;
    };

    let paths = AppPaths::from_exe();
    let logger = Logger::new(paths.log.clone());
    let stop = Arc::new(AtomicBool::new(false));
    let data_buffer = Arc::new(Mutex::new(Vec::new()));
    let rolling_buffer: RollingBuffer = Arc::new(Mutex::new(VecDeque::new()));
    let saved_cfg = load_board_config(&paths.display_config);
    let board: SharedBoard = Arc::new(Mutex::new(BoardRuntime::from_config(saved_cfg)));
    let (push_tx, push_rx) = mpsc::channel();
    let (serial_tx, serial_rx) = mpsc::channel::<Vec<String>>();

    let server = match Server::http(DASHBOARD_BIND) {
        Ok(s) => Some(Arc::new(s)),
        Err(e) => {
            logger.log("ERROR", &format!("Failed to bind web dashboard on {DASHBOARD_BIND}: {e}"));
            None
        }
    };

    let event_loop = EventLoop::<UserEvent>::with_user_event()
        .build()
        .expect("failed to create event loop");
    event_loop.set_control_flow(ControlFlow::Wait);

    let menu_proxy = event_loop.create_proxy();
    MenuEvent::set_event_handler(Some(move |ev| {
        let _ = menu_proxy.send_event(UserEvent::Menu(ev));
    }));

    if let Some(srv) = server.as_ref().map(Arc::clone) {
        let web_paths = AppPaths {
            db: paths.db.clone(),
            icon: paths.icon.clone(),
            log: paths.log.clone(),
            index_html: paths.index_html.clone(),
            display_config: paths.display_config.clone(),
            gifs_dir: paths.gifs_dir.clone(),
        };
        let web_buf = Arc::clone(&data_buffer);
        let web_rolling = Arc::clone(&rolling_buffer);
        let web_board = Arc::clone(&board);
        let web_serial_tx = serial_tx.clone();
        let web_push_tx = push_tx.clone();
        let web_proxy = event_loop.create_proxy();
        let web_stop = Arc::clone(&stop);
        let web_logger = logger.clone();
        thread::spawn(move || {
            web_server_worker(
                srv,
                web_paths,
                web_buf,
                web_rolling,
                web_board,
                web_serial_tx,
                web_push_tx,
                web_proxy,
                web_stop,
                web_logger,
            )
        });
    }

    let push_stop = Arc::clone(&stop);
    let push_logger = logger.clone();
    thread::spawn(move || phonebox_push_worker(push_rx, push_stop, push_logger));

    let sensor_db = paths.db.clone();
    let sensor_cfg = paths.display_config.clone();
    let sensor_buf = Arc::clone(&data_buffer);
    let sensor_rolling = Arc::clone(&rolling_buffer);
    let sensor_board = Arc::clone(&board);
    let sensor_proxy = event_loop.create_proxy();
    let sensor_stop = Arc::clone(&stop);
    let sensor_logger = logger.clone();
    thread::spawn(move || {
        sensor_worker(
            sensor_db,
            sensor_cfg,
            sensor_buf,
            sensor_rolling,
            sensor_board,
            serial_rx,
            push_tx,
            sensor_proxy,
            sensor_stop,
            sensor_logger,
        )
    });

    let avg_db = paths.db;
    let avg_buf = data_buffer;
    let avg_stop = Arc::clone(&stop);
    let avg_logger = logger.clone();
    thread::spawn(move || average_and_save_worker(avg_db, avg_buf, avg_stop, avg_logger));

    let menu = Menu::new();
    let open_item = MenuItem::new("Open Dashboard (http://127.0.0.1:5000)", true, None);
    let disp_on_item = MenuItem::new("เปิดหน้าจอ (ON)", true, None);
    let disp_bl_off_item = MenuItem::new("ปิดแค่ไฟจอ (Backlight Off)", true, None);
    let disp_sleep_item = MenuItem::new("ดับจอเลย (Sleep)", true, None);

    let bright_menu = Submenu::new("ความสว่างหน้าจอ", true);
    let mut bright_ids = Vec::new();
    for pct in [100u8, 75, 50, 25, 10] {
        let item = MenuItem::new(format!("{pct}%"), true, None);
        bright_ids.push((item.id().clone(), pct));
        let _ = bright_menu.append(&item);
    }

    let exit_item = MenuItem::new("Exit", true, None);

    let open_id = open_item.id().clone();
    let disp_on_id = disp_on_item.id().clone();
    let disp_bl_off_id = disp_bl_off_item.id().clone();
    let disp_sleep_id = disp_sleep_item.id().clone();
    let exit_id = exit_item.id().clone();

    let _ = menu.append(&open_item);
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&disp_on_item);
    let _ = menu.append(&disp_bl_off_item);
    let _ = menu.append(&disp_sleep_item);
    let _ = menu.append(&bright_menu);
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&exit_item);

    let mut app = TrayApp {
        open_id,
        disp_on_id,
        disp_bl_off_id,
        disp_sleep_id,
        bright_ids,
        exit_id,
        board,
        serial_tx,
        display_config: paths.display_config,
        stop,
        server,
        icon_path: paths.icon,
        logger,
        tray: None,
        menu: Some(menu),
    };
    let _ = event_loop.run_app(&mut app);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_raw_line() {
        assert_eq!(parse_raw_line("RAW_T:28.50,H:65.20\r\n"), Some((28.5, 65.2)));
        assert_eq!(parse_raw_line("  RAW_T: 24.0 , H: 55.5 "), Some((24.0, 55.5)));
        assert_eq!(parse_raw_line("STATUS:OK"), None);
        assert_eq!(parse_raw_line("RAW_T:NaN,H:50.0"), None);
        assert_eq!(parse_raw_line("RAW_T:25.0,H:inf"), None);
        assert_eq!(parse_raw_line("RAW_T:bad"), None);
    }

    #[test]
    fn test_rolling_buffer_average_and_expiry() {
        let mut buf = VecDeque::new();
        let base = Instant::now();
        let ts1 = Local.with_ymd_and_hms(2026, 11, 30, 10, 0, 0).unwrap();
        let ts2 = Local.with_ymd_and_hms(2026, 11, 30, 10, 5, 0).unwrap();

        prune_and_push_rolling(&mut buf, base, ts1, 20.0, 50.0);
        prune_and_push_rolling(&mut buf, base + StdDuration::from_secs(300), ts2, 30.0, 70.0);

        let snap = compute_current_snapshot(&mut buf, base + StdDuration::from_secs(300));
        assert_eq!(
            snap,
            CurrentResponse {
                temperature: Some(25.0),
                humidity: Some(60.0),
                timestamp: Some("2026-11-30 10:05:00".to_string()),
            }
        );

        let snap_after_first_expires =
            compute_current_snapshot(&mut buf, base + StdDuration::from_secs(601));
        assert_eq!(
            snap_after_first_expires,
            CurrentResponse {
                temperature: Some(30.0),
                humidity: Some(70.0),
                timestamp: Some("2026-11-30 10:05:00".to_string()),
            }
        );

        let snap_all_expired =
            compute_current_snapshot(&mut buf, base + StdDuration::from_secs(901));
        assert_eq!(
            snap_all_expired,
            CurrentResponse {
                temperature: None,
                humidity: None,
                timestamp: None,
            }
        );
    }

    #[test]
    fn test_db_recent_data_and_stats() {
        let mut db_path = std::env::temp_dir();
        db_path.push(format!("dht22_test_{}.db", std::process::id()));
        let _ = fs::remove_file(&db_path);

        init_db(&db_path).expect("init_db");

        // 26 rows across previous month, earlier this month, and today
        insert_to_db(&db_path, "2026-10-15 12:00:00", 18.0, 40.0).unwrap();
        insert_to_db(&db_path, "2026-11-10 14:00:00", 35.0, 60.0).unwrap();
        for h in 0..24 {
            let ts = format!("2026-11-30 {h:02}:00:00");
            let temp = 20.0 + h as f64 * 0.5;
            let hum = 50.0 + h as f64;
            insert_to_db(&db_path, &ts, temp, hum).unwrap();
        }

        let recent = fetch_recent_data(&db_path).expect("fetch_recent_data");
        assert_eq!(recent.len(), 24);
        assert_eq!(recent.first().unwrap().timestamp, "2026-11-30 00:00:00");
        assert_eq!(recent.last().unwrap().timestamp, "2026-11-30 23:00:00");

        let now = Local.with_ymd_and_hms(2026, 11, 30, 23, 30, 0).unwrap();
        let stats = fetch_stats(&db_path, now).expect("fetch_stats");
        assert_eq!(
            stats.today.min,
            Some(TempPoint {
                temp: 20.0,
                time: "2026-11-30 00:00:00".to_string()
            })
        );
        assert_eq!(
            stats.today.max,
            Some(TempPoint {
                temp: 31.5,
                time: "2026-11-30 23:00:00".to_string()
            })
        );
        assert_eq!(
            stats.month.max,
            Some(TempPoint {
                temp: 35.0,
                time: "2026-11-10 14:00:00".to_string()
            })
        );
        assert_eq!(
            stats.all_time.min,
            Some(TempPoint {
                temp: 18.0,
                time: "2026-10-15 12:00:00".to_string()
            })
        );

        let _ = fs::remove_file(&db_path);
    }

    #[test]
    fn test_display_config_persistence_and_clamping() {
        let mut cfg_path = std::env::temp_dir();
        cfg_path.push(format!("dht22_disp_test_{}.json", std::process::id()));
        let _ = fs::remove_file(&cfg_path);

        let default_cfg = load_board_config(&cfg_path);
        assert_eq!(default_cfg.brightness, DEFAULT_BRIGHTNESS);
        assert_eq!(default_cfg.cold_max, DEFAULT_COLD_MAX);
        assert_eq!(default_cfg.hot_min, DEFAULT_HOT_MIN);

        // Backward compatibility: legacy file containing only brightness
        fs::write(&cfg_path, r#"{"brightness": 0}"#).unwrap();
        let legacy = load_board_config(&cfg_path);
        assert_eq!(legacy.brightness, 1);
        assert_eq!(legacy.cold_gif, "/cold.gif");

        let mut cfg = PersistedDisplayConfig::default();
        cfg.brightness = 250;
        cfg.cold_max = 31.0;
        cfg.hot_min = 31.1; // enforces minimum 0.5 gap
        save_board_config(&cfg_path, &cfg).unwrap();
        let loaded = load_board_config(&cfg_path);
        assert_eq!(loaded.brightness, 100);
        assert_eq!(loaded.cold_max, 31.0);
        assert_eq!(loaded.hot_min, 31.5);

        let _ = fs::remove_file(&cfg_path);
    }

    #[test]
    fn test_format_display_sync_commands() {
        assert_eq!(
            format_display_sync_commands(DisplayMode::On, 65),
            vec!["D:ON\n".to_string(), "B:65\n".to_string()]
        );
        assert_eq!(
            format_display_sync_commands(DisplayMode::BacklightOff, 40),
            vec!["B:40\n".to_string(), "D:BL_OFF\n".to_string()]
        );
        assert_eq!(
            format_display_sync_commands(DisplayMode::Sleep, 0),
            vec!["B:1\n".to_string(), "D:SLEEP\n".to_string()]
        );
    }

    #[test]
    fn test_daily_startup_defaults_to_on_with_saved_brightness() {
        let mut cfg_path = std::env::temp_dir();
        cfg_path.push(format!("dht22_disp_boot_{}.json", std::process::id()));
        let _ = fs::remove_file(&cfg_path);

        let mut cfg = PersistedDisplayConfig::default();
        cfg.brightness = 35;
        save_board_config(&cfg_path, &cfg).unwrap();

        let runtime = BoardRuntime::from_config(load_board_config(&cfg_path));
        assert_eq!(runtime.state.mode, DisplayMode::On);
        assert_eq!(runtime.state.brightness, 35);

        let _ = fs::remove_file(&cfg_path);
    }

    #[test]
    fn test_gif_dimensions_and_multipart_builder() {
        let valid_gif = b"GIF89a\xa0\x00\xd8\x00\x80\x00\x00";
        assert_eq!(parse_gif_dimensions(valid_gif), Some((160, 216)));
        assert_eq!(parse_gif_dimensions(b"PNG12345678"), None);

        let body = build_multipart_gif_body("BOUND", "g_1.gif", b"GIF89a");
        let text = String::from_utf8_lossy(&body);
        assert!(text.contains("--BOUND\r\n"));
        assert!(text.contains("filename=\"g_1.gif\""));
        assert!(text.contains("GIF89a\r\n--BOUND--\r\n"));
        assert_eq!(percent_decode("%E0%B9%81%E0%B8%A1%E0%B8%A7.gif"), "แมว.gif");
        assert_eq!(make_safe_sd_gif_name(12345), "g_12345.gif");
    }

    #[test]
    fn test_resize_oversized_gif() {
        let mut src_bytes = Vec::new();
        {
            let mut enc = gif::Encoder::new(&mut src_bytes, 400, 400, &[]).unwrap();
            let mut rgba = vec![200u8; 400 * 400 * 4];
            let frame = gif::Frame::from_rgba_speed(400, 400, &mut rgba, 10);
            enc.write_frame(&frame).unwrap();
        }
        let (resized_bytes, w, h, resized) =
            resize_gif_if_needed(&src_bytes, ZONE1_MAX_W, ZONE1_MAX_H).unwrap();
        assert!(resized);
        assert_eq!((w, h), (168, 168));
        assert_eq!(parse_gif_dimensions(&resized_bytes), Some((168, 168)));
    }

    #[test]
    fn test_offline_batch_insert_dedup_and_ordering() {
        let mut db_path = std::env::temp_dir();
        db_path.push(format!("dht22_offline_batch_{}.db", std::process::id()));
        let _ = fs::remove_file(&db_path);

        init_db(&db_path).expect("init_db");

        // Insert a later live hour first to verify chronological sorting
        insert_to_db(&db_path, "2026-12-03 10:00:00", 31.2, 65.0).unwrap();

        let e1 = Local.with_ymd_and_hms(2026, 12, 3, 1, 0, 0).unwrap().timestamp();
        let e2 = Local.with_ymd_and_hms(2026, 12, 3, 2, 0, 0).unwrap().timestamp();
        let e3 = Local.with_ymd_and_hms(2026, 12, 3, 3, 0, 0).unwrap().timestamp();

        let batch = vec![
            OfflineRecord { epoch: e1, temperature: 26.5, humidity: 78.0 },
            OfflineRecord { epoch: e2, temperature: 26.1, humidity: 79.0 },
            OfflineRecord { epoch: e3, temperature: 25.8, humidity: 80.0 },
            OfflineRecord { epoch: 0, temperature: 25.0, humidity: 70.0 },
            OfflineRecord { epoch: e3, temperature: f64::NAN, humidity: 70.0 },
        ];

        let (inserted, skipped) = insert_offline_batch(&db_path, &batch).expect("first batch");
        assert_eq!(inserted, 3);
        assert_eq!(skipped, 2);

        // Re-sending the valid subset must skip all duplicates
        let (ins2, skip2) = insert_offline_batch(&db_path, &batch[..3]).expect("dup batch");
        assert_eq!(ins2, 0);
        assert_eq!(skip2, 3);

        let recent = fetch_recent_data(&db_path).expect("fetch_recent_data");
        assert_eq!(recent.len(), 4);
        assert_eq!(recent[0].timestamp, "2026-12-03 01:00:00");
        assert_eq!(recent[1].timestamp, "2026-12-03 02:00:00");
        assert_eq!(recent[2].timestamp, "2026-12-03 03:00:00");
        assert_eq!(recent[3].timestamp, "2026-12-03 10:00:00");

        let _ = fs::remove_file(&db_path);
    }

    #[test]
    fn test_jpeg_baseline_and_resize() {
        let mut png_bytes = Vec::new();
        {
            let img = image::RgbaImage::from_pixel(400, 400, image::Rgba([40, 120, 220, 255]));
            image::DynamicImage::ImageRgba8(img)
                .write_to(&mut std::io::Cursor::new(&mut png_bytes), image::ImageFormat::Png)
                .unwrap();
        }
        let (jpg_bytes, w, h, resized) =
            prepare_baseline_jpeg_if_needed(&png_bytes, ZONE1_MAX_W, ZONE1_MAX_H).unwrap();
        assert!(resized);
        assert_eq!((w, h), (168, 168));
        assert_eq!(parse_jpeg_baseline_dimensions(&jpg_bytes), Some((168, 168, true)));
        assert_eq!(folder_from_sd_path("/cold/m_1.jpg"), "cold");
        assert_eq!(folder_from_sd_path("/comfy/m_2.jpg"), "comfy");
        assert_eq!(folder_from_sd_path("/hot/m_3.jpg"), "hot");

        let tmp_dir = std::env::temp_dir();
        let empty: Vec<GifMetadata> = Vec::new();
        assert_eq!(
            next_auto_media_names("cold", "jpg", &empty, &[], &tmp_dir),
            ("cold_01.jpg".to_string(), "หนาว_01.jpg".to_string())
        );
        let existing = vec![
            GifMetadata {
                sd_path: "/cold/cold_01.jpg".to_string(),
                display_name: "หนาว_01.jpg".to_string(),
                width: 168,
                height: 216,
                size_bytes: 1000,
            },
            GifMetadata {
                sd_path: "/cold/cold_02.gif".to_string(),
                display_name: "หนาว_02.gif".to_string(),
                width: 168,
                height: 216,
                size_bytes: 2000,
            },
        ];
        assert_eq!(
            next_auto_media_names("cold", "jpg", &existing, &[], &tmp_dir),
            ("cold_03.jpg".to_string(), "หนาว_03.jpg".to_string())
        );
    }

    #[test]
    fn test_daily_aggregation_and_csv_export() {
        let mut db_path = std::env::temp_dir();
        db_path.push(format!("dht22_daily_test_{}.db", std::process::id()));
        let _ = fs::remove_file(&db_path);

        init_db(&db_path).expect("init_db");
        insert_to_db(&db_path, "2026-12-06 10:00:00", 28.0, 60.0).unwrap();
        insert_to_db(&db_path, "2026-12-06 14:00:00", 32.0, 50.0).unwrap();
        insert_to_db(&db_path, "2026-12-08 08:00:00", 29.0, 70.0).unwrap();

        let now = Local.with_ymd_and_hms(2026, 12, 8, 12, 0, 0).unwrap();
        let daily = fetch_daily_data(&db_path, 7, now).expect("fetch_daily_data");
        assert_eq!(daily.len(), 2);
        assert_eq!(daily[0].timestamp, "2026-12-06");
        assert!((daily[0].temperature - 30.0).abs() < 0.01);
        assert_eq!(daily[0].min_temp, Some(28.0));
        assert_eq!(daily[0].max_temp, Some(32.0));
        assert_eq!(daily[1].timestamp, "2026-12-08");

        let csv_7d = build_csv_export(&db_path, "7d", now).expect("csv 7d");
        assert!(csv_7d.contains("date,avg_temp_c,min_temp_c,max_temp_c,avg_humidity_pct"));
        assert!(csv_7d.contains("2026-12-06,30.00,28.00,32.00,55.00"));

        let csv_all = build_csv_export(&db_path, "all", now).expect("csv all");
        assert!(csv_all.contains("2026-12-08 08:00:00,29.00,70.00"));

        let _ = fs::remove_file(&db_path);
    }

    #[test]
    fn test_mood_folder_mode_and_root_gif_protection() {
        let mut cfg_path = std::env::temp_dir();
        cfg_path.push(format!("dht22_folder_mode_test_{}.json", std::process::id()));
        let mut gifs_dir = std::env::temp_dir();
        gifs_dir.push(format!("dht22_gifs_dir_test_{}", std::process::id()));
        let _ = fs::remove_file(&cfg_path);
        let _ = fs::create_dir_all(&gifs_dir);

        // Legacy config without *_use_folder must default all moods to true
        fs::write(&cfg_path, r#"{"brightness": 75, "comfy_gif": "/comfy.gif"}"#).unwrap();
        let loaded_legacy = load_board_config(&cfg_path);
        assert!(loaded_legacy.cold_use_folder);
        assert!(loaded_legacy.comfy_use_folder);
        assert!(loaded_legacy.hot_use_folder);

        let mut runtime = BoardRuntime::from_config(loaded_legacy);
        let logger = Logger::new(std::env::temp_dir().join("dht22_unused.log"));

        let cmd_single = DisplayCommand::UpdateBoard(DisplayUpdateRequestData {
            mode: None,
            brightness: None,
            cold_max: None,
            hot_min: None,
            cold_gif: None,
            comfy_gif: Some("/comfy.gif".to_string()),
            hot_gif: None,
            cold_use_folder: None,
            comfy_use_folder: Some(false),
            hot_use_folder: None,
            slide_sec: None,
            slide_shuffle: None,
            schedule_enabled: None,
            sleep_min: None,
            wake_min: None,
        });
        let (lines, _) = apply_display_command(&mut runtime, cmd_single, &cfg_path, &logger);
        assert!(!runtime.state.comfy_use_folder);
        assert!(lines.contains(&"F:1,0,1\n".to_string()));

        let reloaded = load_board_config(&cfg_path);
        assert!(!reloaded.comfy_use_folder);
        assert!(reloaded.cold_use_folder);

        // Switching back to folder mode persists and emits F:1,1,1
        let cmd_folder = DisplayCommand::UpdateBoard(DisplayUpdateRequestData {
            mode: None,
            brightness: None,
            cold_max: None,
            hot_min: None,
            cold_gif: None,
            comfy_gif: None,
            hot_gif: None,
            cold_use_folder: None,
            comfy_use_folder: Some(true),
            hot_use_folder: None,
            slide_sec: None,
            slide_shuffle: None,
            schedule_enabled: None,
            sleep_min: None,
            wake_min: None,
        });
        let (lines_back, _) = apply_display_command(&mut runtime, cmd_folder, &cfg_path, &logger);
        assert!(runtime.state.comfy_use_folder);
        assert!(lines_back.contains(&"F:1,1,1\n".to_string()));

        assert_eq!(friendly_default_display_name("/cold.gif"), "GIF มาตรฐาน (หนาว)");
        assert_eq!(friendly_default_display_name("/comfy.gif"), "GIF มาตรฐาน (สบาย)");
        assert_eq!(friendly_default_display_name("/hot.gif"), "GIF มาตรฐาน (ร้อน)");
        assert_eq!(
            preview_cache_path(&gifs_dir, "/cold.gif"),
            Some(gifs_dir.join("__root_cold.gif"))
        );
        assert_eq!(
            preview_cache_path(&gifs_dir, "/gifs/gif_01.gif"),
            Some(gifs_dir.join("gif_01.gif"))
        );

        let board = Arc::new(Mutex::new(runtime));
        let paths = AppPaths {
            db: cfg_path.clone(),
            icon: cfg_path.clone(),
            log: std::env::temp_dir().join("dht22_unused.log"),
            index_html: cfg_path.clone(),
            display_config: cfg_path.clone(),
            gifs_dir: gifs_dir.clone(),
        };
        let (tx, _rx) = mpsc::channel();
        assert_eq!(
            delete_media_items(&board, &paths, &tx, &logger, &["/comfy.gif".to_string()]),
            0
        );

        let _ = fs::remove_dir_all(&gifs_dir);
        let _ = fs::remove_file(&cfg_path);
    }
}
