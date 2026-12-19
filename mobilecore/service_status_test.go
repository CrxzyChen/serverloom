package mobilecore

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/serviceview"
)

func TestServiceStatusOnlyRunsTwoFixedProbes(t *testing.T) {
	h := host(t)
	for i, tc := range []struct{ user, docker string }{
		{"demo", "ok"}, {"limited", "denied"}, {"missing", "absent"}, {"oversize", "oversize"}, {"clock", "ok"},
	} {
		link := connected(t, h, tc.user)
		raw, err := link.ServiceStatus()
		if err != nil || strings.Contains(raw, "private-fixture") {
			t.Fatal(tc.user, err)
		}
		var got struct {
			At              int64
			Docker, Systemd serviceview.Source
		}
		if err = json.Unmarshal([]byte(raw), &got); err != nil {
			t.Fatal(err)
		}
		if got.At < time.Now().Unix()-5 || got.Docker.State != tc.docker || got.Systemd.State != "ok" || len(got.Systemd.Items) != 4 || got.Systemd.Skew != (tc.user == "clock") {
			t.Fatal(tc.user, raw)
		}
		if i == 0 {
			if len(got.Docker.Items) != 4 || got.Docker.Items[0].Health != "unhealthy" || *got.Docker.Items[1].Exit != 137 || got.Docker.Items[1].Age != "2分钟" || got.Systemd.Items[0].ChangedAt == 0 || *got.Systemd.Items[0].Restarts != 3 {
				t.Fatal(raw)
			}
		}
		link.Close()
	}
	if h.ServiceReads.Load() != 10 || h.Commands.Load() != 0 || h.Shells.Load() != 0 || h.Checks.Load() != 0 {
		t.Fatal("unexpected additional channel")
	}
}

func TestWatchedServicesScopesFixedProbes(t *testing.T) {
	h := host(t)
	link := connected(t, h, "demo")
	defer link.Close()
	if _, err := link.WatchedServices(false, false); err == nil || h.ServiceReads.Load() != 0 {
		t.Fatal("empty selection must not execute a probe")
	}
	for _, docker := range []bool{true, false} {
		raw, err := link.WatchedServices(docker, !docker)
		var result struct{ Docker, Systemd serviceview.Source }
		if err != nil || json.Unmarshal([]byte(raw), &result) != nil {
			t.Fatal("bad scoped result", err)
		}
		enabled, disabled := result.Docker, result.Systemd
		if !docker {
			enabled, disabled = disabled, enabled
		}
		if enabled.State != "ok" || len(enabled.Items) == 0 || disabled.State != "skipped" || len(disabled.Items) != 0 {
			t.Fatal("a source outside the monitoring scope was queried")
		}
	}
	if h.ServiceReads.Load() != 2 || h.Commands.Load() != 0 || h.Shells.Load() != 0 || h.Checks.Load() != 0 {
		t.Fatal("unexpected channel")
	}
}

func TestCloseInterruptsServiceStatus(t *testing.T) {
	h := host(t)
	l := connected(t, h, "slow")
	done := make(chan error, 1)
	go func() { _, err := l.ServiceStatus(); done <- err }()
	limit := time.Now().Add(2 * time.Second)
	for h.ServiceReads.Load() < 2 && time.Now().Before(limit) {
		time.Sleep(10 * time.Millisecond)
	}
	if h.ServiceReads.Load() != 2 {
		t.Fatal("expected independent probes")
	}
	l.Close()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("cancelled response")
		}
	case <-time.After(time.Second):
		t.Fatal("cancel failed")
	}
}
