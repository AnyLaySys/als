// ALS adapter, built inside the pinned Droid-VM/gvisor-vswitch module.
// The parent owns stdin. No TCP control port or privileged host interface.
package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"strconv"
	"time"

	"github.com/HuJK/gvisor-vswitch/internal/api"
	"github.com/HuJK/gvisor-vswitch/internal/manager"
	sns "github.com/KusakabeShi/slirpnetstack/pkg/slirpnetstack"
)

type config struct {
	Prefix          string
	Handle          int64
	Start, End, MTU int
	DNS             []string
	Paths           [2]string
	Owner           int
	Forwards        map[int]int
}

func check(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func main() {
	in := bufio.NewReader(os.Stdin)
	line, err := in.ReadBytes('\n')
	check(err)
	var c config
	check(json.Unmarshal(line, &c))
	sns.SetUplink(c.Handle)
	m := manager.New()
	defer m.Close()
	const vlan = 1
	ip := func(n int) string { return fmt.Sprintf("%s.%d", c.Prefix, n) }
	_, err = m.CreateGateway(api.GatewayRequest{VLAN: vlan, MTU: c.MTU,
		IPv4: &api.GatewayV4{Address: ip(1), PrefixLen: 24}, EnableInternetRouting: true, DNSProxy: true})
	check(err)
	check(m.SetDHCP4(vlan, api.DHCP4Config{Enabled: true, PoolStart: ip(c.Start), PoolEnd: ip(c.End), LeaseSeconds: 3600, DNS: c.DNS}))
	for slot, path := range c.Paths {
		access, remove := vlan, false
		_, err = m.CreatePort(api.PortRequest{Identifier: fmt.Sprintf("vm%d", slot), VLAN: &access, AutoRemove: &remove,
			Mode: "server", Transport: "unix", Local: path, ReplacingMode: "occupy"})
		check(err)
	}
	if len(c.Forwards) > 0 {
		owner := fmt.Sprintf("vm%d", c.Owner)
		check(m.PutDHCPStatic(vlan, 4, api.DHCPStaticBinding{ID: "forward", PortIdentifier: &owner, IP: ip(c.Start)}))
		for host, guest := range c.Forwards {
			_, err = m.AddForward(vlan, api.ForwardRequest{Type: "local", Network: "tcp",
				Bind: fmt.Sprintf("127.0.0.1:%d", host), Host: fmt.Sprintf("%s:%d", ip(c.Start), guest)})
			check(err)
		}
	}
	fmt.Println("ALS_READY 2")
	done := make(chan struct{})
	go func() {
		defer close(done)
		updates := bufio.NewScanner(in)
		for updates.Scan() {
			handle, err := strconv.ParseInt(updates.Text(), 10, 64)
			if err != nil {
				return
			}
			sns.SetUplink(handle)
		}
	}()
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-done:
			return
		case <-ticker.C:
			leases, err := m.ListDHCPLeases(vlan, 4)
			check(err)
			stats := make(map[string]any)
			for _, p := range m.ListPorts() {
				stats[p.Identifier] = p.Stats
			}
			b, err := json.Marshal(map[string]any{"ports": stats, "leases": leases})
			check(err)
			fmt.Printf("ALS_STATS %s\n", b)
		}
	}
}
