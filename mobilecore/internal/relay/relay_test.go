package relay

import (
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
	"golang.org/x/crypto/ssh"
	"golang.org/x/crypto/ssh/knownhosts"
)

const testID = "10101010-1234-4567-8901-101010101010"
const testRevision = "20202020-1234-4567-8901-202020202020"

func fixturePair(t *testing.T, base string) (relaywire.Pair, Ledger) {
	t.Helper()
	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	key, _ := ssh.NewPublicKey(pub)
	p := relaywire.Create(base, "", relaywire.Distributor{})
	s := server{ID: "demo", Host: "demo.example.invalid", Port: 2222, User: "tester", AuthType: "sshAgent", ConfigStatus: "configured", AuthorizationID: "auth"}
	p.Hosts = []relaywire.Binding{{ID: testID, Revision: testRevision, Digest: p.Digest(s.Host, s.Port, s.User), Pins: []string{ssh.FingerprintSHA256(key)}}}
	return p, ledger(s, p.Created)
}
func ledger(s server, created int64) Ledger {
	var l Ledger
	l.Servers = []server{s}
	l.InspectionWatch.Plans = []plan{{ID: "plan", Enabled: true, Desktop: true, LastAt: created - 2, NextAt: created + 60,
		Targets: []target{{ID: s.ID, ConnectionVersion: s.version(), Rules: map[string]incident{}}}}}
	return l
}
func event(l *Ledger, now int64, kind string) {
	s := l.Servers[0]
	high, low, value := 90.0, 85.0, 94.25
	since := now
	if kind == "recovery" {
		value = 80
		since = now - 120
	}
	w := &l.InspectionWatch
	w.Sequence++
	r := record{Seq: w.Sequence, ServerID: s.ID, ConnectionVersion: s.version(), AuthorizationID: s.AuthorizationID, PlanID: "plan", Kind: kind, Rule: "disk",
		At: now, Since: since, Source: "/var", Value: &value, High: &high, Clear: &low}
	w.Events = append([]record{r}, w.Events...)
}
func trusted(server, []string) bool { return true }
func selected(t *testing.T, p relaywire.Pair, l Ledger) State {
	t.Helper()
	var s State
	if err := s.pair(l, p, p.Created, trusted); err != nil {
		t.Fatal(err)
	}
	return s
}

func TestConnectionMatchesDesktop(t *testing.T) {
	s := server{ID: "abc", Host: "::1", Port: 2222, User: "tester", AuthType: "privateKey", PrivateKeyPath: "alpha & beta\\连接", KnownHostsPath: "local"}
	script := "const s=" + string(mustJSON(s)) + "; console.log(require('../../../electron/store.cjs').connectionVersion({id:s.ID,host:s.Host,port:s.Port,user:s.User,authType:s.AuthType,privateKeyPath:s.PrivateKeyPath,knownHostsPath:s.KnownHostsPath}))"
	out, err := exec.Command("node", "-e", script).Output()
	if err != nil || strings.TrimSpace(string(out)) != s.version() {
		t.Fatalf("connectionVersion divergence: %v", err)
	}
}

func TestDesktopObservationSequence(t *testing.T) {
	p, _ := fixturePair(t, "https://message.example.invalid")
	command := exec.Command("node", "testdata/observations.cjs", strconv.FormatInt(p.Created, 10))
	var timeline []Ledger
	raw, err := command.Output()
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(raw, &timeline); err != nil {
		t.Fatal(err)
	}
	wantOpen := []int{0, 0, 0, 5, 5, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0}
	// The maintenance window also suppresses any older, undelivered alerts.
	wantPending := []int{0, 0, 0, 5, 5, 10, 10, 10, 11, 11, 12, 0, 0, 0, 0}
	if len(timeline) != len(wantOpen) {
		t.Fatal("unexpected number of observations")
	}
	s := selected(t, p, timeline[0])
	var beforeMaintenance []queued
	for i, l := range timeline {
		now := max(p.Created, l.InspectionWatch.Plans[0].LastAt)
		s.update(l, now, true, trusted)
		// Re-reading the same ledger cannot change the delivery count.
		s.update(l, now, true, trusted)
		if s.Pending() != wantPending[i] || s.Open != wantOpen[i] || s.Source != "online" || s.Gap != 0 {
			t.Fatalf("round %d: pending=%d open=%d source=%s gap=%d", i, s.Pending(), s.Open, s.Source, s.Gap)
		}
		if i == 10 {
			beforeMaintenance = append(beforeMaintenance, s.Poll.Pending...)
		}
	}
	observed := map[string]int64{}
	for _, q := range beforeMaintenance {
		e := q.Event
		if e.Kind == "alert" {
			observed[e.Rule] = e.Since
		} else if observed[e.Rule] != e.Since {
			t.Fatalf("recovery lost its original trigger for %s", e.Rule)
		}
		if e.Rule != "query" {
			if e.High == nil || *e.High != 90 || e.Clear == nil || *e.Clear != 85 || e.Value == nil ||
				(e.Kind == "alert" && *e.Value != 94) || (e.Kind == "recovery" && *e.Value != 81) {
				t.Fatal("resource measurement or thresholds changed")
			}
		}
	}
	if len(observed) != 6 {
		t.Fatal("expected five resources and a failed query")
	}
}
func mustJSON(v any) []byte {
	b, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return b
}

func TestOpenSSHPins(t *testing.T) {
	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	k, _ := ssh.NewPublicKey(pub)
	path := filepath.Join(t.TempDir(), "public-hosts")
	name := "[demo.example.invalid]:2222"
	line := knownhosts.Line([]string{knownhosts.HashHostname(name)}, k) + "\n"
	for _, revoke := range []bool{false, true} {
		content := line
		if revoke {
			content += "@revoked " + knownhosts.Line([]string{name}, k) + "\n"
		}
		if os.WriteFile(path, []byte(content), 0600) != nil {
			t.Fatal("test file")
		}
		db, err := knownhosts.New(path)
		if err != nil {
			t.Fatal(err)
		}
		if accepts(db, "demo.example.invalid:2222", []string{ssh.FingerprintSHA256(k)}, true) == revoke {
			t.Fatal("revocation mismatch")
		}
		if accepts(db, "demo.example.invalid:2222", []string{"different"}, true) || accepts(db, "demo.example.invalid:22", []string{ssh.FingerprintSHA256(k)}, true) {
			t.Fatal("untrusted match")
		}
	}
}

func TestPairExpiryTamperRevocation(t *testing.T) {
	p, l := fixturePair(t, "https://message.example.invalid")
	pass := "自测 / temporary pairing"
	raw, err := p.Ticket(pass)
	if err != nil {
		t.Fatal(err)
	}
	for _, secret := range []string{p.Key, p.Topic, p.Base, l.Servers[0].Host} {
		if bytes.Contains(raw, []byte(secret)) {
			t.Fatal("plaintext leakage")
		}
	}
	got, err := relaywire.OpenTicket(raw, pass, p.Created+899)
	if err != nil || got.Fingerprint() != p.Fingerprint() {
		t.Fatal("roundtrip")
	}
	if _, err = relaywire.OpenTicket(raw, pass, p.Created+901); err == nil {
		t.Fatal("expired accepted")
	}
	raw[40] ^= 1
	if _, err = relaywire.OpenTicket(raw, pass, p.Created); err == nil {
		t.Fatal("tampered accepted")
	}
	s := selected(t, p, l)
	s.Forget()
	if s.Active() || s.pair(l, p, p.Created, trusted) == nil || s.Private != "" || s.Pending() != 0 {
		t.Fatal("re-use after revocation")
	}
	l.Servers = append(l.Servers, l.Servers[0])
	if len(l.bind(p, trusted)) != 0 {
		t.Fatal("ambiguous server")
	}
}

func TestScopeAndReplay(t *testing.T) {
	p, l := fixturePair(t, "https://message.example.invalid")
	at := p.Created
	event(&l, at, "alert")
	s := selected(t, p, l)
	s.update(l, at, true, trusted)
	if s.Source != "online" || s.Pending() != 0 {
		t.Fatal("pre-pair replay")
	}
	for i := 0; i < 5; i++ {
		event(&l, at, "alert")
		r := &l.InspectionWatch.Events[0]
		switch i {
		case 0:
			r.Silenced = "maintenance"
		case 1:
			r.AuthorizationID = "changed"
		case 2:
			r.Rule = "custom"
		case 3:
			r.Source = "/var\nunsafe"
		}
	}
	s.update(l, at, true, trusted)
	s.update(l, at, true, trusted)
	if s.Pending() != 1 || s.Poll.Pending[0].Event.Seq != 6 {
		t.Fatal("duplicate or filtered events")
	}
	l.Servers[0].AuthorizationID = "after-edit"
	s.update(l, at, true, trusted)
	if s.Source != "changed" || s.Pending() != 0 {
		t.Fatal("stale authorization")
	}
	l.Servers[0].AuthorizationID = "auth"
	l.InspectionWatch.Plans[0].Desktop = false
	event(&l, at, "alert")
	s.update(l, at, true, trusted)
	if s.Source != "idle" || s.Pending() != 0 {
		t.Fatal("notifications disabled")
	}
	l.InspectionWatch.Plans[0].Desktop = true
	l.Scheduler.Paused = true
	s.update(l, at, true, trusted)
	if s.Source != "paused" || s.Pending() != 0 {
		t.Fatal("paused")
	}
	l.Scheduler.Paused = false
	s.update(l, at, false, trusted)
	if s.Source != "offline" {
		t.Fatal("offline")
	}
	s.update(l, at+185, true, trusted)
	if s.Source != "stale" {
		t.Fatal("late plan")
	}
	pl := &l.InspectionWatch.Plans[0]
	pl.IntervalMinutes = 1
	pl.ScheduledSince = at
	pl.LastAt, pl.NextAt = at+180, at+240
	s.update(l, at+185, true, trusted)
	if s.Source != "stale" {
		t.Fatal("manual check concealed a missed automatic check")
	}
	pl.LastScheduledAt = at + 180
	s.update(l, at+185, true, trusted)
	if s.Source != "online" {
		t.Fatal("automatic checks did not recover", s.Source)
	}
	epoch := s.Epoch
	l.InspectionWatch.Sequence = 0
	l.InspectionWatch.Events = nil
	s.update(l, at+186, true, trusted)
	if s.Epoch == epoch || s.Gap == 0 {
		t.Fatal("restore without new epoch")
	}
	l.InspectionWatch.Sequence = 222
	event(&l, at+190, "alert")
	s.update(l, at+191, true, trusted)
	if s.Pending() != 1 || s.Gap != at+191 {
		t.Fatal("expired cursor")
	}
}
func TestEncryptedDeliveryRetryAndReplay(t *testing.T) {
	var calls atomic.Int32
	bodies := make(chan string, 10)
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		raw, _ := io.ReadAll(r.Body)
		if r.Header.Get("Authorization") != "Bearer test-only" || !bytes.HasPrefix(raw, []byte("SL1.")) || !strings.HasPrefix(r.URL.Path, "/sl_") || r.Method != "POST" {
			t.Error("invalid request")
		}
		bodies <- string(raw)
		if calls.Add(1) == 1 {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()
	p, l := fixturePair(t, srv.URL)
	p.Token = "test-only"
	s := selected(t, p, l)
	event(&l, p.Created, "alert")
	event(&l, p.Created+120, "recovery")
	now := p.Created + 121
	s.update(l, now, true, trusted)
	if s.Deliver(context.Background(), srv.Client(), now) == nil || s.Pending() != 2 {
		t.Fatal("missing retry")
	}
	var restored State
	if json.Unmarshal(mustJSON(s), &restored) != nil {
		t.Fatal("restore")
	}
	for _, at := range []int64{now + 2, now + 16, now + 17} {
		if err := restored.Deliver(context.Background(), srv.Client(), at); err != nil {
			t.Fatal(err)
		}
	}
	if calls.Load() != 2 || restored.Pending() != 0 {
		t.Fatal("retry count")
	}
	first, second := <-bodies, <-bodies
	if first == second || strings.Contains(second, "/var") || strings.Contains(second, l.Servers[0].Host) {
		t.Fatal("no fresh encryption")
	}
	m, err := p.Decrypt(second, now+20)
	if err != nil || len(m.Events) != 2 || m.Events[1].Kind != "recovery" || m.Events[0].Since != m.Events[1].Since {
		t.Fatalf("delivery %v", err)
	}
	if bytes.Contains(mustJSON(m), []byte(l.Servers[0].Host)) {
		t.Fatal("unexpected identifier")
	}
	p.Hosts[0].Revision = testID
	if _, err = p.Decrypt(second, now+20); err == nil {
		t.Fatal("unbound revision")
	}
}

func TestWebPushAndNoRedirect(t *testing.T) {
	var deliveries atomic.Int32
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/push" {
			b, _ := io.ReadAll(r.Body)
			if r.Header.Get("Content-Encoding") != "aes128gcm" || !strings.HasPrefix(r.Header.Get("Authorization"), "vapid ") || bytes.Contains(b, []byte("SL1.")) {
				t.Error("missing web push encryption")
			}
			deliveries.Add(1)
			w.WriteHeader(http.StatusCreated)
		} else if r.URL.Path == "/wrong" {
			t.Error("redirect followed")
		} else {
			http.Redirect(w, r, "/wrong", 307)
		}
	}))
	defer srv.Close()
	p, l := fixturePair(t, srv.URL)
	key, _ := ecdh.P256().GenerateKey(rand.Reader)
	encode := base64.RawURLEncoding.EncodeToString
	p.Push = relaywire.Distributor{URL: srv.URL + "/push", Public: encode(key.PublicKey().Bytes()), Auth: encode(make([]byte, 16))}
	s := selected(t, p, l)
	event(&l, p.Created, "alert")
	s.update(l, p.Created, true, trusted)
	client := HTTPClient()
	client.Transport = srv.Client().Transport
	if s.Deliver(context.Background(), client, p.Created) == nil || deliveries.Load() != 1 || len(s.Poll.Pending) != 1 || len(s.Push.Pending) != 0 {
		t.Fatal("independent channel state")
	}
	if s.Push.State != "online" {
		t.Fatal("heartbeat")
	}
}
