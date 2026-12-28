use crate::module::{ScriptWait, handle_updated_modules, prune_modules};
use crate::utils::is_safe_mode;
use crate::{
    assets, defs, ksucalls, metamodule, restorecon,
    utils::{self},
};
use anyhow::{Context, Result, bail};
use log::{error, info, warn};
use std::io::ErrorKind;
use std::{path::Path, time::Instant};

const BOOT_ID_PATH: &str = "/proc/sys/kernel/random/boot_id";
const POST_FS_DATA_BOOT_ID_PATH: &str =
    const_format::concatcp!(defs::LOG_DIR, "post-fs-data.boot_id");
const SERVICE_BOOT_ID_PATH: &str = const_format::concatcp!(defs::LOG_DIR, "service.boot_id");
const BOOT_COMPLETED_BOOT_ID_PATH: &str =
    const_format::concatcp!(defs::LOG_DIR, "boot-completed.boot_id");
const BOOT_STAGE_ID_PATHS: [&str; 3] = [
    POST_FS_DATA_BOOT_ID_PATH,
    SERVICE_BOOT_ID_PATH,
    BOOT_COMPLETED_BOOT_ID_PATH,
];

pub fn on_post_fs_data() -> Result<()> {
    if let Err(e) = ksucalls::ensure_uapi_version_matched() {
        error!("{e:#}, skip on_post_fs_data");
        return Ok(());
    }

    ksucalls::report_post_fs_data();

    utils::umask(0);

    // Clear all temporary module configs early
    if let Err(e) = crate::module_config::clear_all_temp_configs() {
        warn!("clear temp configs failed: {e}");
    }

    let _ = catch_bootlog("logcat", &["logcat", "-b", "all"]);
    let _ = catch_bootlog("dmesg", &["dmesg", "-w", "-r"]);

    if utils::has_magisk() {
        warn!("Magisk detected, skip post-fs-data!");
        return Ok(());
    }

    crate::module::init_module_dirs();

    let safe_mode = crate::utils::is_safe_mode();
    let wait = ScriptWait::Until(Instant::now() + defs::BOOT_STAGE_TIMEOUT);

    if safe_mode {
        // we should still ensure module directory exists in safe mode
        // because we may need to operate the module dir in safe mode
        warn!("safe mode, skip common post-fs-data.d scripts");
    } else {
        // Then exec common post-fs-data scripts
        if let Err(e) = crate::module::exec_common_scripts("post-fs-data.d", wait) {
            warn!("exec common post-fs-data scripts failed: {e}");
        }
    }

    let module_dir = defs::MODULE_DIR;

    assets::ensure_binaries(true).with_context(|| "Failed to extract bin assets")?;

    crate::hot_install::clean_trash();

    // if we are in safe mode, we should disable all modules
    if safe_mode {
        warn!("safe mode, skip post-fs-data scripts and disable all modules!");
        if let Err(e) = crate::module::disable_all_modules() {
            warn!("disable all modules failed: {e}");
        }
        record_boot_stage("post-fs-data", POST_FS_DATA_BOOT_ID_PATH);
        return Ok(());
    }

    if let Err(e) = handle_updated_modules() {
        warn!("handle updated modules failed: {e}");
    }

    if let Err(e) = prune_modules() {
        warn!("prune modules failed: {e}");
    }

    // Refresh /metadata/watchdog/ksu/{modules.rc,preinit/} so the next boot's kernel hook sees the
    // current module set. Acts as a safety net when state was changed outside
    // of ksud's normal mutation commands.
    if let Err(e) = crate::module::regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    if let Err(e) = restorecon::restorecon() {
        warn!("restorecon failed: {e}");
    }

    // load sepolicy.rule
    if crate::module::load_sepolicy_rule().is_err() {
        warn!("load sepolicy.rule failed");
    }

    if let Err(e) = crate::profile::apply_sepolies() {
        warn!("apply root profile sepolicy failed: {e}");
    }

    crate::feature::init_forced_features();

    // load feature config
    if is_safe_mode() {
        warn!("safe mode, skip load feature config");
    } else if let Err(e) = crate::feature::init_features() {
        warn!("init features failed: {e}");
    }

    // re-apply the persisted selinux_hide deny override list; malformed
    // entries are skipped inside, this must never break boot
    if let Err(e) = crate::selinux_hide::apply() {
        warn!("apply selinux_hide deny override failed: {e:#}");
    }

    // re-apply persistent umount entries before module scripts run, so
    // apps spawned from here on already see the mounts hidden
    crate::umount_config::load_umount_config();

    // SUSFS early phase (hide mounts, uname, log) before module scripts;
    // the rest is applied at boot-completed, see susfs::boot_apply_late
    crate::susfs::boot_apply_early();

    // execute metamodule post-fs-data script first (priority)
    if let Err(e) = metamodule::exec_stage_script("post-fs-data", wait) {
        warn!("exec metamodule post-fs-data script failed: {e}");
    }

    // exec modules post-fs-data scripts
    if let Err(e) = crate::module::exec_stage_script("post-fs-data", wait) {
        warn!("exec post-fs-data scripts failed: {e}");
    }

    crate::boot_hide::boot_apply();
    crate::uts_view::boot_apply();

    // load system.prop
    if let Err(e) = crate::module::load_system_prop() {
        warn!("load system.prop failed: {e}");
    }

    // execute metamodule mount script
    if let Err(e) = metamodule::exec_mount_script(module_dir) {
        warn!("execute metamodule mount failed: {e}");
    }

    run_stage("post-mount", wait);

    std::env::set_current_dir("/").with_context(|| "failed to chdir to /")?;
    record_boot_stage("post-fs-data", POST_FS_DATA_BOOT_ID_PATH);

    Ok(())
}

pub fn run_stage(stage: &str, wait: ScriptWait) {
    utils::umask(0);

    if utils::has_magisk() {
        warn!("Magisk detected, skip {stage}");
        return;
    }

    if crate::utils::is_safe_mode() {
        warn!("safe mode, skip {stage} scripts");
        return;
    }

    if let Err(e) = crate::module::exec_common_scripts(&format!("{stage}.d"), wait) {
        warn!("Failed to exec common {stage} scripts: {e}");
    }

    // execute metamodule stage script first (priority)
    if let Err(e) = metamodule::exec_stage_script(stage, wait) {
        warn!("Failed to exec metamodule {stage} script: {e}");
    }

    // execute regular modules stage scripts
    if let Err(e) = crate::module::exec_stage_script(stage, wait) {
        warn!("Failed to exec {stage} scripts: {e}");
    }
}

pub fn on_services() {
    if let Err(e) = ksucalls::ensure_uapi_version_matched() {
        error!("{e:#}, skip on_services");
        return;
    }

    match ksucalls::report_services() {
        Ok(true) => {}
        Ok(false) => {
            info!("services already started, skipping");
            return;
        }
        Err(e) => {
            error!("Failed to report services: {e:#}");
            return;
        }
    }

    info!("on_services triggered!");
    run_stage("service", ScriptWait::NoWait);

    // KTune: restore persisted tuning values (opt-in, see tuning.rs)
    if let Err(e) = crate::tuning::apply_persisted() {
        warn!("failed to restore tuning settings: {e:#}");
    }

    record_boot_stage("service", SERVICE_BOOT_ID_PATH);
}

pub fn on_boot_completed() {
    if let Err(e) = ksucalls::ensure_uapi_version_matched() {
        error!("{e:#}, skip on_boot_completed");
        return;
    }

    ksucalls::report_boot_complete();
    if let Err(e) = write_last_success_boot_id() {
        warn!("failed to write last successful boot id: {e:#}");
    }
    info!("on_boot_completed triggered!");

    crate::preinit::on_boot_completed();

    // SUSFS late phase (sus_paths, cmdline, priority UIDs): targets are
    // mounted and package UIDs exist by now
    crate::susfs::boot_apply_late();

    run_stage("boot-completed", ScriptWait::NoWait);
    record_boot_stage("boot-completed", BOOT_COMPLETED_BOOT_ID_PATH);
}

fn read_boot_id() -> Result<String> {
    let boot_id = std::fs::read_to_string(BOOT_ID_PATH)
        .context("failed to read boot_id device node")?
        .trim()
        .to_owned();
    if boot_id.is_empty() {
        bail!("boot_id device node is empty");
    }
    Ok(boot_id)
}

fn record_boot_stage(stage: &str, path: &str) {
    if let Err(e) = write_boot_id(path) {
        warn!("failed to record {stage} boot id: {e:#}");
    }
}

fn write_boot_id(path: &str) -> Result<()> {
    let boot_id = read_boot_id()?;
    utils::ensure_dir_exists(defs::LOG_DIR)?;
    std::fs::write(path, boot_id.as_bytes()).with_context(|| format!("failed to write {path}"))?;

    Ok(())
}

pub fn clear_boot_stage_ids() -> Result<()> {
    for path in BOOT_STAGE_ID_PATHS {
        match std::fs::remove_file(path) {
            Ok(()) => {}
            Err(e) if e.kind() == ErrorKind::NotFound => {}
            Err(e) => return Err(e).with_context(|| format!("failed to remove {path}")),
        }
    }

    Ok(())
}

fn write_last_success_boot_id() -> Result<()> {
    let boot_id = read_boot_id()?;
    std::fs::write(
        const_format::concatcp!(defs::WORKING_DIR, ".last_success_boot_id"),
        boot_id.as_bytes(),
    )
    .with_context(|| {
        format!(
            "failed to write {}",
            const_format::concatcp!(defs::WORKING_DIR, ".last_success_boot_id")
        )
    })?;

    Ok(())
}

fn catch_bootlog(logname: &str, command: &[&str]) -> Result<()> {
    use std::os::unix::process::CommandExt;
    use std::process::Stdio;

    let logdir = Path::new(defs::LOG_DIR);
    utils::ensure_dir_exists(logdir)?;
    let bootlog = logdir.join(format!("{logname}.log"));
    let oldbootlog = logdir.join(format!("{logname}.old.log"));

    if bootlog.exists() {
        std::fs::rename(&bootlog, oldbootlog)?;
    }

    let bootlog = std::fs::File::create(bootlog)?;

    let mut args = vec!["-s", "9", defs::BOOTLOG_TIMEOUT];
    args.extend_from_slice(command);
    // timeout -s 9 30s logcat > boot.log
    let result = unsafe {
        std::process::Command::new("timeout")
            .process_group(0)
            .pre_exec(|| {
                utils::switch_cgroups();
                Ok(())
            })
            .args(args)
            .stdout(Stdio::from(bootlog))
            .spawn()
    };

    if let Err(e) = result {
        warn!("Failed to start logcat: {e:#}");
    }

    Ok(())
}
