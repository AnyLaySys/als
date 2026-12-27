#include <android/log.h>
#include <errno.h>
#include <limits.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <time.h>
#include <unistd.h>


static pthread_mutex_t stdio_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t log_mutex = PTHREAD_MUTEX_INITIALIZER;
static int saved_stdio[3] = {-2, -2, -2};
static int stdio_redirected;
static int log_fd = -1;

static int duplicate_fd(int fd) {
    int result;

    do {
        result = fcntl(fd, F_DUPFD_CLOEXEC, 3);
    } while (result < 0 && errno == EINTR);
    if (result < 0 && errno == EBADF) {
        return -1;
    }
    if (result < 0) {
        return -2;
    }
    return result;
}

static int open_terminal(jint pid) {
    char path[64];
    int terminal_fd;

    snprintf(path, sizeof(path), "/proc/%d/fd/0", pid);
    do {
        terminal_fd = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC);
    } while (terminal_fd < 0 && errno == EINTR);
    if (terminal_fd < 0) {
        return -1;
    }
    if (terminal_fd < 3) {
        int duplicate = fcntl(terminal_fd, F_DUPFD_CLOEXEC, 3);

        if (duplicate < 0) {
            close(terminal_fd);
            return -1;
        }
        close(terminal_fd);
        terminal_fd = duplicate;
    }
    return terminal_fd;
}

static void restore_stdio_locked(void) {
    int index;

    if (!stdio_redirected) {
        return;
    }
    fflush(NULL);
    for (index = 0; index < 3; index++) {
        if (saved_stdio[index] >= 0) {
            dup2(saved_stdio[index], index);
            close(saved_stdio[index]);
        } else if (saved_stdio[index] == -1) {
            close(index);
        }
        saved_stdio[index] = -2;
    }
    stdio_redirected = 0;
}

static int log_open_locked(void) {
    if (log_fd >= 0) {
        return 0;
    }
    const char *path = getenv("ALS_PRIVATE_LOG");
    if (!path) return -1;
    do {
        log_fd = open(path, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    } while (log_fd < 0 && errno == EINTR);
    if (log_fd >= 0 && geteuid() == 0) fchown(log_fd, getuid(), getgid());
    return log_fd < 0 ? -1 : 0;
}

static int log_writev_all(int fd, struct iovec *buffers, int count) {
    while (count > 0) {
        ssize_t written;

        do {
            written = writev(fd, buffers, count);
        } while (written < 0 && errno == EINTR);
        if (written <= 0) {
            return -1;
        }
        while (count > 0 && (size_t) written >= buffers[0].iov_len) {
            written -= (ssize_t) buffers[0].iov_len;
            buffers++;
            count--;
        }
        if (count > 0 && written > 0) {
            buffers[0].iov_base = (char *) buffers[0].iov_base + written;
            buffers[0].iov_len -= written;
        }
    }
    return 0;
}

// Both Android logging and the Kotlin worker write under the same lock.
static int append_record(struct iovec *buffers, int count) {
    size_t size = 0;
    for (int i = 0; i < count; i++) size += buffers[i].iov_len;
    pthread_mutex_lock(&log_mutex);
    int result = log_open_locked();
    struct stat st;
    const char *path = getenv("ALS_PRIVATE_LOG");
    if (!result && !fstat(log_fd, &st) &&
        st.st_size && st.st_size + size > 16u * 1024 * 1024) {
        char previous[PATH_MAX];
        if (snprintf(previous, sizeof(previous), "%s.1", path) < (int)sizeof(previous)
                && !rename(path, previous)) {
            close(log_fd);
            log_fd = -1;
            result = log_open_locked();
            if (result) rename(previous, path);
        }
    }
    if (!result) {
        result = log_writev_all(log_fd, buffers, count);
        if (result) {
            close(log_fd);
            log_fd = -1;
        }
    }
    pthread_mutex_unlock(&log_mutex);
    return result;
}

static char log_priority(int priority) {
    switch (priority) {
        case ANDROID_LOG_VERBOSE:
            return 'V';
        case ANDROID_LOG_DEBUG:
            return 'D';
        case ANDROID_LOG_INFO:
            return 'I';
        case ANDROID_LOG_WARN:
            return 'W';
        case ANDROID_LOG_ERROR:
            return 'E';
        case ANDROID_LOG_FATAL:
            return 'F';
        default:
            return '?';
    }
}

static void log_file_logger(const struct __android_log_message *log_message) {
    const char *tag = log_message->tag ? log_message->tag : "ALS";
    const char *message = log_message->message ? log_message->message : "";
    struct timespec now;
    struct iovec buffers[3];
    char prefix[160];
    int length;
    size_t prefix_length;

    clock_gettime(CLOCK_REALTIME, &now);
    length = snprintf(prefix, sizeof(prefix), "%lld.%03ld %c/%s: ", (long long) now.tv_sec,
                      now.tv_nsec / 1000000, log_priority(log_message->priority), tag);
    prefix_length =
            length > 0 ? ((size_t) length < sizeof(prefix) ? (size_t) length : sizeof(prefix) - 1)
                       : 0;
    buffers[0].iov_base = prefix;
    buffers[0].iov_len = prefix_length;
    buffers[1].iov_base = (void *) message;
    buffers[1].iov_len = strlen(message);
    buffers[2].iov_base = "\n";
    buffers[2].iov_len = 1;
    append_record(buffers, 3);
    __android_log_logd_logger(log_message);
}

JNIEXPORT jint JNICALL
Java_sui_k_als_qemu_vm_VMNative_redirectStdio(JNIEnv *env, jobject object, jint pid) {
    int terminal_fd;
    int error = 0;
    int index;

    pthread_mutex_lock(&stdio_mutex);
    if (stdio_redirected) {
        error = EBUSY;
        goto done;
    }
    if (pid <= 0) {
        error = EINVAL;
        goto done;
    }
    terminal_fd = open_terminal(pid);
    if (terminal_fd < 0) {
        error = errno;
        goto done;
    }
    for (index = 0; index < 3; index++) {
        saved_stdio[index] = duplicate_fd(index);
        if (saved_stdio[index] == -1) {
            continue;
        }
        if (saved_stdio[index] == -2) {
            error = errno;
            while (--index >= 0) {
                if (saved_stdio[index] >= 0) {
                    close(saved_stdio[index]);
                }
                saved_stdio[index] = -2;
            }
            close(terminal_fd);
            goto done;
        }
    }
    stdio_redirected = 1;
    fflush(NULL);
    for (index = 0; index < 3; index++) {
        if (dup2(terminal_fd, index) < 0) {
            error = errno;
            restore_stdio_locked();
            break;
        }
    }
    close(terminal_fd);

    done:
    pthread_mutex_unlock(&stdio_mutex);
    return error;
}

JNIEXPORT jint JNICALL
Java_sui_k_als_qemu_vm_VMNative_rebindOutput(JNIEnv *env, jobject object, jint pid) {
    int terminal_fd;
    int error = 0;
    int target;

    pthread_mutex_lock(&stdio_mutex);
    if (!stdio_redirected) {
        error = EINVAL;
        goto done;
    }
    terminal_fd = open_terminal(pid);
    if (terminal_fd < 0) {
        error = errno;
        goto done;
    }
    fflush(NULL);
    for (target = 1; target <= 2; target++) {
        if (dup2(terminal_fd, target) < 0) {
            error = errno;
            break;
        }
    }
    close(terminal_fd);

    done:
    pthread_mutex_unlock(&stdio_mutex);
    return error;
}

JNIEXPORT void JNICALL
Java_sui_k_als_qemu_vm_VMNative_restoreStdio(JNIEnv *env, jobject object) {
    pthread_mutex_lock(&stdio_mutex);
    restore_stdio_locked();
    pthread_mutex_unlock(&stdio_mutex);
}

JNIEXPORT jint JNICALL
Java_sui_k_als_qemu_vm_VMNative_bindSocketToDevice(JNIEnv *env, jobject object, jint fd, jstring iface) {
    if (fd < 0 || !iface) return EINVAL;
    const char *name = (*env)->GetStringUTFChars(env, iface, NULL);
    if (!name) return ENOMEM;
    size_t len = strlen(name);
    int err = 0;
    if (len == 0 || len >= 16) {
        err = EINVAL;
    } else if (setsockopt(fd, SOL_SOCKET, SO_BINDTODEVICE, name, (socklen_t)(len + 1)) < 0) {
        err = errno;
    }
    (*env)->ReleaseStringUTFChars(env, iface, name);
    return err;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    __android_log_set_minimum_priority(ANDROID_LOG_VERBOSE);
    __android_log_set_logger(log_file_logger);
    return JNI_VERSION_1_6;
}