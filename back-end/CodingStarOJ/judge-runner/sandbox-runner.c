#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <ftw.h>
#include <grp.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define RESULT_MARKER "__CODINGSTAR_RESULT__"

typedef struct {
    long time_ms;
    long memory_kb;
    long output_bytes;
    int processes;
    bool reuse;
    uid_t uid;
    gid_t gid;
    const char *input_path;
    char **command;
} options_t;

static long parse_long(const char *name, const char *value, long minimum) {
    char *end = NULL;
    errno = 0;
    long parsed = strtol(value, &end, 10);
    if (errno || !end || *end || parsed < minimum) {
        fprintf(stderr, "invalid %s\n", name);
        exit(125);
    }
    return parsed;
}

static options_t parse_options(int argc, char **argv) {
    options_t options = {0};
    int index = 1;
    while (index < argc && strcmp(argv[index], "--") != 0) {
        if (index + 1 >= argc) {
            fprintf(stderr, "missing sandbox option value\n");
            exit(125);
        }
        const char *name = argv[index++];
        const char *value = argv[index++];
        if (!strcmp(name, "--time-ms")) options.time_ms = parse_long(name, value, 1);
        else if (!strcmp(name, "--memory-kb")) options.memory_kb = parse_long(name, value, 0);
        else if (!strcmp(name, "--output-bytes")) options.output_bytes = parse_long(name, value, 1);
        else if (!strcmp(name, "--processes")) options.processes = (int) parse_long(name, value, 1);
        else if (!strcmp(name, "--reuse")) options.reuse = parse_long(name, value, 1) == 1;
        else if (!strcmp(name, "--uid")) options.uid = (uid_t) parse_long(name, value, 1);
        else if (!strcmp(name, "--gid")) options.gid = (gid_t) parse_long(name, value, 1);
        else if (!strcmp(name, "--input")) options.input_path = value;
        else {
            fprintf(stderr, "unknown sandbox option: %s\n", name);
            exit(125);
        }
    }
    if (index >= argc || ++index >= argc || !options.time_ms || !options.output_bytes
            || !options.processes || !options.uid || !options.gid || !options.input_path) {
        fprintf(stderr, "incomplete sandbox command\n");
        exit(125);
    }
    options.command = &argv[index];
    return options;
}

static void set_limit(int resource, rlim_t soft, rlim_t hard) {
    struct rlimit limit = {.rlim_cur = soft, .rlim_max = hard};
    if (setrlimit(resource, &limit) != 0) {
        perror("setrlimit");
        _exit(125);
    }
}

static int temporary_file(void) {
    char path[] = "/tmp/codingstar-output-XXXXXX";
    int fd = mkstemp(path);
    if (fd < 0 || unlink(path) != 0) {
        perror("temporary output");
        exit(125);
    }
    return fd;
}

static int64_t monotonic_us(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) {
        perror("clock_gettime");
        exit(125);
    }
    return (int64_t) now.tv_sec * 1000000 + now.tv_nsec / 1000;
}

static int64_t usage_us(const struct rusage *usage) {
    return (int64_t) usage->ru_utime.tv_sec * 1000000 + usage->ru_utime.tv_usec
            + (int64_t) usage->ru_stime.tv_sec * 1000000 + usage->ru_stime.tv_usec;
}

static off_t file_size(int fd) {
    struct stat stat;
    return fstat(fd, &stat) == 0 ? stat.st_size : 0;
}

static void copy_file(int input, int output, long limit) {
    if (lseek(input, 0, SEEK_SET) < 0) return;
    char buffer[8192];
    long copied = 0;
    while (copied < limit) {
        size_t wanted = sizeof(buffer);
        if (limit - copied < (long) wanted) wanted = (size_t) (limit - copied);
        ssize_t count = read(input, buffer, wanted);
        if (count <= 0) break;
        ssize_t offset = 0;
        while (offset < count) {
            ssize_t written = write(output, buffer + offset, (size_t) (count - offset));
            if (written <= 0) return;
            offset += written;
        }
        copied += count;
    }
}

static void run_child(const options_t *options, int input, int output, int error) {
    if (setpgid(0, 0) != 0) _exit(125);
    if (dup2(input, STDIN_FILENO) < 0 || dup2(output, STDOUT_FILENO) < 0
            || dup2(error, STDERR_FILENO) < 0) _exit(125);
    close(input);
    close(output);
    close(error);

    set_limit(RLIMIT_CORE, 0, 0);
    set_limit(RLIMIT_NOFILE, 64, 64);
    /* PID accounting is enforced by the container cgroup. RLIMIT_NPROC is per host UID and would
       make otherwise independent containers interfere with one another. */
    set_limit(RLIMIT_FSIZE, (rlim_t) options->output_bytes + 1, (rlim_t) options->output_bytes + 1);
    rlim_t cpu_seconds = (rlim_t) ((options->time_ms + 999) / 1000 + 1);
    set_limit(RLIMIT_CPU, cpu_seconds, cpu_seconds + 1);
    if (options->memory_kb > 0) {
        rlim_t bytes = (rlim_t) options->memory_kb * 1024;
        set_limit(RLIMIT_AS, bytes, bytes);
    }

    if (setgroups(0, NULL) != 0 || setgid(options->gid) != 0 || setuid(options->uid) != 0
            || prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 || chdir("/work") != 0) {
        _exit(125);
    }
    execvp(options->command[0], options->command);
    _exit(errno == ENOENT ? 127 : 126);
}

// Never remove or follow contestant-controlled paths as root. Discard a dirty container.
static int check_entry(const char *path, const struct stat *st, int type, struct FTW *info) {
    (void) path;
    if (type == FTW_NS || type == FTW_DNR) return 1;
    if (info->level == 0) return type != FTW_D || st->st_uid != 0;
    return (type != FTW_F && type != FTW_D) || st->st_uid == 10002 || (st->st_mode & 0002);
}

static bool empty_ipc(const char *path) {
    FILE *file = fopen(path, "r");
    if (!file) return false;
    char header[1024];
    bool empty = fgets(header, sizeof(header), file) && fgetc(file) == EOF && !ferror(file);
    fclose(file);
    return empty;
}

static bool reusable(void) {
    // The subreaper owns even descendants that left the original process group.
    if (waitpid(-1, NULL, WNOHANG | __WALL) != -1 || errno != ECHILD) return false;
    return nftw("/work", check_entry, 8, FTW_PHYS) == 0
            && nftw("/tmp", check_entry, 8, FTW_PHYS) == 0
            && nftw("/dev/shm", check_entry, 8, FTW_PHYS) == 0
            && nftw("/dev/mqueue", check_entry, 8, FTW_PHYS) == 0
            && empty_ipc("/proc/sysvipc/msg") && empty_ipc("/proc/sysvipc/sem")
            && empty_ipc("/proc/sysvipc/shm");
}

int main(int argc, char **argv) {
    options_t options = parse_options(argc, argv);
    if (geteuid() != 0 || prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) != 0) {
        fprintf(stderr, "sandbox supervisor must run as container root\n");
        return 125;
    }
    if (options.reuse && (options.uid != 10002 || options.gid != 10002
            || prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) != 0)) return 125;
    int input = open(options.input_path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    int output = temporary_file();
    int error = temporary_file();
    if (input < 0) {
        perror("open input");
        return 125;
    }

    // Block before fork so even an immediate exit is visible to sigtimedwait.
    sigset_t exits, original;
    sigemptyset(&exits);
    sigaddset(&exits, SIGCHLD);
    if (sigprocmask(SIG_BLOCK, &exits, &original) != 0) return 125;
    int64_t started = monotonic_us();
    pid_t child = fork();
    if (child < 0) {
        perror("fork");
        return 125;
    }
    if (child == 0) {
        if (sigprocmask(SIG_SETMASK, &original, NULL) != 0) _exit(125);
        run_child(&options, input, output, error);
    }
    close(input);
    setpgid(child, child);

    bool timed_out = false;
    int status = 0;
    struct rusage usage = {0};
    while (true) {
        pid_t waited = wait4(child, &status, WNOHANG, &usage);
        if (waited == child) break;
        if (waited < 0 && errno == EINTR) continue;
        int64_t remaining = (int64_t) options.time_ms * 1000 - (monotonic_us() - started);
        if (waited == 0 && remaining > 0) {
            struct timespec timeout = {
                .tv_sec = remaining / 1000000,
                .tv_nsec = (remaining % 1000000) * 1000
            };
            if (sigtimedwait(&exits, NULL, &timeout) >= 0 || errno == EINTR || errno == EAGAIN) continue;
        }
        kill(-child, SIGKILL);
        if (waited < 0 || remaining > 0) return 125;
        timed_out = true;
        do {
            waited = wait4(child, &status, 0, &usage);
        } while (waited < 0 && errno == EINTR);
        if (waited != child) return 125;
        break;
    }
    int64_t wall_us = monotonic_us() - started;
    kill(-child, SIGKILL);

    int signal_number = WIFSIGNALED(status) ? WTERMSIG(status) : 0;
    int exit_code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + signal_number;
    bool output_exceeded = file_size(output) > options.output_bytes
            || file_size(error) > options.output_bytes || signal_number == SIGXFSZ;

    copy_file(output, STDOUT_FILENO, options.output_bytes);
    copy_file(error, STDERR_FILENO, options.output_bytes);
    int64_t cpu_us = usage_us(&usage);
    fprintf(stderr,
            "\n%s{\"metricsVersion\":\"rusage-v2\",\"exitCode\":%d,\"signal\":%d,"
            "\"timedOut\":%s,\"outputExceeded\":%s,\"cpuUs\":%lld,\"wallUs\":%lld,"
            "\"cpuMs\":%lld,\"wallMs\":%lld,\"maxRssKb\":%ld}\n",
            RESULT_MARKER,
            exit_code,
            signal_number,
            timed_out ? "true" : "false",
            output_exceeded ? "true" : "false",
            (long long) cpu_us,
            (long long) wall_us,
            (long long) ((cpu_us + 999) / 1000),
            (long long) ((wall_us + 999) / 1000),
            usage.ru_maxrss);
    close(output);
    close(error);
    // 200 carries a valid case result, but forbids another exec.
    if (options.reuse && (timed_out || output_exceeded || exit_code != 0 || !reusable())) return 200;
    return 0;
}

