package main

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

type Network struct{ Root string }

func (Network) Name() string { return "network" }
func (n Network) Collect(ctx context.Context) ([]Metric, error) {
	dirs, e := os.ReadDir(filepath.Join(n.Root, "sys/class/net"))
	if e != nil {
		return nil, e
	}
	out := []Metric{}
	fields := []string{"rx_bytes", "tx_bytes", "rx_packets", "tx_packets", "rx_errors", "tx_errors", "rx_dropped", "tx_dropped"}
	for _, d := range dirs {
		if e = ctx.Err(); e != nil {
			return nil, e
		}
		base := filepath.Join(n.Root, "sys/class/net", d.Name())
		index, e := os.ReadFile(filepath.Join(base, "ifindex"))
		if e != nil {
			continue
		}
		addr, _ := os.ReadFile(filepath.Join(base, "address"))
		identity := strings.TrimSpace(string(index)) + ":" + strings.TrimSpace(string(addr))
		for _, f := range fields {
			b, e := os.ReadFile(filepath.Join(base, "statistics", f))
			if e != nil {
				return nil, fmt.Errorf("%s/%s: %w", d.Name(), f, e)
			}
			v, e := strconv.ParseUint(strings.TrimSpace(string(b)), 10, 64)
			if e != nil {
				return nil, e
			}
			unit := "packets"
			if strings.HasSuffix(f, "bytes") {
				unit = "bytes"
			}
			out = append(out, Metric{Name: "network." + f, Unit: unit, Entity: d.Name(), Identity: identity, Counter: &v})
		}
		b, _ := os.ReadFile(filepath.Join(base, "operstate"))
		up := 0.
		if strings.TrimSpace(string(b)) == "up" {
			up = 1
		}
		out = append(out, Metric{Name: "network.up", Unit: "boolean", Entity: d.Name(), Identity: identity, Value: up})
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("no readable network interfaces")
	}
	return out, nil
}

type System struct{ Root string }

func (System) Name() string { return "system" }
func (s System) Collect(ctx context.Context) ([]Metric, error) {
	if e := ctx.Err(); e != nil {
		return nil, e
	}
	b, e := os.ReadFile(filepath.Join(s.Root, "proc/loadavg"))
	if e != nil {
		return nil, e
	}
	fields := strings.Fields(string(b))
	if len(fields) < 3 {
		return nil, fmt.Errorf("invalid loadavg")
	}
	out := []Metric{}
	for i, k := range []string{"load1", "load5", "load15"} {
		v, e := strconv.ParseFloat(fields[i], 64)
		if e != nil {
			return nil, e
		}
		out = append(out, Metric{Name: "system." + k, Unit: "load", Entity: "host", Value: v})
	}
	b, e = os.ReadFile(filepath.Join(s.Root, "proc/meminfo"))
	if e != nil {
		return nil, e
	}
	for _, line := range strings.Split(string(b), "\n") {
		f := strings.Fields(line)
		if len(f) >= 2 && (f[0] == "MemTotal:" || f[0] == "MemAvailable:") {
			v, e := strconv.ParseFloat(f[1], 64)
			if e != nil {
				return nil, e
			}
			out = append(out, Metric{Name: "system." + strings.TrimSuffix(f[0], ":"), Unit: "bytes", Entity: "host", Value: v * 1024})
		}
	}
	return out, nil
}
func bootClock(root string) (string, float64, error) {
	b, e := os.ReadFile(filepath.Join(root, "proc/sys/kernel/random/boot_id"))
	if e != nil {
		return "", 0, e
	}
	u, e := os.ReadFile(filepath.Join(root, "proc/uptime"))
	if e != nil {
		return "", 0, e
	}
	f := strings.Fields(string(u))
	if len(f) == 0 {
		return "", 0, fmt.Errorf("invalid uptime")
	}
	v, e := strconv.ParseFloat(f[0], 64)
	return strings.TrimSpace(string(b)), v, e
}
