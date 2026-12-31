// pc-rootd: the root service behind su. It listens on /dev/socket/pc_rootd; for each request it
//   1. checks the global switch (/data/misc/pcroot/enabled holds 1),
//   2. looks the calling uid up in the manager's policy (/data/misc/pcroot/policy: "uid<TAB>allow|deny[<TAB>package]"),
//   3. without a decision, asks the manager (abstract socket pcroot-prompt) and waits for the person,
//   4. logs the outcome (/data/misc/pcroot/log) and, when allowed, runs a root shell on the client's
//      descriptors, or on a pty it hands back when the client is a terminal. The shell runs in the client's mount
//      namespace (su -M: in init's), so it sees the files of the client's Android user (issue #744).
// A second request type (proto.h, pc_root_control) lets the manager start Shizuku as root; see "Shizuku" below.
// It also keeps the name "su" on the PATH only while that file holds 1 (syncSu).
// A request is served by its own forked process, so a prompt never blocks the others.
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <pty.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/mount.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#include "proto.h"

#ifndef PC_ROOT_SHIZUKU_ABI
#define PC_ROOT_SHIZUKU_ABI "x86_64"
#endif

// Android reuses the uid of an uninstalled app for the next package, so the policy names the package a decision
// was given to and the log names the caller; packages.list tells which packages own a uid now (app id, as in user 0).
#ifndef PC_ROOT_PACKAGES_LIST
#define PC_ROOT_PACKAGES_LIST "/data/system/packages.list"
#endif
#define USER_RANGE 100000
#define LOG_MAX_BYTES (256 * 1024)
#define PROMPT_WAIT_MS 45000
#define MANAGER_START_WAIT_MS 6000
// The name "su" exists only while root access is on: this daemon mounts a tmpfs on PC_ROOT_SU_DIR (the last
// directory of every PATH, empty otherwise) and bind-mounts the client, which is installed under another
// name outside every PATH, as PC_ROOT_SU_DIR/su. Init's mounts are shared and the app namespaces are its
// slaves, so a mount and a detach made here reach every process, apps already running included.
// An empty PC_ROOT_SU_DIR (the host test build) turns this off.
#ifndef PC_ROOT_SU_DIR
#define PC_ROOT_SU_DIR "/vendor/xbin"
#endif
#ifndef PC_ROOT_SU_SOURCE
#define PC_ROOT_SU_SOURCE "/system_ext/bin/pcroot/pcroot-client"
#endif
#define PC_ROOT_SU_MOUNT_OPTIONS "mode=0755,context=u:object_r:system_file:s0"
// Shizuku (issue #268): the one thing the control request can run, resolved here and never sent by a client.
#define SHIZUKU_PACKAGE "moe.shizuku.privileged.api"
#define SHIZUKU_STARTER_LIB "lib/" PC_ROOT_SHIZUKU_ABI "/libshizuku.so"
#define SHIZUKU_SERVER_NAME "shizuku_server"
#define SHIZUKU_START_WAIT_MS 15000
#define SHIZUKU_BOOT_TRIES 10
#define SHIZUKU_BOOT_RETRY_MS 3000
#define SYSTEM_ID 1000 /* AID_SYSTEM: the manager's uid, and the group of the files it reads */

enum decision { ALLOW, DENY_OFF, DENY_POLICY, DENY_ANSWER, DENY_NO_MANAGER };

struct caller {
    uid_t uid;
    pid_t pid;
    char cmd[256];
};

static char *buildPath(char *out, size_t n, const char *name) {
    snprintf(out, n, "%s/%s", PC_ROOT_STATE_DIR, name);
    return out;
}

static int isEnabled(void) {
    char path[256], c = '0';
    int fd = open(buildPath(path, sizeof(path), "enabled"), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    if (read(fd, &c, 1) != 1) c = '0';
    close(fd);
    return c == '1';
}

static int isSuPresent(void) {
    return access(PC_ROOT_SU_DIR "/su", F_OK) == 0;
}

static int mountSu(void) {
    if (mount("tmpfs", PC_ROOT_SU_DIR, "tmpfs", MS_NOSUID | MS_NODEV, PC_ROOT_SU_MOUNT_OPTIONS) < 0) return -1;
    int fd = open(PC_ROOT_SU_DIR "/su", O_WRONLY | O_CREAT | O_CLOEXEC, 0755);
    if (fd >= 0) close(fd);
    if (fd >= 0 && mount(PC_ROOT_SU_SOURCE, PC_ROOT_SU_DIR "/su", NULL, MS_BIND, NULL) == 0) return 0;
    umount2(PC_ROOT_SU_DIR, MNT_DETACH);
    return -1;
}

// MNT_DETACH reaches the namespaces that copied the mount even while a process still runs su from it.
static void hideSu(void) {
    while (isSuPresent() && umount2(PC_ROOT_SU_DIR, MNT_DETACH) == 0) {
    }
}

static void syncSu(void) {
    if (!*PC_ROOT_SU_DIR) return;
    int on = isEnabled();
    if (on && !isSuPresent() && mountSu() < 0) perror("pc-rootd: mount su");
    if (!on) hideSu();
}

// The manager replaces the file `enabled`; any event in the state directory makes the daemon look again.
static int openWatch(void) {
    int fd = inotify_init1(IN_CLOEXEC | IN_NONBLOCK);
    if (fd < 0) return -1;
    if (inotify_add_watch(fd, PC_ROOT_STATE_DIR, IN_CLOSE_WRITE | IN_MOVED_TO | IN_CREATE | IN_DELETE) >= 0) return fd;
    close(fd);
    return -1;
}

static void drainWatch(int fd) {
    char buf[4096];
    while (read(fd, buf, sizeof(buf)) > 0) {
    }
}

// The packages that own the uid, from packages.list ("name uid ..."). Fills [first] with the first one and
// returns 1 when [want] is among them (or is NULL and there is one), 0 when not, -1 when the list cannot be read
// (then nothing is known, and a decision keeps applying).
static int findPackages(uid_t uid, const char *want, char *first, size_t n) {
    FILE *f = fopen(PC_ROOT_PACKAGES_LIST, "re");
    if (n) first[0] = 0;
    if (!f) return -1;
    char line[512], name[256];
    int found = 0;
    while (fgets(line, sizeof(line), f)) {
        unsigned long u;
        if (sscanf(line, "%255s %lu", name, &u) != 2 || u != uid % USER_RANGE) continue;
        if (n && !first[0]) snprintf(first, n, "%s", name);
        if (!want || !strcmp(want, name)) found = 1;
    }
    fclose(f);
    return found;
}

// A decision given to a package that no longer owns the uid belongs to whoever had the uid before: not valid.
static int isPolicyForCaller(uid_t uid, const char *packageName) {
    char first[2];
    return !*packageName || findPackages(uid, packageName, first, sizeof(first)) != 0;
}

// 1 allow, 0 deny, -1 no decision. The last line of a uid wins. A line without a package (written before the
// policy kept it) applies; the manager stamps it with the owner of the uid at its next start.
static int findPolicy(uid_t uid) {
    char path[256], line[384];
    FILE *f = fopen(buildPath(path, sizeof(path), "policy"), "re");
    if (!f) return -1;
    int result = -1;
    while (fgets(line, sizeof(line), f)) {
        unsigned long u;
        char word[16], packageName[256] = "";
        if (sscanf(line, "%lu %15s %255s", &u, word, packageName) < 2 || u != uid) continue;
        if (!isPolicyForCaller(uid, packageName)) continue;
        result = !strcmp(word, "allow") ? 1 : !strcmp(word, "deny") ? 0 : -1;
    }
    fclose(f);
    return result;
}

static const char *describe(enum decision d) {
    static const char *const names[] = {"allowed", "off", "denied", "no answer", "no manager"};
    return names[d];
}

static void writeLog(const struct caller *c, enum decision d) {
    char path[256], old[264];
    buildPath(path, sizeof(path), "log");
    struct stat st;
    if (stat(path, &st) == 0 && st.st_size > LOG_MAX_BYTES) {
        snprintf(old, sizeof(old), "%s.1", path);
        rename(path, old);
    }
    FILE *f = fopen(path, "ae");
    if (!f) return;
    // The manager (system) reads it and clears it: a file made by this root daemon is root's, so hand it
    // to the system group, or the Log tab stays empty and clearing it crashes the manager (issue #78).
    fchown(fileno(f), -1, SYSTEM_ID);
    fchmod(fileno(f), 0660);
    char cmd[256];
    snprintf(cmd, sizeof(cmd), "%s", c->cmd);
    for (char *p = cmd; *p; p++)
        if (*p == '\t' || *p == '\n') *p = ' ';
    char packageName[256];
    findPackages(c->uid, NULL, packageName, sizeof(packageName));
    fprintf(f, "%lld\t%u\t%s\t%s\t%s\n", (long long)time(NULL) * 1000, (unsigned)c->uid, describe(d), cmd,
            packageName);
    fclose(f);
}

static int connectPrompt(void) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    size_t n = strlen(PC_ROOT_PROMPT_SOCKET);
    memcpy(addr.sun_path + 1, PC_ROOT_PROMPT_SOCKET, n);
    if (connect(fd, (struct sockaddr *)&addr, offsetof(struct sockaddr_un, sun_path) + 1 + n) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static int isManagerSystem(int fd) {
    struct ucred cred;
    socklen_t len = sizeof(cred);
    return getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &len) == 0 && cred.uid == SYSTEM_ID;
}

static void startManager(void) {
    pid_t pid = fork();
    if (pid != 0) {
        if (pid > 0) waitpid(pid, NULL, 0);
        return;
    }
    int null = open("/dev/null", O_RDWR);
    dup2(null, 0), dup2(null, 1), dup2(null, 2);
    execl("/system/bin/am", "am", "startservice", "--user", "0", "-n",
          "org.lineageos.pcroot/.PromptService", (char *)NULL);
    _exit(127);
}

static int connectManager(void) {
    int fd = connectPrompt();
    if (fd >= 0) return fd;
    startManager();
    for (int waited = 0; waited < MANAGER_START_WAIT_MS; waited += 200) {
        usleep(200 * 1000);
        if ((fd = connectPrompt()) >= 0) return fd;
    }
    return -1;
}

static enum decision askManager(const struct caller *c) {
    int fd = connectManager();
    if (fd < 0) return DENY_NO_MANAGER;
    if (!isManagerSystem(fd)) {
        close(fd);
        return DENY_NO_MANAGER;
    }
    char msg[400];
    int n = snprintf(msg, sizeof(msg), "%u\t%d\t%s\n", (unsigned)c->uid, (int)c->pid, c->cmd);
    if (write(fd, msg, n) != n) {
        close(fd);
        return DENY_NO_MANAGER;
    }
    struct pollfd p = {fd, POLLIN, 0};
    char reply[32] = "";
    if (poll(&p, 1, PROMPT_WAIT_MS) > 0) {
        ssize_t r = read(fd, reply, sizeof(reply) - 1);
        reply[r > 0 ? r : 0] = 0;
    }
    close(fd);
    return !strncmp(reply, "allow", 5) ? ALLOW : reply[0] ? DENY_POLICY : DENY_ANSWER;
}

static enum decision decide(const struct caller *c) {
    if (c->uid == 0) return ALLOW;
    if (!isEnabled()) return DENY_OFF;
    int policy = findPolicy(c->uid);
    if (policy >= 0) return policy ? ALLOW : DENY_POLICY;
    return askManager(c);
}

static const char *denyText(enum decision d) {
    switch (d) {
    case DENY_OFF: return "root access is off";
    case DENY_POLICY: return "root access was not allowed for this app";
    case DENY_NO_MANAGER: return "the root manager did not answer";
    default: return "no answer, root access was not allowed";
    }
}

static void sendDeny(int sock, enum decision d) {
    char msg[128];
    int n = snprintf(msg, sizeof(msg), "%c%s", PC_ROOT_REPLY_DENY, denyText(d));
    write(sock, msg, n);
}

static void sendAccept(int sock, int master) {
    char byte = PC_ROOT_REPLY_ACCEPT;
    struct iovec iov = {&byte, 1};
    char control[CMSG_SPACE(sizeof(int))] = {0};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1};
    if (master >= 0) {
        msg.msg_control = control;
        msg.msg_controllen = sizeof(control);
        struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
        cm->cmsg_level = SOL_SOCKET;
        cm->cmsg_type = SCM_RIGHTS;
        cm->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(cm), &master, sizeof(int));
    }
    sendmsg(sock, &msg, 0);
}

static void sendExit(int sock, int status) {
    int32_t code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
    char msg[5] = {PC_ROOT_REPLY_EXIT};
    memcpy(msg + 1, &code, sizeof(code));
    write(sock, msg, sizeof(msg));
}

struct job {
    uint32_t flags;
    struct winsize ws;
    char cwd[1024], cmd[PC_ROOT_MAX_BLOB], term[64];
    int fds[3];
    int mntNs; /* the caller's mount namespace, or -1 for this daemon's (init's) */
};

// ---- Mount namespace: the caller's ---------------------------------------------------------------------------
// This daemon lives in init's mount namespace. With the headless system user (HSUM) /storage/emulated there is
// the FUSE view of user 0, whose MediaProvider refuses every path of another user (is_user_accessible_path in
// FuseDaemon.cpp): a root shell saw an empty /sdcard and got "Permission denied" on /storage/emulated/10 (issue
// #744). An app's mount namespace has /storage bound from /mnt/user/<its user> by the zygote, and the FUSE daemon
// lets root through everything else, so the shell joins the namespace of the process that ran su, as Magisk's and
// KernelSU's default ("requester", "inherited") does. su -M keeps init's, for mounts that must reach every app.

// The effective uid on the "Uid:" line of /proc/<pid>/status (SO_PEERCRED reports the effective one), or -1.
static long readStatusUid(int procDir) {
    int fd = openat(procDir, "status", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    FILE *f = fdopen(fd, "re");
    if (!f) return close(fd), -1;
    char line[256];
    long uid = -1;
    while (uid < 0 && fgets(line, sizeof(line), f)) {
        unsigned long real, effective;
        if (sscanf(line, "Uid: %lu %lu", &real, &effective) == 2) uid = (long)effective;
    }
    fclose(f);
    return uid;
}

// The mount namespace of the process that connected, or -1 (then the shell stays in this daemon's). The
// directory of /proc/<pid> is opened first and everything after goes through it: if the client left and the pid
// went to another process, the reads through the old directory fail instead of naming the new process, and the
// uid check covers a pid that was taken before the open.
static int openCallerMountNs(const struct ucred *cred) {
    char path[32];
    snprintf(path, sizeof(path), "/proc/%d", (int)cred->pid);
    int dir = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir < 0) return -1;
    int ns = readStatusUid(dir) == (long)cred->uid ? openat(dir, "ns/mnt", O_RDONLY | O_CLOEXEC) : -1;
    close(dir);
    return ns;
}

// In the shell's process, before it looks at any path. setns makes the namespace's root and its / the current
// directory, so the client's directory is entered after this. A failure leaves the shell in init's namespace,
// as before.
static void enterMountNs(int ns) {
    if (ns < 0) return;
    setns(ns, CLONE_NEWNS);
    close(ns);
}

static void __attribute__((noreturn)) execShell(const struct job *j, int slave) {
    if (slave >= 0) {
        setsid();
        ioctl(slave, TIOCSCTTY, 0);
        dup2(slave, 0), dup2(slave, 1), dup2(slave, 2);
        close(slave);
    } else {
        dup2(j->fds[0], 0), dup2(j->fds[1], 1), dup2(j->fds[2], 2);
    }
    for (int i = 0; i < 3; i++) close(j->fds[i]);
    enterMountNs(j->mntNs);
    if (chdir(j->cwd) < 0) chdir("/");
    setenv("PATH", "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin", 1);
    setenv("HOME", "/data/local", 1);
    setenv("SHELL", PC_ROOT_SHELL, 1);
    setenv("TERM", j->term[0] ? j->term : "dumb", 1);
    if (j->cmd[0]) execl(PC_ROOT_SHELL, "sh", "-c", j->cmd, (char *)NULL);
    else execl(PC_ROOT_SHELL, "sh", (char *)NULL);
    _exit(127);
}

static void runShell(int sock, struct job *j) {
    int master = -1, slave = -1;
    if ((j->flags & PC_ROOT_FLAG_TTY) && openpty(&master, &slave, NULL, NULL, &j->ws) < 0) {
        enum decision d = DENY_ANSWER;
        sendDeny(sock, d);
        return;
    }
    signal(SIGCHLD, SIG_DFL);
    pid_t pid = fork();
    if (pid == 0) {
        close(sock);
        if (master >= 0) close(master);
        execShell(j, slave);
    }
    if (slave >= 0) close(slave);
    if (j->mntNs >= 0) close(j->mntNs);
    sendAccept(sock, master);
    if (master >= 0) close(master);
    int status = 0;
    while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
    sendExit(sock, status);
}

static int readJob(int sock, struct job *j) {
    struct pc_root_request hdr;
    char blob[PC_ROOT_MAX_BLOB];
    struct iovec iov[2] = {{&hdr, sizeof(hdr)}, {blob, sizeof(blob)}};
    char control[CMSG_SPACE(sizeof(j->fds))];
    struct msghdr msg = {.msg_iov = iov, .msg_iovlen = 2, .msg_control = control, .msg_controllen = sizeof(control)};
    ssize_t n = recvmsg(sock, &msg, 0);
    if (n < (ssize_t)sizeof(hdr) || hdr.magic != PC_ROOT_MAGIC) return -1;
    size_t blobLen = n - sizeof(hdr);
    uint64_t total = (uint64_t)hdr.cwd_len + hdr.cmd_len + hdr.term_len;
    if (total != blobLen) return -1;
    if (hdr.cwd_len >= sizeof(j->cwd) || hdr.cmd_len >= sizeof(j->cmd) || hdr.term_len >= sizeof(j->term)) return -1;
    struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
    if (!cm || cm->cmsg_type != SCM_RIGHTS || cm->cmsg_len != CMSG_LEN(sizeof(j->fds))) return -1;
    memcpy(j->fds, CMSG_DATA(cm), sizeof(j->fds));
    j->flags = hdr.flags;
    j->ws = (struct winsize){.ws_row = hdr.rows, .ws_col = hdr.cols};
    memcpy(j->cwd, blob, hdr.cwd_len), j->cwd[hdr.cwd_len] = 0;
    memcpy(j->cmd, blob + hdr.cwd_len, hdr.cmd_len), j->cmd[hdr.cmd_len] = 0;
    memcpy(j->term, blob + hdr.cwd_len + hdr.cmd_len, hdr.term_len), j->term[hdr.term_len] = 0;
    return 0;
}

// ---- Shizuku: only the real one (signing certificate) --------------------------------------------------------
// The package manager checked the signature when the APK was installed and the file sits in /data/app, which
// only the system writes, so reading the certificate out of the APK's signing block (v2 and v3) is enough to
// know who signed it. The digest below is the SHA-256 of the DER certificate "CN=Rikka" that signs the official
// builds (github.com/RikkaApps/Shizuku releases). No library: a small SHA-256 and a bounds-checked reader.
static const uint8_t SHIZUKU_CERT_SHA256[32] = {
    0x26, 0x8b, 0x55, 0x90, 0xe8, 0x68, 0xfb, 0x08,
    0xba, 0xe7, 0xe0, 0xac, 0x41, 0x35, 0x64, 0xcd,
    0x1f, 0xf8, 0x8f, 0x5c, 0xcf, 0xf7, 0x4a, 0xf9,
    0xdb, 0xd0, 0xdc, 0x91, 0x8e, 0x30, 0xdb, 0x30};

struct sha256 {
    uint32_t h[8];
    uint8_t buf[64];
    uint64_t total;
};

static uint32_t rotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }

static void sha256Block(struct sha256 *s, const uint8_t *p) {
    static const uint32_t K[64] = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
    uint32_t w[64], v[8];
    for (int i = 0; i < 16; i++)
        w[i] = (uint32_t)p[i * 4] << 24 | (uint32_t)p[i * 4 + 1] << 16 | (uint32_t)p[i * 4 + 2] << 8 | p[i * 4 + 3];
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    memcpy(v, s->h, sizeof(v));
    for (int i = 0; i < 64; i++) {
        uint32_t t1 = v[7] + (rotr(v[4], 6) ^ rotr(v[4], 11) ^ rotr(v[4], 25)) + ((v[4] & v[5]) ^ (~v[4] & v[6])) + K[i] + w[i];
        uint32_t t2 = (rotr(v[0], 2) ^ rotr(v[0], 13) ^ rotr(v[0], 22)) + ((v[0] & v[1]) ^ (v[0] & v[2]) ^ (v[1] & v[2]));
        memmove(v + 1, v, 7 * sizeof(v[0]));
        v[4] += t1;
        v[0] = t1 + t2;
    }
    for (int i = 0; i < 8; i++) s->h[i] += v[i];
}

static void sha256Digest(const uint8_t *data, size_t len, uint8_t out[32]) {
    struct sha256 s = {.h = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19}};
    size_t full = len / 64;
    for (size_t i = 0; i < full; i++) sha256Block(&s, data + i * 64);
    size_t rest = len - full * 64;
    memcpy(s.buf, data + full * 64, rest);
    s.buf[rest++] = 0x80;
    if (rest > 56) {
        memset(s.buf + rest, 0, 64 - rest);
        sha256Block(&s, s.buf);
        rest = 0;
    }
    memset(s.buf + rest, 0, 64 - rest);
    uint64_t bits = (uint64_t)len * 8;
    for (int i = 0; i < 8; i++) s.buf[56 + i] = (uint8_t)(bits >> (56 - 8 * i));
    sha256Block(&s, s.buf);
    for (int i = 0; i < 8; i++)
        for (int j = 0; j < 4; j++) out[i * 4 + j] = (uint8_t)(s.h[i] >> (24 - 8 * j));
}

struct span {
    const uint8_t *p, *end;
};

static uint32_t readLe32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

// A u32-length-prefixed field at the start of *s: moves *s past it and returns it in *out.
static int takeField(struct span *s, struct span *out) {
    if ((size_t)(s->end - s->p) < 4) return -1;
    uint32_t n = readLe32(s->p);
    if (n > (size_t)(s->end - s->p) - 4) return -1;
    out->p = s->p + 4, out->end = s->p + 4 + n;
    s->p += 4 + n;
    return 0;
}

// One signer of a v2 or v3 block: signed data { digests, certificates { cert... }, ... }. 1 when its first
// (leaf) certificate is the official one.
static int isSignerOfficial(struct span signer) {
    struct span data, certs, cert;
    uint8_t digest[32];
    if (takeField(&signer, &data) < 0 || takeField(&data, &certs) < 0 || takeField(&data, &certs) < 0) return 0;
    if (takeField(&certs, &cert) < 0) return 0;
    sha256Digest(cert.p, cert.end - cert.p, digest);
    return !memcmp(digest, SHIZUKU_CERT_SHA256, sizeof(digest));
}

// A v2 or v3 block value: a sequence of signers, all of which must be official, and at least one.
static int isBlockOfficial(struct span value) {
    struct span signers, signer;
    if (takeField(&value, &signers) < 0) return 0;
    int count = 0;
    while (signers.p < signers.end) {
        if (takeField(&signers, &signer) < 0 || !isSignerOfficial(signer)) return 0;
        count++;
    }
    return count > 0;
}

#define SIG_BLOCK_V2 0x7109871au
#define SIG_BLOCK_V3 0xf05368c0u
#define SIG_BLOCK_MAX (2 * 1024 * 1024)

// The pairs of the APK Signing Block, from the offset of the central directory (end of the block).
static int isBlockPairsOfficial(const uint8_t *pairs, size_t len) {
    struct span all = {pairs, pairs + len};
    int seenAny = 0;
    while ((size_t)(all.end - all.p) >= 12) {
        uint64_t n = (uint64_t)readLe32(all.p) | (uint64_t)readLe32(all.p + 4) << 32;
        if (n < 4 || n > (uint64_t)(all.end - all.p) - 8) return 0;
        uint32_t id = readLe32(all.p + 8);
        struct span value = {all.p + 12, all.p + 8 + n};
        all.p += 8 + n;
        if (id != SIG_BLOCK_V2 && id != SIG_BLOCK_V3) continue;
        if (!isBlockOfficial(value)) return 0;
        seenAny = 1;
    }
    return seenAny;
}

static int isApkSignedByShizuku(const char *apk) {
    int fd = open(apk, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    int ok = 0;
    uint8_t tail[65536 + 22], *block = NULL;
    struct stat st;
    if (fstat(fd, &st) < 0 || st.st_size < 22 + 24) goto done;
    size_t tailLen = st.st_size < (off_t)sizeof(tail) ? (size_t)st.st_size : sizeof(tail);
    if (pread(fd, tail, tailLen, st.st_size - tailLen) != (ssize_t)tailLen) goto done;
    size_t eocd = tailLen - 22;
    while (eocd > 0 && readLe32(tail + eocd) != 0x06054b50u) eocd--;
    if (readLe32(tail + eocd) != 0x06054b50u) goto done;
    uint64_t cd = readLe32(tail + eocd + 16);
    if (cd < 32 || cd > (uint64_t)st.st_size) goto done;
    uint8_t foot[24];
    if (pread(fd, foot, sizeof(foot), cd - 24) != (ssize_t)sizeof(foot) || memcmp(foot + 8, "APK Sig Block 42", 16)) goto done;
    uint64_t size = (uint64_t)readLe32(foot) | (uint64_t)readLe32(foot + 4) << 32;
    if (size < 24 || size > SIG_BLOCK_MAX || size + 8 > cd) goto done;
    size_t pairsLen = size - 24;
    block = malloc(pairsLen + 1);
    if (!block || pread(fd, block, pairsLen, cd - size) != (ssize_t)pairsLen) goto done;
    ok = isBlockPairsOfficial(block, pairsLen);
done:
    free(block);
    close(fd);
    return ok;
}

// ---- Shizuku: start its server as root, for the manager only ------------------------------------------------

static int isDigits(const char *s) {
    if (!*s) return 0;
    for (; *s; s++)
        if (*s < '0' || *s > '9') return 0;
    return 1;
}

static int isNamedShizukuServer(const char *pid) {
    static const char *const files[] = {"cmdline", "comm"};
    for (size_t i = 0; i < sizeof(files) / sizeof(files[0]); i++) {
        char path[64], name[64] = "";
        snprintf(path, sizeof(path), "/proc/%s/%s", pid, files[i]);
        FILE *f = fopen(path, "re");
        if (!f) continue;
        size_t n = fread(name, 1, sizeof(name) - 1, f);
        fclose(f);
        name[n] = 0;
        name[strcspn(name, "\n")] = 0;
        if (!strcmp(name, SHIZUKU_SERVER_NAME)) return 1;
    }
    return 0;
}

static int isShizukuRunning(void) {
    DIR *d = opendir("/proc");
    if (!d) return 0;
    int found = 0;
    struct dirent *e;
    while (!found && (e = readdir(d)))
        found = isDigits(e->d_name) && isNamedShizukuServer(e->d_name);
    closedir(d);
    return found;
}

// The starter inside the APK's directory, from the package manager's own answer for that user. Only a path
// the package manager reports under /data/app, a base.apk signed by the official certificate, whose starter
// is a file owned by the system.
static int resolveShizukuStarter(unsigned user, char *out, size_t n) {
    char cmd[128], line[PATH_MAX + 16] = "";
    snprintf(cmd, sizeof(cmd), "/system/bin/pm path --user %u " SHIZUKU_PACKAGE " 2>/dev/null", user);
    FILE *p = popen(cmd, "r");
    if (!p) return -1;
    while (fgets(line, sizeof(line), p) && strncmp(line, "package:", 8)) line[0] = 0;
    pclose(p);
    line[strcspn(line, "\r\n")] = 0;
    const char *apk = line + 8, *tail = "/base.apk";
    size_t len = strlen(apk), tailLen = strlen(tail);
    if (!line[0] || strncmp(apk, "/data/app/", 10) || strstr(apk, "..")) return -1;
    if (len <= tailLen || strcmp(apk + len - tailLen, tail)) return -1;
    if (!isApkSignedByShizuku(apk)) return -1;
    if (snprintf(out, n, "%.*s/" SHIZUKU_STARTER_LIB, (int)(len - tailLen), apk) >= (int)n) return -1;
    struct stat st;
    return stat(out, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == SYSTEM_ID ? 0 : -1;
}

static int runShizukuStarter(const char *path) {
    signal(SIGCHLD, SIG_DFL);
    pid_t pid = fork();
    if (pid < 0) return -1;
    if (pid == 0) {
        int null = open("/dev/null", O_RDWR);
        dup2(null, 0), dup2(null, 1), dup2(null, 2);
        execl(path, path, (char *)NULL);
        _exit(127);
    }
    int status = 0;
    for (int waited = 0; waited < SHIZUKU_START_WAIT_MS; waited += 100) {
        pid_t r = waitpid(pid, &status, WNOHANG);
        if (r == pid) return WIFEXITED(status) && WEXITSTATUS(status) == 0 ? 0 : -1;
        if (r < 0 && errno != EINTR) return -1;
        usleep(100 * 1000);
    }
    return -1;
}

static int isShizukuUp(void) {
    for (int waited = 0; waited < 5000; waited += 250) {
        if (isShizukuRunning()) return 1;
        usleep(250 * 1000);
    }
    return 0;
}

// The Shizuku server looks for its manager app in user 0 only and exits with status 50 when it is not there
// (issue #268: the person uses user 10, where Shizuku is installed). Making the package present for user 0
// is idempotent, and the package manager reports the same signed base.apk for both users.
static void makeShizukuPresentInUserZero(void) {
    FILE *p = popen("/system/bin/pm install-existing --user 0 " SHIZUKU_PACKAGE " >/dev/null 2>&1", "r");
    if (p) pclose(p);
}

// 0 started (or already running), -1 not.
static int startShizuku(unsigned user) {
    if (isShizukuRunning()) return 0;
    char starter[PATH_MAX];
    if (resolveShizukuStarter(user, starter, sizeof(starter)) < 0) return -1;
    makeShizukuPresentInUserZero();
    return runShizukuStarter(starter) == 0 && isShizukuUp() ? 0 : -1;
}

// The manager writes the user id here when "Start at boot" is on; no file, or a bad one, means off.
static int readShizukuBootUser(void) {
    char path[256], line[16] = "";
    FILE *f = fopen(buildPath(path, sizeof(path), "shizuku-boot"), "re");
    if (!f) return -1;
    char *ok = fgets(line, sizeof(line), f);
    fclose(f);
    if (!ok) return -1;
    line[strcspn(line, "\r\n")] = 0;
    return isDigits(line) ? atoi(line) : -1;
}

// Once, after sys.boot_completed: forked, so the loop keeps serving. It gives the package manager a few
// tries, and does nothing when root access is off or no user asked for it.
static void startShizukuAtBoot(void) {
    int user = readShizukuBootUser();
    if (user < 0 || !isEnabled() || fork() != 0) return;
    for (int i = 0; i < SHIZUKU_BOOT_TRIES; i++) {
        if (startShizuku(user) == 0) break;
        usleep(SHIZUKU_BOOT_RETRY_MS * 1000);
    }
    _exit(0);
}

static int isBootCompleted(void) {
#ifdef __ANDROID__
    char value[PROP_VALUE_MAX] = "";
    return __system_property_get("sys.boot_completed", value) > 0 && value[0] == '1';
#else
    return 1;
#endif
}

static void sendText(int sock, char kind, const char *text) {
    char msg[64];
    int n = snprintf(msg, sizeof(msg), "%c%s", kind, text);
    write(sock, msg, n);
}

static void serveControl(int sock, const struct ucred *cred) {
    struct pc_root_control req;
    if (recv(sock, &req, sizeof(req), 0) != (ssize_t)sizeof(req) || req.magic != PC_ROOT_CTL_MAGIC) return;
    // Only the manager (system). Anything else, an app included, gets a denial and nothing runs.
    if (cred->uid != SYSTEM_ID || req.user >= 100000) return sendText(sock, PC_ROOT_REPLY_DENY, "not allowed");
    if (req.op == PC_ROOT_CTL_SHIZUKU_STATUS) return sendText(sock, PC_ROOT_REPLY_ACCEPT, isShizukuRunning() ? "running" : "stopped");
    if (req.op != PC_ROOT_CTL_SHIZUKU_START) return sendText(sock, PC_ROOT_REPLY_DENY, "unknown request");
    struct caller caller = {.uid = cred->uid, .pid = cred->pid};
    snprintf(caller.cmd, sizeof(caller.cmd), "start Shizuku (user %u)", req.user);
    enum decision d = isEnabled() ? ALLOW : DENY_OFF;
    writeLog(&caller, d);
    if (d != ALLOW) return sendText(sock, PC_ROOT_REPLY_DENY, "root off");
    if (startShizuku(req.user) < 0) return sendText(sock, PC_ROOT_REPLY_DENY, "failed");
    sendText(sock, PC_ROOT_REPLY_ACCEPT, "started");
}

static int isControlRequest(int sock) {
    uint32_t magic = 0;
    return recv(sock, &magic, sizeof(magic), MSG_PEEK) == (ssize_t)sizeof(magic) && magic == PC_ROOT_CTL_MAGIC;
}

static void serve(int sock) {

    struct ucred cred;
    socklen_t len = sizeof(cred);
    if (isControlRequest(sock) && getsockopt(sock, SOL_SOCKET, SO_PEERCRED, &cred, &len) == 0) return serveControl(sock, &cred);
    struct job *job = calloc(1, sizeof(*job));
    if (!job || getsockopt(sock, SOL_SOCKET, SO_PEERCRED, &cred, &len) < 0 || readJob(sock, job) < 0) return;
    // Opened now, while the client waits for the answer: a prompt can take a while.
    job->mntNs = (job->flags & PC_ROOT_FLAG_MOUNT_MASTER) ? -1 : openCallerMountNs(&cred);
    struct caller caller = {.uid = cred.uid, .pid = cred.pid};
    snprintf(caller.cmd, sizeof(caller.cmd), "%.*s", (int)sizeof(caller.cmd) - 1, job->cmd[0] ? job->cmd : "(interactive shell)");
    enum decision d = decide(&caller);
    writeLog(&caller, d);
    if (d != ALLOW) return sendDeny(sock, d);
    runShell(sock, job);
}

static int openListening(void) {
    const char *env = getenv("ANDROID_SOCKET_pc_rootd");
    // init makes and binds the socket (pc-rootd.rc) but leaves listen() to the daemon: without it every su
    // got "the root service is not running" (issue #78).
    if (env) {
        int fd = atoi(env);
        return listen(fd, 16) == 0 ? fd : -1;
    }
    unlink(PC_ROOT_SOCKET);
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    strncpy(addr.sun_path, PC_ROOT_SOCKET, sizeof(addr.sun_path) - 1);
    if (fd < 0 || bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(fd, 16) < 0) return -1;
    chmod(PC_ROOT_SOCKET, 0666);
    return fd;
}

int main(void) {
    struct sigaction sa = {.sa_handler = SIG_IGN, .sa_flags = SA_NOCLDWAIT};
    sigaction(SIGCHLD, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);
    int listener = openListening();
    if (listener < 0) return perror("pc-rootd: listen"), 1;
    fcntl(listener, F_SETFL, fcntl(listener, F_GETFL) | O_NONBLOCK);
    int watch = openWatch();
    int isBootDone = 0;
    struct pollfd fds[2] = {{.fd = listener, .events = POLLIN}, {.fd = watch, .events = POLLIN}};
    for (;;) {
        syncSu();
        if (!isBootDone && isBootCompleted()) isBootDone = 1, startShizukuAtBoot();
        // Without inotify (and until boot completes) the state is looked at again every 3 seconds.
        if (poll(fds, watch >= 0 ? 2 : 1, watch >= 0 && isBootDone ? -1 : 3000) < 0 && errno != EINTR) usleep(100 * 1000);
        if (watch >= 0 && (fds[1].revents & POLLIN)) drainWatch(watch);
        if (!(fds[0].revents & POLLIN)) continue;
        int sock = accept4(listener, NULL, NULL, SOCK_CLOEXEC);
        if (sock < 0) continue;
        pid_t pid = fork();
        if (pid == 0) {
            close(listener);
            serve(sock);
            _exit(0);
        }
        close(sock);
    }
}
