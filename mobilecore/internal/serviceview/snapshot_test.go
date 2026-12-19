package serviceview

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"testing"
)

func TestCompatibilityFixtures(t *testing.T) {
	data, err := os.ReadFile("testdata/compat.json")
	if err != nil {
		t.Fatal(err)
	}
	var cases []struct {
		Kind, Stdout, Stderr, State, Health string
		Code, Count                         int
		ChangedAt                           int64
		Partial                             bool
	}
	if err := json.Unmarshal(data, &cases); err != nil || len(cases) == 0 {
		t.Fatal("missing cases", err)
	}
	for i, tc := range cases {
		s := Parse(tc.Kind == "docker", tc.Code, tc.Stdout, tc.Stderr, 1797688500)
		if s.State != tc.State || s.Partial != tc.Partial || len(s.Items) != tc.Count ||
			(tc.Count > 0 && (s.Items[0].ChangedAt != tc.ChangedAt || s.Items[0].Health != tc.Health)) {
			t.Fatal(i, s)
		}
	}
}

func TestRestrictedSnapshot(t *testing.T) {
	const now = 1797688500
	const header = "NT6 1797688500\n"
	for _, cmd := range []string{Docker(), Systemd()} {
		for _, bad := range []string{"sudo", "journalctl", "inspect ", " restart ", " logs ", "$1", "{{.Command}}", "{{.Labels}}"} {
			if strings.Contains(cmd, bad) {
				t.Fatal(bad)
			}
		}
	}
	if !strings.Contains(Docker(), "--host=unix:///var/run/docker.sock") || !strings.Contains(Systemd(), "--system") {
		t.Fatal("outside local system")
	}
	for _, tc := range []struct {
		code       int
		err, state string
	}{
		{126, "", "denied"}, {127, "", "absent"}, {1, "Permission denied: private", "denied"},
		{1, "Cannot connect to the Docker daemon", "unavailable"}, {1, "unknown flag", "unsupported"}, {1, "other", "failed"},
	} {
		if got := Parse(true, tc.code, header, tc.err, now); got.State != tc.state || len(got.Items) > 0 {
			t.Fatal(tc, got)
		}
	}
	if got := Parse(true, 0, header, "", now); got.State != "ok" || got.Partial || got.Skew || len(got.Items) != 0 {
		t.Fatal(got)
	}
	data := strings.Builder{}
	data.WriteString(header)
	for i := 0; i < 520; i++ {
		fmt.Fprintf(&data, "%064x|web-%d|running|Up About an hour (health: starting)\n", i, i)
	}
	list := Parse(true, 0, data.String(), "", now)
	if len(list.Items) != 512 || !list.Partial || list.Items[0].Health != "starting" || list.Items[0].Age != "1小时" {
		t.Fatal("bounds")
	}
	line := fmt.Sprintf("%064x|job|exited|Exited (0) 3 seconds ago\n", 5)
	fresh := Parse(true, 0, header+strings.Replace(line, "3 seconds", "0 seconds", 1), "", now)
	if len(fresh.Items) != 1 || fresh.Items[0].Age != "0秒" {
		t.Fatal(fresh)
	}
	got := Parse(true, 0, header+line+line+"broken\n", "", now)
	if !got.Partial || len(got.Items) != 1 || got.Items[0].Exit == nil || *got.Items[0].Exit != 0 {
		t.Fatal(got)
	}
	for _, data := range []string{"", "NT6 1", "bad\n", "NT6 2\nbad\n", header + strings.Replace(line, "job", "bad\u202e", 1)} {
		if got := Parse(true, 0, data, "", now); got.State != "invalid" {
			t.Fatal("malformed", got)
		}
	}
	const row = "Id=example@dev\\x2ds.service\nLoadState=loaded\nActiveState=active\nSubState=exited\nResult=success\n"
	got = Parse(false, 0, header+row, "", now+300)
	if got.State != "ok" || !got.Skew || got.Items[0].Restarts != nil || got.Items[0].ChangedAt != 0 {
		t.Fatal(got)
	}
	for _, bad := range []string{"Id=shadow.service", "Environment=foo", "Result=private value"} {
		if got := Parse(false, 0, header+row+bad+"\n", "", now); got.State != "invalid" {
			t.Fatal(got)
		}
	}
}
