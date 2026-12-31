// Wire format between su (the client) and pc-rootd, and the places both read. Plain C so it builds on
// the host too: `make -C daemon test-build` compiles both with PC_ROOT_STATE_DIR / PC_ROOT_SOCKET
// overridden, which is how the daemon is tried without a device.
#ifndef PC_ROOT_PROTO_H
#define PC_ROOT_PROTO_H

#include <stdint.h>

#ifndef PC_ROOT_STATE_DIR
#define PC_ROOT_STATE_DIR "/data/misc/pcroot"
#endif
#ifndef PC_ROOT_SOCKET
#define PC_ROOT_SOCKET "/dev/socket/pc_rootd"
#endif
#ifndef PC_ROOT_PROMPT_SOCKET
// Abstract name (leading NUL added in code) the manager listens on to ask the person.
#define PC_ROOT_PROMPT_SOCKET "pcroot-prompt"
#endif
#ifndef PC_ROOT_SHELL
#define PC_ROOT_SHELL "/system/bin/sh"
#endif

#define PC_ROOT_MAGIC 0x50435231u /* "PCR1" */
#define PC_ROOT_MAX_BLOB 4096

#define PC_ROOT_FLAG_TTY 1u
/* su -M / --mount-master: the shell runs in the global mount namespace (init's), where its mounts reach every
 * process. Without it the shell joins the caller's mount namespace, so it sees the storage of the caller's user
 * (/sdcard, /storage/emulated/<user>; issue #744). */
#define PC_ROOT_FLAG_MOUNT_MASTER 2u

/* Client to daemon, in one sendmsg with three descriptors (stdin, stdout, stderr) and, without su -M, a fourth: the
 * client's own mount namespace (/proc/self/ns/mnt), which the shell joins. */
struct pc_root_request {
    uint32_t magic;
    uint32_t flags;
    uint16_t rows;
    uint16_t cols;
    uint32_t cwd_len;
    uint32_t cmd_len;
    uint32_t term_len;
    /* followed by cwd, cmd and term bytes (no terminators) */
};

/* Daemon to client: 'A' accepted (a pty master descriptor rides along in tty mode), 'D' denied (followed by
 * a message), then, once the shell ended, 'X' and an int32 exit status. */
#define PC_ROOT_REPLY_ACCEPT 'A'
#define PC_ROOT_REPLY_DENY 'D'
#define PC_ROOT_REPLY_EXIT 'X'

/* Control requests: a second, narrow request type on the same socket, for the manager only (SO_PEERCRED uid
 * 1000). No descriptors ride along and nothing in it names a path or a command: the daemon works out what to
 * run itself. Reply: 'A' or 'D' followed by a short word (see pc-rootd.c). */
#define PC_ROOT_CTL_MAGIC 0x50435332u /* "PCS2" */
#define PC_ROOT_CTL_SHIZUKU_STATUS 1u
#define PC_ROOT_CTL_SHIZUKU_START 2u

struct pc_root_control {
    uint32_t magic;
    uint32_t op;
    uint32_t user; /* the Android user that has Shizuku installed */
};

#endif
