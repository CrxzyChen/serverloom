package mobilecore

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/pem"
	"slices"
	"strings"
	"testing"
	"unicode/utf8"

	"golang.org/x/crypto/ssh"
)

func TestEncryptedIdentities(t *testing.T) {
	_, ed, _ := ed25519.GenerateKey(rand.Reader)
	r, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	pass := "临时口令  sample  "
	for _, k := range []any{ed, r} {
		b, err := ssh.MarshalPrivateKeyWithPassphrase(k, "synthetic", []byte(pass))
		if err != nil {
			t.Fatal(err)
		}
		data := pem.EncodeToMemory(b)
		if _, err = PublicIdentity(data, ""); err == nil || !strings.Contains(err.Error(), "需要口令") {
			t.Fatal("expected a passphrase prompt")
		}
		if _, err = PublicIdentity(data, strings.TrimSpace(pass)); err == nil {
			t.Fatal("failed to preserve passphrase")
		}
		auth, err := signer(data, pass)
		if err != nil {
			t.Fatal(err)
		}
		sig, err := auth.Sign(rand.Reader, []byte("sample"))
		if err != nil || auth.PublicKey().Verify([]byte("sample"), sig) != nil {
			t.Fatal("bad signature")
		}
		clear(data)
	}
}
func TestHostKeyPreferenceOnlyReordersSupportedAlgorithms(t *testing.T) {
	private, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	key, err := ssh.NewPublicKey(&private.PublicKey)
	if err != nil {
		t.Fatal(err)
	}
	blob := base64.StdEncoding.EncodeToString(key.Marshal())
	pin := ssh.FingerprintSHA256(key)
	supported := []string{ssh.KeyAlgoED25519, ssh.KeyAlgoRSASHA512, ssh.KeyAlgoECDSA256, ssh.KeyAlgoRSASHA256}
	for _, e := range []endpoint{
		{Pins: []string{pin}},
		{HostBlobs: []string{blob}},
		{Pins: []string{"SHA256:" + strings.Repeat("A", 43)}, HostBlobs: []string{blob}},
		{Pins: []string{pin}, HostBlobs: []string{"!", "YWJj"}},
	} {
		if !slices.Equal(e.hostKeyAlgorithms(supported), supported) {
			t.Fatal("unverified or missing host keys affected negotiation")
		}
	}
	e := endpoint{Pins: []string{pin}, HostBlobs: []string{blob, blob}}
	want := []string{ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256, ssh.KeyAlgoED25519, ssh.KeyAlgoECDSA256}
	if got := e.hostKeyAlgorithms(supported); !slices.Equal(got, want) {
		t.Fatalf("RSA must use supported SHA-2 algorithms only, got %q", got)
	}
}

func TestTextWindow(t *testing.T) {
	b := []byte("服务端🧶日志\n测试")
	for i := 3; i < len(b)-3; i++ {
		left, _, err := textWindow(b[:i], 0, true)
		if err != nil || !utf8.Valid(left) {
			t.Fatalf("page %d", i)
		}
		right, start, err := textWindow(b[len(left):], int64(len(left)), false)
		if err != nil || int(start) != len(left) || string(left)+string(right) != string(b) {
			t.Fatalf("lost rune at %d", i)
		}
	}
	for _, bad := range [][]byte{{'a', 0xff}, {0, 1}, {0x80, 0x81, 0x82, 0x83, 'x'}, {0xf0, 0x80, 0x80, 0x80}} {
		if _, _, err := textWindow(bad, 500, true); err == nil {
			t.Fatal("nontext accepted")
		}
	}
	if raw, _, err := textWindow(nil, 0, false); err != nil || len(raw) != 0 {
		t.Fatal("empty file")
	}
}
func TestInputLimits(t *testing.T) {
	for _, p := range []string{"../etc", "/non/../canonical", "/a\u202e", "/x\nfile", "/tmp//name"} {
		if pathOK(p) {
			t.Fatal("unsafe directory")
		}
	}
	if _, err := historyRequest("disk", "relative", 100, 200); err == nil {
		t.Fatal("invalid disk")
	}
	if _, err := historyRequest("cpu", "", 100, 100+604801); err == nil {
		t.Fatal("too long")
	}
	if _, err := historyRequest("rx", "lo", 100, 200); err == nil {
		t.Fatal("loopback")
	}
	if _, err := historyRequest("unknown", "", 100, 200); err == nil {
		t.Fatal("unknown metric")
	}
}
