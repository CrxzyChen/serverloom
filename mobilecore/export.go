package mobilecore

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"unicode/utf16"
	"unicode/utf8"

	"golang.org/x/crypto/scrypt"
	"golang.org/x/crypto/ssh"
)

// EncodeBundle emits the desktop's v1 envelope. Only connection metadata
// and authenticated host public keys are portable. This path cannot read
// the Android vault, and never serializes the input object verbatim.
func EncodeBundle(raw string, password string, notes bool) ([]byte, error) {
	n := len(utf16.Encode([]rune(password)))
	if n < 10 || n > 256 || !utf8.ValidString(password) {
		return nil, errors.New("连接包口令应为 10–256 个字符，保留空格")
	}
	var input []endpoint
	if len(raw) > 12<<20 || !utf8.ValidString(raw) || json.Unmarshal([]byte(raw), &input) != nil || len(input) < 1 || len(input) > 100 {
		return nil, errors.New("请选择 1–100 台服务器，连接包过大时请分批导出")
	}
	rows := make([]any, 0, len(input))
	seen := make(map[string]bool)
	for i, c := range input {
		if err := c.validate(); err != nil {
			return nil, fmt.Errorf("第 %d 项：%w", i+1, err)
		}
		id := fmt.Sprintf("%s|%d|%s", c.Host, c.Port, c.User)
		if seen[id] {
			return nil, errors.New("连接包中存在重复连接")
		}
		seen[id] = true
		cfg := map[string]any{"name": c.Name, "host": c.Host, "user": c.User, "port": c.Port, "group": c.Group, "authType": "privateKey"}
		if notes && c.Notes != "" {
			if len(utf16.Encode([]rune(c.Notes))) > 2000 {
				return nil, errors.New("备注超过桌面版 2000 字符上限")
			}
			cfg["notes"] = c.Notes
		}
		if len(c.HostBlobs) > 20 {
			return nil, errors.New("主机公钥数量超限")
		}
		keys := make([]any, 0, len(c.HostBlobs))
		for _, v := range c.HostBlobs {
			blob, e := unbase(v, 12288)
			public, err := ssh.ParsePublicKey(blob)
			if e != nil || err != nil || !slices.Contains(c.Pins, ssh.FingerprintSHA256(public)) {
				return nil, fmt.Errorf("第 %d 项主机公钥未通过已固定指纹核验", i+1)
			}
			keys = append(keys, map[string]string{"type": public.Type(), "data": v})
		}
		rows = append(rows, map[string]any{"config": cfg, "hostKeys": keys})
	}
	plain, err := json.Marshal(map[string]any{"version": 1, "servers": rows})
	defer clear(plain)
	if err != nil || len(plain) > 6<<20 {
		return nil, errors.New("请分批导出连接包")
	}
	salt, iv := make([]byte, 16), make([]byte, 12)
	rand.Read(salt)
	rand.Read(iv)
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
	data := g.Seal(nil, iv, plain, []byte("Servers migration v1 / scrypt-32768-8-1 / AES-256-GCM"))
	split := len(data) - g.Overhead()
	b := base64.StdEncoding.EncodeToString
	return json.Marshal(map[string]any{"format": "servers-encrypted", "version": 1, "salt": b(salt), "iv": b(iv), "tag": b(data[split:]), "data": b(data[:split])})
}
