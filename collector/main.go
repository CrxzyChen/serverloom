package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"sync"
	"syscall"
	"time"
)

type Reply struct {
	Protocol int    `json:"protocol"`
	OK       bool   `json:"ok"`
	Data     any    `json:"data,omitempty"`
	Error    string `json:"error,omitempty"`
}
type Service struct {
	mu        sync.Mutex
	Store     *Storage
	Config    Config
	Modules   map[string]ModuleState
	Started   int64
	Last      int64
	Failure   string
	Resources *resourceSnapshot
	cpu       cpuBaseline
}

func (s *Service) answer(q Query) Reply {
	reply := Reply{Protocol: Protocol}
	if q.Protocol != Protocol {
		reply.Error = "protocol_mismatch"
		return reply
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var e error
	switch q.Op {
	case "status":
		reply.Data = map[string]any{
			"version": Version, "protocol": Protocol, "schema": Schema, "capabilities": []string{"network", "system", "history", "catalog", "resources.v1", "resources.history.v1"},
			"modules": s.Modules, "config": s.Config, "startedAt": s.Started, "lastSample": s.Last,
			"storageBytes": s.Store.size(), "error": s.Failure, "resources": s.Resources,
		}
	case "catalog":
		reply.Data, e = s.Store.catalog()
	case "history":
		reply.Data, e = s.Store.history(q)
	default:
		e = errors.New("unsupported_operation")
	}
	reply.OK = e == nil
	if e != nil {
		reply.Error = e.Error()
	}
	return reply
}
func (s *Service) sample(ctx context.Context, root string, modules []Module) {
	metrics, states := collect(ctx, modules)
	boot, mono, e := bootClock(root)
	at := time.Now().Unix()
	resources := &resourceSnapshot{SampledAt: at}
	if e == nil && states["system"].Available {
		resources.CPU = s.cpu.observe(root, boot, at, mono, s.Config.Interval)
		resources.Memory = memoryPercent(metrics)
		disks, cancel := context.WithTimeout(ctx, 2*time.Second)
		resources.Disks, resources.DiskPartial = diskUsage(disks, root)
		cancel()
	} else {
		s.cpu = cpuBaseline{}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Modules = states
	if e == nil {
		if free, err := freeSpace(filepath.Dir(s.Store.Path)); err != nil {
			e = err
		} else if free < 64*1048576 {
			e = errors.New("low_disk_space: sampling paused until 64 MiB available")
		}
	}
	if e == nil {
		e = s.Store.saveSample(at, mono, boot, s.Config.Interval, metrics, resources)
	}
	if e != nil {
		s.Resources = nil
		s.Failure = e.Error()
		log.Printf("sample: %v", e)
	} else {
		s.Resources = resources
		s.Last = at
		s.Failure = ""
	}
}
func serve(ctx context.Context, s *Service, socket, root string) error {
	l, e := net.Listen("unix", socket)
	if e != nil {
		return e
	}
	defer l.Close()
	defer os.Remove(socket)
	if e = os.Chmod(socket, 0660); e != nil {
		return e
	}
	modules := []Module{}
	for _, m := range s.Config.Modules {
		switch m {
		case "network":
			modules = append(modules, Network{root})
		case "system":
			modules = append(modules, System{root})
		}
	}
	s.sample(ctx, root, modules)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		ticker := time.NewTicker(time.Duration(s.Config.Interval) * time.Second)
		defer ticker.Stop()
		maintenance := time.NewTicker(time.Minute)
		defer maintenance.Stop()
		for {
			select {
			case <-ctx.Done():
				l.Close()
				return
			case <-ticker.C:
				s.sample(ctx, root, modules)
			case <-maintenance.C:
				s.mu.Lock()
				if e := s.Store.maintain(time.Now().Unix(), int64(s.Config.BudgetMiB)*1048576); e != nil {
					s.Failure = e.Error()
				}
				s.mu.Unlock()
			}
		}
	}()
	permits := make(chan struct{}, 8)
	for {
		c, e := l.Accept()
		if e != nil {
			if ctx.Err() != nil {
				break
			}
			return e
		}
		select {
		case permits <- struct{}{}:
		default:
			c.Close()
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-permits }()
			defer c.Close()
			c.SetDeadline(time.Now().Add(10 * time.Second))
			d := json.NewDecoder(io.LimitReader(c, 4096))
			d.DisallowUnknownFields()
			var q Query
			if e := d.Decode(&q); e != nil {
				json.NewEncoder(c).Encode(Reply{Protocol: Protocol, Error: "invalid_request"})
				return
			}
			json.NewEncoder(c).Encode(s.answer(q))
		}()
	}
	wg.Wait()
	return nil
}
func run() error {
	if len(os.Args) < 2 {
		return errors.New("usage: serverloom-collector version|validate|daemon|query")
	}
	op := os.Args[1]
	fs := flag.NewFlagSet(op, flag.ContinueOnError)
	config := fs.String("config", "/etc/serverloom-collector/config.json", "configuration")
	data := fs.String("data", "/var/lib/serverloom-collector", "data directory")
	socket := fs.String("socket", "/run/serverloom-collector/query.sock", "Unix socket")
	root := fs.String("root", "/", "Linux metric root")
	if e := fs.Parse(os.Args[2:]); e != nil {
		return e
	}
	switch op {
	case "version":
		return json.NewEncoder(os.Stdout).Encode(map[string]any{"version": Version, "protocol": Protocol, "schema": Schema})
	case "validate":
		_, e := readConfig(*config)
		return e
	case "query", "health":
		input := []byte(`{"protocol":1,"op":"status"}`)
		var e error
		if op == "query" {
			input, e = io.ReadAll(io.LimitReader(os.Stdin, 4097))
		}
		if e != nil {
			return e
		}
		if len(input) > 4096 {
			return errors.New("request too large")
		}
		var q Query
		if e = json.Unmarshal(input, &q); e != nil {
			return e
		}
		c, e := net.DialTimeout("unix", *socket, 3*time.Second)
		if e != nil {
			return e
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(12 * time.Second))
		// The daemon reads a single JSON value. An unread delimiter at a
		// decoder buffer boundary can make Linux reset the socket on close.
		if _, e = c.Write(bytes.TrimSpace(input)); e != nil {
			return e
		}
		output, e := io.ReadAll(io.LimitReader(bufio.NewReader(c), 262145))
		if e != nil {
			return e
		}
		if len(output) > 262144 {
			return errors.New("response_limit")
		}
		if op == "health" {
			var reply struct {
				OK   bool `json:"ok"`
				Data struct {
					Last    int64                  `json:"lastSample"`
					Error   string                 `json:"error"`
					Modules map[string]ModuleState `json:"modules"`
					Config  Config                 `json:"config"`
				} `json:"data"`
			}
			if e = json.Unmarshal(output, &reply); e != nil {
				return e
			}
			if !reply.OK || reply.Data.Last == 0 || reply.Data.Error != "" || time.Now().Unix()-reply.Data.Last > int64(reply.Data.Config.Interval*3+15) {
				return errors.New("collector_unhealthy")
			}
			for _, m := range reply.Data.Config.Modules {
				if !reply.Data.Modules[m].Available {
					return fmt.Errorf("module_unhealthy: %s", m)
				}
			}
		}
		_, e = os.Stdout.Write(output)
		return e
	case "daemon":
		c, e := readConfig(*config)
		if e != nil {
			return e
		}
		if e = ensureData(*data); e != nil {
			return e
		}
		s, e := openStorage(filepath.Join(*data, "metrics.sqlite"))
		if e != nil {
			return e
		}
		defer s.DB.Close()
		if e = s.limit(int64(c.BudgetMiB) * 1048576); e != nil {
			return e
		}
		ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer cancel()
		service := &Service{Store: s, Config: c, Modules: map[string]ModuleState{}, Started: time.Now().Unix()}
		s.DB.QueryRow("SELECT value FROM metadata WHERE key='lastSample'").Scan(&service.Last)
		return serve(ctx, service, *socket, *root)
	default:
		return fmt.Errorf("unknown command %s", op)
	}
}
func main() {
	if e := run(); e != nil {
		fmt.Fprintln(os.Stderr, e)
		os.Exit(1)
	}
}
