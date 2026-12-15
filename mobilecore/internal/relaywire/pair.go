// Package relaywire defines the only data allowed to cross the alert channel.
// A pairing ticket never contains an SSH credential, address or host name.
package relaywire

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"strings"
	"time"

	"golang.org/x/crypto/scrypt"
)

var encoding = base64.RawURLEncoding
var topicRE = regexp.MustCompile("^sl_[A-Za-z0-9_-]{32}$")
var idRE = regexp.MustCompile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
var pinRE = regexp.MustCompile("^SHA256:[A-Za-z0-9+/]{43}$")

const ticketAAD = "ServerLoom Android / alert ticket v1"

type Distributor struct {
	URL    string `json:"url"`
	Public string `json:"public"`
	Auth   string `json:"auth"`
}
type Binding struct {
	Digest   string   `json:"digest"`
	ID       string   `json:"id"`
	Revision string   `json:"revision"`
	Pins     []string `json:"pins"`
}
type Pair struct {
	ID      string      `json:"id"`
	Key     string      `json:"key"`
	Created int64       `json:"created"`
	Base    string      `json:"base"`
	Topic   string      `json:"topic"`
	Token   string      `json:"token,omitempty"`
	Push    Distributor `json:"push"`
	Hosts   []Binding   `json:"hosts"`
}

func random(n int) []byte { b := make([]byte, n); rand.Read(b); return b }
func Token() string       { return encoding.EncodeToString(random(24)) }
func (p Pair) Digest(host string, port int, user string) string {
	mac := hmac.New(sha256.New, []byte(p.Key))
	fmt.Fprintf(mac, "binding-v1|%s|%d|%s", strings.Trim(strings.ToLower(host), "[]"), port, user)
	return encoding.EncodeToString(mac.Sum(nil))
}
func Create(base, token string, push Distributor) Pair {
	return Pair{ID: Token(), Key: encoding.EncodeToString(random(32)), Base: strings.TrimRight(strings.TrimSpace(base), "/"), Topic: "sl_" + Token(), Token: token, Push: push, Created: time.Now().Unix()}
}
func checkURL(value string, root bool) bool {
	u, err := url.Parse(value)
	return err == nil && len(value) <= 1024 && u.Scheme == "https" && u.Hostname() != "" && u.User == nil &&
		u.Fragment == "" && !u.ForceQuery && (!root || u.RawQuery == "") && !strings.Contains(u.Path, "..")
}
func (p Pair) Check() error {
	key, err := encoding.DecodeString(p.Key)
	if err != nil || len(key) != 32 || len(p.ID) != 32 || !topicRE.MatchString(p.Topic) || p.Created <= 0 || len(p.Hosts) < 1 || len(p.Hosts) > 100 {
		return errors.New("无效或过大的通知配对")
	}
	if p.Base != "" && !checkURL(p.Base, true) {
		return errors.New("请使用不带账号、查询参数的 HTTPS ntfy 服务地址")
	}
	if len(p.Token) > 512 || strings.ContainsAny(p.Token, "\r\n") || p.Token != "" && p.Base == "" {
		return errors.New("请核对 ntfy 访问令牌")
	}
	if p.Push.URL != "" {
		pub, e := encoding.DecodeString(strings.TrimRight(p.Push.Public, "="))
		auth, e2 := encoding.DecodeString(strings.TrimRight(p.Push.Auth, "="))
		if !checkURL(p.Push.URL, false) || e != nil || len(pub) != 65 || e2 != nil || len(auth) != 16 {
			return errors.New("无效的 UnifiedPush 端点")
		}
	}
	if p.Base == "" && p.Push.URL == "" {
		return errors.New("请提供 ntfy 收件箱或选择 UnifiedPush 分发器")
	}
	seen := map[string]bool{}
	for _, b := range p.Hosts {
		if len(b.Digest) != 43 || !idRE.MatchString(b.ID) || !idRE.MatchString(b.Revision) || seen[b.ID] || seen[b.Digest] || len(b.Pins) == 0 || len(b.Pins) > 20 {
			return errors.New("请先配置并核验配对目标")
		}
		seen[b.ID], seen[b.Digest] = true, true
		for _, pin := range b.Pins {
			if !pinRE.MatchString(pin) {
				return errors.New("请核对配对主机指纹")
			}
		}
	}
	return nil
}
func (p Pair) Fingerprint() string {
	digest := sha256.Sum256([]byte(p.ID + "|" + p.Key))
	return fmt.Sprintf("%X-%X-%X", digest[:3], digest[3:6], digest[6:9])
}
func gcm(key []byte) (cipher.AEAD, error) {
	c, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(c)
}
func ticketKey(pass string, salt []byte) (cipher.AEAD, error) {
	if len([]rune(pass)) < 12 || len(pass) > 256 {
		return nil, errors.New("配对口令至少需要 12 个字符，最多 256 字节")
	}
	key, err := scrypt.Key([]byte(pass), salt, 32768, 8, 1, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	return gcm(key)
}
func (p Pair) Ticket(pass string) ([]byte, error) {
	if err := p.Check(); err != nil {
		return nil, err
	}
	salt, iv := random(16), random(12)
	a, err := ticketKey(pass, salt)
	if err != nil {
		return nil, err
	}
	data, err := json.Marshal(p)
	if err != nil {
		return nil, err
	}
	defer clear(data)
	out := append(append([]byte("SLP1"), salt...), iv...)
	return a.Seal(out, iv, data, []byte(ticketAAD)), nil
}
func OpenTicket(raw []byte, pass string, now int64) (Pair, error) {
	var p Pair
	if len(raw) < 48 || len(raw) > 192*1024 || !bytes.Equal(raw[:4], []byte("SLP1")) {
		return p, errors.New("无效配对文件")
	}
	a, err := ticketKey(pass, raw[4:20])
	if err != nil {
		return p, err
	}
	plain, err := a.Open(nil, raw[20:32], raw[32:], []byte(ticketAAD))
	if err != nil {
		return p, errors.New("配对文件损坏或口令不匹配")
	}
	defer clear(plain)
	if json.Unmarshal(plain, &p) != nil {
		return p, errors.New("无效配对内容")
	}
	if p.Created < now-900 || p.Created > now+60 {
		return p, errors.New("配对已过期，请核对设备时钟或重新导出")
	}
	return p, p.Check()
}

type Event struct {
	Seq      int64    `json:"seq"`
	ID       string   `json:"id"`
	Revision string   `json:"revision"`
	Kind     string   `json:"kind"`
	Rule     string   `json:"rule"`
	Since    int64    `json:"since"`
	At       int64    `json:"at"`
	Value    *float64 `json:"value,omitempty"`
	High     *float64 `json:"high,omitempty"`
	Clear    *float64 `json:"clear,omitempty"`
	Source   string   `json:"source,omitempty"`
}
type Message struct {
	Pair   string  `json:"pair"`
	Epoch  string  `json:"epoch"`
	Sent   int64   `json:"sent"`
	State  string  `json:"state"`
	Open   int     `json:"open"`
	Gap    int64   `json:"gap,omitempty"`
	Events []Event `json:"events"`
}

func (p Pair) Encrypt(m Message) (string, error) {
	key, err := encoding.DecodeString(p.Key)
	if err != nil {
		return "", err
	}
	defer clear(key)
	a, err := gcm(key)
	if err != nil {
		return "", err
	}
	iv := random(12)
	m.Pair = p.ID
	plain, err := json.Marshal(m)
	if err != nil {
		return "", err
	}
	if len(plain) > 2600 {
		return "", errors.New("事件批次过大")
	}
	return "SL1." + encoding.EncodeToString(a.Seal(iv, iv, plain, []byte("ServerLoom alert v1|"+p.ID))), nil
}
func (p Pair) Decrypt(raw string, now int64) (Message, error) {
	var m Message
	errData := errors.New("通知验证未通过")
	if len(raw) > 3800 || !strings.HasPrefix(raw, "SL1.") {
		return m, errData
	}
	b, err := encoding.DecodeString(raw[4:])
	if err != nil || len(b) < 28 {
		return m, errData
	}
	key, err := encoding.DecodeString(p.Key)
	if err != nil {
		return m, errData
	}
	defer clear(key)
	a, err := gcm(key)
	if err != nil {
		return m, errData
	}
	plain, err := a.Open(nil, b[:12], b[12:], []byte("ServerLoom alert v1|"+p.ID))
	if err != nil || json.Unmarshal(plain, &m) != nil || m.Pair != p.ID || len(m.Epoch) != 32 || m.Sent < p.Created-60 || m.Sent > now+120 || m.Sent < now-7*86400 || len(m.Events) > 8 {
		return m, errData
	}
	if m.Open < 0 || m.Open > 1000 || m.Gap < 0 || m.Gap > m.Sent+60 {
		return Message{}, errData
	}
	switch m.State {
	case "paused", "offline", "idle", "online", "stale", "changed", "partial":
	default:
		return Message{}, errData
	}
	for _, e := range m.Events {
		match := false
		for _, h := range p.Hosts {
			if h.ID == e.ID && h.Revision == e.Revision {
				match = true
				break
			}
		}
		if !match || e.Seq < 1 || e.At > m.Sent+60 || e.At < p.Created-60 || e.Since <= 0 || e.Since > e.At || e.Kind != "alert" && e.Kind != "recovery" {
			return Message{}, errData
		}
		switch e.Rule {
		case "cpu", "memory", "disk", "rx", "tx", "query", "system", "network", "stale", "storage":
		default:
			return Message{}, errData
		}
	}
	return m, nil
}
