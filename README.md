# Re-KernelSUxx

Re-KernelSUxx is a continuation of the KernelSU fork by backslashxx
(v3.3.1+, commit `cbc0b49`), which itself builds on the original
[KernelSU](https://github.com/tiann/KernelSU) by tiann. KernelSU is a
kernel-based root solution for Android: the driver lives in the kernel,
`ksud` is the userspace daemon, and the Manager app is where you grant
root, manage app profiles, and install modules.

Development happens on the **`alpha`** branch. That is the branch to
build from and the one new changes land on. The `main` branch is kept
as-is and is not updated.

## Status

- Kernel driver version: **32800**
- Kernel/userspace UAPI version: **7**
- Manager package: `xx.gusss.ksu`
- Build updates are posted to the Telegram channel
  [@rekernelsuxxupdate](https://t.me/rekernelsuxxupdate), with the
  Manager APK and a short changelog for each build.

The kernel, `ksud`, and the Manager must agree on the UAPI version. A
Manager built for UAPI 7 running on an older kernel driver still opens,
but in a limited mode: features the kernel does not provide are hidden
or disabled instead of failing. For full functionality, update the
kernel and the Manager together.

## Features

Most of what you would expect from KernelSU is here, plus the extra
work this fork carries. In plain terms:

- Per-app root grants with app profiles, including custom SELinux
  domains that are validated before they are applied.
- Magisk-style modules with install and boot scripts, a `system/`
  overlay, module configuration, preinit actions, and metamodule
  support. Modules can declare what kind of reboot they need, and
  modules with a WebUI get it opened from the Manager.
- Soft reboot that stops the previous session's module scripts first,
  instead of leaving them running.
- Built-in kernel integration for non-GKI kernels (arm64 branch-link
  hooking) as well as the syscall-table hook, and LKM late-load for
  kernels that can load the driver after boot.
- Boot image patching from `ksud` and the Manager, for devices where
  that is the install path.
- SUSFS support on both sides: the kernel integration when your kernel
  carries the SUSFS patches, and a `ksud susfs` command to configure
  it, including the priority UID filter package list.
- Boot hide, UTS view, and mount view filter, each with a toggle in
  the Manager settings and a matching `ksud` command.
- SELinux hide, with an opt-in deny-override list managed through
  `ksud selinux-hide`.
- The usual KernelSU feature toggles: sucompat, kernel umount, sulog,
  adb root, and shell-su-adb-only, listed by `ksud feature list`.
- A hostsredirect implementation in the kernel, and small tools that
  modules tend to need, like a Magisk-compatible `resetprop`.
- A Manager with two UI styles (Material and Miuix), a module
  repository browser, and a limited mode that keeps working when the
  kernel driver is older than the app.

Not everything is on every kernel. Features that need kernel support
stay disabled when the running kernel does not provide it, and the
Manager says so instead of failing silently.

## Requirements

- A kernel with this driver integrated (built-in), or a device where
  the driver can be loaded as a kernel module (LKM / late-load).
- SELinux enabled in the kernel (`CONFIG_SECURITY_SELINUX`); the driver
  depends on it.
- arm64 is the primary target. The Manager APK ships the daemon for
  arm64-v8a, armeabi-v7a, and x86_64.

## Installation

### Manager app

Download the APK from the updates channel and install it. Updating is
the same: install the new APK over the current one. The signing
certificate stays the same across builds, so your settings, profiles,
and modules are kept. There is no need to uninstall first.

### Kernel integration (built-in)

The driver source is in `kernel/`. To build it into a kernel tree:

1. Clone this repository and check out the `alpha` branch.
2. Link the driver into the kernel tree:
   `ln -s <path-to-this-repo>/kernel <kernel-tree>/drivers/kernelsu`
3. Add `obj-$(CONFIG_KSU) += kernelsu/` to `drivers/Makefile`.
4. Add `source "drivers/kernelsu/Kconfig"` to `drivers/Kconfig`.
5. Enable `CONFIG_KSU=y` in your defconfig and build as usual.

`kernel/setup.sh` automates the symlink and Makefile/Kconfig edits,
but it clones the upstream backslashxx repository; if you use it,
point it at this fork's `alpha` branch instead, or do the steps above
by hand so you know exactly what changed in your tree.

Useful Kconfig options beyond `CONFIG_KSU` itself:

- `CONFIG_KSU_HACK_ARM64_BRANCH_LINK` - inline call-site hooking on
  arm64 (needs `CONFIG_KALLSYMS`). This is the hook method used on
  non-GKI kernels; without a working hook method the driver cannot
  intercept `sys_reboot`, and the Manager will report missing boot
  stage records.
- `CONFIG_KSU_TAMPER_SYSCALL_TABLE` - the alternative hook method via
  the syscall table (arm/arm64).
- `CONFIG_KSU_SUSFS` - SUSFS integration, when your kernel carries the
  SUSFS patches.

### Late-load (LKM)

On kernels that support it, the driver can be loaded after boot
instead of being built in. `ksud late-load` loads `kernelsu.ko` (the
embedded module for the detected KMI, or a module you pass with
`--module`) and runs the late-load stage scripts. The Manager also
exposes this flow. Late-load mode is also what the "jailbreak" style
installs use, where root is gained for the current boot only.

## Usage

### Superuser and app profiles

The Manager's Superuser tab lists apps and lets you grant or revoke
root per app. Each app has a profile: the default profile, or a custom
one where you can set the SELinux domain, groups, capabilities, mount
namespace behaviour, and related options. A custom domain is checked
against policy rules before it is applied, so a profile cannot quietly
grant itself permissions the policy does not allow.

### Modules

Modules are installed from zip files in the Manager's Module tab, the
same format as other KernelSU-family managers: `module.prop`,
install/boot scripts, and an optional `system/` overlay. Modules can
be enabled, disabled, and uninstalled from the same tab. A module can
declare `reboot=none`, `reboot=soft`, or `reboot=hard` in
`module.prop`; after installing, the Manager then suggests exactly
that kind of reboot (or none) instead of always asking for a full
reboot. The suggestion is only a prompt - nothing reboots until you
tap it.

### Soft reboot

The Manager and `ksud soft-reboot` can restart the Android userspace
without rebooting the kernel. Module scripts from the previous session
are stopped first, so a soft reboot does not leave stale module
processes running alongside the new session.

### Settings worth knowing

- **Boot hide** - hides the bootloader unlock state from apps.
- **UTS view** - controls the `uname` values apps see (kernel release
  and version strings), globally or per selected app.
- **Mount view filter** - filters module mounts out of the mount
  information apps can read. The toggle is only enabled when the
  running kernel supports it.
- **Limited mode** - not a setting but a state: when the kernel driver
  is older than the Manager expects, unsupported features are hidden
  and the home screen says so. Updating the kernel clears it.

## ksud command line

`ksud` is mostly driven by the Manager, but it is also a usable CLI
from a root shell. A few examples (run `ksud --help` for the full
list):

```sh
ksud module list                 # list installed modules
ksud module install <zip>        # install a module from a zip file
ksud soft-reboot                 # restart Android userspace
ksud late-load --module <ko>     # load the driver module after boot
ksud profile set-sepolicy <package> "<rule>"
ksud feature list                # kernel features and their state
ksud susfs --help                # configure kernel-side SUSFS
ksud boot-hide --help            # bootloader unlock state hiding
ksud uts --help                  # uname values shown to apps
```

Boot-stage commands (`post-fs-data`, `services`, `boot-completed`)
exist for the init integration and are not meant to be run by hand.

## Building

### Manager APK

CI builds the Manager: the `build-manager.yml` GitHub Actions workflow
produces the final APK (Manager plus the embedded `ksud` daemon for
three ABIs) as the `manager` artifact. Locally, it is a standard
Gradle Android project under `manager/`, but the `ksud` binaries must
be in place first:

```sh
mkdir -p manager/app/src/main/jniLibs/arm64-v8a
cp userspace/ksud/target/aarch64-linux-android/release/ksud \
  manager/app/src/main/jniLibs/arm64-v8a/libdaemon.so
cd manager
./gradlew assembleRelease
```

### ksud

`ksud` is a Rust binary under `userspace/ksud`:

```sh
cargo build --release --target aarch64-linux-android \
  --manifest-path userspace/ksud/Cargo.toml
```

You need the Android NDK toolchain configured for the target linker,
the same way CI does it in `ksud.yml`.

### Kernel driver

Built-in: integrate as described above and build your kernel normally.
As a loadable module, see the `build-lkm.yml` / `ddk-lkm.yml`
workflows, which build `kernelsu.ko` against the supported KMI
versions.

## Notes and limitations

- This is an alpha branch. Changes are compile- and CI-verified, and
  tested on real hardware where possible, but not every feature is
  exercised on every device or kernel version. Keep a way to recover
  (a known-good boot image or kernel zip) before flashing.
- Keep the kernel, `ksud`, and Manager on matching UAPI versions.
  Mixing a new Manager with an old kernel gives limited mode; mixing
  a new kernel with an old `ksud` can break boot stages.
- Some features depend on kernel support (SUSFS, mount view filter,
  the arm64 branch-link hook). If the kernel does not provide them,
  the corresponding toggles stay disabled rather than pretending to
  work.
- Root is powerful. Modules and profiles you grant can do anything on
  the device; only install modules from sources you trust.

## Credits

- [tiann](https://github.com/tiann) - original KernelSU.
- backslashxx - the fork this repository continues.
- [KernelSU-Next](https://github.com/KernelSU-Next/KernelSU-Next) -
  several features and fixes ported from there.
- LyraVoid / FinaSU - UTS view, mount view filter, boot hide, and
  other pieces adapted from FinaSU.
- SUSFS - kernel-side support this driver integrates with when the
  kernel carries it.

## License

GPL-3.0. See [LICENSE](LICENSE). The kernel driver under `kernel/`
carries its own license file as well.
