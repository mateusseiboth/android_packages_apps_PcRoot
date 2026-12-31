# PcRoot: root access for LineageOS for PCs

Root for apps, **off by default**, with a root manager like KernelSU's manager: the apps that asked for root,
allow or deny for each, a prompt the first time, a log of root use, and the on/off state.

- `daemon/`: `pc-rootd`, the root service, and `su`, the client (C, no libraries).
- `core/`: the decisions in plain Kotlin (policy file, log lines, prompt message, the list of apps).
- `src/`, `res/`: the root manager app (Compose), system user, persistent.
- Settings > System > Root access (packages/apps/Settings, branch `adblock-root`) has the switch. It shows
  only while Developer options are on.

## What the person sees

1. Settings > System > Root access: the switch is off. Turning it on asks for a confirmation.
2. An app runs `su` (for example `su -c id`). With no decision yet, the manager opens "Allow root access to
   <app>?" with Deny, Allow once and Always allow. No answer in 40 seconds is a denial for that time.
3. The manager (launcher entry "Root manager", also linked from the Settings page) has three pages in a
   sidebar (icons only on a narrow window). Access: the root switch, the password option and the last
   requests. Apps: every app that asked, with its icon, its decision, a switch to allow or deny and
   "Ask again" to forget the decision. Log: the time, app, outcome and command of each request.
4. Optional password: in the manager, "Ask for a password before allowing root". Turning it on asks for a new
   password twice (at least 4 characters). While it is on, Allow once and Always allow in the prompt ask for
   the password first; a wrong password or Cancel is a denial for that request, and Deny needs no password.
   The switches and "Ask again" in the Apps page ask for it too. "Change password" and turning the option off
   ask for the current one. The 40 second limit covers the password too.
5. Turning the switch off: `su` disappears from the PATH at once, in every process, and a new `su` finds no
   such command. A shell that is already running keeps running until it ends.

## Shizuku (issue #268)

Shizuku shows its own "Start (root)" button only in user 0, and the person uses user 10 on this system, so
the Root manager starts it instead. Access page, section "Shizuku", shown only while `moe.shizuku.privileged.api`
is installed for the user who opened the manager:

- "Start Shizuku": starts the server as root and shows whether it runs (a process named `shizuku_server`).
  It is disabled, with a one line hint, while Root access is off. With the password option on, it asks for the
  password like the other actions. The server stops at reboot.
- "Start at boot": when on, and Root access is on, `pc-rootd` starts Shizuku once after `sys.boot_completed=1`
  (a few tries, in case the package manager is not ready). Off by default.

How: the manager (system) asks `pc-rootd` over the same socket with a second request type (`pc_root_control`
in `proto.h`, magic `PCS2`): status or start, plus the user id. The daemon accepts it only from uid 1000
(`SO_PEERCRED`), runs nothing but the one thing it resolves itself, and refuses start while `enabled` is not 1.
It asks the package manager (`pm path --user N moe.shizuku.privileged.api`), accepts only a `base.apk` under
`/data/app`, takes `lib/x86_64/libshizuku.so` next to it (must be a file owned by system) and runs it as root;
the client never sends a path or command. Each start is a line in the log (it never becomes a row in the Apps tab: the manager is not an app that asks). The Shizuku server looks for its manager in user 0 and exits with status 50 when it is not installed there, so before the start the daemon runs `pm install-existing --user 0` for it. The manager reaches the daemon
through `RootStateProvider` (`get_shizuku`, `start_shizuku`, `set_shizuku_boot`), whose caller's user decides
which user's Shizuku it is, so the manager in user 10 works. "Start at boot" is the file
`/data/misc/pcroot/shizuku-boot` (the user id). Only the real Shizuku: both the manager and the daemon check the signing certificate, not the package
name. The official APK is signed by `CN=Rikka`, certificate SHA-256
`268b5590e868fb08bae7e0ac413564cd1ff88f5ccff74af9dbd0dc918e30db30`. The manager shows the section only when
the installed package's signers (`GET_SIGNING_CERTIFICATES`) all have that digest (`ShizukuService`). That is
only for display; the check that counts is in `pc-rootd` (`isApkSignedByShizuku`), because the daemon never
trusts the manager's word before running something as root: it opens the `base.apk` the package manager
reported, reads the APK Signing Block (v2 and v3 blocks, no library, its own SHA-256), and starts nothing
unless every signer's leaf certificate has that digest. The package manager verified the signature at
install and `/data/app` is writable only by the system, so reading the certificate from the block is enough.
APKs with only a v1 (JAR) signature are refused. Another app that takes the package name is therefore never
shown and never started. Limit: start-at-boot holds one user id.

## How it works

```
app: su -c cmd ──unix socket /dev/socket/pc_rootd──> pc-rootd (root, init service)
                                                       │ 1. /data/misc/pcroot/enabled == 1 ?
                                                       │ 2. /data/misc/pcroot/policy: uid allow|deny ?
                                                       │ 3. no decision: ask the manager
manager (system uid, persistent) <─abstract socket "pcroot-prompt"─┘     (prompt, stores "always")
                                                       │ 4. line in /data/misc/pcroot/log
                                                       └ 5. root shell on the app's stdin/out/err
                                                           (or on a pty it hands back, for a terminal)
```

- `su` is a normal executable (no setuid: apps run with `no_new_privs` and nosuid mounts, so setuid cannot
  work). It sends its three descriptors to the daemon with `SCM_RIGHTS`; the daemon learns the caller's uid
  from `SO_PEERCRED`, which an app cannot forge.
- With a terminal on stdin (adb shell, an on-device terminal) the daemon makes a pty, runs the shell on it and
  gives the master back; `su` puts the terminal in raw mode and relays the bytes and window size. Without a
  terminal (`Runtime.exec`, pipes) the shell runs on the app's own descriptors.
- Every request is served by its own forked process, so a prompt never blocks other requests.
- Only root may talk to the manager's socket (`getPeerCredentials`), and the daemon only talks to a manager
  running as uid 1000. An app cannot make the manager show a prompt or store a decision.
- `/data/misc/pcroot` is owned by system (mode 0770): `enabled` (`1` = on; missing or anything else = off),
  `policy` (`uid<TAB>allow|deny<TAB>package`), `log` (`ms<TAB>uid<TAB>outcome<TAB>command<TAB>package`, rotated at
  256 KB to `log.1`). Android gives the uid of an uninstalled app to the next package that needs one (a runtime
  overlay included), so the package is stored next to the uid: the daemon ignores a policy line whose package no
  longer owns the uid (it reads `/data/system/packages.list`), and the manager ignores overlays when it maps a uid to
  an app and drops the decisions of a uid left with none. Lines without the package (older files) still apply; the
  manager stamps them with the uid's current package at its start. Old and new daemon and app read each other's files.
- Settings talks to the manager through the provider `org.lineageos.pcroot.state`, which runs once, in the
  system user's process (`singleUser`), and answers the system app of any user. With a headless system user
  the person is user 10 or later, whose processes (uid 1010000) cannot read `/data/misc/pcroot`: the manager
  opened there reads and changes the state through the same provider (`RemoteRootStore`), and the prompt opens
  on the screen's user (`startActivityAsUser`, `UserHandle.CURRENT`) and answers through it (`is_pending`,
  `answer`). Only the system user's process listens on `pcroot-prompt`.
- The password option is entirely in the manager: `pc-rootd` does not know about it. The manager keeps one
  line (`v1`, iterations, salt, hash; PBKDF2WithHmacSHA256, 310000 iterations, random 16 byte salt, 256 bit
  key) in its own private file `files/password` (mode 0600), which is per user: the prompt and the manager
  of the user on screen check that user's password. It is not in `/data/misc/pcroot` because that
  directory is shared with the daemon and the system group, and only the manager ever needs the hash. The
  option is on while that file holds a valid record. The password itself is never stored or logged. A decision
  already stored in the policy keeps working without a password; only changing it asks. Someone who can run
  `su` or write the policy file as root can still bypass the check: it protects the prompt and the manager.
- The name `su` exists only while root access is on. The client is installed as
  `/system_ext/bin/pcroot/pcroot-client`, a directory that is on no PATH and a file name that is not `su`, so
  with root access off (the default) no `su` exists under any path or name a root detector checks, and a root
  that the person adds themselves (KernelSU, Magisk) is not shadowed by ours. `pc-rootd` puts the name on
  the PATH only while `enabled` holds `1`: it sets `sys.pc.root.su`, and init (`pc-rootd.rc`; only init may mount on
  vendor files under SELinux) mounts a tmpfs on `/vendor/xbin` (the last directory of every PATH, an empty directory
  made by the `pc-su-dir` module) and bind-mounts the client on `/vendor/xbin/su`; when the switch goes off init
  takes both off again. The daemon notices a change at once: it
  watches `/data/misc/pcroot` with inotify (every 3 seconds if inotify is not available). Init's mounts are
  shared and the zygote and app mount namespaces are slaves of it (`MS_SLAVE | MS_REC` in the zygote), so the
  mount and the detach reach every process, apps that were already running included, with no reboot. The
  daemon starts when the APEXes are active (`apexd.status=activated`), before the first app, and applies the
  saved state then, so the state is right at boot. Because `/vendor/xbin` is last on the PATH, a root added
  by the person in an earlier directory wins over ours even while ours is on.
- What is still visible with root access off: the service `pc_rootd`, its socket `/dev/socket/pc_rootd` and
  the file `/system_ext/bin/pcroot/pcroot-client`. The names are not the ones root detectors usually look for
  (`su`, `magisk`, `supersu`, `busybox`, `ksu` and the like), so they were left alone; renaming the socket
  would change the daemon, the client and the SELinux policy together and was not needed.

Supported `su` forms: `su`, `su -c COMMAND [ARG...]`, `su -M` (also `-mm`, `--mount-master`), `su -h`, `su -v`.
`-l`, `-p` and `-m` are accepted and ignored. The shell is `/system/bin/sh` as root (uid 0) in the daemon's SELinux
domain. There is no user switching (`su USER`).

The shell runs in the mount namespace of the process that ran `su` (Magisk's "requester" and KernelSU's "inherited"
default), so `/sdcard` and `/storage/emulated/<user>` are the storage of the caller's Android user (issue #744). The
daemon itself lives in init's mount namespace, where `/storage/emulated` is the FUSE view of user 0: with the headless
system user the person is user 10 or later, and user 0's MediaProvider refuses their paths, so a root shell there saw
an empty `/sdcard` and got "Permission denied" on `/storage/emulated/10`. `su` opens its own
`/proc/self/ns/mnt` and sends it with its stdin, stdout and stderr, and the shell's process enters it with `setns`
before it changes to the caller's directory (the daemon never opens another process's `/proc`: under SELinux that
would take `CAP_SYS_PTRACE`, which AOSP forbids). When the client sends none or `setns` fails, the shell runs in
init's namespace as before. `su -M` keeps init's namespace on purpose, for mounts that must
reach every process. There `/sdcard` is user 0's storage, and the person's files are at `/storage/emulated/<user>`
(user 0's FUSE daemon lets root through to other users' storage, device/pc
`patches/packages/providers/MediaProvider/0004`), `/mnt/user/<user>/emulated/<user>` or `/data/media/<user>`. KernelSU's
`su -M` and its global namespace get the same.

## KernelSU, as an option

KernelSU gives root from inside the kernel. It is not this project's root and it is off by default, but since KernelSU
3.3 (its `CONFIG_KSU_X86_PATCH_SYSCALL_DISPATCHER`, see its `website/docs/guide/x86_64-support.md`) it runs as a
loadable module on a non-GKI x86_64 kernel like ours, a stable Linux 7.2.15. The system carries it as an option:

- `external/kernelsu` is our fork of tiann/KernelSU (branch `lineage-24.0`: tag v3.3.2 plus our commits).
  `device/pc/pc_x86_64/kernel/build_kernelsu.sh` builds its module with the kernel and signs it with the builder's
  key like every other module, so it loads with Secure Boot on. The kernel exports what the module calls in the
  `KERNELSU` namespace (`kernel/patches/0069`); upstream's own loader patches those addresses into the module instead,
  which would break the signature.
- The module ships as `/vendor/lib/modules/kernelsu.ko`, blocked for ueventd and modprobe. pc-init loads it only when
  the boot entry has `pc.ksu=1`: the GRUB entry "LineageOS (<place>), KernelSU" in each install's more options
  submenu (pc-installd) and "LineageOS (KernelSU)" on the live ISO. The main entry starts without it and is the way
  back when a KernelSU module stops the start; the previous system starts with its own module, or without one.
- Why not in the kernel itself: the dispatcher patch rewrites `x64_sys_call` at load time to call through
  `sys_call_table`, which takes back the kernel's branch history (BHI) hardening of the syscall path for as long
  as the module is loaded. That cost is only paid by those who pick the KernelSU entry.
- KernelSU's manager is upstream's APK (package `me.weishu.kernelsu`, release v3.3.2 or newer); `ksud` and the
  modules live in `/data/adb`, which updates keep. Modules that mount files need a metamodule (meta-overlayfs).

Our own `su` stays the root of the normal entry: it needs no kernel change, works with the manager in the tree and
honours the global switch. With KernelSU running, its `su` (for the apps it allows, at `/system/bin/su`) comes before
ours on the PATH; keep root access off here to have a single prompt. Hiding root from other apps, KernelSU's modules
and root before userspace are up are what KernelSU adds; none is a goal of this daemon.

## Not covered

- The root shell runs in AOSP's `su` domain (`u:r:su:s0`, written to `/proc/thread-self/attr/exec` before the exec),
  which exists only on userdebug and eng builds: a user build has no root through this daemon. The daemon itself
  is enforcing (`daemon/sepolicy/private/pc_rootd.te`).
- Running shells are not killed when the switch goes off.
- Apps in other users get the same uid-based decision per user (the uid includes the user).
- An uninstalled app loses its decision: `GrantPruner` (system user process) drops it on `PACKAGE_FULLY_REMOVED` (per user, not on an update, not while another package shares the uid) and, at start, for every app uid with no package left. The Apps list also hides uids with no package, so old log lines of a removed app do not bring it back.

## Where things are

- `daemon/src/pc-rootd.c` (also `syncSu`, the mount of the `su` name), `daemon/src/su.c`, `daemon/src/proto.h`, `daemon/pc-rootd.rc`.
- `core/src/.../`: `PolicyCodec`, `RootLog`, `PromptRequest`, `AppRoster`, `Choice`, `Password` (hash, file
  line and rules for a new password).
- `core/.../ShizukuControl.kt` and `src/.../ShizukuService.kt`, `ShizukuClient.kt`: the Shizuku control request, the
  provider-side service and the manager-side client.
- `src/.../`: `RootApp` (starts `PromptServer`), `PromptBroker`, `PromptActivity`, `RootStateProvider`,
  `RootStore`, `PasswordStore`, `ui/` (`PasswordDialog`).

## Try without a device

```
make -C daemon test-build        # builds pc-rootd and su into /var/tmp-disk/pcroot-host with host paths
tools/typecheck.sh               # PCROOT_JARS=<dir with framework.jar and kotlinx_coroutines.jar>
```

On the host the daemon reads `state/` next to its socket instead of `/data/misc/pcroot`. Start it as your
user, `echo 1 > state/enabled`, write `<your uid><TAB>allow` in `state/policy`, run `su -c id`.

## Test in the VM

1. Boot the image. Settings > System: Root access is hidden until Developer options are on; turn them on.
2. Settings > System > Root access: off. In a terminal app or `adb shell`: `su -c id` prints `su: not found`;
   `ls /system/bin/su /system/xbin/su /system_ext/bin/su /vendor/xbin/su` finds nothing, `which su` finds nothing
   and `grep su /proc/mounts` shows no mount.
3. Turn it on (confirm). `su -c id` from `adb shell`: the Root manager opens the prompt. Choose Allow once:
   `uid=0(root)`. Run again: it asks again. Choose Always allow: it stops asking.
4. Root manager: the shell's uid is listed as Allowed; flip it to Denied: `su -c id` is refused. "Ask again"
   brings the prompt back.
5. Interactive: `su`, then `id`, `tty`, resize the terminal, `exit`.
6. The Log page shows each attempt. Turn the switch off: `su` is gone at once (also in an app that was already
   open: `Runtime.exec("su")` fails), without a reboot.
7. Reboot: the switch stays as it was (`which su` finds `/vendor/xbin/su` only if it was on); decisions stay.
8. Password: Root manager > turn on "Ask for a password before allowing root", set a password twice. `su -c id`
   from `adb shell`: Always allow asks for it; a wrong one denies (`su` is refused, the Log says Denied). Flip
   an app's switch or press "Ask again": the password is asked. Leave the prompt alone for 40 seconds: denied.
   "Change password" and turning the option off ask for the current password.
9. Shizuku (installed in user 10): Root access off: Access page shows "Turn on root access to start Shizuku." and the
   button is disabled. On: Start; the section says Running and Shizuku's own app shows "running, root". Turn on
   "Start at boot", reboot, wait: Shizuku runs without a tap. The Log has "start Shizuku (user 10)".
