// Built into slirpnetstack by build-switch.sh. One process per ALS network.
package slirpnetstack

/*
#cgo LDFLAGS: -landroid
#include <android/multinetwork.h>
*/
import "C"

import (
	"fmt"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"
)

// 0 follows Android, -1 means the selected transport is unavailable.
var uplink atomic.Int64

func SetUplink(handle int64) { uplink.Store(handle) }

func bindSocket(fd int) error {
	h := uplink.Load()
	if h < 0 {
		return syscall.ENETUNREACH
	}
	if h == 0 {
		return nil
	}
	if rc, err := C.android_setsocknetwork(C.net_handle_t(h), C.int(fd)); rc != 0 {
		fmt.Printf("uplink: bind failed: %v\n", err)
		return syscall.ENETUNREACH
	}
	return nil
}

func bindOutbound(_, _ string, conn syscall.RawConn) error {
	var bindErr error
	if err := conn.Control(func(fd uintptr) { bindErr = bindSocket(int(fd)) }); err != nil {
		return err
	}
	return bindErr
}

// Resolve on the same Android Network as guest traffic. Never retry an
// explicit selection against the default network or a public fallback.
func resolveOnNetwork(query []byte) ([]byte, error) {
	h := uplink.Load()
	if h < 0 {
		return nil, syscall.ENETUNREACH
	}
	if len(query) < 12 {
		return nil, syscall.EINVAL
	}
	fd := C.android_res_nsend(C.net_handle_t(h), (*C.uint8_t)(unsafe.Pointer(&query[0])), C.size_t(len(query)), 0)
	if fd < 0 {
		return nil, syscall.Errno(-fd)
	}
	events := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLIN}}
	deadline := time.Now().Add(dnsQueryTimeout)
	for {
		remaining := time.Until(deadline)
		if remaining <= 0 {
			C.android_res_cancel(fd)
			return nil, syscall.ETIMEDOUT
		}
		n, err := unix.Poll(events, int(remaining.Milliseconds())+1)
		if err == syscall.EINTR {
			continue
		}
		if err != nil {
			C.android_res_cancel(fd)
			return nil, err
		}
		if n > 0 {
			break
		}
	}
	var rcode C.int
	answer := make([]byte, dnsMaxMessage)
	n := C.android_res_nresult(fd, &rcode, (*C.uint8_t)(unsafe.Pointer(&answer[0])), C.size_t(len(answer)))
	if n < 0 {
		return nil, syscall.Errno(-n)
	}
	if n == 0 {
		return synthesizeDNSError(query, int(rcode)), nil
	}
	return answer[:n], nil
}
