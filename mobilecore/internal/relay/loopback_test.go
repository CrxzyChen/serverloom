package relay

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
)

// An opt-in, loopback-only TLS mailbox for the Android test APK. The client
// pins this test certificate only inside its instrumentation process.
func TestLocalInbox(t *testing.T) {
	dir := os.Getenv("LOOM_QA_CERT_DIR")
	if dir == "" {
		t.Skip("requires a dedicated emulator")
	}
	if !filepath.IsAbs(dir) || filepath.Base(dir) != "assets" || filepath.Base(filepath.Dir(dir)) != "androidTest" {
		t.Fatal("expected androidTest assets")
	}
	const base = "https://127.0.0.1:34228"
	ln, err := net.Listen("tcp4", "127.0.0.1:34228")
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	srv := &httptest.Server{Listener: ln, Config: &http.Server{Handler: mux, ReadTimeout: 10 * time.Second, WriteTimeout: 15 * time.Second}}
	var mu sync.Mutex
	var topic string
	var bodies []string
	done := make(chan struct{}, 1)
	mux.HandleFunc("/done", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "POST" {
			w.WriteHeader(405)
			return
		}
		select {
		case done <- struct{}{}:
		default:
		}
	})
	mux.HandleFunc("/pair", func(w http.ResponseWriter, r *http.Request) {
		raw, _ := io.ReadAll(io.LimitReader(r.Body, 192<<10))
		now := time.Now().Unix()
		p, e := relaywire.OpenTicket(raw, "QA-only mobile notification", now)
		if e != nil || p.Base != base || len(p.Hosts) != 1 || p.Push.URL != "" || p.Token != "local-test" || p.Hosts[0].Digest != p.Digest("127.0.0.1", 34227, "demo") {
			w.WriteHeader(400)
			return
		}
		l := ledger(server{ID: "test-1", Host: "127.0.0.1", Port: 34227, User: "demo", AuthType: "sshAgent", ConfigStatus: "configured"}, now)
		var s State
		if s.pair(l, p, now, trusted) != nil {
			w.WriteHeader(422)
			return
		}
		mu.Lock()
		topic, bodies = p.Topic, nil
		mu.Unlock()
		event(&l, now-20, "alert")
		s.update(l, now, true, trusted)
		if s.Deliver(r.Context(), srv.Client(), now) != nil {
			w.WriteHeader(500)
			return
		}
		event(&l, now-1, "recovery")
		l.InspectionWatch.Events[0].Since = now - 20
		s.update(l, now, true, trusted)
		if s.Deliver(r.Context(), srv.Client(), now) != nil {
			w.WriteHeader(500)
			return
		}
		fmt.Fprint(w, p.Fingerprint())
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		if topic == "" || r.Header.Get("Authorization") != "Bearer local-test" {
			w.WriteHeader(403)
			return
		}
		if r.Method == "POST" && r.URL.Path == "/"+topic {
			b, _ := io.ReadAll(io.LimitReader(r.Body, 4096))
			if len(bodies) < 2 {
				bodies = append(bodies, string(b))
			}
			w.WriteHeader(200)
			return
		}
		if r.Method != "GET" || r.URL.Path != "/"+topic+"/json" || r.URL.Query().Get("poll") != "1" {
			w.WriteHeader(404)
			return
		}
		w.Header().Set("Content-Type", "application/x-ndjson")
		enc := json.NewEncoder(w)
		if len(bodies) == 2 {
			for _, b := range []string{bodies[1], "SL1.invalid", bodies[0], bodies[1]} {
				_ = enc.Encode(map[string]string{"topic": topic, "event": "message", "message": b})
			}
		}
	})
	srv.StartTLS()
	defer srv.Close()
	if err = os.WriteFile(filepath.Join(dir, "isolated-test.cer"), srv.Certificate().Raw, 0600); err != nil {
		t.Fatal(err)
	}
	fmt.Println("Loopback TLS alert fixture ready")
	select {
	case <-done:
	case <-time.After(2 * time.Hour):
	}
}
