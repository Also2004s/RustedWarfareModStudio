#include <jni.h>

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
#include <unwind.h>

#ifndef SYS_gettid
#define SYS_gettid __NR_gettid
#endif

#define CRASH_MAX_FRAMES 128
#define CRASH_MAX_MAPS_BYTES (160 * 1024)
#define CRASH_DUMP_PREFIX "native-"

static int g_dir_fd = -1;
static volatile sig_atomic_t g_installed = 0;
static volatile sig_atomic_t g_in_handler = 0;
static struct sigaction g_old_actions[32];
static unsigned char g_alt_stack[64 * 1024];

struct crash_buf {
    char data[1024];
    size_t len;
};

static void buf_flush(struct crash_buf *b, int fd) {
    if (b->len > 0) {
        size_t off = 0;
        while (off < b->len) {
            ssize_t n = write(fd, b->data + off, b->len - off);
            if (n <= 0) {
                if (n < 0 && errno == EINTR) continue;
                break;
            }
            off += (size_t) n;
        }
        b->len = 0;
    }
}

static void buf_putc(struct crash_buf *b, int fd, char c) {
    if (b->len >= sizeof(b->data)) buf_flush(b, fd);
    b->data[b->len++] = c;
}

static void buf_puts(struct crash_buf *b, int fd, const char *s) {
    if (!s) s = "(null)";
    while (*s) {
        buf_putc(b, fd, *s++);
    }
}

static void buf_put_unsigned(struct crash_buf *b, int fd, unsigned long long value, int base) {
    char tmp[32];
    int i = 0;
    const char *digits = "0123456789abcdef";
    if (value == 0) {
        buf_putc(b, fd, '0');
        return;
    }
    while (value > 0 && i < (int) sizeof(tmp)) {
        tmp[i++] = digits[value % (unsigned) base];
        value /= (unsigned) base;
    }
    while (i > 0) {
        buf_putc(b, fd, tmp[--i]);
    }
}

static void buf_put_long(struct crash_buf *b, int fd, long long value) {
    if (value < 0) {
        buf_putc(b, fd, '-');
        buf_put_unsigned(b, fd, (unsigned long long) (-(value + 1)) + 1ULL, 10);
    } else {
        buf_put_unsigned(b, fd, (unsigned long long) value, 10);
    }
}

static void buf_put_hex(struct crash_buf *b, int fd, uintptr_t value) {
    buf_puts(b, fd, "0x");
    buf_put_unsigned(b, fd, (unsigned long long) value, 16);
}

static void append_kv_str(struct crash_buf *b, int fd, const char *key, const char *value) {
    buf_puts(b, fd, key);
    buf_puts(b, fd, "=");
    buf_puts(b, fd, value);
    buf_putc(b, fd, '\n');
}

static void append_kv_long(struct crash_buf *b, int fd, const char *key, long long value) {
    buf_puts(b, fd, key);
    buf_puts(b, fd, "=");
    buf_put_long(b, fd, value);
    buf_putc(b, fd, '\n');
}

static void append_kv_hex(struct crash_buf *b, int fd, const char *key, uintptr_t value) {
    buf_puts(b, fd, key);
    buf_puts(b, fd, "=");
    buf_put_hex(b, fd, value);
    buf_putc(b, fd, '\n');
}

static const char *signal_name(int sig) {
    switch (sig) {
        case SIGABRT: return "SIGABRT";
        case SIGSEGV: return "SIGSEGV";
        case SIGBUS: return "SIGBUS";
        case SIGILL: return "SIGILL";
        case SIGFPE: return "SIGFPE";
        case SIGTRAP: return "SIGTRAP";
#ifdef SIGSYS
        case SIGSYS: return "SIGSYS";
#endif
        default: return "SIGUNKNOWN";
    }
}

struct unwind_state {
    uintptr_t frames[CRASH_MAX_FRAMES];
    int count;
};

static _Unwind_Reason_Code unwind_callback(struct _Unwind_Context *context, void *arg) {
    struct unwind_state *state = (struct unwind_state *) arg;
    uintptr_t ip = (uintptr_t) _Unwind_GetIP(context);
    if (ip != 0) {
        if (state->count < CRASH_MAX_FRAMES) {
            state->frames[state->count++] = ip;
        }
        if (state->count >= CRASH_MAX_FRAMES) {
            return _URC_END_OF_STACK;
        }
    }
    return _URC_NO_REASON;
}

static int collect_frames_fp(uintptr_t *frames, int max_frames) {
    int count = 0;
    uintptr_t *bp = (uintptr_t *) __builtin_frame_address(0);
    while (bp != NULL && count < max_frames) {
        uintptr_t next = bp[0];
        uintptr_t ret = bp[1];
        if (ret == 0 || next <= (uintptr_t) bp) break;
        frames[count++] = ret;
        bp = (uintptr_t *) next;
    }
    return count;
}

static void collect_frames(struct unwind_state *state) {
    state->count = 0;
    _Unwind_Backtrace(unwind_callback, state);
    if (state->count < 2) {
        state->count = collect_frames_fp(state->frames, CRASH_MAX_FRAMES);
    }
}

static void write_maps(struct crash_buf *b, int fd) {
    int maps_fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (maps_fd < 0) {
        buf_puts(b, fd, "maps_unavailable\n");
        buf_flush(b, fd);
        return;
    }
    char buf[1024];
    int total = 0;
    int done = 0;
    while (!done && total < CRASH_MAX_MAPS_BYTES) {
        ssize_t n = read(maps_fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        int allowed = n;
        if (total + allowed > CRASH_MAX_MAPS_BYTES) {
            allowed = CRASH_MAX_MAPS_BYTES - total;
            done = 1;
        }
        int off = 0;
        while (off < allowed) {
            ssize_t w = write(fd, buf + off, (size_t) (allowed - off));
            if (w <= 0) {
                if (w < 0 && errno == EINTR) continue;
                done = 1;
                break;
            }
            off += (int) w;
        }
        total += allowed;
    }
    close(maps_fd);
    if (total >= CRASH_MAX_MAPS_BYTES) {
        buf_puts(b, fd, "\n...maps truncated...\n");
        buf_flush(b, fd);
    }
}

static void write_crash_dump(int fd, int sig, siginfo_t *info) {
    struct crash_buf b;
    b.len = 0;

    struct timespec ts;
    long long sec = 0;
    long long nsec = 0;
    if (clock_gettime(CLOCK_REALTIME, &ts) == 0) {
        sec = (long long) ts.tv_sec;
        nsec = (long long) ts.tv_nsec;
    }

    long tid = (long) syscall(SYS_gettid);
    long pid = (long) getpid();
    char thread_name[17];
    memset(thread_name, 0, sizeof(thread_name));
    prctl(PR_GET_NAME, (unsigned long) thread_name, 0, 0, 0);
    for (int i = 0; i < 16 && thread_name[i] != '\0'; i++) {
        unsigned char c = (unsigned char) thread_name[i];
        if (c < 0x20 || c == 0x7f) thread_name[i] = '?';
    }

    int code = info != NULL ? info->si_code : 0;
    uintptr_t fault_addr = info != NULL ? (uintptr_t) info->si_addr : 0;

    struct unwind_state state;
    collect_frames(&state);

    buf_puts(&b, fd, "RWX_NATIVE_CRASH v1\n");
    append_kv_long(&b, fd, "time_sec", sec);
    append_kv_long(&b, fd, "time_nsec", nsec);
    append_kv_long(&b, fd, "pid", pid);
    append_kv_long(&b, fd, "tid", tid);
    append_kv_long(&b, fd, "signal", sig);
    append_kv_str(&b, fd, "signal_name", signal_name(sig));
    append_kv_long(&b, fd, "code", code);
    append_kv_hex(&b, fd, "fault_addr", fault_addr);
    append_kv_str(&b, fd, "thread_name", thread_name);
    append_kv_long(&b, fd, "frame_count", state.count);
    for (int i = 0; i < state.count; i++) {
        append_kv_hex(&b, fd, "frame", state.frames[i]);
    }
    buf_puts(&b, fd, "--maps--\n");
    buf_flush(&b, fd);
    write_maps(&b, fd);
    buf_flush(&b, fd);
}

static void crash_signal_handler(int sig, siginfo_t *info, void *context) {
    (void) context;
    if (__atomic_exchange_n(&g_in_handler, 1, __ATOMIC_ACQ_REL) != 0) {
        _exit(128 + sig);
    }

    int fd = -1;
    if (g_dir_fd >= 0) {
        struct timespec ts;
        long long sec = 0;
        if (clock_gettime(CLOCK_REALTIME, &ts) == 0) sec = (long long) ts.tv_sec;
        long pid = (long) getpid();
        long tid = (long) syscall(SYS_gettid);
        char name[128];
        int len = 0;
        const char *prefix = CRASH_DUMP_PREFIX;
        while (*prefix && len < (int) sizeof(name) - 1) name[len++] = *prefix++;
        // pid
        char num[32];
        int n = 0;
        unsigned long long v = (unsigned long long) pid;
        do { num[n++] = (char) ('0' + (v % 10)); v /= 10; } while (v > 0 && n < (int) sizeof(num));
        while (n > 0 && len < (int) sizeof(name) - 1) name[len++] = num[--n];
        if (len < (int) sizeof(name) - 1) name[len++] = '-';
        n = 0;
        v = (unsigned long long) tid;
        do { num[n++] = (char) ('0' + (v % 10)); v /= 10; } while (v > 0 && n < (int) sizeof(num));
        while (n > 0 && len < (int) sizeof(name) - 1) name[len++] = num[--n];
        if (len < (int) sizeof(name) - 1) name[len++] = '-';
        n = 0;
        v = (unsigned long long) sec;
        do { num[n++] = (char) ('0' + (v % 10)); v /= 10; } while (v > 0 && n < (int) sizeof(num));
        while (n > 0 && len < (int) sizeof(name) - 1) name[len++] = num[--n];
        const char *suffix = ".dump";
        while (*suffix && len < (int) sizeof(name) - 1) name[len++] = *suffix++;
        name[len] = '\0';

        fd = openat(g_dir_fd, name, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (fd >= 0) {
            write_crash_dump(fd, sig, info);
            fsync(fd);
            close(fd);
        }
    }

    __atomic_store_n(&g_in_handler, 0, __ATOMIC_RELEASE);

    // 写完后恢复原信号处理并重发信号，让系统 debuggerd / 系统崩溃流程照常工作。
    if (sig > 0 && sig < 32) {
        struct sigaction old = g_old_actions[sig];
        if (old.sa_handler == SIG_IGN) {
            signal(sig, SIG_DFL);
        } else if (old.sa_handler != NULL || (old.sa_flags & SA_SIGINFO) != 0) {
            sigaction(sig, &old, NULL);
        } else {
            signal(sig, SIG_DFL);
        }
    } else {
        signal(sig, SIG_DFL);
    }
    raise(sig);
    _exit(128 + sig);
}

static void install_one_signal(int sig) {
    if (sig <= 0 || sig >= 32) return;
    struct sigaction old;
    memset(&old, 0, sizeof(old));
    int r = sigaction(sig, NULL, &old);
    if (r == 0) {
        g_old_actions[sig] = old;
    }
    struct sigaction action;
    memset(&action, 0, sizeof(action));
    action.sa_sigaction = crash_signal_handler;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    sigaction(sig, &action, NULL);
}

static int ensure_alt_stack(void) {
    stack_t current;
    memset(&current, 0, sizeof(current));
    if (sigaltstack(NULL, &current) == 0 && (current.ss_flags & SS_DISABLE) == 0) {
        return 0;
    }
    stack_t ss;
    memset(&ss, 0, sizeof(ss));
    ss.ss_sp = g_alt_stack;
    ss.ss_size = sizeof(g_alt_stack);
    ss.ss_flags = 0;
    return sigaltstack(&ss, NULL);
}

JNIEXPORT void JNICALL
Java_com_rwmodstudio_NativeCrashCapture_nativeInstall(JNIEnv *env, jobject thiz, jstring dir) {
    (void) thiz;
    if (dir == NULL) return;
    const char *chars = (*env)->GetStringUTFChars(env, dir, NULL);
    if (chars == NULL) return;
    int fd = open(chars, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    (*env)->ReleaseStringUTFChars(env, dir, chars);
    if (fd < 0) return;
    if (g_dir_fd >= 0) close(g_dir_fd);
    g_dir_fd = fd;

    ensure_alt_stack();

    install_one_signal(SIGABRT);
    install_one_signal(SIGSEGV);
    install_one_signal(SIGBUS);
    install_one_signal(SIGILL);
    install_one_signal(SIGFPE);
    install_one_signal(SIGTRAP);
#ifdef SIGSYS
    install_one_signal(SIGSYS);
#endif
    g_installed = 1;
}

JNIEXPORT void JNICALL
Java_com_rwmodstudio_NativeCrashCapture_nativeTestCrash(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    if (!g_installed) return;
    abort();
}
