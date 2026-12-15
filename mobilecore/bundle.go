// Package mobilecore provides the bounded, non-UI portion of NodeTern for Android.
// Its exported surface is deliberately limited to types supported by gomobile bind.
package mobilecore

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"net"
	"regexp"
	"strings"
	"unicode/utf16"
	"unicode/utf8"

	"golang.org/x/crypto/scrypt"
	"golang.org/x/crypto/ssh"
)

var hostRE = regexp.MustCompile("^[a-zA-Z0-9:.\\[\\]-]+$")
var userRE = regexp.MustCompile("^[a-zA-Z_][a-zA-Z0-9_.-]*[$]?$")
var pinRE = regexp.MustCompile("^SHA256:[0-9A-Za-z+/]{43}$")
var badLabel = regexp.MustCompile("[\\x00-\\x1f\\x7f-\\x9f\u061c\u200e\u200f\u2028-\u202e\u2066-\u2069]")

type endpoint struct {
	Name      string   `json:"name"`
	Host      string   `json:"host"`
	User      string   `json:"user"`
	Port      int      `json:"port"`
	Group     string   `json:"group"`
	Pins      []string `json:"pins"`
	HostBlobs []string `json:"hostBlobs,omitempty"`
	AuthType  string   `json:"authType,omitempty"`
	Key       string   `json:"key,omitempty"`
	Notes     string   `json:"notes,omitempty"`
}

func (e *endpoint) validate() error {
	e.Host = strings.ToLower(strings.TrimSpace(e.Host))
	e.Name, e.Group, e.User = strings.TrimSpace(e.Name), strings.TrimSpace(e.Group), strings.TrimSpace(e.User)
	if strings.HasPrefix(e.Host, "[") && strings.HasSuffix(e.Host, "]") {
		e.Host = e.Host[1 : len(e.Host)-1]
	}
	if e.Name == "" || len(utf16.Encode([]rune(e.Name))) > 80 || len(utf16.Encode([]rune(e.Group))) > 40 ||
		badLabel.MatchString(e.Name+e.Group) || len(e.Host) > 253 || !hostRE.MatchString(e.Host) ||
		strings.HasPrefix(e.Host, "-") || strings.ContainsAny(e.Host, "[]") || (strings.Contains(e.Host, ":") && net.ParseIP(e.Host) == nil) ||
		(e.User != "" && !userRE.MatchString(e.User)) || len(e.User) > 64 || e.Port < 1 || e.Port > 65535 ||
		len(e.Pins) > 20 || len(e.Notes) > 8000 {
		return errors.New("请检查名称、地址、SSH 用户名和端口")
	}
	for _, pin := range e.Pins {
		if !pinRE.MatchString(pin) {
			return errors.New("主机指纹格式错误")
		}
	}
	return nil
}

func toJSON(v any) string { b, _ := json.Marshal(v); return string(b) }
func unbase(s string, max int) ([]byte, error) {
	if len(s) > max*4/3+4 {
		return nil, errors.New("内容超过大小上限")
	}
	b, err := base64.StdEncoding.Strict().DecodeString(s)
	if err != nil || len(b) > max || base64.StdEncoding.EncodeToString(b) != s {
		return nil, errors.New("连接包编码无效")
	}
	return b, nil
}

type envelope struct {
	Format              string
	Version             int
	Salt, IV, Tag, Data string
}

func unwrap(raw []byte, password string) ([]byte, error) {
	var v envelope
	n := len(utf16.Encode([]rune(password)))
	if n < 10 || n > 256 {
		return nil, errors.New("连接包口令应为 10–256 个字符，保留空格")
	}
	if len(raw) > 12<<20 || !utf8.Valid(raw) || json.Unmarshal(raw, &v) != nil || v.Format != "servers-encrypted" || v.Version != 1 {
		return nil, errors.New("请选择 .servers v1 加密包（最大 12 MiB）")
	}
	salt, _ := unbase(v.Salt, 16)
	iv, _ := unbase(v.IV, 12)
	tag, _ := unbase(v.Tag, 16)
	data, err := unbase(v.Data, 6<<20)
	if err != nil || len(salt) != 16 || len(iv) != 12 || len(tag) != 16 {
		return nil, errors.New("连接包格式错误")
	}
	key, err := scrypt.Key([]byte(password), salt, 32768, 8, 1, 32)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	ciphertext := append(data, tag...)
	for _, name := range []string{"Servers", "ServerLoom"} {
		plain, err := g.Open(nil, iv, ciphertext, []byte(name+" migration v1 / scrypt-32768-8-1 / AES-256-GCM"))
		if err == nil {
			return plain, nil
		}
	}
	return nil, errors.New("口令错误或连接包已损坏")
}

// DecodeBundle verifies both historical AADs before parsing any connection.
// Imported pins never become trusted until the user accepts the preview.
func DecodeBundle(raw []byte, password string) (string, error) {
	plain, err := unwrap(raw, password)
	if err != nil {
		return "", err
	}
	defer clear(plain)
	var payload struct {
		Version int
		Servers []struct {
			Config     endpoint
			PrivateKey string
			HostKeys   []struct {
				Type, Data string
				Revoked    bool
			}
		}
	}
	if !utf8.Valid(plain) || json.Unmarshal(plain, &payload) != nil || payload.Version != 1 || len(payload.Servers) < 1 || len(payload.Servers) > 100 {
		return "", errors.New("连接包应包含 1–100 台服务器")
	}
	rows := make([]endpoint, 0, len(payload.Servers))
	seen := make(map[string]bool)
	for i, item := range payload.Servers {
		e := item.Config
		e.Key = ""
		e.Pins = []string{}
		e.HostBlobs = nil
		if err := e.validate(); err != nil {
			return "", fmt.Errorf("第 %d 项：%w", i+1, err)
		}
		id := fmt.Sprintf("%s|%d|%s", e.Host, e.Port, e.User)
		if seen[id] {
			return "", errors.New("连接包中存在重复连接")
		}
		seen[id] = true
		switch e.AuthType {
		case "sshAgent", "privateKey", "unspecified", "":
		default:
			return "", errors.New("未知 SSH 认证类型")
		}
		if item.PrivateKey != "" {
			k, err := unbase(item.PrivateKey, 65536)
			if err != nil || e.AuthType != "privateKey" {
				return "", errors.New("连接包私钥无效")
			}
			block, _ := pem.Decode(k)
			clear(k)
			if block == nil || !strings.HasSuffix(block.Type, "PRIVATE KEY") {
				return "", errors.New("连接包私钥内容异常")
			}
			clear(block.Bytes)
			e.Key = item.PrivateKey
		}
		if len(item.HostKeys) > 20 {
			return "", errors.New("单台服务器的主机指纹过多")
		}
		for _, entry := range item.HostKeys {
			blob, err := unbase(entry.Data, 12288)
			key, parseErr := ssh.ParsePublicKey(blob)
			if err != nil || parseErr != nil || entry.Revoked || entry.Type != key.Type() {
				return "", errors.New("包含已撤销或格式错误的主机密钥")
			}
			e.Pins = append(e.Pins, ssh.FingerprintSHA256(key))
			e.HostBlobs = append(e.HostBlobs, entry.Data)
		}
		rows = append(rows, e)
	}
	return toJSON(rows), nil
}

// GenerateIdentity returns a private OpenSSH Ed25519 key for immediate wrapping
// by the Android device vault. The public part alone may be shared.
func GenerateIdentity() (string, error) {
	public, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return "", err
	}
	defer clear(private)
	block, err := ssh.MarshalPrivateKey(private, "NodeTern Android")
	if err != nil {
		return "", err
	}
	defer clear(block.Bytes)
	pub, err := ssh.NewPublicKey(public)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]string{"key": base64.StdEncoding.EncodeToString(pem.EncodeToMemory(block)), "publicKey": strings.TrimSpace(string(ssh.MarshalAuthorizedKey(pub)))}), nil
}

func signer(key []byte, pass string) (ssh.Signer, error) {
	if len(key) == 0 {
		return nil, errors.New("请先为手机配置 SSH 私钥")
	}
	if len(key) > 65536 {
		return nil, errors.New("私钥超过 64 KiB")
	}
	var s ssh.Signer
	var err error
	if pass != "" {
		s, err = ssh.ParsePrivateKeyWithPassphrase(key, []byte(pass))
	} else {
		s, err = ssh.ParsePrivateKey(key)
	}
	var missing *ssh.PassphraseMissingError
	if errors.As(err, &missing) {
		return nil, errors.New("私钥需要口令，请在连接前解锁")
	}
	if err != nil {
		return nil, errors.New("私钥格式不受支持或口令不正确")
	}
	switch s.PublicKey().Type() {
	case ssh.KeyAlgoED25519, ssh.KeyAlgoRSA, ssh.KeyAlgoECDSA256, ssh.KeyAlgoECDSA384, ssh.KeyAlgoECDSA521:
	default:
		return nil, errors.New("不支持此密钥算法")
	}
	return s, nil
}

func PublicIdentity(key []byte, pass string) (string, error) {
	s, err := signer(key, pass)
	if err != nil {
		return "", err
	}
	return strings.TrimSpace(string(ssh.MarshalAuthorizedKey(s.PublicKey()))), nil
}

func CheckTarget(raw string) (string, error) {
	var e endpoint
	if err := json.Unmarshal([]byte(raw), &e); err != nil {
		return "", errors.New("连接格式错误")
	}
	if err := e.validate(); err != nil {
		return "", err
	}
	return toJSON(e), nil
}
