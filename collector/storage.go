package main

import (
	"database/sql"
	"errors"
	"fmt"
	"math"
	_ "modernc.org/sqlite"
	"os"
	"path/filepath"
	"strconv"
	"time"
)

type Storage struct {
	DB   *sql.DB
	Path string
}

func openStorage(path string) (*Storage, error) {
	db, e := sql.Open("sqlite", path)
	if e != nil {
		return nil, e
	}
	db.SetMaxOpenConns(1)
	fail := func(e error) (*Storage, error) { db.Close(); return nil, e }
	if _, e = db.Exec("PRAGMA busy_timeout=3000"); e != nil {
		return fail(e)
	}
	var version int
	if e = db.QueryRow("PRAGMA user_version").Scan(&version); e != nil {
		return fail(e)
	}
	if version > Schema {
		return fail(fmt.Errorf("database schema %d newer than supported %d", version, Schema))
	}
	if version == 0 {
		if _, e = db.Exec("PRAGMA auto_vacuum=INCREMENTAL"); e != nil {
			return fail(e)
		}
	}
	if version > 0 && version < Schema {
		backup := path + fmt.Sprintf(".before-v%d-%d", Schema, time.Now().UnixNano())
		if _, e = db.Exec("VACUUM INTO ?", backup); e != nil {
			return fail(fmt.Errorf("migration backup: %w", e))
		}
	}
	tx, e := db.Begin()
	if e != nil {
		return fail(e)
	}
	defer tx.Rollback()
	_, e = tx.Exec(`CREATE TABLE IF NOT EXISTS baseline(name TEXT,entity TEXT,identity TEXT,boot TEXT,mono REAL,counter TEXT, PRIMARY KEY(name,entity));
 CREATE TABLE IF NOT EXISTS points(resolution INTEGER,time INTEGER,name TEXT,entity TEXT,unit TEXT,kind TEXT,total REAL,peak REAL,weight REAL,samples INTEGER,invalid INTEGER,PRIMARY KEY(resolution,time,name,entity));
 CREATE TABLE IF NOT EXISTS metadata(key TEXT PRIMARY KEY,value TEXT);
 CREATE INDEX IF NOT EXISTS points_lookup ON points(name,entity,resolution,time);
 PRAGMA user_version=2;`)
	if e != nil {
		return fail(e)
	}
	if e = tx.Commit(); e != nil {
		return fail(e)
	}
	if _, e = db.Exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL; PRAGMA journal_size_limit=8388608"); e != nil {
		return fail(e)
	}
	return &Storage{db, path}, nil
}
func (s *Storage) save(at int64, mono float64, boot string, interval int, metrics []Metric) error {
	tx, e := s.DB.Begin()
	if e != nil {
		return e
	}
	defer tx.Rollback()
	var lastWall int64
	tx.QueryRow("SELECT value FROM metadata WHERE key='lastSample'").Scan(&lastWall)
	for _, m := range metrics {
		kind := "gauge"
		total, peak, weight, invalid := m.Value, m.Value, 1., 0
		if math.IsNaN(total) || math.IsInf(total, 0) {
			continue
		}
		if m.Counter != nil {
			kind = "counter"
			total, peak, weight = 0, 0, 0
			invalid = 1
			var identity, oldBoot, raw string
			var oldMono float64
			e = tx.QueryRow("SELECT identity,boot,mono,counter FROM baseline WHERE name=? AND entity=?", m.Name, m.Entity).Scan(&identity, &oldBoot, &oldMono, &raw)
			if e != nil && !errors.Is(e, sql.ErrNoRows) {
				return e
			}
			old, parse := strconv.ParseUint(raw, 10, 64)
			elapsed := mono - oldMono
			if e == nil && parse == nil && oldBoot == boot && identity == m.Identity && *m.Counter >= old && elapsed > 0 {
				// Long gaps cannot be assigned to precise time buckets. Keep them unknown.
				if elapsed <= float64(interval)*2.5 && (lastWall == 0 || (at >= lastWall && math.Abs(float64(at-lastWall)-elapsed) <= float64(interval)*2.5)) {
					total = float64(*m.Counter - old)
					weight = elapsed
					peak = total / elapsed
					invalid = 0
				}
			}
			_, e = tx.Exec("INSERT OR REPLACE INTO baseline VALUES(?,?,?,?,?,?)", m.Name, m.Entity, m.Identity, boot, mono, strconv.FormatUint(*m.Counter, 10))
			if e != nil {
				return e
			}
		}
		for _, res := range []int64{5, 60, 3600} {
			_, e = tx.Exec(`INSERT INTO points VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(resolution,time,name,entity) DO UPDATE SET total=total+excluded.total,peak=MAX(peak,excluded.peak),weight=weight+excluded.weight,samples=samples+excluded.samples,invalid=invalid+excluded.invalid`, res, at/res*res, m.Name, m.Entity, m.Unit, kind, total, peak, weight, 1, invalid)
			if e != nil {
				return e
			}
		}
	}
	_, e = tx.Exec("INSERT OR REPLACE INTO metadata VALUES('lastSample',?)", strconv.FormatInt(at, 10))
	if e != nil {
		return e
	}
	return tx.Commit()
}
func (s *Storage) maintain(now int64, budget int64) error {
	for _, p := range [][2]int64{{5, 2 * 86400}, {60, 30 * 86400}, {3600, 365 * 86400}} {
		if _, e := s.DB.Exec("DELETE FROM points WHERE rowid IN (SELECT rowid FROM points WHERE resolution=? AND time<? LIMIT 20000)", p[0], now-p[1]); e != nil {
			return e
		}
	}
	if s.size() > budget*3/4 {
		if _, e := s.DB.Exec("DELETE FROM points WHERE rowid IN (SELECT rowid FROM points ORDER BY resolution ASC,time ASC LIMIT 20000)"); e != nil {
			return e
		}
		if _, e := s.DB.Exec("PRAGMA incremental_vacuum(2000)"); e != nil {
			return e
		}
	}
	_, e := s.DB.Exec("PRAGMA wal_checkpoint(TRUNCATE)")
	return e
}

func (s *Storage) limit(budget int64) error {
	var page int64
	if e := s.DB.QueryRow("PRAGMA page_size").Scan(&page); e != nil {
		return e
	}
	// Reserve a quarter of the budget for WAL/metadata and checkpoint overhead.
	_, e := s.DB.Exec(fmt.Sprintf("PRAGMA max_page_count=%d", budget*3/4/page))
	return e
}
func (s *Storage) size() int64 {
	var n int64
	for _, suffix := range []string{"", "-wal", "-shm"} {
		if f, e := os.Stat(s.Path + suffix); e == nil {
			n += f.Size()
		}
	}
	return n
}

type Query struct {
	Protocol  int    `json:"protocol"`
	Op        string `json:"op"`
	From      int64  `json:"from"`
	To        int64  `json:"to"`
	Metric    string `json:"metric"`
	Entity    string `json:"entity"`
	MaxPoints int    `json:"maxPoints"`
}
type Point struct {
	Time     int64    `json:"time"`
	Value    *float64 `json:"value"`
	Total    float64  `json:"total"`
	Peak     float64  `json:"peak"`
	Coverage float64  `json:"coverageSeconds"`
	Samples  int      `json:"samples"`
	Invalid  int      `json:"invalid"`
}

func (s *Storage) history(q Query) (any, error) {
	if q.From < 0 || q.To <= q.From || q.To-q.From > 366*86400 || q.MaxPoints < 2 || q.MaxPoints > 1000 || len(q.Metric) > 80 || len(q.Entity) > 128 {
		return nil, errors.New("invalid query range or limits")
	}
	resolution := int64(5)
	now := time.Now().Unix()
	if q.From < now-2*86400 {
		resolution = 60
	}
	if q.From < now-30*86400 {
		resolution = 3600
	}
	step := ((q.To-q.From)/int64(q.MaxPoints) + resolution - 1) / resolution * resolution
	if step < resolution {
		step = resolution
	}
	rows, e := s.DB.Query(`SELECT time / ? * ? AS bucket,SUM(total),MAX(peak),SUM(weight),SUM(samples),SUM(invalid),kind FROM points WHERE resolution=? AND name=? AND entity=? AND time>=? AND time<? GROUP BY bucket,kind ORDER BY bucket LIMIT 1001`, step, step, resolution, q.Metric, q.Entity, q.From, q.To)
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	out := []Point{}
	for rows.Next() {
		var p Point
		var kind string
		if e = rows.Scan(&p.Time, &p.Total, &p.Peak, &p.Coverage, &p.Samples, &p.Invalid, &kind); e != nil {
			return nil, e
		}
		if p.Coverage > 0 {
			v := p.Total / p.Coverage
			p.Value = &v
		}
		// Gauge weights count samples, not elapsed seconds. Never expose them as
		// temporal coverage; callers use Samples for gauge aggregation quality.
		if kind != "counter" {
			p.Coverage = 0
		}
		out = append(out, p)
	}
	return map[string]any{"points": out, "stepSeconds": step, "resolutionSeconds": resolution, "from": q.From, "to": q.To, "metric": q.Metric, "entity": q.Entity, "boundaryPolicy": "buckets selected by start time; partial boundaries are approximate"}, rows.Err()
}
func (s *Storage) catalog() (any, error) {
	rows, e := s.DB.Query("SELECT name,entity,unit,kind,MIN(time),MAX(time) FROM points GROUP BY name,entity,unit,kind ORDER BY name,entity")
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	out := []map[string]any{}
	for rows.Next() {
		var name, entity, unit, kind string
		var first, last int64
		if e = rows.Scan(&name, &entity, &unit, &kind, &first, &last); e != nil {
			return nil, e
		}
		out = append(out, map[string]any{"name": name, "entity": entity, "unit": unit, "kind": kind, "first": first, "last": last})
	}
	return out, rows.Err()
}
func ensureData(path string) error {
	if !filepath.IsAbs(path) {
		return errors.New("data path must be absolute")
	}
	return os.MkdirAll(path, 0700)
}
