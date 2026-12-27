package mobilecore

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	wire "encoding/binary"
	"encoding/json"
	"errors"
	"net"
	"strings"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

func exampleQR(t *testing.T) string {
	t.Helper()
	pub, _, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	key, err := ssh.NewPublicKey(pub)
	if err != nil {
		t.Fatal(err)
	}
	return migrationSubsystem + ":192.168.30.2:56123:" +
		base64.RawURLEncoding.EncodeToString(key.Marshal()) + ":" +
		base64.RawURLEncoding.EncodeToString(bytes.Repeat([]byte{'x'}, 32))
}

func TestLanQRIsBoundToAPrivateLiteral(t *testing.T) {
	qr := exampleQR(t)
	p, err := parseOffer(qr)
	if err != nil || p.address != "192.168.30.2:56123" {
		t.Fatal("refused valid offer")
	}
	for _, host := range []string{"localhost", "0.0.0.0", "192.168.030.2", "127.0.0.1", "169.254.1.2", "172.32.99.2", "example.com", "203.0.113.1", "::1", "[::ffff:10.0.0.4]"} {
		if _, err := parseOffer(strings.Replace(qr, "192.168.30.2", host, 1)); err == nil {
			t.Errorf("accepted %q", host)
		}
	}
	for _, invalid := range []string{qr + " ", qr + ":extra", qr[:len(qr)-1], qr + "\n", qr[1:], "https://example.invalid", strings.Repeat(":", 8192),
		strings.Replace(qr, ":56123:", ":22:", 1), strings.Replace(qr, ":56123:", ":65536:", 1),
		strings.Replace(qr, ":56123:", ":056123:", 1), strings.Replace(qr, ":56123:", ":56123:!", 1)} {
		if _, err := parseOffer(invalid); !errors.Is(err, badPairing) {
			t.Fatal("invalid QR admitted")
		}
	}
}

func TestLanReadBoundedAndAuthenticated(t *testing.T) {
	p, err := parseOffer(exampleQR(t))
	if err != nil {
		t.Fatal(err)
	}
	bundle, err := EncodeBundle(toJSON([]endpoint{
		{Name: "alpha", User: "first", Host: "one.invalid", Port: 22, AuthType: "sshAgent"},
		{Name: "beta", User: "second", Host: "two.invalid", Port: 2200, AuthType: "sshAgent"},
	}), p.ticket, false)
	if err != nil {
		t.Fatal(err)
	}
	header := make([]byte, 47)
	copy(header[4:], p.ticket)
	for _, n := range []uint32{0, 12*1024*1024 + 1, 0xffffffff} {
		wire.BigEndian.PutUint32(header, n)
		if _, err := readTransfer(bytes.NewReader(header)); err == nil || errors.Is(err, lostPairing) {
			t.Fatal("size was not rejected up front")
		}
	}
	wire.BigEndian.PutUint32(header, uint32(len(bundle)))
	frame := append(header, bundle...)
	for _, n := range []int{0, 8, 46, len(frame) - 1} {
		if _, err := readTransfer(bytes.NewReader(frame[:n])); !errors.Is(err, lostPairing) {
			t.Fatal("truncation accepted")
		}
	}
	result, err := readTransfer(bytes.NewReader(frame))
	var rows []endpoint
	if err != nil || json.Unmarshal([]byte(result), &rows) != nil || len(rows) != 2 {
		t.Fatal("valid frame lost")
	}
	frame[5] = 'A'
	if _, err := readTransfer(bytes.NewReader(frame)); err == nil {
		t.Fatal("bad password accepted")
	}
	frame[5] = p.ticket[1]
	frame[len(frame)-4] ^= 1
	if _, err := readTransfer(bytes.NewReader(frame)); err == nil {
		t.Fatal("tampered packet accepted")
	}
}

// A wrong key must fail before the phone presents the ticket, even if a
// different SSH server occupies the port from an expired QR.
func TestLanRejectsDifferentDesktopBeforeAuthentication(t *testing.T) {
	p, err := parseOffer(exampleQR(t))
	if err != nil {
		t.Fatal(err)
	}
	_, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(priv)
	if err != nil {
		t.Fatal(err)
	}
	attempt := make(chan struct{}, 1)
	srv := &ssh.ServerConfig{PasswordCallback: func(ssh.ConnMetadata, []byte) (*ssh.Permissions, error) {
		attempt <- struct{}{}
		return nil, errors.New("unexpected ticket")
	}}
	srv.AddHostKey(signer)
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	finished := make(chan struct{})
	go func() {
		defer close(finished)
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
		_, _, _, _ = ssh.NewServerConn(conn, srv)
	}()
	r := NewLanReceiver()
	defer r.Close()
	_, err = r.connect(p, func(ctx context.Context, network, address string) (net.Conn, error) {
		if address != p.address || network != "tcp4" {
			t.Fatal("wrong target")
		}
		return new(net.Dialer).DialContext(ctx, network, listener.Addr().String())
	})
	if err == nil || strings.Contains(err.Error(), p.ticket) {
		t.Fatal("accepted replacement or exposed ticket")
	}
	<-finished
	if len(attempt) != 0 {
		t.Fatal("untrusted endpoint received an authentication attempt")
	}
}

func TestLanCancellationInterruptsDial(t *testing.T) {
	p, err := parseOffer(exampleQR(t))
	if err != nil {
		t.Fatal(err)
	}
	r := NewLanReceiver()
	started := make(chan struct{})
	done := make(chan error, 1)
	go func() {
		_, err := r.connect(p, func(ctx context.Context, _, _ string) (net.Conn, error) {
			close(started)
			<-ctx.Done()
			return nil, ctx.Err()
		})
		done <- err
	}()
	<-started
	r.Close()
	r.Close()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("cancelled dial succeeded")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("dial did not stop")
	}
	if _, err := r.Receive(); err == nil {
		t.Fatal("no approved connection")
	}
	if _, err := r.Connect(exampleQR(t)); err == nil {
		t.Fatal("receiver reused")
	}
}
