// pc-rootd: the root service behind su. It listens on /dev/socket/pc_rootd; for each request it
//   1. checks the global switch (/data/misc/pcroot/enabled holds 1),
//   2. looks the calling uid up in the manager's policy (/data/misc/pcroot/policy: "uid<TAB>allow|deny"),
//   3. without a decision, asks the manager (abstract socket pcroot-prompt) and waits for the person,
//   4. logs the outcome (/data/misc/pcroot/log) and, when allowed, runs a root shell on the client's
//      descriptors, or on a pty it hands back when the client is a terminal.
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

// 1 allow, 0 deny, -1 no decision. The last line of a uid wins.
static int findPolicy(uid_t uid) {
    char path[256], line[128];
    FILE *f = fopen(buildPath(path, sizeof(path), "policy"), "re");
    if (!f) return -1;
    int result = -1;
    while (fgets(line, sizeof(line), f)) {
        unsigned long u;
        char word[16];
        if (sscanf(line, "%lu %15s", &u, word) != 2 || u != uid) continue;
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
    fprintf(f, "%lld\t%u\t%s\t%s\n", (long long)time(NULL) * 1000, (unsigned)c->uid, describe(d), cmd);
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
};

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
// the package manager reports under /data/app, a base.apk, whose starter is a file owned by the system.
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

// 0 started (or already running), -1 not.
static int startShizuku(unsigned user) {
    if (isShizukuRunning()) return 0;
    char starter[PATH_MAX];
    if (resolveShizukuStarter(user, starter, sizeof(starter)) < 0) return -1;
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
