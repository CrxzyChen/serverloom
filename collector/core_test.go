package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestBudgetFullRollsBackWholeSample(t *testing.T) {
	s := storeTest(t)
	if e := s.limit(128 * 1024); e != nil {
		t.Fatal(e)
	}
	metrics := []Metric{}
	for i := 0; i < 2000; i++ {
		metrics = append(metrics, Metric{Name: "network.rx_bytes", Entity: fmt.Sprintf("eth%d", i), Identity: "1", Counter: number(1)})
	}
	if e := s.save(time.Now().Unix(), 1, "boot", 5, metrics); e == nil {
		t.Fatal("database exceeded page budget")
	}
	var n int
	s.DB.QueryRow("SELECT COUNT(*) FROM baseline").Scan(&n)
	if n != 0 {
		t.Fatal("partial baseline after full transaction")
	}
}
func TestCounterPrecisionClockAndRetention(t *testing.T) {
	s := storeTest(t)
	at := time.Now().Unix() / 5 * 5
	v := uint64(1) << 60
	m := Metric{Name: "network.rx_bytes", Unit: "bytes", Entity: "eth0", Identity: "1", Counter: number(v)}
	s.save(at, 100, "boot", 5, []Metric{m})
	m.Counter = number(v + 50)
	s.save(at+5, 105, "boot", 5, []Metric{m})
	p := historyTest(t, s, at)
	if *p[1].Value != 10 {
		t.Fatal("large counter lost precision")
	}
	m.Counter = number(v + 100)
	s.save(at+30, 110, "boot", 5, []Metric{m})
	p = historyTest(t, s, at)
	if p[2].Value != nil {
		t.Fatal("clock jump became valid interval")
	}
	if e := s.maintain(at+3*86400, 1024*1048576); e != nil {
		t.Fatal(e)
	}
	var raw, minute int
	s.DB.QueryRow("SELECT COUNT(*) FROM points WHERE resolution=5").Scan(&raw)
	s.DB.QueryRow("SELECT COUNT(*) FROM points WHERE resolution=60").Scan(&minute)
	if raw != 0 || minute == 0 {
		t.Fatalf("retention discarded wrong tier: %d %d", raw, minute)
	}
}

func number(v uint64) *uint64 { return &v }
func storeTest(t *testing.T) *Storage {
	t.Helper()
	s, e := openStorage(filepath.Join(t.TempDir(), "metrics.sqlite"))
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { s.DB.Close() })
	return s
}
func historyTest(t *testing.T, s *Storage, at int64) []Point {
	t.Helper()
	v, e := s.history(Query{From: at - 5, To: at + 100, Metric: "network.rx_bytes", Entity: "eth0", MaxPoints: 100})
	if e != nil {
		t.Fatal(e)
	}
	return v.(map[string]any)["points"].([]Point)
}
func TestCounterRestartAndReset(t *testing.T) {
	s := storeTest(t)
	at := time.Now().Unix() / 5 * 5
	for i, v := range []uint64{100, 150, 3, 23} {
		e := s.save(at+int64(i*5), float64(100+i*5), "boot", 5, []Metric{{Name: "network.rx_bytes", Unit: "bytes", Entity: "eth0", Identity: "1", Counter: number(v)}})
		if e != nil {
			t.Fatal(e)
		}
	}
	p := historyTest(t, s, at)
	if len(p) != 4 || p[0].Value != nil || *p[1].Value != 10 || p[2].Value != nil || *p[3].Value != 4 {
		t.Fatalf("bad reset handling: %+v", p)
	}
	if e := s.save(at+20, 1, "newboot", 5, []Metric{{Name: "network.rx_bytes", Entity: "eth0", Identity: "1", Counter: number(1000)}}); e != nil {
		t.Fatal(e)
	}
	p = historyTest(t, s, at)
	if p[4].Value != nil {
		t.Fatal("reboot became spike")
	}
}
func TestPersistentBaselineAndGap(t *testing.T) {
	s := storeTest(t)
	at := time.Now().Unix() / 5 * 5
	m := Metric{Name: "network.rx_bytes", Entity: "eth0", Identity: "1", Counter: number(100)}
	s.save(at, 5, "boot", 5, []Metric{m})
	s.DB.Close()
	var e error
	s, e = openStorage(s.Path)
	if e != nil {
		t.Fatal(e)
	}
	defer s.DB.Close()
	m.Counter = number(150)
	if e = s.save(at+5, 10, "boot", 5, []Metric{m}); e != nil {
		t.Fatal(e)
	}
	p := historyTest(t, s, at)
	if *p[1].Value != 10 {
		t.Fatal("baseline lost")
	}
	m.Counter = number(10000)
	s.save(at+60, 65, "boot", 5, []Metric{m})
	p = historyTest(t, s, at)
	if p[2].Value != nil {
		t.Fatal("invented history across gap")
	}
}
func TestMigrationAndFutureSchema(t *testing.T) {
	path := filepath.Join(t.TempDir(), "db")
	db, _ := sql.Open("sqlite", path)
	db.Exec("PRAGMA user_version=1; CREATE TABLE metadata(key TEXT PRIMARY KEY,value TEXT); INSERT INTO metadata VALUES('example','kept')")
	db.Close()
	s, e := openStorage(path)
	if e != nil {
		t.Fatal(e)
	}
	var value string
	s.DB.QueryRow("SELECT value FROM metadata WHERE key='example'").Scan(&value)
	if value != "kept" {
		t.Fatal("migration lost metadata")
	}
	s.DB.Exec("PRAGMA user_version=99")
	s.DB.Close()
	if _, e = openStorage(path); e == nil {
		t.Fatal("accepted future schema")
	}
	files, _ := filepath.Glob(path + ".before-v2-*")
	if len(files) != 1 {
		t.Fatal("missing backup")
	}
}
func TestProtocolAndBounds(t *testing.T) {
	s := storeTest(t)
	service := Service{Store: s}
	if service.answer(Query{Protocol: 2, Op: "status"}).OK {
		t.Fatal("accepted incompatible protocol")
	}
	if service.answer(Query{Protocol: 1, Op: "exec"}).OK {
		t.Fatal("accepted arbitrary command")
	}
	if _, e := s.history(Query{From: 1, To: 2, MaxPoints: 10001}); e == nil {
		t.Fatal("unbounded request")
	}
}

type broken struct{}

func (broken) Name() string                              { return "broken" }
func (broken) Collect(context.Context) ([]Metric, error) { panic("fixture") }
func TestModuleIsolation(t *testing.T) {
	_, states := collect(context.Background(), []Module{broken{}})
	if states["broken"].Available || states["broken"].Error == "" {
		t.Fatal("panic not isolated")
	}
}
func TestConfig(t *testing.T) {
	c := defaultConfig()
	if e := c.validate(); e != nil {
		t.Fatal(e)
	}
	c.Modules = append(c.Modules, "exec")
	if c.validate() == nil {
		t.Fatal("unknown module")
	}
	b, _ := json.Marshal(defaultConfig())
	path := filepath.Join(t.TempDir(), "config")
	os.WriteFile(path, b, 0600)
	if _, e := readConfig(path); e != nil {
		t.Fatal(e)
	}
}

func TestGaugeWeightIsNotReportedAsSeconds(t *testing.T) {
	s := storeTest(t)
	at := time.Now().Unix() / 5 * 5
	if e := s.save(at, 1, "boot", 5, []Metric{{Name: "system.load1", Unit: "load", Entity: "host", Value: 3}}); e != nil {
		t.Fatal(e)
	}
	r, e := s.history(Query{From: at, To: at + 5, Metric: "system.load1", Entity: "host", MaxPoints: 100})
	if e != nil {
		t.Fatal(e)
	}
	p := r.(map[string]any)["points"].([]Point)[0]
	if p.Coverage != 0 || p.Samples != 1 || *p.Value != 3 {
		t.Fatalf("incorrect gauge semantics: %+v", p)
	}
}
