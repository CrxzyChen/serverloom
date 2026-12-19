// Package serviceview is the closed, read-only status contract used by the
// mobile SSH client and the loopback fixture. Electron ships the same commands.
package serviceview

import (
	_ "embed"
	"encoding/json"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

//go:embed commands.json
var definitions []byte

var commands map[string]string

func init() {
	if err := json.Unmarshal(definitions, &commands); err != nil || len(commands) != 2 || commands["docker"] == "" || commands["systemd"] == "" {
		panic("invalid service status commands")
	}
}

func Docker() string  { return commands["docker"] }
func Systemd() string { return commands["systemd"] }

const MaxItems = 512

type Source struct {
	State   string `json:"state"`
	Items   []Item `json:"items"`
	Partial bool   `json:"partial,omitempty"`
	Skew    bool   `json:"skew,omitempty"`
}

type Item struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	State     string `json:"state"`
	Health    string `json:"health,omitempty"`
	Exit      *int   `json:"exit,omitempty"`
	Age       string `json:"age,omitempty"`
	Load      string `json:"load,omitempty"`
	Sub       string `json:"sub,omitempty"`
	Result    string `json:"result,omitempty"`
	Restarts  *int   `json:"restarts,omitempty"`
	ChangedAt int64  `json:"changedAt,omitempty"`
}

var (
	dockerID    = regexp.MustCompile("^[a-f0-9]{64}$")
	dockerName  = regexp.MustCompile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,254}$")
	dockerState = regexp.MustCompile("^(created|restarting|running|removing|paused|exited|dead)$")
	exitPattern = regexp.MustCompile("^(?:Exited|Restarting) \\(([0-9]{1,3})\\)")
	duration    = regexp.MustCompile("(?i)^(?:Up|Exited \\([0-9]{1,3}\\)|Restarting \\([0-9]{1,3}\\)) (?:about )?(an?|[0-9]{1,6}) (second|minute|hour|day|week|month|year)s?\\b")
	unit        = regexp.MustCompile("^[a-zA-Z0-9_@:.\\\\-]{1,247}\\.service$")
	token       = regexp.MustCompile("^[a-z][a-z0-9-]{0,35}$")
	count       = regexp.MustCompile("^[0-9]{1,9}$")
	clock       = regexp.MustCompile("^NT6 ([0-9]{1,12})$")
	denied      = regexp.MustCompile("(?i)permission denied|access denied|operation not permitted|interactive authentication required|accessdenied")
	unavailable = regexp.MustCompile("(?i)cannot connect|connection refused|failed to connect to bus|not been booted with systemd|no such file or directory|error during connect|failed to get d-bus connection|host is down")
	unsupported = regexp.MustCompile("(?i)unknown (?:shorthand )?(?:option|flag|command)|unrecognized option|invalid option|template parsing|can't evaluate field|is not a docker command|client version .* is too (?:new|old)")
)

func container(line string) Item {
	p := strings.Split(line, "|")
	if len(p) != 4 || !dockerID.MatchString(p[0]) || !dockerName.MatchString(p[1]) || !dockerState.MatchString(p[2]) {
		return Item{}
	}
	v := Item{ID: p[0], Name: p[1], State: p[2]}
	switch {
	case strings.HasSuffix(p[3], "(unhealthy)"):
		v.Health = "unhealthy"
	case strings.HasSuffix(p[3], "(healthy)"):
		v.Health = "healthy"
	case strings.HasSuffix(p[3], "(health: starting)"):
		v.Health = "starting"
	}
	if match := exitPattern.FindStringSubmatch(p[3]); match != nil {
		n, _ := strconv.Atoi(match[1])
		if n <= 255 {
			v.Exit = &n
		}
	}
	// Status is free text. Keep only the bounded age, never the original.
	if m := duration.FindStringSubmatch(p[3]); m != nil {
		n, err := strconv.Atoi(m[1])
		if err != nil {
			n = 1
		}
		v.Age = strconv.Itoa(n) + map[string]string{"second": "秒", "minute": "分钟", "hour": "小时", "day": "天", "week": "周", "month": "个月", "year": "年"}[strings.ToLower(m[2])]
	}
	return v
}

func service(block string, remote int64) Item {
	props := map[string]string{}
	for _, line := range strings.Split(block, "\n") {
		key, value, ok := strings.Cut(line, "=")
		if _, dup := props[key]; !ok || dup || len(key) > 32 || len(value) > 255 {
			return Item{}
		}
		switch key {
		case "Id", "LoadState", "ActiveState", "SubState", "Result", "NRestarts", "StateChangeTimestamp":
			props[key] = value
		default:
			return Item{}
		}
	}
	v := Item{ID: props["Id"], Name: props["Id"], Load: props["LoadState"], State: props["ActiveState"], Sub: props["SubState"], Result: props["Result"]}
	if !unit.MatchString(v.ID) || !token.MatchString(v.Load) || !token.MatchString(v.State) || !token.MatchString(v.Sub) || v.Result != "" && !token.MatchString(v.Result) {
		return Item{}
	}
	if count.MatchString(props["NRestarts"]) {
		n, _ := strconv.Atoi(props["NRestarts"])
		v.Restarts = &n
	}
	const layout = "Mon 2006-01-02 15:04:05 UTC"
	stamp := props["StateChangeTimestamp"]
	for _, zone := range []string{" GMT", " +0000"} {
		if strings.HasSuffix(stamp, zone) {
			stamp = strings.TrimSuffix(stamp, zone) + " UTC"
			break
		}
	}
	t, err := time.ParseInLocation(layout, stamp, time.UTC)
	if err == nil && t.Unix() > 0 && t.Unix() <= remote+5 {
		v.ChangedAt = t.Unix()
	}
	return v
}

func Parse(isDocker bool, code int, out, stderr string, now int64) Source {
	if len(out) > 256<<10 || len(stderr) > 4096 {
		return Source{State: "oversize"}
	}
	if code != 0 {
		state := "failed"
		switch {
		case code == 127:
			state = "absent"
		case code == 126 || denied.MatchString(stderr):
			state = "denied"
		case unavailable.MatchString(stderr):
			state = "unavailable"
		case unsupported.MatchString(stderr):
			state = "unsupported"
		}
		return Source{State: state}
	}
	if !utf8.ValidString(out) || strings.ContainsRune(out, utf8.RuneError) {
		return Source{State: "invalid"}
	}
	header, body, ok := strings.Cut(strings.ReplaceAll(out, "\r\n", "\n"), "\n")
	match := clock.FindStringSubmatch(header)
	if !ok || match == nil {
		return Source{State: "invalid"}
	}
	remote, _ := strconv.ParseInt(match[1], 10, 64)
	source := Source{State: "ok", Items: []Item{}, Skew: remote > now+120 || remote < now-120, Partial: strings.TrimSpace(stderr) != ""}
	sep := "\n\n"
	if isDocker {
		sep = "\n"
	}
	keys := map[string]bool{}
	for _, block := range strings.Split(strings.Trim(body, "\n"), sep) {
		block = strings.Trim(block, "\n")
		if block == "" {
			continue
		}
		if len(source.Items) >= MaxItems {
			source.Partial = true
			break
		}
		var row Item
		if isDocker {
			row = container(block)
		} else {
			row = service(block, remote)
		}
		if row.ID == "" || keys[row.ID] {
			source.Partial = true
			continue
		}
		keys[row.ID] = true
		source.Items = append(source.Items, row)
	}
	if len(source.Items) == 0 && source.Partial {
		source.State = "invalid"
	}
	return source
}
