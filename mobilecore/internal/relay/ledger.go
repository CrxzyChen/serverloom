// Package relay projects the Windows desktop ledger into a small, explicit
// allowlist. The publisher never needs a private SSH key or any SSH session.
package relay

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"unicode"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
	"golang.org/x/crypto/ssh"
	"golang.org/x/crypto/ssh/knownhosts"
)

type server struct {
	ID, Host, User, AuthType, PrivateKeyPath, KnownHostsPath, ConfigStatus, AuthorizationID string
	Port                                                                                    int
}

// Match electron/store.cjs byte-for-byte, including HTML-sensitive characters.
func (s server) version() string {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	_ = enc.Encode([]any{s.ID, s.Host, s.Port, s.User, s.AuthType, s.PrivateKeyPath, s.KnownHostsPath})
	sum := sha256.Sum256(bytes.TrimSuffix(buf.Bytes(), []byte{'\n'}))
	return hex.EncodeToString(sum[:])
}

type incident struct {
	OpenSeq, Since int64
	Source         string
	Trigger        struct{ Value, High, Clear *float64 }
}
type target struct {
	ID, ConnectionVersion string
	Invalid               bool
	Rules                 map[string]incident
}
type plan struct {
	ID                                               string
	Enabled, Desktop                                 bool
	LastAt, NextAt                                   int64
	ScheduledSince, LastScheduledAt, IntervalMinutes int64
	Targets                                          []target
	Silences                                         []struct {
		ServerID, ConnectionVersion, Rule string
		Start, End                        int64
	}
}

// Legacy plans do not distinguish automatic and manual checks. For newer
// plans use the same grace period as the desktop, even after a manual run.
func (p plan) overdue(now int64) bool {
	if p.NextAt < now-120 || p.LastAt > now+60 {
		return true
	}
	at := p.LastScheduledAt
	if at == 0 {
		at = p.ScheduledSince
	}
	if at == 0 {
		return false
	}
	return at > now+5 || p.IntervalMinutes <= 0 || p.IntervalMinutes > 1440 ||
		at < now-p.IntervalMinutes*120-10
}

type record struct {
	Seq, Since, At                                                                     int64
	ServerID, PlanID, ConnectionVersion, AuthorizationID, Silenced, Rule, Kind, Source string
	Value, High, Clear                                                                 *float64
}
type Ledger struct {
	Servers         []server
	Scheduler       struct{ Paused bool }
	InspectionWatch struct {
		Sequence int64
		Events   []record
		Plans    []plan
	}
}

func ReadFile(path string, max int64) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() || info.Size() < 1 || info.Size() > max {
		return nil, errors.New("文件长度无效")
	}
	data, err := io.ReadAll(io.LimitReader(f, max+1))
	if err != nil || int64(len(data)) != info.Size() {
		return nil, errors.New("读取期间文件发生变化")
	}
	return data, nil
}
func ReadLedger(path string) (Ledger, error) {
	var l Ledger
	data, err := ReadFile(path, 128<<20)
	if err != nil {
		return l, errors.New("无法打开桌面版 servers.json，请检查 -store 路径")
	}
	defer clear(data)
	if json.Unmarshal(data, &l) != nil || l.Servers == nil || l.InspectionWatch.Sequence < 0 || len(l.InspectionWatch.Events) > 200 {
		return l, errors.New("无法识别桌面版数据，本轮停止发送")
	}
	return l, nil
}

type authorization struct{ ServerID, Version, Auth string }
type scope struct {
	host   relaywire.Binding
	owner  authorization
	plan   plan
	target target
}

func (s scope) muted(rule string, at int64) bool {
	for _, w := range s.plan.Silences {
		if w.Start <= at && at < w.End && (w.ServerID == "" || w.ServerID == s.owner.ServerID && w.ConnectionVersion == s.owner.Version) && (w.Rule == "" || w.Rule == rule) {
			return true
		}
	}
	return false
}

// Ask the OpenSSH-compatible matcher which keys this host should have.
// No DNS lookup, network probe or external command is needed.
type lookupKey struct{}

func (lookupKey) Type() string                        { return "serverloom-lookup" }
func (lookupKey) Marshal() []byte                     { return []byte("serverloom-lookup") }
func (lookupKey) Verify([]byte, *ssh.Signature) error { return errors.New("lookup only") }

func accepts(db ssh.HostKeyCallback, addr string, pins []string, required bool) bool {
	remote := &net.TCPAddr{}
	var keys *knownhosts.KeyError
	if !errors.As(db(addr, remote, lookupKey{}), &keys) {
		return false
	}
	if required && len(keys.Want) == 0 {
		return false
	}
	for _, expected := range keys.Want {
		if !slices.Contains(pins, ssh.FingerprintSHA256(expected.Key)) || db(addr, remote, expected.Key) != nil {
			return false
		}
	}
	return true
}
func verifyKnownHosts(s server, pins []string) bool {
	home, err := os.UserHomeDir()
	if err != nil {
		return false
	}
	defaults := filepath.Join(home, ".ssh", "known_hosts")
	files := []string{defaults}
	if s.KnownHostsPath != "" {
		files = append([]string{s.KnownHostsPath}, defaults)
	}
	addr := net.JoinHostPort(strings.Trim(strings.ToLower(s.Host), "[]"), strconv.Itoa(s.Port))
	var primary ssh.HostKeyCallback
	for i, file := range files {
		if !filepath.IsAbs(file) || runtime.GOOS == "windows" && len(filepath.VolumeName(file)) != 2 {
			return false
		}
		info, e := os.Stat(file)
		if i > 0 && errors.Is(e, os.ErrNotExist) {
			continue
		}
		if e != nil || !info.Mode().IsRegular() || info.Size() > 8<<20 {
			return false
		}
		db, e := knownhosts.New(file)
		if e != nil || !accepts(db, addr, pins, i == 0) {
			return false
		}
		if i == 0 {
			primary = db
			continue
		}
		// A global revocation must also override a per-connection file.
		var want *knownhosts.KeyError
		if !errors.As(primary(addr, &net.TCPAddr{}, lookupKey{}), &want) {
			return false
		}
		for _, k := range want.Want {
			var revoked *knownhosts.RevokedError
			if errors.As(db(addr, &net.TCPAddr{}, k.Key), &revoked) {
				return false
			}
		}
	}
	return true
}

type trustCheck func(server, []string) bool

func (l Ledger) bind(p relaywire.Pair, trust trustCheck) map[string]authorization {
	byDigest := map[string][]server{}
	for _, s := range l.Servers {
		d := p.Digest(s.Host, s.Port, s.User)
		byDigest[d] = append(byDigest[d], s)
	}
	bindings := map[string]authorization{}
	for _, h := range p.Hosts {
		list := byDigest[h.Digest]
		if len(list) != 1 {
			continue
		}
		s := list[0]
		if s.ID == "" || s.ConfigStatus != "configured" || !trust(s, h.Pins) {
			continue
		}
		bindings[h.ID] = authorization{s.ID, s.version(), s.AuthorizationID}
	}
	return bindings
}
func (l Ledger) active(p relaywire.Pair, fixed map[string]authorization, trust trustCheck) (map[string]scope, bool) {
	valid := l.bind(p, trust)
	out := map[string]scope{}
	for _, h := range p.Hosts {
		a, ok := fixed[h.ID]
		if !ok || valid[h.ID] != a {
			continue
		}
		for _, pl := range l.InspectionWatch.Plans {
			if !pl.Enabled || !pl.Desktop || pl.ID == "" || pl.NextAt <= 0 {
				continue
			}
			for _, t := range pl.Targets {
				if !t.Invalid && t.ID == a.ServerID && t.ConnectionVersion == a.Version {
					out[t.ID] = scope{h, a, pl, t}
				}
			}
		}
	}
	return out, len(valid) == len(p.Hosts) && !hasChanges(fixed, valid)
}
func hasChanges(fixed, valid map[string]authorization) bool {
	for k, old := range fixed {
		if valid[k] != old {
			return true
		}
	}
	return false
}

func (r record) project(s scope, now int64) (relaywire.Event, bool) {
	e := relaywire.Event{Seq: r.Seq, ID: s.host.ID, Revision: s.host.Revision, Rule: r.Rule, Kind: r.Kind, At: r.At, Since: r.Since}
	if s.owner.ServerID != r.ServerID || s.plan.ID != r.PlanID || r.ConnectionVersion != s.owner.Version || r.AuthorizationID != s.owner.Auth ||
		r.Silenced != "" || s.muted(r.Rule, r.At) || r.Seq < 1 || r.Since < 1 || r.Since > r.At || r.At > now+60 || (r.Kind != "alert" && r.Kind != "recovery") {
		return e, false
	}
	switch r.Rule {
	case "query", "storage", "system", "network", "stale":
		return e, true
	case "cpu", "memory", "disk", "rx", "tx":
		rate := r.Rule == "rx" || r.Rule == "tx"
		if r.Value == nil || r.High == nil || r.Clear == nil || *r.Value < 0 || *r.Clear < 0 || *r.High <= *r.Clear || (!rate && (*r.High > 100 || *r.Value > 100)) || rate && *r.High > 1e7 {
			return e, false
		}
		if rate || r.Rule == "disk" {
			if len(r.Source) == 0 || len(r.Source) > 512 || rate && (len(r.Source) > 64 || strings.Contains(r.Source, "/")) || !rate && !strings.HasPrefix(r.Source, "/") ||
				strings.IndexFunc(r.Source, func(c rune) bool {
					return unicode.IsControl(c) || unicode.Is(unicode.Cf, c) || c == '\u2028' || c == '\u2029'
				}) >= 0 {
				return e, false
			}
			e.Source = r.Source
		}
		e.Value, e.High, e.Clear = r.Value, r.High, r.Clear
		return e, true
	}
	return e, false
}
