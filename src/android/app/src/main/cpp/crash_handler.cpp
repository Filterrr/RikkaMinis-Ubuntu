// T283 — native crash → file (NDK signal handler).
//
// Registered at app startup from MinisApp.onCreate via JNI. Catches
// fatal signals raised inside JNI / proot / pty_bridge / any other
// native code, writes a one-shot text report to the configured logs
// dir, then hands the signal to the handler that was installed before
// us — debuggerd — so the system tombstone is also generated and the
// app exits like normal.
//
// [T-android-crash-observability] That last step used to be
// `signal(sig, SIG_DFL); raise(sig)`, and the comment claimed it let
// Android "still produce a tombstone". It does not. A tombstone is
// written by debuggerd's OWN signal handler, which lives inside this
// process and which our sigaction() call replaced. Resetting to
// SIG_DFL and re-raising therefore skips debuggerd entirely: the
// kernel just applies the default action and kills us. No tombstone,
// no backtrace, and — worst of all — no "Abort message:" line, which
// for a SIGABRT is the single most useful field there is.
//
// The observable result was two user crash reports nine hours apart
// that both said only "SIGABRT, si_code=-1, self-abort" with nothing
// to act on, while /data/tombstones/ held no matching entry. We were
// eating the evidence for the crash we were trying to diagnose.
//
// Two changes fix that:
//   1. Save the previous handler per signal and CHAIN to it instead of
//      SIG_DFL, so debuggerd runs and writes the real tombstone.
//   2. Write a small unwound backtrace into our own summary, so the
//      file the user can actually find and send (app logs dir) carries
//      frame addresses even when nobody can fetch the tombstone.
//
// Strict async-signal-safety: only signal-safe libc calls inside the
// handler (open/write/close/snprintf are safe; printf/malloc are not).
// Neither _Unwind_Backtrace nor dladdr() is on POSIX's async-signal-safe
// list, so both are called only after the summary text is already
// written and only on the first entry into the handler — a hang or
// fault inside either can no longer cost us the report, at worst only
// the backtrace section appended below it.

#include <jni.h>
#include <signal.h>
#include <unistd.h>
#include <fcntl.h>
#include <cstring>
#include <cstdio>
#include <ctime>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <android/log.h>
#include <unwind.h>
#include <dlfcn.h>

#define LOG_TAG "MinisCrashHandler"

// Plenty of headroom for "<logs_dir>/native-crash-YYYY-MM-DD_HH-MM-SS.log".
static char g_log_dir[512] = {0};

// Reentrancy guard. If the handler crashes itself, we want the second
// signal to skip straight to SIG_DFL rather than recursing.
static volatile sig_atomic_t g_in_handler = 0;

// ---- async-signal-safe helpers for richer crash context ----
//
// Everything here avoids malloc/printf/fopen: only open/read/write/close
// (async-signal-safe per POSIX) plus manual integer formatting.

// Reads /proc/self/status and copies the value (rest of line) for a
// requested "Key:" into outbuf. Returns true if the key was found.
// Async-signal-safe: open/read/close only.
static bool read_status_field(const char* key, char* outbuf, size_t outsize) {
    int fd = open("/proc/self/status", O_RDONLY);
    if (fd < 0) return false;
    char chunk[1024];
    size_t keylen = 0;
    while (key[keylen] != '\0') keylen++;

    char pending[128];      // tail of previous chunk (to catch keys split across reads)
    size_t pending_len = 0;
    bool found = false;

    ssize_t r;
    while ((r = read(fd, chunk, sizeof(chunk))) > 0) {
        // Build a combined buffer: pending tail + this chunk.
        char scan[sizeof(pending) + sizeof(chunk)];
        memcpy(scan, pending, pending_len);
        memcpy(scan + pending_len, chunk, (size_t)r);
        size_t total = pending_len + (size_t)r;

        size_t i = 0;
        while (i < total) {
            // Find line start (after a '\n').
            size_t line_start = i;
            // Find line end.
            size_t line_end = line_start;
            while (line_end < total && scan[line_end] != '\n') line_end++;
            size_t line_len = line_end - line_start;
            if (line_len >= keylen && memcmp(scan + line_start, key, keylen) == 0 &&
                line_start + keylen < line_end && scan[line_start + keylen] == ':') {
                // Value begins after key, skip spaces/tabs (status uses ": ").
                size_t v = line_start + keylen;
                if (v < line_end && scan[v] == ':') v++;
                while (v < line_end && (scan[v] == ' ' || scan[v] == '\t')) v++;
                size_t val_len = line_end - v;
                if (val_len >= outsize) val_len = outsize - 1;
                memcpy(outbuf, scan + v, val_len);
                outbuf[val_len] = '\0';
                found = true;
                close(fd);
                return true;
            }
            i = line_end + 1;
        }

        // Preserve a partial line tail for the next read.
        // Find last '\n' in scan.
        size_t last_nl = total;
        while (last_nl > 0 && scan[last_nl - 1] != '\n') last_nl--;
        // scan[last_nl .. total) is a partial line; keep up to pending capacity.
        size_t tail_len = total - last_nl;
        if (tail_len >= sizeof(pending)) {
            // Partial line is already longer than our buffer: it cannot be a
            // short key like "VmRSS:", so drop it — those keys are short.
            pending_len = 0;
        } else {
            memcpy(pending, scan + last_nl, tail_len);
            pending_len = tail_len;
        }
    }
    close(fd);
    return found;
}

// Reads /proc/self/cmdline (NUL-separated argv) and joins with spaces.
// Returns true on success (even an empty cmdline is "success").
static bool read_cmdline(char* outbuf, size_t outsize) {
    int fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd < 0) return false;
    ssize_t r = read(fd, outbuf, outsize - 1);
    close(fd);
    if (r < 0) return false;
    outbuf[r] = '\0';
    for (ssize_t i = 0; i < r; i++) {
        if (outbuf[i] == '\0') outbuf[i] = ' ';
    }
    return true;
}

// Signal name lookup — strsignal() is NOT async-signal-safe on all
// libc implementations, so use a hardcoded table.
static const char* signal_name(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV";
        case SIGABRT: return "SIGABRT";
        case SIGBUS:  return "SIGBUS";
        case SIGFPE:  return "SIGFPE";
        case SIGILL:  return "SIGILL";
        case SIGSYS:  return "SIGSYS";
        case SIGTRAP: return "SIGTRAP";
        default:      return "UNKNOWN";
    }
}

// [T-android-crash-observability] Pass the signal on to whoever held it
// before us — debuggerd in a normal app process — so the tombstone (and
// with it the "Abort message:" line) still gets written.
//
// SA_SIGINFO handlers are re-invoked with the original siginfo/context
// so debuggerd sees exactly what the kernel delivered. For a plain
// sa_handler we call it directly. Only if there genuinely was no prior
// handler (SIG_DFL/SIG_IGN, e.g. we installed before debuggerd, or on a
// host where it is absent) do we fall back to the old reset-and-raise,
// which at least terminates with the right signal.
static void chain_to_previous(int sig, siginfo_t* info, void* ctx) {
    if (sig > 0 && sig < NSIG && g_prev_valid[sig]) {
        const struct sigaction& prev = g_prev[sig];
        if ((prev.sa_flags & SA_SIGINFO) && prev.sa_sigaction != nullptr) {
            prev.sa_sigaction(sig, info, ctx);
            return;
        }
        if (prev.sa_handler != SIG_DFL && prev.sa_handler != SIG_IGN &&
            prev.sa_handler != nullptr) {
            prev.sa_handler(sig);
            return;
        }
    }
    struct sigaction dfl{};
    dfl.sa_handler = SIG_DFL;
    sigemptyset(&dfl.sa_mask);
    sigaction(sig, &dfl, nullptr);
    raise(sig);
}

// ── [GH #453] Resource counts at the moment of the crash ─────────────────
//
// A process that dies because it ran out of threads or memory mappings
// (pthread_create EAGAIN, "Scudo ERROR: internal map failure") looks like an
// ordinary abort in this report. Two numbers tell them apart: how many threads
// the process has and how many lines /proc/self/maps holds (the kernel's
// default limit is 65530). Both are counted with open/read/getdents64 into
// stack buffers - no malloc, no new mapping, no thread - so they work in a
// process whose allocator is the thing that failed.

// Lines in /proc/self/maps, stopping at `cap`. -1 when unreadable.
static int count_maps_lines(int cap) {
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    char buf[4096];
    int lines = 0;
    while (lines < cap) {
        ssize_t r = read(fd, buf, sizeof(buf));
        if (r <= 0) break;
        for (ssize_t i = 0; i < r; i++) if (buf[i] == '\n') lines++;
    }
    close(fd);
    return lines;
}

// Entries in a /proc directory (threads in task/, fds in fd/), minus . and ..
static int count_dir_entries(const char* path, int cap) {
    int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (fd < 0) return -1;
    // linux_dirent64: ino(8) off(8) reclen(2) type(1) name[]
    char buf[4096];
    int n = 0;
    while (n < cap) {
        long r = syscall(SYS_getdents64, fd, buf, sizeof(buf));
        if (r <= 0) break;
        for (long off = 0; off < r;) {
            unsigned short reclen;
            memcpy(&reclen, buf + off + 16, sizeof(reclen));
            if (reclen == 0) { off = r; break; }
            const char* name = buf + off + 19;
            if (!(name[0] == '.' && (name[1] == 0 || (name[1] == '.' && name[2] == 0)))) n++;
            off += reclen;
        }
    }
    close(fd);
    return n;
}

static void write_resource_counts(int fd) {
    const int threads = count_dir_entries("/proc/self/task", 1 << 20);
    const int fds = count_dir_entries("/proc/self/fd", 1 << 20);
    const int maps = count_maps_lines(70000);
    char line[256];
    int n = snprintf(line, sizeof(line),
        "\nResources at crash: threads=%d maps=%d%s fds=%d\n"
        "(maps near 65530 or threads in the thousands = the process ran out of\n"
        "mappings / threads; threads per name: exitinfo-*.log \"Tombstone summary\")\n",
        threads, maps, maps >= 70000 ? "+" : "", fds);
    if (n > 0) write(fd, line, n < (int)sizeof(line) ? n : (int)sizeof(line) - 1);
}

static void crash_signal_handler(int sig, siginfo_t* info, void* ctx) {
    // Reentrancy: if we're already in the handler, hand straight over.
    // Avoids an infinite loop when the handler itself faults, while
    // still letting debuggerd produce the tombstone for the second
    // signal (the old code went to SIG_DFL here and lost it).
    if (g_in_handler) {
        chain_to_previous(sig, info, ctx);
        return;
    }
    g_in_handler = 1;

    if (g_log_dir[0] == 0) {
        chain_to_previous(sig, info, ctx);
        return;
    }

    // Build the per-crash filename. We timestamp in UTC and mark it "Z"
    // so the filename always matches wall-clock / file mtime regardless
    // of device timezone; the report body prints both UTC and local time.
    time_t now = time(nullptr);
    struct tm tm_utc;
    gmtime_r(&now, &tm_utc);

    char path[640];
    snprintf(path, sizeof(path),
        "%s/native-crash-%04d-%02d-%02dT%02d-%02d-%02dZ.log",
        g_log_dir,
        tm_utc.tm_year + 1900, tm_utc.tm_mon + 1, tm_utc.tm_mday,
        tm_utc.tm_hour, tm_utc.tm_min, tm_utc.tm_sec);

    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) {
        chain_to_previous(sig, info, ctx);
        return;
    }

    // [fix/voice-crash-observability] Sentinel write BEFORE gathering any
    // context. If the process is SIGKILL'd mid-handler (lmkd / kernel OOM
    // killer — uncatchable, no tombstone, no dialog), the file is at least
    // non-empty: the sentinel proves "signal reached the handler, then the
    // process was externally killed before we could write the report". A
    // 0-byte file means the handler never even ran its write path — which
    // by itself is a decisive signal we could not capture before.
    static const char SENTINEL[] = "SIGNAL-REACHED\n";
    ssize_t sentinel_written = write(fd, SENTINEL, sizeof(SENTINEL) - 1);
    (void)sentinel_written; // best-effort; ignore partial write

    // Gather process identity + memory context (async-signal-safe reads).
    char cmdline[256] = {0};
    read_cmdline(cmdline, sizeof(cmdline));

    char vm_rss[32] = {0};
    read_status_field("VmRSS", vm_rss, sizeof(vm_rss));

    char threads[32] = {0};
    read_status_field("Threads", threads, sizeof(threads));

    char vm_peak[32] = {0};
    read_status_field("VmPeak", vm_peak, sizeof(vm_peak));

    char buf[1400];
    int off = 0;
    off += snprintf(buf + off, sizeof(buf) - (size_t)off,
        "=== Minis Native Crash ===\n"
        "Signal: %d (%s)\n"
        "si_code: %d\n"
        "Fault addr: %p\n"
        "PID: %d  TID: %d\n"
        "UTC: %04d-%02d-%02dT%02d:%02d:%02dZ\n",
        sig, signal_name(sig),
        info ? info->si_code : -1,
        info ? info->si_addr : nullptr,
        getpid(), (int)syscall(SYS_gettid),
        tm_utc.tm_year + 1900, tm_utc.tm_mon + 1, tm_utc.tm_mday,
        tm_utc.tm_hour, tm_utc.tm_min, tm_utc.tm_sec);

    // Local time (for humans reading the report on the device).
    struct tm tm_local;
    localtime_r(&now, &tm_local);
    off += snprintf(buf + off, sizeof(buf) - (size_t)off,
        "Local: %04d-%02d-%02d %02d:%02d:%02d\n",
        tm_local.tm_year + 1900, tm_local.tm_mon + 1, tm_local.tm_mday,
        tm_local.tm_hour, tm_local.tm_min, tm_local.tm_sec);

    if (cmdline[0] != '\0') {
        off += snprintf(buf + off, sizeof(buf) - (size_t)off,
            "Process: %s\n", cmdline);
    }
    if (vm_rss[0] != '\0') {
        off += snprintf(buf + off, sizeof(buf) - (size_t)off,
            "VmRSS: %s kB\n", vm_rss);
    }
    if (vm_peak[0] != '\0') {
        off += snprintf(buf + off, sizeof(buf) - (size_t)off,
            "VmPeak: %s kB\n", vm_peak);
    }
    if (threads[0] != '\0') {
        off += snprintf(buf + off, sizeof(buf) - (size_t)off,
            "Threads: %s\n", threads);
    }
    off += snprintf(buf + off, sizeof(buf) - (size_t)off,
        "\n"
        "(Full backtrace + abort message: run `logcat -b crash -d` and "
        "find this PID/TID.)\n");

    if (off > 0) {
        ssize_t written = 0;
        while (written < off) {
            ssize_t w = write(fd, buf + written, (size_t)off - (size_t)written);
            if (w <= 0) break;
            written += w;
        }
    }
    // [GH #453] Plain syscalls only, so it goes before dlsym() and the
    // unwinder below, neither of which is async-signal-safe.
    write_resource_counts(fd);

    // [OpenMinis#363] The abort message, for the signal class where it is
    // the whole answer. Written AFTER the summary for the same reason the
    // backtrace is: dlsym() is not async-signal-safe, so a fault or hang
    // inside it can cost at most this section, never the report above it.
    if (!addr_is_fault) {
        const char* amsg = abort_message_or_null();
        if (amsg != nullptr) {
            const char* h = "\nAbort message: ";
            write(fd, h, strlen(h));
            // Bounded write: the bionic block is attacker-adjacent memory in
            // the sense that we do not own its layout, so cap what we copy
            // out rather than trusting it to be NUL-terminated in range.
            size_t len = 0;
            while (len < 4096 && amsg[len] != '\0') len++;
            write(fd, amsg, len);
            write(fd, "\n", 1);
        } else {
            // No message — the usual cause is a runtime that raises SIGABRT
            // without going through bionic (the Go runtime in libgojni.so
            // does exactly this). The old advice text is still the best
            // output we have for that case.
            const char* note =
                "\nAbort message: (none captured)\n"
                "The REASON is not in siginfo and no bionic abort message was\n"
                "set — a runtime that aborts on its own (e.g. the Go runtime)\n"
                "leaves none. Look for it in:\n"
                "  * logcat around this timestamp, tags: scudo / libc / DEBUG\n"
                "    (Scudo prints e.g. \"Scudo ERROR: invalid chunk state\")\n"
                "  * the tombstone's \"Abort message:\" line\n"
                "  * exitinfo-*.log in this directory (ApplicationExitInfo\n"
                "    carries the description and the full tombstone)\n";
            write(fd, note, strlen(note));
        }
    }

    // Backtrace LAST, and only after the summary bytes are already on
    // their way to disk: _Unwind_Backtrace is the one call here that is
    // not async-signal-safe, so if it faults or hangs on some device we
    // lose the frames but keep everything above them.
    write_backtrace(fd);
    close(fd);

    // Hand off to debuggerd (see the header comment). This is what
    // actually produces /data/tombstones/ and the "Abort message:"
    // line; the previous SIG_DFL reset silently suppressed both.
    chain_to_previous(sig, info, ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_openminis_app_crash_NativeCrashHandler_nativeInstall(
        JNIEnv* env, jobject /*thiz*/, jstring jLogDir) {
    if (jLogDir == nullptr) return;
    const char* dir = env->GetStringUTFChars(jLogDir, nullptr);
    if (dir == nullptr) return;
    strncpy(g_log_dir, dir, sizeof(g_log_dir) - 1);
    g_log_dir[sizeof(g_log_dir) - 1] = 0;
    env->ReleaseStringUTFChars(jLogDir, dir);

    // mkdir is fine here — we're on the JVM thread, not in a signal.
    mkdir(g_log_dir, 0755);

    // [OpenMinis#363] Hook the liblog aborter first, so a LOG_ALWAYS_FATAL
    // between here and the sigaction() calls below is still captured.
    //
    // Resolved at runtime: minSdk is 26 and the symbol is
    // __INTRODUCED_IN(30), so a direct call would not link for older
    // targets. Absent (API < 30) simply means path (2) — the bionic global —
    // does all the work, which is the majority case anyway.
    using set_aborter_fn = void (*)(void (*)(const char*));
    if (auto set_aborter =
            reinterpret_cast<set_aborter_fn>(dlsym(RTLD_DEFAULT, "__android_log_set_aborter"))) {
        set_aborter(minis_aborter);
    }

    struct sigaction sa{};
    sa.sa_sigaction = crash_signal_handler;
    // SA_ONSTACK: a SIGSEGV from stack overflow leaves no usable stack
    // for the handler, so run it on the alternate stack when the
    // platform has installed one (debuggerd does). Without this the
    // handler for the one crash class that most needs it never runs.
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);

    // Register for the signals that map to JNI/native bugs we actually
    // want to capture. SIGABRT covers __android_log_assert / abort()
    // from libc; SIGSEGV/BUS/ILL cover most JNI memory bugs; SIGFPE
    // covers integer div-by-zero. SIGSYS catches seccomp violations
    // (proot occasionally trips these on new kernels).
    //
    // [T-android-crash-observability] Each old handler is saved so
    // crash_signal_handler can chain to it. That predecessor is
    // debuggerd — losing it is what cost us every tombstone.
    static const int kSignals[] = {
        SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL, SIGSYS,
    };
    for (size_t i = 0; i < sizeof(kSignals) / sizeof(kSignals[0]); i++) {
        const int s = kSignals[i];
        struct sigaction old{};
        if (sigaction(s, &sa, &old) == 0) {
            g_prev[s] = old;
            g_prev_valid[s] = 1;
        }
    }

    __android_log_print(ANDROID_LOG_INFO, LOG_TAG,
        "installed: dir=%s (chaining to prior handlers)", g_log_dir);
}
