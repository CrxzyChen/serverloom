package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"time"
)

const Version = "0.1.0-alpha.2"
const Protocol = 1
const Schema = 2

type Config struct {
	Version   int      `json:"version"`
	Interval  int      `json:"intervalSeconds"`
	BudgetMiB int      `json:"budgetMiB"`
	Modules   []string `json:"modules"`
}

func defaultConfig() Config { return Config{1, 5, 1024, []string{"network", "system"}} }
func (c Config) validate() error {
	if c.Version != 1 || c.Interval < 5 || c.Interval > 300 || c.BudgetMiB < 64 || c.BudgetMiB > 102400 {
		return errors.New("unsupported config version or limits")
	}
	seen := map[string]bool{}
	for _, m := range c.Modules {
		if (m != "network" && m != "system") || seen[m] {
			return errors.New("unknown or duplicate module")
		}
		seen[m] = true
	}
	if len(c.Modules) == 0 {
		return errors.New("enable at least one module")
	}
	return nil
}
func readConfig(path string) (Config, error) {
	c := defaultConfig()
	f, e := os.Open(path)
	if e != nil {
		return c, e
	}
	defer f.Close()
	d := json.NewDecoder(f)
	d.DisallowUnknownFields()
	if e = d.Decode(&c); e != nil {
		return c, e
	}
	return c, c.validate()
}

type Metric struct {
	Name     string  `json:"name"`
	Unit     string  `json:"unit"`
	Entity   string  `json:"entity"`
	Identity string  `json:"-"`
	Value    float64 `json:"value"`
	Counter  *uint64 `json:"-"`
}
type Module interface {
	Name() string
	Collect(context.Context) ([]Metric, error)
}
type ModuleState struct {
	Available   bool   `json:"available"`
	Error       string `json:"error,omitempty"`
	CollectedAt int64  `json:"collectedAt,omitempty"`
}

func collect(ctx context.Context, modules []Module) ([]Metric, map[string]ModuleState) {
	all := []Metric{}
	states := map[string]ModuleState{}
	for _, m := range modules {
		child, cancel := context.WithTimeout(ctx, 2*time.Second)
		metrics, err := safeCollect(child, m)
		cancel()
		state := ModuleState{Available: err == nil, CollectedAt: time.Now().Unix()}
		if err != nil {
			state.Error = err.Error()
		} else {
			all = append(all, metrics...)
		}
		states[m.Name()] = state
	}
	return all, states
}

// Built-in collectors must honor cancellation between bounded reads. Modules are
// sequential: timed-out work is never spawned repeatedly in background goroutines.
func safeCollect(ctx context.Context, m Module) (out []Metric, err error) {
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("module panic: %v", r)
		}
	}()
	return m.Collect(ctx)
}
