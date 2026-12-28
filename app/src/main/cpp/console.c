// Each worker owns one permanent PTY. The Android UI is only a replaceable terminal client.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <termios.h>
#include <unistd.h>

static int master = -1, slave = -1;
static int commands[2];
static unsigned char pending[32768];

static void consume(unsigned char *buf, size_t *size, ssize_t written) {
    if (written > 0) {
        *size -= written;
        memmove(buf, buf + written, *size);
    }
}

// Never let a detached or frozen UI block QEMU. Retain a bounded tail in RAM only.
static void *relay(void *unused) {
    int client = -1;
    size_t queued = 0, input_size = 0;
    unsigned char buffer[4096], input[4096];
    for (;;) {
        struct pollfd fds[] = {
            {commands[0], POLLIN, 0},
            {master, POLLIN | (input_size ? POLLOUT : 0), 0},
            {client, (input_size ? 0 : POLLIN) | (queued ? POLLOUT : 0), 0}
        };
        if (poll(fds, 3, -1) < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (fds[0].revents & POLLIN) {
            int next;
            if (read(commands[0], &next, sizeof(next)) != sizeof(next)) break;
            if (client >= 0) close(client);
            client = next;
            input_size = 0;
            continue;
        }
        if (fds[1].revents & POLLIN) {
            ssize_t n = read(master, buffer, sizeof(buffer));
            if (n > 0) {
                if (queued + n > sizeof(pending))
                    consume(pending, &queued, queued + n - sizeof(pending));
                memcpy(pending + queued, buffer, n);
                queued += n;
            }
        }
        if (fds[1].revents & POLLOUT)
            consume(input, &input_size, write(master, input, input_size));
        if (client < 0) continue;
        int lost = fds[2].revents & (POLLHUP | POLLERR | POLLNVAL);
        if (!lost && (fds[2].revents & POLLIN)) {
            ssize_t n = read(client, input, sizeof(input));
            if (n > 0) input_size = n;
            else if (n == 0 || (errno != EAGAIN && errno != EINTR)) lost = 1;
        }
        if (!lost && (fds[2].revents & POLLOUT)) {
            ssize_t n = write(client, pending, queued);
            if (n < 0 && errno != EAGAIN && errno != EINTR) lost = 1;
            else consume(pending, &queued, n);
        }
        if (lost) {
            close(client);
            client = -1;
            input_size = 0;
        }
    }
    return NULL;
}

static int raw_tty(int fd) {
    struct termios term;
    if (tcgetattr(fd, &term)) return -1;
    cfmakeraw(&term);
    return tcsetattr(fd, TCSANOW, &term);
}

// Called once for startup, then by the same worker to restore native output routing.
int als_console_slave(void) {
    if (slave < 0) {
        char path[128];
        master = open("/dev/ptmx", O_RDWR | O_CLOEXEC | O_NONBLOCK | O_NOCTTY);
        if (master < 0 || grantpt(master) || unlockpt(master) ||
            ptsname_r(master, path, sizeof(path))) return -1;
        slave = open(path, O_RDWR | O_CLOEXEC | O_NOCTTY);
        if (slave < 0 || raw_tty(slave) || pipe2(commands, O_CLOEXEC | O_NONBLOCK)) return -1;
        struct winsize size = {.ws_row = 36, .ws_col = 120};
        ioctl(slave, TIOCSWINSZ, &size);
        pthread_t thread;
        int result = pthread_create(&thread, NULL, relay, NULL);
        if (result) { errno = result; return -1; }
        pthread_detach(thread);
    }
    return fcntl(slave, F_DUPFD_CLOEXEC, 3);
}

JNIEXPORT jint JNICALL
Java_sui_k_als_qemu_vm_VMNative_attachConsole(JNIEnv *env, jobject self, jint pid, jint uid) {
    int fd = -1;
    if (pid > 0) {
        char path[64];
        struct stat st;
        snprintf(path, sizeof(path), "/proc/%d", pid);
        if (stat(path, &st) || st.st_uid != (uid_t)uid) return EPERM;
        snprintf(path, sizeof(path), "/proc/%d/fd/0", pid);
        fd = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC | O_NONBLOCK);
        if (fd < 0) return errno;
        if (fstat(fd, &st) || st.st_uid != (uid_t)uid || !S_ISCHR(st.st_mode) || raw_tty(fd)) {
            close(fd);
            return EPERM;
        }
    }
    if (write(commands[1], &fd, sizeof(fd)) != sizeof(fd)) {
        int error = errno;
        if (fd >= 0) close(fd);
        return error;
    }
    return 0;
}
