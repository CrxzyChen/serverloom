package main

import (
	"context"
	"encoding/json"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestCPUFromCounterDeltas(t *testing.T) {
	root := t.TempDir()
	if err := os.Mkdir(filepath.Join(root, "proc"), 0700); err != nil {
		t.Fatal(err)
	}
	var samples cpuBaseline
	sample := func(at int64, boot, content string) *float64 {
		if err := os.WriteFile(filepath.Join(root, "proc/stat"), []byte(content), 0600); err != nil {
			t.Fatal(err)
		}
		return samples.observe(root, boot, at, float64(at), 5)
	}
	// The aggregate line includes guest counters and values larger than 2^53.
	first := "cpu 1152921504606846976 10 10 10 10 10 10 10 50 0\ncpu0 0 0 0 0 0 0 0 0\n"
	next := "cpu 1152921504606847006 15 20 45 20 12 13 15 75 0\n"
	if got := sample(5, "a", first); got != nil {
		t.Fatal("first sample must be unknown")
	}
	if got := sample(10, "a", next); got == nil || *got != 50 {
		t.Fatalf("want 50%%, got %v", got)
	}
	if sample(15, "a", next) != nil || sample(20, "a", first) != nil {
		t.Fatal("unchanged or reset counters")
	}
	if sample(45, "a", next) != nil || sample(50, "b", first) != nil {
		t.Fatal("gap or reboot")
	}
	if got := sample(55, "b", "cpu 1152921504606846976 10 10 50 10 10 10 10\n"); got == nil || *got != 0 {
		t.Fatal("idle samples must report zero")
	}
	if got := sample(60, "b", "cpu 1152921504606847005 10 10 71 10 10 10 10\n"); got == nil || *got != 58 {
		t.Fatal("exact CPU threshold rounded down")
	}
	for _, invalid := range []string{"", "cpu0 1 2 3 4 5 6 7 8", "cpu 1 2 3", "cpu 1 2 bad 4 5 6 7 8", "cpu " + strings.Repeat("1 ", 1024)} {
		if sample(60, "b", invalid) != nil || sample(65, "b", first) != nil {
			t.Fatal("invalid input must reset the baseline")
		}
	}
}

func TestMemoryAndFilesystemUnits(t *testing.T) {
	memory := func(total, available float64) *float64 {
		return memoryPercent([]Metric{{Name: "system.MemTotal", Value: total}, {Name: "system.MemAvailable", Value: available}})
	}
	if got := memory(1000, 120); got == nil || *got != 88 {
		t.Fatal("wrong memory usage")
	}
	if got := memory(500, 0); got == nil || *got != 100 {
		t.Fatal("zero available is valid")
	}
	if memory(0, 0) != nil || memory(10, 11) != nil || memory(10, math.NaN()) != nil || memoryPercent(nil) != nil {
		t.Fatal("invalid memory must be unknown")
	}
	if got, ok := diskPercent(120, 40, 20); !ok || got != 80 {
		t.Fatalf("reserved blocks, got %v", got)
	}
	if got, ok := diskPercent(10, 0, 0); !ok || got != 100 {
		t.Fatal("full disk")
	}
	if got, ok := diskPercent(50, 21, 21); !ok || got != 58 {
		t.Fatal("exact disk threshold rounded down")
	}
	for _, test := range [][3]uint64{{0, 0, 0}, {10, 20, 1}, {10, 2, 3}, {8, 8, 0}} {
		if _, ok := diskPercent(test[0], test[1], test[2]); ok {
			t.Fatalf("invalid disk reading %v", test)
		}
	}
}

func TestLocalMountsExcludeRemotePseudoAndDuplicateDisks(t *testing.T) {
	raw := strings.Join([]string{
		"1 0 0:7 / / ro - overlay overlay rw",
		"2 1 8:1 / /data\\040disk ro - ext4 /dev/sda1 rw",
		"3 1 8:1 / /other/mount ro - ext4 /dev/sda1 rw",
		"4 1 0:1 / /net rw - nfs4 srv:/net rw",
		"5 1 0:2 / /run rw - tmpfs tmpfs rw",
		"6 1 8:2 / /container rw - overlay overlay rw",
		"7 1 8:3 /subdir /bind rw - ext4 /dev/sda3 rw",
		"8 1 8:4 / /var ro - xfs /dev/sda4 rw",
		"9 1 8:5 / /var ro - xfs /dev/sda5 rw",
	}, "\n")
	mounts, partial := localMounts(strings.NewReader(raw))
	if partial || strings.Join(mounts, ",") != "/,/data disk,/var" {
		t.Fatalf("unexpected mounts: %v", mounts)
	}
	for _, table := range []string{"", raw + "\nbad entry", raw + "\n10 1 8:6 / /x\u202ey ro - xfs /dev/sda6 rw", strings.Repeat("x", 1024*1024+1)} {
		paths, incomplete := localMounts(strings.NewReader(table))
		if !incomplete || len(paths) == 0 || paths[0] != "/" || len(paths) > 3 {
			t.Fatal("missing, unsafe or truncated mounts must leave coverage incomplete")
		}
	}
	many := strings.Builder{}
	for i := 0; i < 100; i++ {
		fmt.Fprintf(&many, "%d 1 8:%d / /vol%d rw - ext4 /dev/x rw\n", i, i, i)
	}
	mounts, partial = localMounts(strings.NewReader(many.String()))
	if !partial || len(mounts) != resourceLimit || mounts[0] != "/" {
		t.Fatal("unbounded mount snapshot")
	}
}

func TestResourceNetworkUsesCommittedHistoryRate(t *testing.T) {
	s := storeTest(t)
	sample := func(at int64, identity string, rx, tx uint64) resourceSnapshot {
		r := resourceSnapshot{SampledAt: at}
		metrics := []Metric{
			{Name: "network.rx_bytes", Entity: "eth0", Identity: identity, Counter: number(rx)},
			{Name: "network.tx_bytes", Entity: "eth0", Identity: identity, Counter: number(tx)},
			{Name: "network.rx_bytes", Entity: "lo", Identity: "loop", Counter: number(rx)},
		}
		if err := s.saveSample(at, float64(at), "boot", 5, metrics, &r); err != nil {
			t.Fatal(err)
		}
		if len(r.Network) != 1 || r.Network[0].Name != "eth0" {
			t.Fatal("unexpected link")
		}
		return r
	}
	large := uint64(1) << 60
	first := sample(100, "one", large, 50)
	if first.Network[0].RX != nil || first.Network[0].TX != nil {
		t.Fatal("first rate must be unavailable")
	}
	second := sample(105, "one", large+150, 50)
	link := second.Network[0]
	if link.RX == nil || *link.RX != 30 || link.TX == nil || *link.TX != 0 {
		t.Fatalf("delta or zero handling %v", link)
	}
	if sample(110, "one", 100, 90).Network[0].RX != nil || sample(115, "two", 200, 100).Network[0].RX != nil || sample(150, "two", 300, 120).Network[0].RX != nil {
		t.Fatal("reset, new interface and gaps cannot yield rates")
	}
	service := Service{Store: s, Resources: &second, Last: 105}
	out, err := json.Marshal(service.answer(Query{Protocol: 1, Op: "status"}))
	if err != nil || !strings.Contains(string(out), "\"txBytesPerSecond\":0") || strings.Contains(string(out), "\"identity\"") {
		t.Fatalf("snapshot contract: %s %v", out, err)
	}
}

func TestFailedSampleHidesPreviousResources(t *testing.T) {
	store := storeTest(t)
	s := Service{Store: store, Config: defaultConfig(), Last: 42, Resources: &resourceSnapshot{SampledAt: 42}}
	// The empty metric root cannot provide a boot clock for the next transaction.
	s.sample(context.Background(), t.TempDir(), nil)
	if s.Last != 42 || s.Resources != nil || s.Failure == "" {
		t.Fatal("a failed sample exposed an obsolete resource snapshot")
	}
	out, err := json.Marshal(s.answer(Query{Protocol: 1, Op: "status"}))
	if err != nil || !strings.Contains(string(out), `"resources":null`) {
		t.Fatal("status must explicitly withhold invalid resource readings")
	}
}

func TestCommittedResourceGaugesAndCatalogPrivacy(t *testing.T) {
	s := storeTest(t)
	at := time.Now().Unix() / 5 * 5
	cpu, mem := 0.0, 72.5
	snapshot := &resourceSnapshot{
		SampledAt: at, CPU: &cpu, Memory: &mem,
		Disks: []diskReading{{Mount: "/", Percent: 45}, {Mount: "/sensitive-名字", Percent: 90.5}},
	}
	if err := s.saveSample(at, 5, "boot", 5, nil, snapshot); err != nil {
		t.Fatal(err)
	}
	if err := s.saveSample(at+5, 10, "boot", 5, nil, &resourceSnapshot{SampledAt: at + 5}); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		metric string
		entity string
		want   float64
	}{{"system.cpu_percent", "host", 0}, {"system.memory_percent", "host", 72.5},
		{"filesystem.used_percent", diskEntity("/"), 45}, {"filesystem.used_percent", diskEntity("/sensitive-名字"), 90.5}} {
		r, err := s.history(Query{From: at, To: at + 10, Metric: tc.metric, Entity: tc.entity, MaxPoints: 100})
		if err != nil {
			t.Fatal(err)
		}
		points := r.(map[string]any)["points"].([]Point)
		if len(points) != 1 || points[0].Value == nil || *points[0].Value != tc.want || points[0].Coverage != 0 {
			t.Fatalf("missing readings must not become zero: %v", points)
		}
	}
	catalog, err := s.catalog()
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := json.Marshal(catalog)
	if strings.Contains(string(raw), "sensitive") {
		t.Fatal("mount leaked into catalog")
	}
}
