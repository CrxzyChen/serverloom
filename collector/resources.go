package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"fmt"
	"io"
	"math"
	"os"
	"path"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"
)

const resourceLimit = 64

// Only the last committed sample is published. Missing values (e.g. first
// counter observation) must be distinguishable from genuine 0% or 0 B/s.
type resourceSnapshot struct {
	SampledAt      int64              `json:"sampledAt"`
	CPU            *float64           `json:"cpuPercent,omitempty"`
	Memory         *float64           `json:"memoryPercent,omitempty"`
	Disks          []diskReading      `json:"disks,omitempty"`
	Network        []interfaceReading `json:"network,omitempty"`
	DiskPartial    bool               `json:"diskPartial,omitempty"`
	NetworkPartial bool               `json:"networkPartial,omitempty"`
}

type diskReading struct {
	Mount   string  `json:"mount"`
	Percent float64 `json:"usedPercent"`
}

type interfaceReading struct {
	Name string   `json:"name"`
	RX   *float64 `json:"rxBytesPerSecond,omitempty"`
	TX   *float64 `json:"txBytesPerSecond,omitempty"`
}

// Store only a stable per-mount identifier in the catalog. A path may contain
// account or project names. The desktop matches it against a local selection.
func diskEntity(mount string) string {
	return fmt.Sprintf("mount-%x", sha256.Sum256([]byte(mount)))
}

func (r *resourceSnapshot) gauges(metrics []Metric) []Metric {
	add := func(name, entity string, n *float64) {
		if n != nil && *n >= 0 && *n <= 100 {
			metrics = append(metrics, Metric{Name: name, Entity: entity, Unit: "percent", Value: *n})
		}
	}
	add("system.cpu_percent", "host", r.CPU)
	add("system.memory_percent", "host", r.Memory)
	for _, disk := range r.Disks {
		add("filesystem.used_percent", diskEntity(disk.Mount), &disk.Percent)
	}
	return metrics
}

func (r *resourceSnapshot) recordRate(m Metric, value float64, valid bool) {
	if m.Entity == "lo" || (m.Name != "network.rx_bytes" && m.Name != "network.tx_bytes") {
		return
	}
	var link *interfaceReading
	for i := range r.Network {
		if r.Network[i].Name == m.Entity {
			link = &r.Network[i]
			break
		}
	}
	if link == nil {
		if len(r.Network) >= resourceLimit || !validLabel(m.Entity, 64) {
			r.NetworkPartial = true
			return
		}
		r.Network = append(r.Network, interfaceReading{Name: m.Entity})
		link = &r.Network[len(r.Network)-1]
	}
	if !valid || value < 0 || math.IsNaN(value) || math.IsInf(value, 0) {
		return
	}
	if m.Name == "network.rx_bytes" {
		link.RX = &value
	} else {
		link.TX = &value
	}
}

func memoryPercent(metrics []Metric) *float64 {
	total, available := 0., -1.
	for _, m := range metrics {
		switch m.Name {
		case "system.MemTotal":
			total = m.Value
		case "system.MemAvailable":
			available = m.Value
		}
	}
	if !(total > 0 && available >= 0 && available <= total) || math.IsInf(total, 0) {
		return nil
	}
	used := 100 * (total - available) / total
	if math.IsInf(used, 0) || math.IsNaN(used) {
		return nil
	}
	return &used
}

type cpuBaseline struct {
	boot  string
	at    int64
	mono  float64
	ticks [8]uint64
}

// Read just the aggregate CPU line. guest and guest_nice are already included
// in user and nice. idle, iowait and steal do not count as executing work.
func readCPU(root string) ([8]uint64, bool) {
	var ticks [8]uint64
	f, err := os.Open(filepath.Join(root, "proc/stat"))
	if err != nil {
		return ticks, false
	}
	defer f.Close()
	line, err := bufio.NewReaderSize(f, 1024).ReadSlice('\n')
	if err != nil && err != io.EOF {
		return ticks, false
	}
	fields := bytes.Fields(line)
	if len(fields) < len(ticks)+1 || string(fields[0]) != "cpu" {
		return ticks, false
	}
	for i := range ticks {
		ticks[i], err = strconv.ParseUint(string(fields[i+1]), 10, 64)
		if err != nil {
			return ticks, false
		}
	}
	return ticks, true
}

func (c *cpuBaseline) observe(root, boot string, at int64, mono float64, interval int) *float64 {
	ticks, ok := readCPU(root)
	if !ok || boot == "" || mono < 0 || math.IsNaN(mono) || math.IsInf(mono, 0) {
		*c = cpuBaseline{}
		return nil
	}
	prev := *c
	*c = cpuBaseline{boot: boot, at: at, mono: mono, ticks: ticks}
	elapsed := mono - prev.mono
	if prev.boot != boot || at <= prev.at || elapsed <= 0 || elapsed > 2.5*float64(interval) ||
		math.Abs(float64(at-prev.at)-elapsed) > 2.5*float64(interval) {
		return nil
	}
	var total, busy float64
	for i, current := range ticks {
		if current < prev.ticks[i] {
			return nil
		}
		delta := float64(current - prev.ticks[i])
		total += delta
		if i != 3 && i != 4 && i != 7 {
			busy += delta
		}
	}
	if total == 0 {
		return nil
	}
	// Scale before dividing so an exact boundary (e.g. 29/50 = 58%) is
	// not rounded down by a second floating-point operation.
	value := 100 * busy / total
	return &value
}

// Equivalent to used/(used+available) for non-privileged applications. The
// filesystem's reserved blocks are not part of the available capacity.
func diskPercent(blocks, free, available uint64) (float64, bool) {
	if blocks < free || free < available {
		return 0, false
	}
	used := blocks - free
	if used+available == 0 {
		return 0, false
	}
	return 100 * float64(used) / float64(used+available), true
}

func validLabel(value string, limit int) bool {
	return len(value) > 0 && len(value) <= limit && utf8.ValidString(value) && strings.IndexFunc(value, func(r rune) bool {
		return unicode.IsControl(r) || unicode.Is(unicode.Bidi_Control, r) || r == '\u2028' || r == '\u2029'
	}) == -1
}

// Read a bounded mount table, never traverse directories. Root is inspected
// even in a container. Restrict additional mounts to local filesystem types
// and deduplicate bind mounts by device before issuing any statfs calls.
func localMounts(reader io.Reader) ([]string, bool) {
	const limit = 1024 * 1024
	b, err := io.ReadAll(io.LimitReader(reader, limit+1))
	if err != nil || len(b) > limit {
		return []string{"/"}, true
	}
	devices := make(map[string]string)
	partial, hasRoot := false, false
	unescape := strings.NewReplacer("\\040", " ", "\\134", "\\")
	for _, line := range strings.Split(string(b), "\n") {
		if line == "" {
			continue
		}
		before, after, ok := strings.Cut(line, " - ")
		if !ok {
			partial = true
			continue
		}
		fields, source := strings.Fields(before), strings.Fields(after)
		if len(fields) < 5 || len(source) < 1 {
			partial = true
			continue
		}
		mount := unescape.Replace(fields[4])
		if mount == "/" {
			hasRoot = true
		} else {
			switch source[0] {
			case "ext2", "ext3", "ext4", "xfs", "btrfs", "f2fs", "zfs", "vfat", "exfat", "ntfs3", "bcachefs":
			default:
				continue
			}
			// Bind-mounted files and nested container layers are not volumes.
			if fields[3] != "/" && source[0] != "btrfs" {
				continue
			}
			if !validLabel(mount, 256) || !path.IsAbs(mount) || path.Clean(mount) != mount {
				partial = true
				continue
			}
		}
		old := devices[fields[2]]
		if old == "" || len(mount) < len(old) {
			devices[fields[2]] = mount
		}
	}
	paths := []string{"/"}
	seen := map[string]bool{"/": true}
	for _, mount := range devices {
		if !seen[mount] {
			seen[mount] = true
			paths = append(paths, mount)
		}
	}
	sort.Strings(paths)
	if len(paths) > resourceLimit {
		return paths[:resourceLimit], true
	}
	return paths, partial || !hasRoot
}
