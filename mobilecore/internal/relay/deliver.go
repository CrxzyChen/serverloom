package relay

import (
	"context"
	"errors"
	"io"
	"net/http"
	"slices"
	"strings"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
	webpush "github.com/SherClockHolmes/webpush-go"
)

func HTTPClient() *http.Client {
	// Never forward the bearer token or an endpoint capability to a redirect.
	return &http.Client{
		Timeout:       12 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
}

func (s *State) send(ctx context.Context, client *http.Client, push bool, body string) error {
	var resp *http.Response
	var err error
	p := s.Pair
	failure := errors.New("发送未确认，已保留加密队列")
	if push {
		resp, err = webpush.SendNotificationWithContext(ctx, []byte(body),
			&webpush.Subscription{Endpoint: p.Push.URL, Keys: webpush.Keys{Auth: p.Push.Auth, P256dh: p.Push.Public}},
			&webpush.Options{HTTPClient: client, Subscriber: "https://github.com/CrxzyChen/serverloom",
				TTL: 86400, VAPIDPublicKey: s.Public, VAPIDPrivateKey: s.Private})
	} else {
		req, e := http.NewRequestWithContext(ctx, http.MethodPost, p.Base+"/"+p.Topic, strings.NewReader(body))
		if e != nil {
			return failure
		}
		req.Header.Set("Content-Type", "text/plain; charset=utf-8")
		if p.Token != "" {
			req.Header.Set("Authorization", "Bearer "+p.Token)
		}
		resp, err = client.Do(req)
	}
	if err != nil {
		return failure
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 8192))
	if resp.StatusCode == http.StatusGone || resp.StatusCode == http.StatusNotFound {
		return errors.New("消息端点不可用，请核对地址或重新配对")
	}
	if resp.StatusCode == http.StatusForbidden || resp.StatusCode == http.StatusUnauthorized {
		return errors.New("消息服务拒绝了授权，请重新核对权限")
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return failure
	}
	return nil
}

func (s *State) due(ch *channel, now int64) bool {
	return ch.Retry <= now && (len(ch.Pending) > 0 || ch.Delivered == 0 || ch.Delivered <= now-900 ||
		ch.Delivered > now+60 || ch.State != s.Source || ch.Count != s.Open)
}
func (s *State) deliver(ctx context.Context, client *http.Client, now int64, push bool, ch *channel) error {
	if !s.due(ch, now) {
		return nil
	}
	m := relaywire.Message{Epoch: s.Epoch, Sent: now, State: s.Source, Open: s.Open, Gap: s.Gap, Events: []relaywire.Event{}}
	for _, q := range ch.Pending[:min(8, len(ch.Pending))] {
		m.Events = append(m.Events, q.Event)
	}
	var raw string
	var err error
	for {
		raw, err = s.Pair.Encrypt(m)
		if err == nil || len(m.Events) <= 1 {
			break
		}
		m.Events = m.Events[:len(m.Events)-1]
	}
	if err == nil {
		err = s.send(ctx, client, push, raw)
	}
	if err != nil {
		ch.Failures = min(ch.Failures+1, 7)
		ch.Retry = now + min(int64(15)<<(ch.Failures-1), 900)
		return err
	}
	ch.Delivered, ch.Retry, ch.Failures, ch.State, ch.Count = now, 0, 0, s.Source, s.Open
	ch.Pending = slices.Clone(ch.Pending[len(m.Events):])
	return nil
}

// Each channel has independent durable acknowledgements. The device coalesces
// overlapping delivery and crash retries by (pair, recovery epoch, seq).
func (s *State) Deliver(ctx context.Context, client *http.Client, now int64) error {
	if !s.Active() || s.Pair.Check() != nil || s.Source == "" {
		return errors.New("尚未配对")
	}
	var first, second error
	if s.Pair.Base != "" {
		first = s.deliver(ctx, client, now, false, &s.Poll)
	}
	if s.Pair.Push.URL != "" {
		second = s.deliver(ctx, client, now, true, &s.Push)
	}
	return errors.Join(first, second)
}
