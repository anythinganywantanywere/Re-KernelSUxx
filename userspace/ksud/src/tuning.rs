//! KTune: thermal, charging, scheduler, cgroup, network and memory tuning.
//!
//! These knobs are vendor/kernel specific sysfs nodes. ksud only writes
//! them when they actually exist, and records the user's choice in
//! `/data/adb/ksu/tuning.conf`.
//!
//! Safety guards (stricter than the original KTune this was ported from):
//! - Thermal profiles Disabled (0) and Extreme (2), live zRAM resize and
//!   enabling dangerous persistence require `--confirm-dangerous`.
//! - Charge current is refused above the device default (snapshotted from
//!   `constant_charge_current_max` before ksud first writes it); when no
//!   default is readable a hard cap of 5 A applies, well below the
//!   original 10 A ceiling.
//! - Restoring values at boot is opt-in (`tuning persist 1`); dangerous
//!   entries (Disabled/Extreme thermal, per-app mappings to them, cgroup
//!   uclamp, zRAM size/algorithm) are additionally skipped at restore
//!   unless `tuning persist-dangerous 1 --confirm-dangerous` was set.
//! - Cgroup uclamp writes require `--allow-uclamp-override` because they
//!   override kernel UCLAMP_ASSIST defaults and task_profiles values.

use anyhow::{Context, Result, bail};
use log::{info, warn};
use std::collections::HashMap;
use std::fs;
use std::os::fd::AsRawFd;
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::{Duration, SystemTime};

use crate::defs;

mod config;
mod controls;
mod settings;
mod zram;

use config::{Config, edit_config, load_config, remove_config, update_config};
pub use zram::{set_zram_algorithm, set_zram_size};

pub const THERMAL_PROFILES: &[(i32, &str)] = &[
    (10, "Dynamic"),
    (11, "Class 0"),
    (15, "AR VR"),
    (8, "In-calls"),
    (9, "Game"),
    (16, "Game 2"),
    (2, "Extreme"),
    (12, "Pubg"),
    (13, "Camera"),
    (14, "Youtube"),
    (0, "Disabled"),
    (-1, "Not Set"),
];

const THERMAL_NODES: &[&str] = &["/sys/class/thermal/thermal_message/sconfig"];

// Per-app thermal overrides. The mapping is stored in tuning.conf as
// `thermal_apps=uid:index,uid:index`. The watcher daemon applies a mapped
// profile while one of those app UIDs is in the top-app cgroup and restores
// the global profile once the app leaves the foreground.
const THERMAL_APPS_KEY: &str = "thermal_apps";
const THERMAL_WATCH_INTERVAL: Duration = Duration::from_millis(1500);
const TOP_APP_CGROUP_NODES: &[&str] = &[
    "/dev/cpuctl/top-app/cgroup.procs",
    "/sys/fs/cgroup/top-app/cgroup.procs",
    "/sys/fs/cgroup/cpu/top-app/cgroup.procs",
];
const MIN_APP_UID: u32 = 10000;

const CHARGE_CURRENT_MAX: &str = "/sys/class/power_supply/battery/constant_charge_current_max";
const CHARGE_CURRENT_MIN_UA: u64 = 1_000_000; // 1.0 A
/// Fallback cap when the device default cannot be read: 5.0 A, well below
/// the original KTune 10 A ceiling.
const CHARGE_CURRENT_HARD_CAP_UA: u64 = 5_000_000;
/// A snapshotted "default" above this is not trusted as a device default.
const CHARGE_CURRENT_SANITY_MAX_UA: u64 = 10_000_000;
const CHARGE_CURRENT_DEFAULT_KEY: &str = "charge_current_default_ua";

/// Thermal profiles that remove or sharply raise thermal limits.
const DANGEROUS_THERMAL_PROFILES: &[i32] = &[0, 2]; // Disabled, Extreme
const PERSIST_KEY: &str = "persist";
const PERSIST_DANGEROUS_KEY: &str = "persist_dangerous";

fn is_dangerous_thermal(index: i32) -> bool {
    DANGEROUS_THERMAL_PROFILES.contains(&index)
}

fn require_confirm(confirmed: bool, what: &str) -> Result<()> {
    if confirmed {
        Ok(())
    } else {
        bail!("{what} is dangerous; re-run with --confirm-dangerous to proceed")
    }
}

/// Boot restore is opt-in: absent or non-"1" means do not restore.
fn persist_enabled(config: &HashMap<String, String>) -> bool {
    config.get(PERSIST_KEY).is_some_and(|v| v == "1")
}

/// Dangerous entries are restored only with this separate opt-in.
fn persist_dangerous_enabled(config: &HashMap<String, String>) -> bool {
    config.get(PERSIST_DANGEROUS_KEY).is_some_and(|v| v == "1")
}

/// Charge current cap: the snapshotted device default when one was
/// recorded, otherwise the 5 A hard cap.
fn charge_current_cap_ua(config: &HashMap<String, String>) -> u64 {
    config
        .get(CHARGE_CURRENT_DEFAULT_KEY)
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| (CHARGE_CURRENT_MIN_UA..=CHARGE_CURRENT_SANITY_MAX_UA).contains(&v))
        .unwrap_or(CHARGE_CURRENT_HARD_CAP_UA)
}
const BYPASS_NODES: &[&str] = &[
    "/sys/class/power_supply/battery/input_suspend",
    "/sys/class/power_supply/bms/input_suspend",
];

// Percentage-based charge limit. There is no portable "stop charging at N%"
// sysfs knob, so the watcher daemon reads the fuel gauge and toggles the
// charger gate once the configured capacity is reached. Each gate lists
// (node, stop value, resume value, is_input_suspend).
const BATTERY_CAPACITY: &str = "/sys/class/power_supply/battery/capacity";
const CHARGE_LIMIT_ENABLED_KEY: &str = "charge_limit_enabled";
const CHARGE_LIMIT_PERCENT_KEY: &str = "charge_limit_percent";
const CHARGE_LIMIT_MIN_PERCENT: i32 = 70;
const CHARGE_LIMIT_MAX_PERCENT: i32 = 100;
const CHARGE_LIMIT_DEFAULT_PERCENT: i32 = 80;
const CHARGE_LIMIT_RESUME_GAP: i32 = 3;
const CHARGE_LIMIT_CHECK_TICKS: u32 = 8;
const CHARGE_GATES: &[(&str, &str, &str, bool)] = &[
    (
        "/sys/class/power_supply/battery/charging_enabled",
        "0",
        "1",
        false,
    ),
    (
        "/sys/class/power_supply/battery/battery_charging_enabled",
        "0",
        "1",
        false,
    ),
    (
        "/sys/class/power_supply/battery/battery_input_suspend",
        "1",
        "0",
        true,
    ),
    (
        "/sys/class/power_supply/battery/input_suspend",
        "1",
        "0",
        true,
    ),
];

// Scheduler sysfs nodes (FakeDreamers)
const SCHED_SKIP_HEADROOM: &str = "/proc/sys/kernel/sched_skip_headroom";
const SCHED_PELT_MULTIPLIER: &str = "/proc/sys/kernel/sched_pelt_multiplier";
const SCHED_HR_SCALING: &str = "/proc/sys/kernel/sched_hr_scaling";
const SCHED_BOOST_HR_LP: &str = "/proc/sys/kernel/sched_boost_hr_lp";
const SCHED_BOOST_HR_BIG: &str = "/proc/sys/kernel/sched_boost_hr_big";
const SCHED_BOOST_HR_PRIME: &str = "/proc/sys/kernel/sched_boost_hr_prime";

// CGroup tunables
const CGROUP_NAMES: &[&str] = &["background", "top-app", "foreground"];
const CGROUP_BASE: &str = "/dev/cpuctl";

// Networking tunables
const TCP_AVAILABLE: &str = "/proc/sys/net/ipv4/tcp_available_congestion_control";
const TCP_CURRENT: &str = "/proc/sys/net/ipv4/tcp_congestion_control";
const QDISC_CURRENT: &str = "/proc/sys/net/core/default_qdisc";

// Memory tunables
const SWAPPINESS: &str = "/proc/sys/vm/swappiness";
const VFS_CACHE_PRESSURE: &str = "/proc/sys/vm/vfs_cache_pressure";
const KCOMPRESSD: &str = "/proc/sys/vm/kcompressd";
const MGLRU_ENABLED: &str = "/sys/kernel/mm/lru_gen/enabled";
const MGLRU_MIN_TTL: &str = "/sys/kernel/mm/lru_gen/min_ttl_ms";

// zRAM
const ZRAM_DEV: &str = "/dev/block/zram0";
const ZRAM_SYSFS: &str = "/sys/block/zram0";
const ZRAM_SIZE_OPTIONS_GB: &[u64] = &[2, 3, 4, 6, 8];

fn config_path() -> PathBuf {
    PathBuf::from(defs::TUNING_CONFIG_PATH)
}

fn profile_name(index: i32) -> Option<&'static str> {
    THERMAL_PROFILES
        .iter()
        .find_map(|(value, name)| (*value == index).then_some(*name))
}

fn valid_sysfs_path(path: &str) -> bool {
    path.starts_with("/sys/") && !path.contains("..")
}

fn find_node(candidates: &[&str], override_path: Option<&str>) -> Option<PathBuf> {
    if let Some(path) = override_path.filter(|path| valid_sysfs_path(path)) {
        let node = PathBuf::from(path);
        if node.exists() {
            return Some(node);
        }
    }

    candidates
        .iter()
        .map(|path| PathBuf::from(*path))
        .find(|path| path.exists())
}

fn read_node(path: &Path) -> Option<String> {
    fs::read_to_string(path)
        .ok()
        .map(|value| value.trim().to_string())
}

fn read_i32(path: &Path) -> Option<i32> {
    read_node(path)?.parse().ok()
}

fn read_i32_str(path: &str) -> Option<i32> {
    fs::read_to_string(path).ok()?.trim().parse().ok()
}

fn read_u64_str(path: &str) -> Option<u64> {
    fs::read_to_string(path).ok()?.trim().parse().ok()
}

fn is_node_writable(path: &Path) -> bool {
    fs::metadata(path).is_ok_and(|m| m.permissions().mode() & 0o200 != 0)
}

fn write_i32_str(path: &str, value: i32) -> Result<()> {
    fs::write(path, value.to_string()).with_context(|| format!("failed to write {path}"))?;
    Ok(())
}

fn cgroup_path(name: &str, file: &str) -> PathBuf {
    PathBuf::from(format!("{CGROUP_BASE}/{name}/{file}"))
}

fn parse_app_thermals(config: &HashMap<String, String>) -> HashMap<u32, i32> {
    let Some(value) = config.get(THERMAL_APPS_KEY) else {
        return HashMap::new();
    };

    value
        .split(',')
        .filter_map(|entry| {
            let (uid, index) = entry.trim().split_once(':')?;
            let uid = uid.trim().parse::<u32>().ok()?;
            let index = index.trim().parse::<i32>().ok()?;
            (profile_name(index).is_some() && index >= 0).then_some((uid, index))
        })
        .collect()
}

fn app_thermals_value(mappings: &HashMap<u32, i32>) -> String {
    let mut entries: Vec<(u32, i32)> = mappings.iter().map(|(uid, index)| (*uid, *index)).collect();
    entries.sort_unstable();
    entries
        .into_iter()
        .map(|(uid, index)| format!("{uid}:{index}"))
        .collect::<Vec<_>>()
        .join(",")
}

fn read_proc_uid(pid: u32) -> Option<u32> {
    let status = fs::read_to_string(format!("/proc/{pid}/status")).ok()?;
    status.lines().find_map(|line| {
        line.strip_prefix("Uid:")?
            .split_whitespace()
            .next()?
            .parse::<u32>()
            .ok()
    })
}

/// First mapped profile whose app is currently in the top-app cgroup, if any.
/// Stops scanning at the first hit so the watcher does not stat every pid in
/// the cgroup on every tick.
fn foreground_mapped_profile(mappings: &HashMap<u32, i32>) -> Option<i32> {
    for path in TOP_APP_CGROUP_NODES {
        let Ok(content) = fs::read_to_string(path) else {
            continue;
        };

        for pid in content
            .lines()
            .filter_map(|line| line.trim().parse::<u32>().ok())
        {
            if let Some(uid) = read_proc_uid(pid)
                && uid >= MIN_APP_UID
                && let Some(index) = mappings.get(&uid)
            {
                return Some(*index);
            }
        }
        return None;
    }
    None
}

fn thermal_node(config: &HashMap<String, String>) -> Option<PathBuf> {
    find_node(
        THERMAL_NODES,
        config.get("thermal_node").map(String::as_str),
    )
}

fn bypass_node(config: &HashMap<String, String>) -> Option<PathBuf> {
    find_node(BYPASS_NODES, config.get("bypass_node").map(String::as_str))
}

struct ChargeGate {
    node: PathBuf,
    stop: &'static str,
    resume: &'static str,
    input_suspend: bool,
}

fn charge_gates() -> impl Iterator<Item = ChargeGate> {
    CHARGE_GATES
        .iter()
        .map(|&(path, stop, resume, input_suspend)| ChargeGate {
            node: PathBuf::from(path),
            stop,
            resume,
            input_suspend,
        })
}

fn find_charge_gate() -> Option<ChargeGate> {
    charge_gates().find(|gate| gate.node.exists())
}

fn charge_limit_enabled(config: &HashMap<String, String>) -> bool {
    config
        .get(CHARGE_LIMIT_ENABLED_KEY)
        .is_some_and(|value| value == "1")
}

fn charge_limit_percent(config: &HashMap<String, String>) -> i32 {
    config
        .get(CHARGE_LIMIT_PERCENT_KEY)
        .and_then(|value| value.parse::<i32>().ok())
        .unwrap_or(CHARGE_LIMIT_DEFAULT_PERCENT)
        .clamp(CHARGE_LIMIT_MIN_PERCENT, CHARGE_LIMIT_MAX_PERCENT)
}

fn charge_limit_active(config: &HashMap<String, String>) -> bool {
    charge_limit_enabled(config) && charge_limit_percent(config) < CHARGE_LIMIT_MAX_PERCENT
}

fn wait_for_node(
    candidates: &[&str],
    override_path: Option<&str>,
    attempts: u32,
) -> Option<PathBuf> {
    for _ in 0..attempts {
        if let Some(node) = find_node(candidates, override_path) {
            return Some(node);
        }
        thread::sleep(Duration::from_millis(250));
    }
    find_node(candidates, override_path)
}

/// Print machine-readable status for the manager app.
pub fn print_status() {
    let config = load_config();

    println!("persist={}", i32::from(persist_enabled(&config)));
    println!(
        "persist_dangerous={}",
        i32::from(persist_dangerous_enabled(&config))
    );

    let thermal = thermal_node(&config);
    let thermal_current = thermal.as_deref().and_then(read_i32).unwrap_or(-1);
    let thermal_saved = config
        .get("thermal_profile")
        .and_then(|value| value.parse::<i32>().ok())
        .unwrap_or(-1);

    let charge_supported = Path::new(CHARGE_CURRENT_MAX).exists();
    let charge_current = read_u64_str(CHARGE_CURRENT_MAX).unwrap_or(0);
    let charge_writable = is_node_writable(Path::new(CHARGE_CURRENT_MAX));
    println!("charge_current_supported={}", i32::from(charge_supported));
    println!("charge_current={charge_current}");
    println!(
        "charge_current_default={}",
        config
            .get(CHARGE_CURRENT_DEFAULT_KEY)
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(0)
    );
    println!("charge_current_cap={}", charge_current_cap_ua(&config));
    println!("charge_writable={}", i32::from(charge_writable));

    let bypass = bypass_node(&config);
    let bypass_current = bypass
        .as_deref()
        .and_then(read_i32)
        .is_some_and(|value| value != 0);
    let bypass_saved = config
        .get("bypass_charging")
        .and_then(|value| value.parse::<i32>().ok())
        .unwrap_or(-1);

    println!("thermal_supported={}", i32::from(thermal.is_some()));
    println!(
        "thermal_node={}",
        thermal
            .as_deref()
            .map_or("", |path| path.to_str().unwrap_or_default())
    );
    println!("thermal_current={thermal_current}");
    println!("thermal_saved={thermal_saved}");
    println!("bypass_supported={}", i32::from(bypass.is_some()));
    println!(
        "bypass_node={}",
        bypass
            .as_deref()
            .map_or("", |path| path.to_str().unwrap_or_default())
    );
    println!("bypass_current={}", i32::from(bypass_current));
    println!("bypass_saved={bypass_saved}");
    let enabled = bypass_current && bypass.as_deref().is_some_and(controls::bypass_owned);
    println!("bypass_enabled={}", i32::from(enabled));

    // --- Charge limit ---
    let gate = find_charge_gate();
    println!("charge_limit_supported={}", i32::from(gate.is_some()));
    println!(
        "charge_limit_node={}",
        gate.as_ref()
            .map_or("", |gate| gate.node.to_str().unwrap_or_default())
    );
    println!(
        "charge_limit_enabled={}",
        i32::from(charge_limit_enabled(&config))
    );
    println!("charge_limit_percent={}", charge_limit_percent(&config));
    println!(
        "battery_capacity={}",
        read_i32_str(BATTERY_CAPACITY).unwrap_or(-1)
    );

    // --- Scheduler ---
    let skip = read_i32_str(SCHED_SKIP_HEADROOM);
    let pelt = read_i32_str(SCHED_PELT_MULTIPLIER);
    let hr = read_i32_str(SCHED_HR_SCALING);
    let lp = read_i32_str(SCHED_BOOST_HR_LP);
    let big = read_i32_str(SCHED_BOOST_HR_BIG);
    let prime = read_i32_str(SCHED_BOOST_HR_PRIME);

    println!("sched_supported={}", i32::from(skip.is_some()));
    println!("sched_skip_headroom={}", skip.unwrap_or(1));
    println!(
        "sched_pelt_multiplier_supported={}",
        i32::from(pelt.is_some())
    );
    println!("sched_pelt_multiplier={}", pelt.unwrap_or(0));
    for (key, value) in [
        ("hr_scaling", hr),
        ("boost_hr_lp", lp),
        ("boost_hr_big", big),
        ("boost_hr_prime", prime),
    ] {
        println!("sched_{key}_supported={}", i32::from(value.is_some()));
        println!("sched_{key}={}", value.unwrap_or(0));
    }

    for name in CGROUP_NAMES {
        let min = settings::uclamp(name, "cpu.uclamp.min");
        let max = settings::uclamp(name, "cpu.uclamp.max");
        let shares = read_i32(&cgroup_path(name, "cpu.shares"));
        let supported = min.is_some() || max.is_some() || shares.is_some();
        println!("cgroup_{name}_supported={}", i32::from(supported));
        for (key, value, default) in [
            ("uclamp_min", min, 0),
            ("uclamp_max", max, 100),
            ("shares", shares, 1024),
        ] {
            println!(
                "cgroup_{name}_{key}_supported={}",
                i32::from(value.is_some())
            );
            println!("cgroup_{name}_{key}={}", value.unwrap_or(default));
        }
    }

    // --- Networking ---
    let tcp_avail = fs::read_to_string(TCP_AVAILABLE).unwrap_or_default();
    let tcp_cur = fs::read_to_string(TCP_CURRENT)
        .unwrap_or_default()
        .trim()
        .to_string();
    let qdisc_cur = fs::read_to_string(QDISC_CURRENT)
        .unwrap_or_default()
        .trim()
        .to_string();

    // Comma-separated so Kotlin can split it easily
    println!("tcp_available={}", tcp_avail.trim().replace(' ', ","));
    println!("tcp_current={tcp_cur}");
    println!("qdisc_current={qdisc_cur}");

    // --- Memory Management ---
    let swappiness_ro = fs::metadata(SWAPPINESS).map_or(true, |m| m.permissions().readonly());
    for (key, path, default) in [
        ("swappiness", SWAPPINESS, 60),
        ("vfs_cache", VFS_CACHE_PRESSURE, 100),
        ("kcompressd", KCOMPRESSD, 24),
        ("mglru_ttl", MGLRU_MIN_TTL, 1000),
    ] {
        let value = read_i32_str(path);
        println!("mem_{key}_supported={}", i32::from(value.is_some()));
        println!("mem_{key}={}", value.unwrap_or(default));
    }
    let raw = read_node(Path::new(MGLRU_ENABLED)).unwrap_or_default();
    let enabled = settings::mglru(&raw);
    println!("mem_swappiness_ro={}", i32::from(swappiness_ro));
    println!("mem_mglru_raw={raw}");
    println!("mem_mglru_supported={}", i32::from(enabled.is_some()));
    println!("mem_mglru_enabled={}", i32::from(enabled.unwrap_or(false)));

    // --- zRAM ---
    let zram_exists = Path::new(ZRAM_DEV).exists();
    let disksize = fs::read_to_string(format!("{ZRAM_SYSFS}/disksize"))
        .ok()
        .and_then(|s| s.trim().parse::<u64>().ok())
        .unwrap_or(0);
    let comp_raw = fs::read_to_string(format!("{ZRAM_SYSFS}/comp_algorithm")).unwrap_or_default();
    // The active algorithm is wrapped in [brackets], e.g. "lzo [lz4] zstd"
    let comp_current = comp_raw
        .split_whitespace()
        .find(|s| s.starts_with('[') && s.ends_with(']'))
        .map(|s| s.trim_matches(|c| c == '[' || c == ']').to_string())
        .unwrap_or_default();
    let comp_available: Vec<String> = comp_raw
        .split_whitespace()
        .map(|s| s.trim_matches(|c| c == '[' || c == ']').to_string())
        .collect();
    let swap_active = zram::active();
    let size = config
        .get("zram_size_gb")
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(0);
    println!("zram_size_gb={size}");
    println!("zram_supported={}", i32::from(zram_exists));
    println!("zram_disksize={disksize}");
    println!("zram_comp_current={comp_current}");
    println!("zram_comp_available={}", comp_available.join(","));
    println!("zram_swap_active={}", i32::from(swap_active));
}

/// Print the supported thermal profiles as `index=name` lines.
pub fn print_profiles() {
    for (index, name) in THERMAL_PROFILES {
        println!("{index}={name}");
    }
}

/// Apply a thermal profile and remember it for the next boot.
///
/// # Errors
/// Returns an error when the profile index is unknown or the sysfs node is
/// missing or cannot be written.
pub fn set_thermal(index: i32, confirm_dangerous: bool) -> Result<()> {
    let Some(name) = profile_name(index) else {
        bail!("unknown thermal profile index {index}");
    };
    if index < 0 {
        bail!("cannot apply the '{name}' sentinel profile");
    }
    if is_dangerous_thermal(index) {
        require_confirm(
            confirm_dangerous,
            &format!("thermal profile {name} ({index})"),
        )?;
    }

    let config = load_config();
    let node = thermal_node(&config).context(
        "thermal node not found (kernel must expose /sys/class/thermal/thermal_message/sconfig)",
    )?;

    controls::set_global(&node, index)?;
    update_config("thermal_profile", &index.to_string())?;

    info!(
        "thermal profile set to {name} ({index}) via {}",
        node.display()
    );
    println!("ok");
    Ok(())
}

/// Map an app UID to a thermal profile. The value takes effect the next time
/// the app is in the foreground (or immediately if it already is).
pub fn set_app_thermal(uid: u32, index: i32, confirm_dangerous: bool) -> Result<()> {
    if uid < MIN_APP_UID {
        bail!("uid {uid} is not an app UID");
    }
    let Some(name) = profile_name(index) else {
        bail!("unknown thermal profile index {index}");
    };
    if index < 0 {
        bail!("cannot apply the '{name}' sentinel profile");
    }
    if is_dangerous_thermal(index) {
        require_confirm(
            confirm_dangerous,
            &format!("per-app thermal profile {name} ({index})"),
        )?;
    }

    edit_config(|config| {
        let mut mappings = parse_app_thermals(config);
        mappings.insert(uid, index);
        config.insert(THERMAL_APPS_KEY.into(), app_thermals_value(&mappings));
    })?;
    info!("app uid {uid} mapped to thermal profile {name} ({index})");
    ensure_tuning_watch_running()?;
    println!("ok");
    Ok(())
}

/// Remove the per-app thermal override for an app UID.
pub fn remove_app_thermal(uid: u32) -> Result<()> {
    edit_config(|config| {
        let mut mappings = parse_app_thermals(config);
        mappings.remove(&uid);
        config.insert(THERMAL_APPS_KEY.into(), app_thermals_value(&mappings));
    })?;
    ensure_tuning_watch_running()?;
    info!("app uid {uid} thermal mapping removed");
    println!("ok");
    Ok(())
}

/// Remove every per-app thermal override.
pub fn clear_app_thermals() -> Result<()> {
    update_config(THERMAL_APPS_KEY, "")?;
    ensure_tuning_watch_running()?;
    info!("all per-app thermal mappings cleared");
    println!("ok");
    Ok(())
}

/// Print the per-app thermal mappings as `uid=index` lines.
pub fn print_app_thermals() {
    let mappings = parse_app_thermals(&load_config());
    let mut entries: Vec<(u32, i32)> = mappings.into_iter().collect();
    entries.sort_unstable();
    for (uid, index) in entries {
        println!("{uid}={index}");
    }
}

struct TuningWatchLock {
    _file: fs::File,
}

impl TuningWatchLock {
    fn acquire() -> Result<Option<Self>> {
        let path = Path::new(defs::TUNING_WATCH_LOCK_PATH);
        let file = fs::OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .mode(0o600)
            .open(path)
            .with_context(|| format!("failed to open {}", path.display()))?;

        let ret = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) };
        if ret == 0 {
            Ok(Some(Self { _file: file }))
        } else {
            Ok(None)
        }
    }
}

// The watcher holds flock for its lifetime. Keep the exact gate in the locked
// inode so a replacement watcher can release it, but never across boots.
fn charge_owner() -> Option<ChargeGate> {
    let record = read_node(Path::new(defs::TUNING_WATCH_LOCK_PATH))?;
    let (boot, path) = record.split_once('\n')?;
    let current = read_node(Path::new("/proc/sys/kernel/random/boot_id"))?;
    if current.is_empty() || boot != current {
        return None;
    }
    charge_gates().find(|gate| gate.node == Path::new(path))
}

fn save_charge_owner(owner: Option<&ChargeGate>) -> Result<()> {
    let record = match owner {
        Some(gate) => {
            let boot = read_node(Path::new("/proc/sys/kernel/random/boot_id"))
                .filter(|id| !id.is_empty())
                .context("cannot read boot ID")?;
            format!("{boot}\n{}", gate.node.display())
        }
        None => String::new(),
    };
    fs::write(defs::TUNING_WATCH_LOCK_PATH, record)?;
    Ok(())
}

#[derive(Debug, PartialEq)]
enum ChargeAction {
    Suspend,
    Release,
    Forget,
}

fn charge_action(
    config: &HashMap<String, String>,
    capacity: Option<i32>,
    owned: bool,
    stopped: bool,
) -> Option<ChargeAction> {
    // A reset gate (e.g. after reconnect) no longer belongs to this watcher.
    if owned && !stopped {
        return Some(ChargeAction::Forget);
    }
    // PPS and thermal mitigation can close the same gate independently.
    if stopped && !owned {
        return None;
    }
    let capacity = capacity.filter(|value| (0..=100).contains(value))?;
    if !charge_limit_active(config) {
        return owned.then_some(ChargeAction::Release);
    }
    let limit = charge_limit_percent(config);
    let gap = config
        .get("charge_limit_resume_gap")
        .and_then(|value| value.parse::<i32>().ok())
        .unwrap_or(CHARGE_LIMIT_RESUME_GAP)
        .clamp(1, 10);
    if owned && capacity <= limit - gap {
        Some(ChargeAction::Release)
    } else if !owned && capacity >= limit {
        Some(ChargeAction::Suspend)
    } else {
        None
    }
}

fn apply_charge_limit(config: &HashMap<String, String>, owner: &mut Option<ChargeGate>) {
    let candidate = if owner.is_none() && charge_limit_active(config) {
        find_charge_gate()
    } else {
        None
    };
    let Some(gate) = owner.as_ref().or(candidate.as_ref()) else {
        return;
    };
    let _lock = match config::lock("tuning.charger.lock") {
        Ok(lock) => lock,
        Err(err) => {
            warn!("cannot lock charger: {err:#}");
            return;
        }
    };
    let stopped = match read_node(&gate.node).as_deref() {
        Some(value) if value == gate.stop => true,
        Some(value) if value == gate.resume => false,
        _ => return,
    };
    let capacity = read_i32_str(BATTERY_CAPACITY);
    let Some(action) = charge_action(config, capacity, owner.is_some(), stopped) else {
        return;
    };
    if action != ChargeAction::Forget {
        // A limiter-owned input_suspend reads as suspended even without bypass.
        if bypass_node(config).is_some_and(|node| {
            if gate.input_suspend && node == gate.node {
                controls::bypass_owned(&node) && stopped
            } else {
                read_i32(&node) != Some(0)
            }
        }) {
            return;
        }
        let value = if action == ChargeAction::Suspend {
            gate.stop
        } else {
            gate.resume
        };
        // Unlike thermal profiles, shared charger controls must stay writable by the vendor.
        if let Err(err) = fs::write(&gate.node, value) {
            warn!(
                "charge limit: failed to write {}: {err}",
                gate.node.display()
            );
            return;
        }
        info!("charge limit: {action:?} via {}", gate.node.display());
    }
    *owner = match action {
        ChargeAction::Suspend => candidate,
        ChargeAction::Release | ChargeAction::Forget => None,
    };
    if let Err(err) = save_charge_owner(owner.as_ref()) {
        warn!("charge limit: failed to save ownership: {err:#}");
    }
}

/// A previous watcher may still have a restriction to release after disable.
fn tuning_watch_needed(config: &HashMap<String, String>) -> bool {
    !parse_app_thermals(config).is_empty()
        || charge_limit_active(config)
        || charge_owner().is_some()
        || controls::has_override()
}

/// Spawn the thermal / charge-limit watcher if it is not running and either a
/// per-app thermal mapping exists or the charge limit is enabled.
pub fn ensure_tuning_watch_running() -> Result<()> {
    if !tuning_watch_needed(&load_config()) {
        return Ok(());
    }

    if crate::utils::create_daemon(true)? {
        let mut command = Command::new("/proc/self/exe");
        command
            .args(["tuning", "watch"])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .current_dir("/");

        let err = command.exec();
        warn!("failed to exec tuning watcher: {err}");
        unsafe {
            libc::_exit(1);
        }
    }
    Ok(())
}

/// Keep the per-app thermal profile and the charge limit in sync. This runs as
/// a detached daemon so both keep working while the manager is closed.
pub fn run_tuning_watch() -> Result<()> {
    let Some(watcher_lock) = TuningWatchLock::acquire()? else {
        info!("tuning watcher already running");
        return Ok(());
    };

    info!("tuning watcher started");
    // Outer None forces reconciliation of an interrupted override on restart.
    let mut last_target = if controls::has_override() {
        None
    } else {
        Some(None)
    };
    let mut owner = charge_owner();
    let mut tick: u32 = 0;
    let mut cached_config: Option<HashMap<String, String>> = None;
    let mut cached_mtime: Option<SystemTime> = None;

    loop {
        let mtime = fs::metadata(config_path()).and_then(|m| m.modified()).ok();
        if cached_config.is_none() || mtime != cached_mtime {
            tick = 0;
            cached_config = Some(load_config());
            cached_mtime = mtime;
        }
        let config = cached_config.as_ref().expect("config just loaded");
        let mappings = parse_app_thermals(config);

        if tick.is_multiple_of(CHARGE_LIMIT_CHECK_TICKS) {
            apply_charge_limit(config, &mut owner);
        }

        let target = if mappings.is_empty() {
            None
        } else {
            foreground_mapped_profile(&mappings)
        };
        if last_target != Some(target) {
            match controls::thermal(config, target) {
                Ok(()) => last_target = Some(target),
                Err(err) => {
                    if tick.is_multiple_of(CHARGE_LIMIT_CHECK_TICKS) {
                        warn!("cannot reconcile thermal profile: {err:#}");
                    }
                }
            }
        }
        if mappings.is_empty()
            && last_target == Some(None)
            && !charge_limit_active(config)
            && owner.is_none()
        {
            // A setter may have raced this tick and found the old watcher alive.
            // Exclude config writers until the watcher lock is handed back.
            let _config_lock = config::lock("tuning.config.lock")?;
            if &load_config() != config {
                cached_config = None;
                continue;
            }
            drop(watcher_lock);
            info!("tuning watcher exiting (idle)");
            return Ok(());
        }

        tick = tick.wrapping_add(1);
        thread::sleep(THERMAL_WATCH_INTERVAL);
    }
}

/// Set the battery percentage at which charging should stop.
pub fn set_charge_limit(percent: i32) -> Result<()> {
    let clamped = percent.clamp(CHARGE_LIMIT_MIN_PERCENT, CHARGE_LIMIT_MAX_PERCENT);
    if clamped < CHARGE_LIMIT_MAX_PERCENT && find_charge_gate().is_none() {
        bail!("no charger gate node found (charging_enabled / input_suspend)");
    }

    update_config(CHARGE_LIMIT_PERCENT_KEY, &clamped.to_string())?;
    ensure_tuning_watch_running()?;
    info!("charge limit set to {clamped}%");
    println!("ok");
    Ok(())
}

/// Enable or disable the percentage-based charge limit.
pub fn set_charge_limit_enabled(enabled: bool) -> Result<()> {
    if enabled && find_charge_gate().is_none() {
        bail!("no charger gate node found (charging_enabled / input_suspend)");
    }

    update_config(CHARGE_LIMIT_ENABLED_KEY, if enabled { "1" } else { "0" })?;
    ensure_tuning_watch_running()?;

    info!(
        "charge limit {}",
        if enabled { "enabled" } else { "disabled" }
    );
    println!("ok");
    Ok(())
}

pub fn set_charge_current(value_ua: u64) -> Result<()> {
    if !Path::new(CHARGE_CURRENT_MAX).exists() {
        bail!("constant_charge_current_max node not found");
    }
    // Snapshot the device default before ksud first writes the node; the
    // snapshot becomes the cap for this and later runs.
    let config = load_config();
    if !config.contains_key(CHARGE_CURRENT_DEFAULT_KEY)
        && let Some(current) = read_u64_str(CHARGE_CURRENT_MAX)
        && (CHARGE_CURRENT_MIN_UA..=CHARGE_CURRENT_SANITY_MAX_UA).contains(&current)
    {
        update_config(CHARGE_CURRENT_DEFAULT_KEY, &current.to_string())?;
    }
    let cap = charge_current_cap_ua(&load_config());
    if !(CHARGE_CURRENT_MIN_UA..=cap).contains(&value_ua) {
        bail!(
            "charge current {value_ua} uA refused: allowed {CHARGE_CURRENT_MIN_UA}..={cap} uA              (cap is the device default when readable, else the 5 A hard cap)"
        );
    }

    controls::charge_current(value_ua)?;
    update_config("charge_current_ua", &value_ua.to_string())?;
    println!("ok");
    Ok(())
}

/// Toggle the sysfs node between 0644 (writable) and 0444 (read-only).
/// Persistent: applied again at boot from tuning.conf.
pub fn set_charge_writable(enabled: bool) -> Result<()> {
    let path = Path::new(CHARGE_CURRENT_MAX);
    if !path.exists() {
        bail!("constant_charge_current_max node not found");
    }
    controls::writable(enabled)?;
    update_config("charge_writable", if enabled { "1" } else { "0" })?;
    info!("charge node writable = {enabled}");
    println!("ok");
    Ok(())
}

/// Enable or disable bypass charging and remember it for the next boot.
///
/// # Errors
/// Returns an error when the sysfs node is missing or cannot be written.
pub fn set_bypass(enabled: bool) -> Result<()> {
    let config = load_config();
    let node = bypass_node(&config)
        .context("bypass charging node not found (kernel must expose input_suspend)")?;

    controls::bypass(&node, enabled)?;
    update_config("bypass_charging", if enabled { "1" } else { "0" })?;

    info!(
        "bypass charging {} via {}",
        if enabled { "enabled" } else { "disabled" },
        node.display()
    );
    println!("ok");
    Ok(())
}

/// Enable (0) / disable (1) DVFS headroom via sched_skip_headroom.
///
/// Note the *reverse* convention: 0 = enabled, 1 = disabled.
pub fn set_sched_skip_headroom(value: u8) -> Result<()> {
    if value > 1 {
        bail!("expected 0 or 1 for sched_skip_headroom");
    }
    write_i32_str(SCHED_SKIP_HEADROOM, i32::from(value))?;
    update_config("sched_skip_headroom", &value.to_string())?;
    println!("ok");
    Ok(())
}

/// Enable (1) / disable (0) the PELT multiplier via sched_pelt_multiplier.
pub fn set_sched_pelt_multiplier(value: u8) -> Result<()> {
    let raw = i32::from(value != 0);
    write_i32_str(SCHED_PELT_MULTIPLIER, raw)?;
    update_config("sched_pelt_multiplier", &raw.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_sched_hr_scaling(value: u8) -> Result<()> {
    let raw = i32::from(value != 0);
    write_i32_str(SCHED_HR_SCALING, raw)?;
    update_config("sched_hr_scaling", &raw.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_sched_boost_hr_lp(value: i32) -> Result<()> {
    let v = value.clamp(-50, 100);
    write_i32_str(SCHED_BOOST_HR_LP, v)?;
    update_config("sched_boost_hr_lp", &v.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_sched_boost_hr_big(value: i32) -> Result<()> {
    let v = value.clamp(-50, 100);
    write_i32_str(SCHED_BOOST_HR_BIG, v)?;
    update_config("sched_boost_hr_big", &v.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_sched_boost_hr_prime(value: i32) -> Result<()> {
    let v = value.clamp(-50, 30);
    write_i32_str(SCHED_BOOST_HR_PRIME, v)?;
    update_config("sched_boost_hr_prime", &v.to_string())?;
    println!("ok");
    Ok(())
}

/// Set one cgroup tunable. `key` is one of `uclamp_min`, `uclamp_max`, `shares`.
///
/// uclamp writes are opt-in (`allow_uclamp_override`): they override the
/// values UCLAMP_ASSIST and task_profiles set for these cgroups.
pub fn set_cgroup_value(
    name: &str,
    key: &str,
    value: i32,
    allow_uclamp_override: bool,
) -> Result<()> {
    if matches!(key, "uclamp_min" | "uclamp_max") {
        if !allow_uclamp_override {
            bail!(
                "cgroup uclamp writes override UCLAMP_ASSIST/task_profiles values; \
                 re-run with --allow-uclamp-override to opt in"
            );
        }
        warn!("cgroup {name} {key}={value} overrides UCLAMP_ASSIST/task_profiles values");
        eprintln!("warning: cgroup {name} {key} overrides UCLAMP_ASSIST/task_profiles values");
    }
    // Sienna kernels lock UCLAMP_ASSIST values against init writes.
    // State 2 is an override window: writes land as-is, and going
    // back to the previous state neither replays the ROM values
    // (2 -> 0) nor re-applies assist (2 -> 1), so the override
    // sticks. Restore whatever state was there before, not always 1.
    let lock = "/proc/sys/kernel/uclamp_assist_lock";
    let previous = if matches!(key, "uclamp_min" | "uclamp_max") {
        let state = std::fs::read_to_string(lock)
            .ok()
            .and_then(|s| s.trim().parse::<i32>().ok())
            .filter(|s| (0..=2).contains(s))
            .unwrap_or(1);
        std::fs::write(lock, "2").ok().map(|()| state)
    } else {
        None
    };
    let result = settings::cgroup(name, key, value);
    if let Some(state) = previous {
        let _ = std::fs::write(lock, state.to_string());
    }
    result?;
    update_config(&format!("cgroup_{name}_{key}"), &value.to_string())?;
    println!("ok");
    Ok(())
}

/// Enable or disable restoring tuning values on boot (default: disabled).
pub fn set_persist(enabled: bool) -> Result<()> {
    let value = if enabled { "1" } else { "0" };
    update_config(PERSIST_KEY, value)?;
    info!("ktune persistence set to {value}");
    println!("ok");
    Ok(())
}

/// Opt in to also restoring dangerous entries at boot (Disabled/Extreme
/// thermal, per-app mappings to them, cgroup uclamp, zRAM size/algorithm).
/// Enabling requires the same explicit confirmation as applying them live.
pub fn set_persist_dangerous(enabled: bool, confirm_dangerous: bool) -> Result<()> {
    if enabled {
        require_confirm(confirm_dangerous, "persisting dangerous tuning settings")?;
    }
    let value = if enabled { "1" } else { "0" };
    update_config(PERSIST_DANGEROUS_KEY, value)?;
    info!("ktune dangerous persistence set to {value}");
    println!("ok");
    Ok(())
}

pub fn set_tcp_congestion(value: &str) -> Result<()> {
    settings::network(TCP_CURRENT, value)?;
    update_config("tcp_congestion_control", value)?;
    println!("ok");
    Ok(())
}

pub fn set_qdisc(value: &str) -> Result<()> {
    settings::network(QDISC_CURRENT, value)?;
    update_config("default_qdisc", value)?;
    println!("ok");
    Ok(())
}

pub fn set_swappiness(value: i32) -> Result<()> {
    let v = value.clamp(0, 100);
    fs::write(SWAPPINESS, v.to_string()).with_context(|| "failed to write swappiness")?;
    update_config("vm_swappiness", &v.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_vfs_cache_pressure(value: i32) -> Result<()> {
    let v = value.clamp(0, 1000);
    fs::write(VFS_CACHE_PRESSURE, v.to_string())
        .with_context(|| "failed to write vfs_cache_pressure")?;
    update_config("vm_vfs_cache", &v.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_kcompressd(value: i32) -> Result<()> {
    // Kernel enforces its own max, we just avoid negative numbers
    let v = value.max(0);
    fs::write(KCOMPRESSD, v.to_string()).with_context(|| "failed to write kcompressd")?;
    update_config("vm_kcompressd", &v.to_string())?;
    println!("ok");
    Ok(())
}

pub fn set_mglru(enabled: bool) -> Result<()> {
    settings::set_mglru_state(enabled)?;
    update_config("vm_mglru", if enabled { "1" } else { "0" })?;
    println!("ok");
    Ok(())
}

pub fn set_mglru_ttl(value: i32) -> Result<()> {
    let v = value.clamp(0, 10000);
    fs::write(MGLRU_MIN_TTL, v.to_string())
        .with_context(|| "failed to write lru_gen/min_ttl_ms")?;
    update_config("vm_mglru_ttl", &v.to_string())?;
    println!("ok");
    Ok(())
}

/// Boot restoration is separate from settings explicitly requested this session.
///
/// Opt-in only: nothing is restored unless `tuning persist 1` was set, and
/// dangerous entries are skipped (per-app mappings to Disabled/Extreme are
/// pruned so the watcher cannot apply them) unless dangerous persistence
/// was separately opted into.
pub fn apply_persisted() -> Result<()> {
    let config = load_config();
    if config.is_empty() || !persist_enabled(&config) {
        return Ok(());
    }
    let allow_dangerous = persist_dangerous_enabled(&config);
    if !allow_dangerous {
        let mappings = parse_app_thermals(&config);
        let kept: HashMap<u32, i32> = mappings
            .iter()
            .filter(|&(_, &index)| !is_dangerous_thermal(index))
            .map(|(&uid, &index)| (uid, index))
            .collect();
        if kept.len() != mappings.len() {
            warn!("dropping per-app thermal mappings to Disabled/Extreme at restore");
            update_config(THERMAL_APPS_KEY, &app_thermals_value(&kept))?;
        }
    }
    settings::restore(&load_config(), allow_dangerous)
}

#[cfg(test)]
mod charge_limit_tests {
    use super::ChargeAction::{Forget, Release, Suspend};
    use super::*;

    #[test]
    fn leave_external_stops_alone() {
        let mut config = HashMap::new();
        assert_eq!(charge_action(&config, Some(50), false, true), None);
        config.insert(CHARGE_LIMIT_ENABLED_KEY.into(), "1".into());
        for capacity in 0..=100 {
            assert_eq!(charge_action(&config, Some(capacity), false, true), None);
        }
        assert_eq!(charge_action(&config, Some(50), true, false), Some(Forget));
    }

    #[test]
    fn suspend_once_and_release_at_resume_threshold() {
        let mut config = HashMap::from([
            (CHARGE_LIMIT_ENABLED_KEY.into(), "1".into()),
            (CHARGE_LIMIT_PERCENT_KEY.into(), "80".into()),
            ("charge_limit_resume_gap".into(), "5".into()),
        ]);
        assert_eq!(charge_action(&config, Some(79), false, false), None);
        assert_eq!(
            charge_action(&config, Some(80), false, false),
            Some(Suspend)
        );
        assert_eq!(charge_action(&config, Some(81), true, true), None);
        assert_eq!(charge_action(&config, Some(76), true, true), None);
        assert_eq!(charge_action(&config, Some(75), true, true), Some(Release));
        for capacity in [None, Some(-1), Some(101)] {
            assert_eq!(charge_action(&config, capacity, true, true), None);
            assert_eq!(charge_action(&config, capacity, false, false), None);
        }
        config.insert(CHARGE_LIMIT_PERCENT_KEY.into(), "100".into());
        assert_eq!(charge_action(&config, Some(100), false, false), None);
        assert_eq!(charge_action(&config, Some(100), true, true), Some(Release));
        config.clear();
        assert_eq!(charge_action(&config, Some(81), true, true), Some(Release));
    }
}
