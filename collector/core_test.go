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

func insertHistory(t *testing.T, s *Storage, entity string, resolution, start, n int64) {
	t.Helper()
	_, err := s.DB.Exec(`WITH RECURSIVE idx(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM idx WHERE i+1<?)
		INSERT INTO points SELECT ?,?+i*?,'network.rx_bytes',?,'bytes','counter',?,10,?,?,0 FROM idx`,
		n, resolution, start, resolution, entity, resolution*10, resolution, resolution/5)
	if err != nil {
		t.Fatal(err)
	}
}

func checkHistory(t *testing.T, s *Storage, q Query, resolution, expectedSeconds, last int64) []Point {
	t.Helper()
	r, err := s.history(q)
	if err != nil {
		t.Fatal(err)
	}
	data := r.(map[string]any)
	points := data["points"].([]Point)
	step := data["stepSeconds"].(int64)
	if data["resolutionSeconds"] != resolution || len(points) > q.MaxPoints || step%resolution != 0 {
		t.Fatalf("resolution=%v step=%d points=%d, expected resolution=%d limit=%d", data["resolutionSeconds"], step, len(points), resolution, q.MaxPoints)
	}
	var total, coverage float64
	for i, p := range points {
		if p.Time < q.From || p.Time >= q.To || (i > 0 && p.Time <= points[i-1].Time) {
			t.Fatalf("bucket outside window or out of order: %+v", p)
		}
		if p.Value == nil || *p.Value != 10 || p.Peak != 10 {
			t.Fatalf("lost counter rate or peak: %+v", p)
		}
		total += p.Total
		coverage += p.Coverage
	}
	if total != float64(expectedSeconds*10) || coverage != float64(expectedSeconds) || data["coverageSeconds"] != coverage {
		t.Fatalf("total=%v coverage=%v expected %d seconds", total, coverage, expectedSeconds)
	}
	if expectedSeconds > 0 {
		end := points[len(points)-1].Time
		if end > last || end+step <= last {
			t.Fatalf("last sample %d not represented by bucket %d (step %d)", last, end, step)
		}
	}
	return points
}

func TestHistoryBoundsIncludeLastBucket(t *testing.T) {
	s := storeTest(t)
	start := time.Now().Unix()/3600*3600 - 7200
	insertHistory(t, s, "eth0", 5, start, 1300)
	for _, tc := range []struct {
		offset, span int64
		limit        int
	}{
		{0, 5900, 1000}, {0, 1795, 300}, {5, 6000, 1000}, {3, 6000, 300},
		{2, 5904, 2}, {4, 1, 2}, {1, 5, 2}, {0, 6000, 2}, {5, 5000, 1000},
	} {
		t.Run(fmt.Sprintf("offset%d_span%d_limit%d", tc.offset, tc.span, tc.limit), func(t *testing.T) {
			from := start + tc.offset
			to := from + tc.span
			q := Query{From: from, To: to, Metric: "network.rx_bytes", Entity: "eth0", MaxPoints: tc.limit}
			first, last := (from+4)/5*5, (to-1)/5*5
			checkHistory(t, s, q, 5, last-first+5, last)
		})
	}
}

func TestHistoryUsesAvailableTierWithoutOverlappingRollups(t *testing.T) {
	s := storeTest(t)
	start := time.Now().Unix()/3600*3600 - 3600
	q := Query{From: start, To: start + 3600, Metric: "network.rx_bytes", Entity: "eth0", MaxPoints: 300}
	insertHistory(t, s, "eth1", 5, start, 720)
	checkHistory(t, s, q, 5, 0, 0)
	insertHistory(t, s, "eth0", 60, start, 60)
	insertHistory(t, s, "eth0", 3600, start, 1)
	checkHistory(t, s, q, 60, 3600, start+3540)
	// The first half minute was evicted, but the rest is still in all tiers.
	insertHistory(t, s, "eth0", 5, start+30, 714)
	checkHistory(t, s, q, 60, 3600, start+3540)
	// A narrower window has complete fine data.
	q.From = start + 30
	checkHistory(t, s, q, 5, 3570, start+3595)
	q.From = start
	insertHistory(t, s, "eth0", 5, start, 6)
	checkHistory(t, s, q, 5, 3600, start+3595)
	q.Entity = "eth2"
	insertHistory(t, s, q.Entity, 3600, start, 1)
	insertHistory(t, s, q.Entity, 60, start+120, 58)
	checkHistory(t, s, q, 3600, 3600, start)
}

func TestHistoryDoesNotMistakeSampleOffsetsForEviction(t *testing.T) {
	s := storeTest(t)
	start := time.Now().Unix()/3600*3600 - 3600
	for i := int64(0); i < 60; i++ {
		m := Metric{Name: "system.load1", Entity: "host", Value: float64(i)}
		if err := s.save(start+35+i*60, float64(i*60), "boot", 60, []Metric{m}); err != nil {
			t.Fatal(err)
		}
	}
	q := Query{From: start, To: start + 3600, Metric: "system.load1", Entity: "host", MaxPoints: 300}
	r, err := s.history(q)
	if err != nil {
		t.Fatal(err)
	}
	data := r.(map[string]any)
	if data["resolutionSeconds"] != int64(5) || len(data["points"].([]Point)) != 60 || data["coverageSeconds"] != float64(0) {
		t.Fatal("unexpected aggregation of sparse samples")
	}
	q.To = start + 30
	r, err = s.history(q)
	if err != nil || len(r.(map[string]any)["points"].([]Point)) != 0 {
		t.Fatalf("included a later sample via a coarser bucket: %v", err)
	}
}
