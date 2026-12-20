package mobilecore

import (
	"encoding/base64"
	"encoding/json"
	"github.com/CrxzyChen/serverloom/mobilecore/internal/testhost"
	"os/exec"
	"strings"
	"testing"
	"time"
)

func host(t *testing.T) *testhost.Host {
	t.Helper()
	h, err := testhost.Start(0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h.Close() })
	return h
}
func connected(t *testing.T, h *testhost.Host, user string) *Link {
	t.Helper()
	l, err := NewLink(toJSON(h.Target(user)))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(l.Close)
	if _, err = l.Connect(h.Key, ""); err != nil {
		t.Fatal(err)
	}
	return l
}
func TestDesktopInterop(t *testing.T) {
	h := host(t)
	b, err := h.Bundle("../electron/migration.cjs", true)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := DecodeBundle(b, testhost.Phrase)
	if err != nil {
		t.Fatal(err)
	}
	var rows []endpoint
	if json.Unmarshal([]byte(decoded), &rows) != nil || len(rows) != 8 || rows[0].Pins[0] != h.Pin || rows[0].Key != base64.StdEncoding.EncodeToString(h.Key) {
		t.Fatal("desktop migration contract")
	}
	if _, err = DecodeBundle(b, strings.TrimSpace(testhost.Phrase)); err == nil {
		t.Fatal("wrong password accepted")
	}
	var raw map[string]any
	json.Unmarshal(b, &raw)
	raw["tag"] = base64.StdEncoding.EncodeToString(make([]byte, 16))
	if _, err = DecodeBundle([]byte(toJSON(raw)), testhost.Phrase); err == nil {
		t.Fatal("modified tag accepted")
	}
}
func TestDesktopPinOnMultiKeyHost(t *testing.T) {
	h, err := testhost.StartMultiKey(0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h.Close() })
	b, err := h.Bundle("../electron/migration.cjs", false)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := DecodeBundle(b, testhost.Phrase)
	if err != nil {
		t.Fatal(err)
	}
	var rows []endpoint
	if json.Unmarshal([]byte(decoded), &rows) != nil || len(rows) != 1 {
		t.Fatal("invalid desktop fixture")
	}
	target := rows[0]
	key, err := base64.StdEncoding.DecodeString(target.Key)
	if err != nil {
		t.Fatal(err)
	}
	target.Key = ""
	link := func() *Link {
		t.Helper()
		l, err := NewLink(toJSON(target))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(l.Close)
		return l
	}
	probe, err := link().Probe()
	if err != nil || !strings.Contains(probe, h.Pin) || h.Login.Load() != 0 {
		t.Errorf("probe must prefer the pinned desktop key before authentication: %v", err)
	}
	session := link()
	if fp, err := session.Connect(key, ""); err != nil || fp != h.Pin {
		t.Fatalf("imported connection failed: %v", err)
	}
	if err := session.TestSFTP(); err != nil {
		t.Fatal(err)
	}
	if err := session.OpenTerminal(80, 24); err != nil {
		t.Fatal(err)
	}

	// Same key type with different bytes must still fail before user auth.
	other := host(t)
	target.Port = other.Target("demo")["port"].(int)
	if _, err := link().Connect(key, ""); err == nil || !strings.Contains(err.Error(), "指纹") || other.Login.Load() != 0 {
		t.Fatalf("changed host key was not blocked before authentication: %v", err)
	}
}

func TestHistoricalAndRejectedPackages(t *testing.T) {
	js := "const {scryptSync,createCipheriv}=require('crypto'),salt=Buffer.alloc(16),iv=Buffer.alloc(12),key=scryptSync(process.argv[1],salt,32,{N:32768,r:8,p:1,maxmem:67108864}),c=createCipheriv('aes-256-gcm',key,iv);c.setAAD(Buffer.from('ServerLoom migration v1 / scrypt-32768-8-1 / AES-256-GCM'));const data=Buffer.concat([c.update(process.argv[2]),c.final()]);const b=x=>x.toString('base64');process.stdout.write(JSON.stringify({format:'servers-encrypted',version:1,salt:b(salt),iv:b(iv),tag:b(c.getAuthTag()),data:b(data)}))"
	h := host(t)
	config := h.Target("demo")
	badKey := map[string]any{"data": "bad", "revoked": true, "type": "ssh-ed25519"}
	for i, rows := range [][]any{{map[string]any{"config": config}}, {map[string]any{"config": config}, map[string]any{"config": config}}, {map[string]any{"config": config, "hostKeys": []any{badKey}}}} {
		payload := map[string]any{"version": 1, "servers": rows}
		b, e := exec.Command("node", "-e", js, testhost.Phrase, toJSON(payload)).Output()
		if e != nil {
			t.Fatal(e)
		}
		_, err := DecodeBundle(b, testhost.Phrase)
		if (err == nil) != (i == 0) {
			t.Fatalf("case %d: %v", i, err)
		}
	}
}
func TestProbeAndPin(t *testing.T) {
	h := host(t)
	entry := h.Target("demo")
	p, _ := NewLink(toJSON(entry))
	fp, err := p.Probe()
	if err != nil || !strings.Contains(fp, h.Pin) {
		t.Fatal(fp, err)
	}
	entry["pins"] = []string{"SHA256:" + strings.Repeat("A", 43)}
	l, _ := NewLink(toJSON(entry))
	defer l.Close()
	if _, err := l.Connect(h.Key, ""); err == nil || !strings.Contains(err.Error(), "指纹") {
		t.Fatal("wrong trust", err)
	}
	if h.Login.Load() != 0 {
		t.Fatal("auth attempted before host verification")
	}
}
func TestGroupAndHistory(t *testing.T) {
	h := host(t)
	for user, state := range map[string]string{"demo": "ok", "db": "ok", "clock": "clock", "stale": "stale", "empty": "empty", "missing": "absent", "legacy": "ok", "limited": "fault"} {
		l := connected(t, h, user)
		raw, err := l.Status()
		var v view
		if err != nil || json.Unmarshal([]byte(raw), &v) != nil || v.State != state {
			t.Fatal(user, raw, err)
		}
		if user == "demo" {
			if v.Readings["disk"] != 94 || v.Readings["rx"] != 3.1 || v.Readings["tx"] != 7.8 || v.Devices["disk"] != "/" {
				t.Fatal(v)
			}
			if vals, err := l.Interfaces(); err != nil || !strings.Contains(vals, "eth0") {
				t.Fatal(err)
			}
			for _, m := range []string{"cpu", "disk", "memory", "rx", "tx"} {
				d := "eth0"
				if m == "disk" {
					d = "/"
				}
				if s, err := l.History(m, d, 1700000000, 1700003600); err != nil || !strings.Contains(s, "points") {
					t.Fatal(m, err)
				}
			}
		}
		l.Close()
	}
	if h.Shells.Load() != 0 {
		t.Fatal("checks opened a terminal")
	}
}
func TestOldCollectorPadding(t *testing.T) {
	for _, m := range []string{"cpu", "memory", "rx", "tx", "disk"} {
		for i := 1; i < 65; i++ {
			d := strings.Repeat("a", i)
			if m == "disk" {
				d = "/"
			}
			q, err := historyRequest(m, d, 1700000000, 1700003600)
			if err != nil {
				t.Fatal(err)
			}
			wire := wireRequest(q)
			if len(wire)%128 == 0 || !json.Valid(wire) {
				t.Fatal("boundary compatibility")
			}
		}
	}
}
func TestReadOnlyFiles(t *testing.T) {
	h := host(t)
	l := connected(t, h, "demo")
	first, err := l.List(".")
	if err != nil {
		t.Fatal(err)
	}
	var dir struct {
		Path string
		Rows []struct {
			Name, Revision string
			Size           int64
		}
	}
	if json.Unmarshal([]byte(first), &dir) != nil || dir.Path != "/" || len(dir.Rows) != 4 {
		t.Fatal(first)
	}
	for _, f := range dir.Rows {
		if f.Name == "binary.dat" {
			if _, err = l.Preview("/"+f.Name, f.Revision, 0); err == nil {
				t.Fatal("binary preview")
			}
		}
		if f.Name != "service.log" {
			continue
		}
		if _, err = l.FileOpen("/service.log", "wrong", 0); err == nil {
			t.Fatal("ignored file revision")
		}
		s, err := l.Preview("/service.log", f.Revision, -1)
		if err != nil || !strings.Contains(s, "系统") {
			t.Fatal("tail", err)
		}
		n, err := l.FileOpen("/service.log", f.Revision, 0)
		if err != nil || n != f.Size {
			t.Fatal("open", err)
		}
		if l.FileVerify() == nil {
			t.Fatal("accepted incomplete read")
		}
		var total int64
		for total < n {
			chunk, err := l.FileRead(8192)
			if err != nil {
				t.Fatal(err)
			}
			total += int64(len(chunk))
		}
		if err = l.FileVerify(); err != nil {
			t.Fatal(err)
		}
		l.FileClose()
	}
	if _, err = l.List("/logs"); err != nil {
		t.Fatal(err)
	}
	if s, err := l.Page("task", 200); err != nil || !strings.Contains(s, "task-204") {
		t.Fatal("pagination", err)
	}
}
func TestTerminalAndCancel(t *testing.T) {
	h := host(t)
	l := connected(t, h, "demo")
	if err := l.OpenTerminal(82, 25); err != nil {
		t.Fatal(err)
	}
	first, err := l.ReadTerminal()
	if err != nil || !strings.Contains(string(first), "test PTY") {
		t.Fatal(err)
	}
	if l.Resize(78, 24) != nil || l.WriteTerminal([]byte("中文\r")) != nil {
		t.Fatal("write")
	}
	echo, err := l.ReadTerminal()
	if err != nil || string(echo) != "中文\r" {
		t.Fatal("echo", err)
	}
	l.Close()
	l = connected(t, h, "slow")
	ch := make(chan error, 1)
	go func() { _, e := l.Status(); ch <- e }()
	time.Sleep(80 * time.Millisecond)
	l.Close()
	select {
	case e := <-ch:
		if e == nil {
			t.Fatal("late result")
		}
	case <-time.After(time.Second):
		t.Fatal("cancellation blocked")
	}
}
func TestIdentity(t *testing.T) {
	id, err := GenerateIdentity()
	if err != nil {
		t.Fatal(err)
	}
	var pair map[string]string
	json.Unmarshal([]byte(id), &pair)
	k, err := unbase(pair["key"], 65536)
	if err != nil {
		t.Fatal(err)
	}
	pk, err := PublicIdentity(k, "")
	if err != nil || pk != pair["publicKey"] {
		t.Fatal(err)
	}
}
