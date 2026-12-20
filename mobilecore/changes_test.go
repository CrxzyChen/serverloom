package mobilecore

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"strings"
	"testing"
)

func TestCommandIsBoundedAndSingleUse(t *testing.T) {
	h := host(t)
	for _, c := range []string{"", "x\u200by", "x\ry", "x\x00", "x\u202ey", strings.Repeat("x", 4097)} {
		if _, err := connected(t, h, "demo").RunApproved(c); err == nil {
			t.Fatalf("accepted invalid command")
		}
	}
	if h.Commands.Load() != 0 {
		t.Fatal("executed rejected command")
	}
	l := connected(t, h, "demo")
	s, err := l.RunApproved("uptime")
	if err != nil || !strings.Contains(s, "fixture uptime") || !strings.Contains(s, "\"exitCode\":0") {
		t.Fatal(s, err)
	}
	if _, err = l.RunApproved("uptime"); err == nil {
		t.Fatal("connection reused")
	}
	s, err = connected(t, h, "demo").RunApproved("fixture-exit")
	if err != nil || !strings.Contains(s, "fixture failure") || !strings.Contains(s, "\"exitCode\":7") {
		t.Fatal(s, err)
	}
	if _, err = connected(t, h, "demo").RunApproved("fixture-over"); err == nil {
		t.Fatal("unbounded output")
	}
	if h.Commands.Load() != 3 || h.Shells.Load() != 0 {
		t.Fatal("unexpected calls")
	}
}

func TestLostCommandReceiptDoesNotRetry(t *testing.T) {
	h := host(t)
	if _, err := connected(t, h, "demo").RunApproved("fixture-drop"); err == nil {
		t.Fatal("disconnect reported success")
	}
	if h.Commands.Load() != 1 {
		t.Fatal("unexpected execution count")
	}
	count, err := connected(t, h, "demo").RunApproved("fixture-count")
	if err != nil || !strings.Contains(count, `"stdout":"1"`) || h.Commands.Load() != 1 {
		t.Fatal("receipt inspection changed the counter")
	}
}

const token1 = "13450000-0000-4000-8000-000000000011"
const token2 = "13450000-0000-4000-8000-000000000022"
const token3 = "13450000-0000-4000-8000-000000000033"

func TestPrivateStageRequired(t *testing.T) {
	h := host(t)
	l := connected(t, h, "ignores-mode")
	if err := l.UploadStart("/", "should-not-exist", token1, 5); err == nil || !strings.Contains(err.Error(), "仅本人") {
		t.Fatal("did not stop on ignored chmod", err)
	}
	if err := l.UploadWrite([]byte("hello")); err == nil {
		t.Fatal("sent bytes after failed mode check")
	}
	empty, err := connected(t, h, "editor").ReadApprovedFile("/.serverloom-" + token1 + ".part")
	if err != nil || empty != "" {
		t.Fatal("nonempty stage", err)
	}
}

func TestFollowTailWithValidatedPrefix(t *testing.T) {
	h := host(t)
	l := connected(t, h, "editor")
	if err := l.TestSFTP(); err != nil {
		t.Fatal(err)
	}
	body := "初始正文\n"
	growth := strings.Repeat("新的一行\n", 9000)
	all := body + growth
	if err := l.UploadStart("/", "events.log", token1, int64(len(all))); err != nil {
		t.Fatal(err)
	}
	if err := l.UploadWrite([]byte(all)); err != nil {
		t.Fatal(err)
	}
	if _, err := l.UploadFinish(); err != nil {
		t.Fatal(err)
	}
	next := connected(t, h, "editor")
	page, err := next.FollowTail("/events.log", int64(len(body)), body)
	if err != nil {
		t.Fatal(err)
	}
	var data struct{ Page, Revision string }
	var text struct {
		Text              string
		Offset, Size, End int64
	}
	if json.Unmarshal([]byte(page), &data) != nil || json.Unmarshal([]byte(data.Page), &text) != nil ||
		data.Revision == "" || text.End != int64(len(all)) || text.Size != text.End || text.Offset <= 0 || text.Text != all[text.Offset:] {
		t.Fatal("incorrect utf8 window")
	}
	if _, err = next.FollowTail("/events.log", text.End, text.Text); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []struct {
		size   int64
		anchor string
	}{
		{int64(len(body)), "变更正文\n"}, {int64(len(all) + 1), text.Text}, {1024, "abc"}, {-1, ""},
	} {
		if _, err = next.FollowTail("/events.log", bad.size, bad.anchor); err == nil {
			t.Fatal("followed rewritten log or invalid previous page")
		}
	}
}

func TestMobileWrites(t *testing.T) {
	h := host(t)
	open := func() *Link { return connected(t, h, "editor") }
	lookup := func(dir, name string) (string, string) {
		raw, err := open().List(dir)
		if err != nil {
			t.Fatal(err)
		}
		var data struct {
			Rows []struct{ Name, Revision string }
		}
		if err = json.Unmarshal([]byte(raw), &data); err != nil {
			t.Fatal(err)
		}
		for _, r := range data.Rows {
			if r.Name == name {
				s, err := open().Preview(strings.TrimRight(dir, "/")+"/"+name, r.Revision, 0)
				if err != nil {
					t.Fatal(err)
				}
				var preview struct{ Text string }
				if json.Unmarshal([]byte(s), &preview) != nil {
					t.Fatal("bad preview")
				}
				return r.Revision, preview.Text
			}
		}
		return "", ""
	}
	for _, unsafe := range []string{"", "..", "/test", "x/../y", "x\\y", "a\n", " x", "x\u202e"} {
		if _, err := childPath("/", unsafe); err == nil {
			t.Fatalf("unsafe child %q", unsafe)
		}
	}
	if err := open().CreateDirectory("/", "config"); err != nil {
		t.Fatal(err)
	}
	if err := open().CreateDirectory("/", "config"); err == nil {
		t.Fatal("mkdir replaced existing")
	}
	l := open()
	data := "测试\nhello"
	if err := l.UploadStart("/config", "sample", token1, int64(len(data))); err != nil {
		t.Fatal(err)
	}
	for _, part := range []string{"测试\n", "hello"} {
		if err := l.UploadWrite([]byte(part)); err != nil {
			t.Fatal(err)
		}
	}
	hash, err := l.UploadFinish()
	if err != nil || hash != fmt.Sprintf("%x", sha256.Sum256([]byte(data))) {
		t.Fatal(hash, err)
	}
	if err := open().UploadStart("/config", "sample", token1, 0); err == nil {
		t.Fatal("upload allowed overwrite")
	}
	rev, text := lookup("/config", "sample")
	if rev == "" || text != data {
		t.Fatal("missing upload", rev, text)
	}
	if err := open().RenameEntry("/config", "sample", "stale", "a.txt"); err == nil {
		t.Fatal("renamed stale")
	}
	if err := open().RenameEntry("/config", "sample", rev, "a.txt"); err != nil {
		t.Fatal(err)
	}
	rev, text = lookup("/config", "a.txt")
	if _, err = open().SaveText("/config", "a.txt", rev, "测试\nHELLO", "new", token2); err == nil {
		t.Fatal("same size conflict missed")
	}
	backup, err := open().SaveText("/config", "a.txt", rev, text, "new", token2)
	if err != nil {
		t.Fatal(err)
	}
	if _, s := lookup("/config", strings.TrimPrefix(backup, "/config/")); s != data {
		t.Fatal("backup wrong")
	}
	if _, s := lookup("/config", "a.txt"); s != "new" {
		t.Fatal("new content missing")
	}
	if small, err := open().ReadApprovedFile("/config/a.txt"); err != nil || small != "new" {
		t.Fatal("approved small file", err)
	}
	rev, text = lookup("/config", "a.txt")
	large := strings.Repeat("文", maxEditable/3) + "x"
	if _, err := open().SaveText("/config", "a.txt", rev, text, large, token1); err != nil {
		t.Fatal("256 KiB save", err)
	}
	rev, part := lookup("/config", "a.txt")
	if len(part) >= len(large) {
		t.Fatal("log page no longer bounded")
	}
	if _, err := open().ReadApprovedFile("/config/a.txt"); err == nil {
		t.Fatal("editor cap applied to AI")
	}
	if body, err := open().EditableText("/config/a.txt", rev); err != nil || body != large {
		t.Fatal("whole file read", err)
	}
	if _, err := open().SaveText("/config", "a.txt", rev, large, large+"x", token3); err == nil {
		t.Fatal("accepted oversized save")
	}
	if _, err := open().SaveText("/config", "a.txt", rev, part, "truncated", token3); err == nil {
		t.Fatal("accepted page as original")
	}
	l = open()
	if err := l.UploadStart("/config", "incomplete", token3, 42); err != nil {
		t.Fatal(err)
	}
	if _, err = l.UploadFinish(); err == nil {
		t.Fatal("truncated upload published")
	}
	if rev, _ := lookup("/config", "incomplete"); rev != "" {
		t.Fatal("partial file visible under final name")
	}
}
