package main

import (
	"reflect"
	"testing"
)

// The underlying index orders resolution before time. The first raw row
// need not be the earliest retained point, or the last hourly row the latest.
func TestCatalogMatchesRetainedSeriesAcrossTiers(t *testing.T) {
	s := storeTest(t)
	initial, err := s.catalog()
	if err != nil || len(initial.([]map[string]any)) != 0 {
		t.Fatalf("empty catalog: %+v %v", initial, err)
	}
	for _, entry := range []struct {
		res, first, count        int
		name, entity, unit, kind string
	}{
		{5, 10000, 27, "network.rx_bytes", "eth0", "bytes", "counter"},
		{60, 7200, 40, "network.rx_bytes", "eth0", "bytes", "counter"},
		{3600, 3600, 2, "network.rx_bytes", "eth0", "bytes", "counter"},
		{5, 5000, 1, "network.rx_bytes", "eth1", "bytes", "counter"},
		{60, 480, 20, "network.rx_bytes", "eth10", "bytes", "counter"},
		{3600, 0, 8, "network.tx_bytes", "eth0", "bytes", "counter"},
		{60, 60, 2, "system.memory_percent", "host", "percent", "gauge"},
		{5, 5, 1, "filesystem.used_percent", "mount-123", "percent", "gauge"},
	} {
		_, err := s.DB.Exec(`WITH RECURSIVE seq(i) AS (VALUES(0) UNION ALL SELECT i+1 FROM seq WHERE i+1<?)
			INSERT INTO points SELECT ?,?+?*i,?,?,?,?,1,1,1,1,0 FROM seq`, entry.count,
			entry.res, entry.first, entry.res, entry.name, entry.entity, entry.unit, entry.kind)
		if err != nil {
			t.Fatal(err)
		}
	}
	got, err := s.catalog()
	if err != nil {
		t.Fatal(err)
	}
	// Reference semantics for a small fixture only.
	rows, err := s.DB.Query(`SELECT name,entity,unit,kind,MIN(time),MAX(time)
		FROM points GROUP BY name,entity,unit,kind ORDER BY name,entity`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	var want []map[string]any
	for rows.Next() {
		var name, entity, unit, kind string
		var first, last int64
		if err := rows.Scan(&name, &entity, &unit, &kind, &first, &last); err != nil {
			t.Fatal(err)
		}
		want = append(want, map[string]any{"name": name, "entity": entity, "unit": unit, "kind": kind, "first": first, "last": last})
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("catalog mismatch: %+v, want %+v", got, want)
	}
}
