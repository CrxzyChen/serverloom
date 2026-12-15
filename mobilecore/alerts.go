package mobilecore

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relaywire"
)

// CreatePair builds an expiring encrypted ticket and the separate local state.
// The caller provides only the selected hosts' public connection properties.
func CreatePair(targets, base, bearer, push, pass string) (string, error) {
	var selected []struct {
		ID       string   `json:"id"`
		Revision string   `json:"revision"`
		Target   endpoint `json:"target"`
	}
	var sub relaywire.Distributor
	if json.Unmarshal([]byte(targets), &selected) != nil || len(selected) == 0 || len(selected) > 100 {
		return "", errors.New("请选择 1–100 台已核验服务器")
	}
	if push != "" && json.Unmarshal([]byte(push), &sub) != nil {
		return "", errors.New("分发器无法识别")
	}
	p := relaywire.Create(base, bearer, sub)
	for _, item := range selected {
		h := item.Target
		if h.validate() != nil || h.User == "" || len(h.Pins) == 0 {
			return "", errors.New("请先核验服务器主机指纹")
		}
		p.Hosts = append(p.Hosts, relaywire.Binding{Digest: p.Digest(h.Host, h.Port, h.User), ID: item.ID, Revision: item.Revision, Pins: h.Pins})
	}
	b, err := p.Ticket(pass)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]any{"local": p, "ticket": base64.StdEncoding.EncodeToString(b), "fingerprint": p.Fingerprint()}), nil
}

func ReadMessage(pair, body string) (string, error) {
	var p relaywire.Pair
	if json.Unmarshal([]byte(pair), &p) != nil || p.Check() != nil {
		return "", errors.New("请重新配对通知来源")
	}
	m, err := p.Decrypt(body, time.Now().Unix())
	if err != nil {
		return "", err
	}
	return toJSON(m), nil
}
