//go:build windows

package main

import (
	"bytes"
	"os"
	"sync"
	"testing"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relay"
)

func TestDesktopExecutable(t *testing.T) {
	for _, name := range []string{"NodeTern.exe", "NODETERN.EXE", "ServerLoom.exe", "serverloom.exe"} {
		if !desktopExecutable(name) {
			t.Errorf("desktop process %q was ignored", name)
		}
	}
	for _, name := range []string{"NodeTern-Relay.exe", "NotNodeTern.exe", "ServerLoom.exe.bak", ""} {
		if desktopExecutable(name) {
			t.Errorf("unexpected desktop process %q", name)
		}
	}
}

func TestUserScopedStore(t *testing.T) {
	d := storage{dir: t.TempDir()}
	var group sync.WaitGroup
	for range 5 {
		group.Go(func() {
			err := d.locked(func() error {
				s, err := d.load()
				if err != nil {
					return err
				}
				s.Cursor++
				s.Private = "synthetic-dpapi-check"
				return d.save(s)
			})
			if err != nil {
				t.Error(err)
			}
		})
	}
	group.Wait()
	s, err := d.load()
	if err != nil || s.Cursor != 5 {
		t.Fatalf("inconsistent save %#v %v", s.Cursor, err)
	}
	raw, _ := os.ReadFile(d.file())
	if bytes.Contains(raw, []byte(s.Private)) || len(raw) < 40 {
		t.Fatal("plaintext relay state")
	}
	raw[len(raw)-12] ^= 1
	if _, err = protect(raw, false); err == nil {
		t.Fatal("tamper accepted")
	}
	if err = d.save(relay.State{}); err != nil {
		t.Fatal(err)
	}
	if s, err = d.load(); err != nil || s.Private != "" || s.Active() {
		t.Fatal("failed reset")
	}
}
