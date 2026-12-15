package mobilecore

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"slices"
	"strings"
	"time"
	"unicode/utf8"
)

const binary = "/usr/local/lib/serverloom-collector/collector"
const probeCommand = "if [ -x " + binary + " ]; then printf installed; else printf absent; fi"
const maxReply = 256 << 10

type boundedOutput struct {
	bytes.Buffer
	limit int
	over  bool
	stop  func()
}

func (w *boundedOutput) Write(p []byte) (int, error) {
	if len(p) > w.limit-w.Len() {
		w.over = true
		w.stop()
		return 0, io.ErrShortBuffer
	}
	return w.Buffer.Write(p)
}

// Prevent io.Copy from bypassing the Write bound via bytes.Buffer.ReadFrom.
func (w *boundedOutput) ReadFrom(r io.Reader) (int64, error) {
	return io.Copy(struct{ io.Writer }{w}, r)
}

func (l *Link) fixed(cmd string, payload []byte) ([]byte, error) {
	if (cmd != probeCommand && cmd != binary+" query") || len(payload) > 4096 {
		return nil, errors.New("不支持此查询")
	}
	if err := l.deadline(16 * time.Second); err != nil {
		return nil, err
	}
	defer l.wire.SetDeadline(time.Time{})
	s, err := l.ssh.NewSession()
	if err != nil {
		return nil, safeNet(err)
	}
	defer s.Close()
	out, stderr := &boundedOutput{limit: maxReply, stop: l.Close}, &boundedOutput{limit: 4096, stop: l.Close}
	s.Stdin = bytes.NewReader(payload)
	s.Stdout = out
	s.Stderr = stderr
	err = s.Run(cmd)
	if out.over || stderr.over {
		return nil, errors.New("采集器响应超过上限")
	}
	if err != nil {
		if strings.Contains(strings.ToLower(stderr.String()), "permission denied") {
			return nil, errors.New("无权查询，请核对 serverloom-monitor 组")
		}
		if l.ctx.Err() != nil {
			return nil, errors.New("查询已取消")
		}
		return nil, errors.New("采集器不可用，请检查服务和查询权限")
	}
	return out.Bytes(), nil
}

type request struct {
	Protocol  int    `json:"protocol"`
	Op        string `json:"op"`
	From      int64  `json:"from,omitempty"`
	To        int64  `json:"to,omitempty"`
	Metric    string `json:"metric,omitempty"`
	Entity    string `json:"entity,omitempty"`
	MaxPoints int    `json:"maxPoints,omitempty"`
}

func wireRequest(q request) []byte {
	q.Protocol = 1
	b, _ := json.Marshal(q)
	if len(b)%128 == 0 {
		return append([]byte(" "), b...)
	}
	return b
}
func (l *Link) query(q request, v any) error {
	raw, err := l.fixed(binary+" query", wireRequest(q))
	if err != nil {
		return err
	}
	var reply struct {
		Protocol int
		OK       bool
		Data     json.RawMessage
	}
	if json.Unmarshal(raw, &reply) != nil || reply.Protocol != 1 {
		return errors.New("采集器协议不兼容")
	}
	if !reply.OK || len(reply.Data) == 0 || string(reply.Data) == "null" || json.Unmarshal(reply.Data, v) != nil {
		return errors.New("采集器未返回有效数据")
	}
	return nil
}

type moduleState struct {
	Available   *bool
	Error       string
	CollectedAt int64
}
type disk struct {
	Mount       string
	UsedPercent *float64
}
type iface struct {
	Name                               string
	RxBytesPerSecond, TxBytesPerSecond *float64
}
type snapshot struct {
	SampledAt                   int64
	CPUPercent, MemoryPercent   *float64
	Disks                       []disk
	Network                     []iface
	DiskPartial, NetworkPartial bool
}
type status struct {
	Protocol, Schema int
	Version, Error   string
	Capabilities     []string
	LastSample       int64
	Modules          map[string]moduleState
	Config           struct {
		IntervalSeconds int64
		Modules         []string
	}
	Resources *snapshot
}
type view struct {
	State      string                        `json:"state"`
	Detail     string                        `json:"detail"`
	Version    string                        `json:"version"`
	At         int64                         `json:"at"`
	Sample     int64                         `json:"sample"`
	Interval   int64                         `json:"interval"`
	History    bool                          `json:"history"`
	Readings   map[string]float64            `json:"readings"`
	Devices    map[string]string             `json:"devices"`
	Mounts     []string                      `json:"mounts"`
	Interfaces []string                      `json:"interfaces"`
	Partial    []string                      `json:"partial"`
	Values     map[string]map[string]float64 `json:"values,omitempty"`
	Checks     map[string]observation        `json:"checks,omitempty"`
}

type observation struct {
	Failed bool  `json:"failed"`
	Stamp  int64 `json:"stamp"`
}

// Only fresh, individually timestamped modules can advance a fault streak.
// A module may have failed to save the latest sample to SQLite. In this
// case the storage watermark is the module attempt, not the old sample.
func (s status) checks(now int64, state string) map[string]observation {
	if state != "ok" && state != "fault" && state != "stale" {
		return nil
	}
	step := s.Config.IntervalSeconds
	if step < 5 || step > 300 || len(s.Config.Modules) == 0 || s.LastSample > now+5 {
		return nil
	}
	out := map[string]observation{}
	seen := map[string]bool{}
	var attempt int64
	for _, key := range s.Config.Modules {
		if seen[key] || key != "system" && key != "network" {
			return nil
		}
		seen[key] = true
		m := s.Modules[key]
		stamp := m.CollectedAt
		if stamp == 0 {
			stamp = s.LastSample
		}
		if stamp > now+5 {
			return nil
		}
		if stamp < 1 || now-stamp > max(int64(30), step*3) || m.Available == nil {
			continue
		}
		attempt = max(attempt, stamp)
		if !*m.Available || m.Error != "" {
			out[key] = observation{true, stamp}
		} else if state == "ok" {
			out[key] = observation{false, stamp}
		}
	}
	if s.Error != "" && attempt > 0 {
		out["storage"] = observation{true, attempt}
	}
	if state == "fault" && attempt == 0 && s.LastSample > 0 && now-s.LastSample > max(int64(30), step*3) || state == "stale" {
		out["stale"] = observation{true, 0}
	}
	if state == "ok" && len(seen) == len(out) {
		for _, key := range []string{"storage", "stale", "query"} {
			out[key] = observation{false, s.LastSample}
		}
	}
	return out
}

func labelOK(s string, limit int) bool {
	return s != "" && len(s) <= limit && utf8.ValidString(s) && !badLabel.MatchString(s)
}
func validNetwork(s string) bool { return labelOK(s, 64) && s != "lo" && !strings.Contains(s, "/") }
func validMount(s string) bool   { return labelOK(s, 256) && strings.HasPrefix(s, "/") }
func (s status) project(now int64) view {
	sample, step := s.LastSample, s.Config.IntervalSeconds
	r := view{State: "ok", Detail: "采集正常", At: now, Sample: sample, Interval: step, Readings: map[string]float64{}, Devices: map[string]string{}, History: slices.Contains(s.Capabilities, "resources.history.v1")}
	if labelOK(s.Version, 60) {
		r.Version = s.Version
	}
	bad := func(state, detail string) view { r.State = state; r.Detail = detail; return r }
	if s.Protocol != 1 || s.Schema != 2 {
		return bad("incompatible", "采集器协议或数据结构不兼容")
	}
	if s.Error != "" {
		if strings.Contains(s.Error, "low_disk_space") {
			return bad("fault", "磁盘余量不足，采集已暂停")
		}
		return bad("fault", "采样或存储失败")
	}
	if step < 5 || step > 300 || len(s.Config.Modules) == 0 {
		return bad("unknown", "缺少采集配置")
	}
	fresh := func(t int64) bool { return t > 0 && t <= now+5 && now-t <= max(int64(30), step*3) }
	enabled := map[string]bool{}
	for _, m := range s.Config.Modules {
		mod, exists := s.Modules[m]
		if _, repeated := enabled[m]; repeated || (m != "system" && m != "network") || !exists || mod.Available == nil {
			return bad("unknown", "模块信息不全")
		}
		enabled[m] = false
		if mod.CollectedAt > now+5 {
			return bad("clock", "采样时间超前，请核对两端时钟")
		}
		if mod.Error != "" || !*mod.Available {
			r.State = "fault"
			r.Detail = map[string]string{"network": "网络模块异常", "system": "系统模块异常"}[m]
			continue
		}
		at := mod.CollectedAt
		if at == 0 {
			at = sample
		}
		if at > now+5 {
			return bad("clock", "采样时间超前，请核对两端时钟")
		}
		enabled[m] = fresh(at)
		if !enabled[m] && sample > 0 && r.State == "ok" {
			r.State = "stale"
			r.Detail = "模块采样已过期"
		}
	}
	if r.State == "fault" && !fresh(sample) {
		return r
	}
	if sample == 0 {
		return bad("empty", "尚无成功采样")
	}
	if sample < 0 || sample > now+5 {
		return bad("clock", "采样时间异常，请核对两端时钟")
	}
	if !fresh(sample) {
		return bad("stale", "采样已过期")
	}
	d := s.Resources
	if d == nil || d.SampledAt != sample {
		if r.State == "ok" {
			if !slices.Contains(s.Capabilities, "resources.v1") {
				r.Detail = "采集正常，资源快照需升级采集器"
			} else {
				r.Detail = "等待有效资源快照"
			}
		}
		return r
	}
	put := func(k string, v *float64, unit string) bool {
		if v == nil || *v < 0 || math.IsNaN(*v) || math.IsInf(*v, 0) {
			return false
		}
		n := *v
		if k == "rx" || k == "tx" {
			if n > 9007199254740991 {
				return false
			}
			n /= 125000
		} else if n > 100 {
			return false
		}
		if unit != "" {
			if r.Values == nil {
				r.Values = map[string]map[string]float64{}
			}
			if r.Values[k] == nil {
				r.Values[k] = map[string]float64{}
			}
			r.Values[k][unit] = n
		}
		if old, exists := r.Readings[k]; !exists || n > old {
			r.Readings[k] = n
			if unit != "" {
				r.Devices[k] = unit
			}
		}
		return true
	}
	if enabled["system"] {
		put("cpu", d.CPUPercent, "")
		put("memory", d.MemoryPercent, "")
		partial := d.DiskPartial
		if len(d.Disks) <= 64 {
			for _, dev := range d.Disks {
				if !validMount(dev.Mount) || slices.Contains(r.Mounts, dev.Mount) {
					partial = true
					continue
				}
				r.Mounts = append(r.Mounts, dev.Mount)
				if !put("disk", dev.UsedPercent, dev.Mount) {
					partial = true
				}
			}
		} else {
			partial = true
		}
		if partial {
			r.Partial = append(r.Partial, "disk")
		}
	}
	if enabled["network"] {
		rx, tx := d.NetworkPartial, d.NetworkPartial
		if len(d.Network) <= 64 {
			for _, i := range d.Network {
				if i.Name == "lo" {
					continue
				}
				if !validNetwork(i.Name) || slices.Contains(r.Interfaces, i.Name) {
					rx = true
					tx = true
					continue
				}
				r.Interfaces = append(r.Interfaces, i.Name)
				if !put("rx", i.RxBytesPerSecond, i.Name) {
					rx = true
				}
				if !put("tx", i.TxBytesPerSecond, i.Name) {
					tx = true
				}
			}
		} else {
			rx = true
			tx = true
		}
		if rx {
			r.Partial = append(r.Partial, "rx")
		}
		if tx {
			r.Partial = append(r.Partial, "tx")
		}
	}
	return r
}

func (l *Link) Status() (string, error) {
	b, err := l.fixed(probeCommand, nil)
	if err != nil {
		return "", err
	}
	switch string(b) {
	case "absent":
		return toJSON(view{State: "absent", Detail: "未安装采集器，可使用 SSH 和文件", At: time.Now().Unix()}), nil
	case "installed":
	default:
		return "", errors.New("无法确认采集器安装状态")
	}
	var s status
	if err = l.query(request{Op: "status"}, &s); err != nil {
		return "", err
	}
	now := time.Now().Unix()
	projected := s.project(now)
	projected.Checks = s.checks(now, projected.State)
	return toJSON(projected), nil
}
func (l *Link) Interfaces() (string, error) {
	var catalog []struct{ Name, Entity string }
	if err := l.query(request{Op: "catalog"}, &catalog); err != nil {
		return "", err
	}
	list := []string{}
	for _, item := range catalog {
		if (item.Name == "network.rx_bytes" || item.Name == "network.tx_bytes") && validNetwork(item.Entity) && !slices.Contains(list, item.Entity) {
			list = append(list, item.Entity)
			if len(list) == 128 {
				break
			}
		}
	}
	return toJSON(list), nil
}

type point struct {
	Time     int64    `json:"time"`
	Value    *float64 `json:"value"`
	Peak     float64  `json:"peak"`
	Coverage float64  `json:"coverageSeconds"`
	Invalid  int      `json:"invalid"`
}
type series struct {
	From, To       int64
	StepSeconds    int64
	Metric, Entity string
	Points         []point
}

func historyRequest(metric, device string, from, to int64) (request, error) {
	q := request{Protocol: 1, Op: "history", Metric: map[string]string{
		"cpu": "system.cpu_percent", "memory": "system.memory_percent", "disk": "filesystem.used_percent", "rx": "network.rx_bytes", "tx": "network.tx_bytes",
	}[metric], Entity: "host", From: from, To: to, MaxPoints: 300}
	if from < 0 || to <= from || to-from > 7*86400 || q.Metric == "" {
		return q, errors.New("无效的历史范围或指标")
	}
	if metric == "disk" {
		if !validMount(device) {
			return q, errors.New("请选择挂载点")
		}
		q.Entity = fmt.Sprintf("mount-%x", sha256.Sum256([]byte(device)))
	} else if metric == "rx" || metric == "tx" {
		if !validNetwork(device) {
			return q, errors.New("请选择网卡")
		}
		q.Entity = device
	}
	return q, nil
}
func (l *Link) History(metric, device string, from, to int64) (string, error) {
	q, err := historyRequest(metric, device, from, to)
	if err != nil {
		return "", err
	}
	var d series
	if err = l.query(q, &d); err != nil {
		return "", err
	}
	if d.From != from || d.To != to || d.Entity != q.Entity || d.Metric != q.Metric || d.StepSeconds < 1 || d.StepSeconds > 366*86400 || len(d.Points) > q.MaxPoints {
		return "", errors.New("历史目标或时间范围不一致")
	}
	rate := metric == "rx" || metric == "tx"
	var last int64
	for i := range d.Points {
		p := &d.Points[i]
		if p.Time < from-d.StepSeconds || p.Time >= to || i > 0 && p.Time <= last {
			return "", errors.New("历史采样时间无效")
		}
		last = p.Time
		if p.Value == nil || *p.Value < 0 || (p.Invalid > 0 && (!rate || p.Coverage <= 0)) || (!rate && *p.Value > 100) {
			p.Value = nil
			continue
		}
		if p.Peak < *p.Value || (!rate && p.Peak > 100) {
			p.Peak = *p.Value
		}
		if rate {
			*p.Value /= 125000
			p.Peak /= 125000
		}
	}
	return toJSON(map[string]any{"from": from, "to": to, "step": d.StepSeconds, "points": d.Points}), nil
}
