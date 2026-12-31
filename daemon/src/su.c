// su: the client. It asks pc-rootd for a root shell and hands over its own descriptors; the daemon checks
// the global switch and the manager's decision for the calling uid. Nothing here is privileged.
//   su                 interactive root shell
//   su -c "command"    run a command (also: su -c command args...)
//   su -M              the shell runs in the global mount namespace (also --mount-master, -mm); without it, in the
//                      caller's, which shows the storage of the caller's user
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <termios.h>
#include <unistd.h>

#include "proto.h"

static struct termios saved_tty;
static int has_saved_tty;
static int pty_master = -1;

static void restoreTty(void) {
    if (has_saved_tty) tcsetattr(STDIN_FILENO, TCSAFLUSH, &saved_tty);
}

static void onWinch(int sig) {
    (void)sig;
    struct winsize ws;
    if (pty_master >= 0 && ioctl(STDIN_FILENO, TIOCGWINSZ, &ws) == 0) ioctl(pty_master, TIOCSWINSZ, &ws);
}

static int connectDaemon(void) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    strncpy(addr.sun_path, PC_ROOT_SOCKET, sizeof(addr.sun_path) - 1);
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static int sendRequest(int sock, const char *cmd, int tty, int mountMaster) {
    char cwd[1024] = "/";
    if (!getcwd(cwd, sizeof(cwd))) strcpy(cwd, "/");
    const char *term = getenv("TERM");
    if (!term) term = "";
    struct winsize ws = {0};
    if (tty) ioctl(STDIN_FILENO, TIOCGWINSZ, &ws);

    struct pc_root_request hdr = {
        .magic = PC_ROOT_MAGIC,
        .flags = (tty ? PC_ROOT_FLAG_TTY : 0) | (mountMaster ? PC_ROOT_FLAG_MOUNT_MASTER : 0),
        .rows = ws.ws_row,
        .cols = ws.ws_col,
        .cwd_len = strlen(cwd),
        .cmd_len = strlen(cmd),
        .term_len = strlen(term),
    };
    char blob[PC_ROOT_MAX_BLOB];
    if (hdr.cwd_len + hdr.cmd_len + hdr.term_len > sizeof(blob)) {
        fprintf(stderr, "su: command too long\n");
        return -1;
    }
    memcpy(blob, cwd, hdr.cwd_len);
    memcpy(blob + hdr.cwd_len, cmd, hdr.cmd_len);
    memcpy(blob + hdr.cwd_len + hdr.cmd_len, term, hdr.term_len);

    struct iovec iov[2] = {{&hdr, sizeof(hdr)}, {blob, hdr.cwd_len + hdr.cmd_len + hdr.term_len}};
    // The fourth descriptor is this process's own mount namespace, which the shell joins (issue #744). Opening it
    // needs no rights over another process, so the daemon never looks into the caller's /proc. su -M sends none.
    int fds[4] = {STDIN_FILENO, STDOUT_FILENO, STDERR_FILENO, -1};
    if (!mountMaster) fds[3] = open("/proc/self/ns/mnt", O_RDONLY | O_CLOEXEC);
    size_t count = fds[3] >= 0 ? 4 : 3;
    char control[CMSG_SPACE(sizeof(fds))] = {0};
    struct msghdr msg = {.msg_iov = iov, .msg_iovlen = 2, .msg_control = control,
                         .msg_controllen = CMSG_SPACE(count * sizeof(int))};
    struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
    cm->cmsg_level = SOL_SOCKET;
    cm->cmsg_type = SCM_RIGHTS;
    cm->cmsg_len = CMSG_LEN(count * sizeof(int));
    memcpy(CMSG_DATA(cm), fds, count * sizeof(int));
    int sent = sendmsg(sock, &msg, 0) < 0 ? -1 : 0;
    if (fds[3] >= 0) close(fds[3]);
    return sent;
}

// Reads the first reply; returns the descriptor that came with it (or -1) and the status byte.
static int readFirstReply(int sock, char *status, char *text, size_t textLen) {
    char buf[256];
    char control[CMSG_SPACE(sizeof(int))];
    struct iovec iov = {buf, sizeof(buf) - 1};
    struct msghdr msg = {.msg_iov = &iov, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof(control)};
    ssize_t n;
    do n = recvmsg(sock, &msg, 0);
    while (n < 0 && errno == EINTR);
    if (n <= 0) return -2;
    buf[n] = 0;
    *status = buf[0];
    snprintf(text, textLen, "%s", buf + 1);
    int fd = -1;
    for (struct cmsghdr *cm = CMSG_FIRSTHDR(&msg); cm; cm = CMSG_NXTHDR(&msg, cm))
        if (cm->cmsg_level == SOL_SOCKET && cm->cmsg_type == SCM_RIGHTS) memcpy(&fd, CMSG_DATA(cm), sizeof(int));
    return fd;
}

static int readExit(int sock) {
    char buf[8];
    ssize_t n;
    do n = read(sock, buf, sizeof(buf));
    while (n < 0 && errno == EINTR);
    if (n < 5 || buf[0] != PC_ROOT_REPLY_EXIT) return 255;
    int32_t code;
    memcpy(&code, buf + 1, sizeof(code));
    return code;
}

static void writeAll(int fd, const char *p, ssize_t n) {
    while (n > 0) {
        ssize_t w = write(fd, p, n);
        if (w < 0 && errno == EINTR) continue;
        if (w <= 0) return;
        p += w;
        n -= w;
    }
}

// Raw mode on the person's terminal, bytes both ways between it and the pty the shell runs on.
static int pumpPty(int sock, int master) {
    pty_master = master;
    struct sigaction sa = {.sa_handler = onWinch};
    sigaction(SIGWINCH, &sa, NULL);
    onWinch(0);
    if (tcgetattr(STDIN_FILENO, &saved_tty) == 0) {
        has_saved_tty = 1;
        struct termios raw = saved_tty;
        cfmakeraw(&raw);
        tcsetattr(STDIN_FILENO, TCSAFLUSH, &raw);
    }
    struct pollfd pfds[3] = {{STDIN_FILENO, POLLIN, 0}, {master, POLLIN, 0}, {sock, POLLIN, 0}};
    char buf[4096];
    int open_stdin = 1;
    for (;;) {
        pfds[0].fd = open_stdin ? STDIN_FILENO : -1;
        if (poll(pfds, 3, -1) < 0 && errno != EINTR) break;
        if (pfds[1].revents & (POLLIN | POLLHUP)) {
            ssize_t n = read(master, buf, sizeof(buf));
            if (n > 0) writeAll(STDOUT_FILENO, buf, n);
            if (n < 0 && errno != EINTR && errno != EIO) break;
            if (n == 0 || (n < 0 && errno == EIO)) pfds[1].fd = -1;
        }
        if (open_stdin && (pfds[0].revents & (POLLIN | POLLHUP))) {
            ssize_t n = read(STDIN_FILENO, buf, sizeof(buf));
            if (n > 0) writeAll(master, buf, n);
            else if (n == 0) open_stdin = 0;
        }
        if (pfds[2].revents & (POLLIN | POLLHUP)) {
            // The shell ended: take what is left on the pty, then the status.
            struct pollfd drain = {master, POLLIN, 0};
            while (poll(&drain, 1, 50) > 0) {
                ssize_t n = read(master, buf, sizeof(buf));
                if (n <= 0) break;
                writeAll(STDOUT_FILENO, buf, n);
            }
            break;
        }
    }
    restoreTty();
    return readExit(sock);
}

static void printUsage(void) {
    fprintf(stderr, "usage: su [-M] [-c COMMAND [ARG...]]\n\nRuns COMMAND (default: an interactive shell) as root, when Root access is on\nin Settings and the Root manager allows this app.\n\n  -M, --mount-master  run in the global mount namespace, where mounts reach every app\n");
}

static int isWordIn(const char *arg, const char *const *words, size_t n) {
    for (size_t i = 0; i < n; i++)
        if (!strcmp(arg, words[i])) return 1;
    return 0;
}

// Options and user names other su implementations accept and callers such as libsu (Shizuku) pass. This su
// has one root shell with no user switching, so they change nothing; an unknown word still prints the usage.
static int isIgnoredArg(const char *arg) {
    static const char *const ignored[] = {"-", "-l", "--login", "-m", "-p", "--preserve-environment", "root", "0"};
    return isWordIn(arg, ignored, sizeof(ignored) / sizeof(ignored[0]));
}

// The spellings of Magisk's and KernelSU's mount master option.
static int isMountMasterArg(const char *arg) {
    static const char *const words[] = {"-M", "-mm", "--mount-master"};
    return isWordIn(arg, words, sizeof(words) / sizeof(words[0]));
}

int main(int argc, char **argv) {
    char cmd[PC_ROOT_MAX_BLOB / 2] = "";
    int mountMaster = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-h") || !strcmp(argv[i], "--help")) return printUsage(), 0;
        if (!strcmp(argv[i], "-v") || !strcmp(argv[i], "--version")) return puts("pc-su 1"), 0;
        if (!strcmp(argv[i], "-c") || !strcmp(argv[i], "--command")) {
            for (int j = i + 1; j < argc; j++) {
                if (strlen(cmd) + strlen(argv[j]) + 2 >= sizeof(cmd)) return fprintf(stderr, "su: command too long\n"), 1;
                if (j > i + 1) strcat(cmd, " ");
                strcat(cmd, argv[j]);
            }
            break;
        }
        if (isMountMasterArg(argv[i])) {
            mountMaster = 1;
            continue;
        }
        if (isIgnoredArg(argv[i])) continue;
        return printUsage(), 1;
    }

    int sock = connectDaemon();
    if (sock < 0) return fprintf(stderr, "su: the root service is not running\n"), 1;
    int tty = isatty(STDIN_FILENO);
    if (sendRequest(sock, cmd, tty, mountMaster) < 0) return fprintf(stderr, "su: cannot reach the root service\n"), 1;

    char status = 0, text[256];
    int fd = readFirstReply(sock, &status, text, sizeof(text));
    if (fd == -2) return fprintf(stderr, "su: the root service did not answer\n"), 1;
    if (status == PC_ROOT_REPLY_DENY) return fprintf(stderr, "su: %s\n", text), 1;
    if (status != PC_ROOT_REPLY_ACCEPT) return fprintf(stderr, "su: unexpected answer\n"), 1;
    if (tty && fd >= 0) return pumpPty(sock, fd);
    return readExit(sock);
}
