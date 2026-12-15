//go:build linux

package mobilecore

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/testhost"
)

// Uses the unmodified Linux collector, a new SQLite database, private Unix
// socket and a synthetic proc/sys tree. Requires no service installation.
func TestLiveCollector(t *testing.T) {
	exe := os.Getenv("LOOM_TEST_COLLECTOR")
	if exe == "" {
		t.Skip("set LOOM_TEST_COLLECTOR to a local test build")
	}
	if !filepath.IsAbs(exe) {
		t.Fatal("absolute test binary required")
	}
	root := t.TempDir()
	write := func(key, text string) {
		file := filepath.Join(root, key)
		if err := os.MkdirAll(filepath.Dir(file), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, []byte(text+"\n"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	write("config.json", `{"version":1,"budgetMiB":64,"intervalSeconds":5,"modules":["system","network"]}`)
	write("proc/sys/kernel/random/boot_id", "test-mobile")
	write("proc/loadavg", "0.2 0.1 0.1")
	write("proc/meminfo", "MemTotal: 100000 kB\nMemAvailable: 38000 kB")
	write("proc/self/mountinfo", "38 28 8:1 / / rw,relatime - ext4 /dev/test rw")
	const iface = "sys/class/net/eth0/"
	write(iface+"ifindex", "1")
	write(iface+"operstate", "up")
	write(iface+"address", "02:00:00:00:00:01")
	for _, key := range []string{"rx_packets", "tx_packets", "rx_errors", "tx_errors", "rx_dropped", "tx_dropped"} {
		write(iface+"statistics/"+key, "0")
	}
	counters := func(i int) {
		write("proc/uptime", fmt.Sprintf("%d 0", 100+i*5))
		write("proc/stat", fmt.Sprintf("cpu  %d 0 50 %d 0 0 0 0 0 0", 100+i*10, 1000+i*30))
		write(iface+"statistics/rx_bytes", fmt.Sprint(1000+i*625000))
		write(iface+"statistics/tx_bytes", fmt.Sprint(2000+i*1250000))
	}
	counters(0)
	socket := filepath.Join(root, "qa.sock")
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	service := exec.CommandContext(ctx, exe, "daemon", "-config", filepath.Join(root, "config.json"), "-data", filepath.Join(root, "data"), "-root", root, "-socket", socket)
	service.Stderr = os.Stderr
	if err := service.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = service.Process.Signal(os.Interrupt); _ = service.Wait() }()
	query := func(input []byte) ([]byte, error) {
		proc := exec.CommandContext(ctx, exe, "query", "-socket", socket)
		proc.Stdin = bytes.NewReader(input)
		return proc.Output()
	}
	for i := 0; i < 55; i++ {
		response, err := query([]byte(`{"protocol":1,"op":"status"}`))
		if err == nil && bytes.Contains(response, []byte(`"ok":true`)) {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	counters(1)
	fixture, err := testhost.StartWithQuery(0, query)
	if err != nil {
		t.Fatal(err)
	}
	defer fixture.Close()
	l := connected(t, fixture, "demo")
	var v view
	for i := 0; i < 45; i++ {
		raw, err := l.Status()
		if err != nil {
			t.Fatal(err)
		}
		if err = json.Unmarshal([]byte(raw), &v); err != nil {
			t.Fatal(err)
		}
		if len(v.Readings) == 5 {
			break
		}
		time.Sleep(200 * time.Millisecond)
	}
	if v.State != "ok" || !v.History || len(v.Readings) != 5 || v.Readings["memory"] != 62 || v.Readings["cpu"] != 25 || v.Readings["rx"] != 1 || v.Readings["tx"] != 2 {
		t.Fatalf("snapshot %s %s %v", v.State, v.Detail, v.Readings)
	}
	names, err := l.Interfaces()
	if err != nil || !strings.Contains(names, "eth0") {
		t.Fatal("catalog", err, names)
	}
	for _, span := range []int64{3600, 86400, 604800} {
		end := time.Now().Unix() + 1
		for metric, entity := range map[string]string{"cpu": "", "memory": "", "disk": "/", "rx": "eth0", "tx": "eth0"} {
			raw, err := l.History(metric, entity, end-span, end)
			if err != nil {
				t.Fatalf("%s span %d: %v", metric, span, err)
			}
			var result struct{ Points []point }
			if err = json.Unmarshal([]byte(raw), &result); err != nil {
				t.Fatal(err)
			}
			valid := 0
			for _, p := range result.Points {
				if p.Value != nil {
					valid++
				}
			}
			if len(result.Points) > 300 || valid == 0 {
				t.Errorf("missing %s span=%d, points=%d", metric, span, len(result.Points))
			}
		}
	}
}
