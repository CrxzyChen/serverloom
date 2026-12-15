package relay

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"slices"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
	webpush "github.com/SherClockHolmes/webpush-go"
)

type queued struct {
	Server, Plan string
	Event        relaywire.Event
}
type channel struct {
	Pending          []queued
	Delivered, Retry int64
	State            string
	Count, Failures  int
}
type State struct {
	Pair                           relaywire.Pair
	Pins                           map[string]authorization
	Epoch, Anchor, Public, Private string
	Cursor, Gap                    int64
	Source                         string
	Open                           int
	Poll, Push                     channel
	Used                           map[string]int64
}

func (s *State) Forget()      { *s = State{Used: s.Used} }
func (s *State) Active() bool { return s.Pair.ID != "" }
func (s *State) Pending() int { return len(s.Poll.Pending) + len(s.Push.Pending) }
func (s *State) PairWith(l Ledger, p relaywire.Pair, now int64) error {
	return s.pair(l, p, now, verifyKnownHosts)
}
func (s *State) pair(l Ledger, p relaywire.Pair, now int64, trust trustCheck) error {
	if err := p.Check(); err != nil {
		return err
	}
	if s.Used[p.ID] != 0 || p.Created < now-900 || p.Created > now+60 {
		return errors.New("文件已使用或过期，请重新配对")
	}
	pins := l.bind(p, trust)
	if len(pins) != len(p.Hosts) {
		return errors.New("未能一一匹配。请核对账户、端口、连接状态及双方已信任的主机指纹，排除重复连接")
	}
	fresh := State{Pair: p, Pins: pins, Epoch: relaywire.Token(), Cursor: l.InspectionWatch.Sequence, Used: map[string]int64{p.ID: p.Created}}
	for _, r := range l.InspectionWatch.Events {
		if r.Seq == fresh.Cursor {
			fresh.Anchor = r.anchor()
		}
	}
	for id, at := range s.Used {
		if at >= now-960 {
			fresh.Used[id] = at
		}
	}
	if p.Push.URL != "" {
		var err error
		fresh.Private, fresh.Public, err = webpush.GenerateVAPIDKeys()
		if err != nil {
			return errors.New("无法创建推送签名密钥")
		}
	}
	*s = fresh
	return nil
}

func (r record) anchor() string {
	// Excludes recovery, acknowledgment and sample fields modified after creation.
	raw, _ := json.Marshal(r)
	hash := sha256.Sum256(raw)
	return hex.EncodeToString(hash[:])
}
func (s *State) Update(l Ledger, now int64, desktop bool) {
	s.update(l, now, desktop, verifyKnownHosts)
}
func (s *State) update(l Ledger, now int64, desktop bool, trust trustCheck) {
	watch := l.InspectionWatch
	allowed, unchanged := l.active(s.Pair, s.Pins, trust)
	s.Open = 0
	late := false
	for _, a := range allowed {
		if a.plan.NextAt < now-120 || a.plan.LastAt > now+60 {
			late = true
		}
		for rule, incident := range a.target.Rules {
			if incident.Since > 0 && !a.muted(rule, now) && !a.muted(rule, incident.Since) {
				s.Open++
			}
		}
	}
	switch {
	case !unchanged:
		s.Source = "changed"
	case !desktop:
		s.Source = "offline"
	case l.Scheduler.Paused:
		s.Source = "paused"
	case len(allowed) == 0:
		s.Source = "idle"
	case late:
		s.Source = "stale"
	case len(allowed) != len(s.Pins):
		s.Source = "partial"
	default:
		s.Source = "online"
	}

	// A restored ledger may reuse sequence numbers. Never replay its old rows.
	reset := watch.Sequence < s.Cursor
	head := ""
	for _, r := range watch.Events {
		if r.Seq == s.Cursor && s.Anchor != "" && r.anchor() != s.Anchor {
			reset = true
		}
		if r.Seq == watch.Sequence {
			head = r.anchor()
		}
	}
	if reset {
		s.Epoch = relaywire.Token()
		s.Gap = now
		s.Cursor = watch.Sequence
		s.Poll = channel{}
		s.Push = channel{}
	}
	var additions []queued
	next := s.Cursor + 1
	if watch.Sequence > s.Cursor {
		// Desktop retains the newest 200 records in reverse sequence order.
		records := slices.Clone(watch.Events)
		slices.SortFunc(records, func(a, b record) int {
			if a.Seq == b.Seq {
				return 0
			}
			if a.Seq < b.Seq {
				return -1
			}
			return 1
		})
		for _, r := range records {
			if r.Seq < next || r.Seq > watch.Sequence {
				continue
			}
			if r.Seq > next {
				s.Gap = now
			}
			next = r.Seq + 1
			a, ok := allowed[r.ServerID]
			if !ok || r.At < s.Pair.Created-60 || r.At < now-7*86400 {
				continue
			}
			if e, ok := r.project(a, now); ok {
				additions = append(additions, queued{r.ServerID, r.PlanID, e})
			}
		}
		if next <= watch.Sequence {
			s.Gap = now
		}
	}
	s.Cursor, s.Anchor = watch.Sequence, head
	update := func(c *channel) {
		c.Pending = append(c.Pending, additions...)
		c.Pending = slices.DeleteFunc(c.Pending, func(q queued) bool {
			a, ok := allowed[q.Server]
			return !ok || a.plan.ID != q.Plan || q.Event.At < now-7*86400 || a.muted(q.Event.Rule, now)
		})
		if len(c.Pending) > 200 {
			s.Gap = now
			c.Pending = slices.Clone(c.Pending[len(c.Pending)-200:])
		}
	}
	if s.Pair.Base != "" {
		update(&s.Poll)
	}
	if s.Pair.Push.URL != "" {
		update(&s.Push)
	}
}
