package mobilecore

import (
	"context"
	"encoding/base64"
	wire "encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

const migrationSubsystem = "nodetern-migration-v1"

var (
	badPairing  = errors.New("请扫描巡燕桌面版新生成的局域网迁移二维码")
	lostPairing = errors.New("配对已取消、过期或连接中断，请在电脑上重新生成二维码")
)

type offer struct {
	address string
	key     ssh.PublicKey
	ticket  string
}

func tokenBytes(encoded string, size int) ([]byte, bool) {
	if len(encoded) != base64.RawURLEncoding.EncodedLen(size) {
		return nil, false
	}
	b, err := base64.RawURLEncoding.Strict().DecodeString(encoded)
	return b, err == nil && len(b) == size
}

// No general URLs, DNS, redirects, zone IDs, loopback, or shell commands.
func parseOffer(value string) (offer, error) {
	var none offer
	if len(value) > 180 {
		return none, badPairing
	}
	fields := strings.Split(value, ":")
	if len(fields) != 5 || fields[0] != migrationSubsystem {
		return none, badPairing
	}
	address, err := netip.ParseAddrPort(fields[1] + ":" + fields[2])
	if err != nil || !address.Addr().Is4() || !address.Addr().IsPrivate() ||
		address.Port() < 1024 || fields[2] != strconv.Itoa(int(address.Port())) {
		return none, badPairing
	}
	blob, ok := tokenBytes(fields[3], 51)
	if !ok {
		return none, badPairing
	}
	key, err := ssh.ParsePublicKey(blob)
	if err != nil || key.Type() != ssh.KeyAlgoED25519 {
		return none, badPairing
	}
	if _, ok := tokenBytes(fields[4], 32); !ok {
		return none, badPairing
	}
	return offer{address.String(), key, fields[4]}, nil
}

// LanReceiver owns one short-lived desktop connection. Close can interrupt either
// step from the UI thread, including a pending TCP dial or SSH key exchange.
type LanReceiver struct {
	mu              sync.Mutex
	started, closed bool
	cancel          context.CancelFunc
	conn            net.Conn
	channel         ssh.Channel
}

func NewLanReceiver() *LanReceiver { return &LanReceiver{} }

func (r *LanReceiver) Close() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.closed = true
	if r.cancel != nil {
		r.cancel()
	}
	if r.conn != nil {
		r.conn.Close()
	}
	r.conn, r.channel = nil, nil
}

// Connect authenticates the specific ephemeral desktop key BEFORE presenting
// the QR ticket. Only a display code is returned while waiting for approval.
func (r *LanReceiver) Connect(value string) (string, error) {
	p, err := parseOffer(value)
	if err != nil {
		return "", err
	}
	return r.connect(p, (&net.Dialer{Timeout: 8 * time.Second}).DialContext)
}

func (r *LanReceiver) connect(p offer, dial func(context.Context, string, string) (net.Conn, error)) (code string, err error) {
	r.mu.Lock()
	if r.started || r.closed {
		r.mu.Unlock()
		return "", lostPairing
	}
	r.started = true
	ctx, cancel := context.WithCancel(context.Background())
	r.cancel = cancel
	r.mu.Unlock()
	defer func() {
		cancel()
		if err != nil {
			r.Close()
		}
	}()
	conn, err := dial(ctx, "tcp4", p.address)
	if err != nil {
		return "", errors.New("无法连接电脑，请检查同一局域网、电脑网卡与防火墙，或重新生成二维码")
	}
	r.mu.Lock()
	if r.closed {
		r.mu.Unlock()
		conn.Close()
		return "", lostPairing
	}
	r.conn = conn
	r.mu.Unlock()
	deadline := time.Now().Add(2 * time.Minute)
	if conn.SetDeadline(time.Now().Add(10*time.Second)) != nil {
		return "", lostPairing
	}
	c, chans, reqs, err := ssh.NewClientConn(conn, p.address, &ssh.ClientConfig{
		User:              "nodetern",
		HostKeyAlgorithms: []string{ssh.KeyAlgoED25519},
		HostKeyCallback:   ssh.FixedHostKey(p.key),
		Auth:              []ssh.AuthMethod{ssh.Password(p.ticket)},
	})
	if err != nil {
		return "", errors.New("电脑身份或配对凭据无法核验，请重新扫描电脑上的二维码")
	}
	client := ssh.NewClient(c, chans, reqs)
	ch, requests, err := client.OpenChannel("session", nil)
	if err != nil {
		return "", lostPairing
	}
	go ssh.DiscardRequests(requests)
	ok, err := ch.SendRequest("subsystem", true, ssh.Marshal(struct{ Name string }{migrationSubsystem}))
	if err != nil || !ok {
		return "", lostPairing
	}
	var digits [6]byte
	if _, err = io.ReadFull(ch, digits[:]); err != nil {
		return "", lostPairing
	}
	for _, v := range digits {
		if v < '0' || v > '9' {
			return "", lostPairing
		}
	}
	if conn.SetDeadline(deadline) != nil {
		return "", lostPairing
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed {
		return "", lostPairing
	}
	r.channel = ch
	return string(digits[:]), nil
}

// Receive reuses the authenticated .servers parser. No temporary file or
// passphrase reaches Android storage, and receipt does not imply user consent.
func (r *LanReceiver) Receive() (string, error) {
	r.mu.Lock()
	ch := r.channel
	r.channel = nil
	r.mu.Unlock()
	if ch == nil {
		return "", lostPairing
	}
	defer r.Close()
	data, err := readTransfer(ch)
	if err != nil {
		return "", err
	}
	if _, err = ch.Write([]byte{1}); err != nil {
		return "", lostPairing
	}
	return data, nil
}

func readTransfer(src io.Reader) (string, error) {
	var header [47]byte
	defer clear(header[:])
	if _, err := io.ReadFull(src, header[:]); err != nil {
		return "", lostPairing
	}
	size := wire.BigEndian.Uint32(header[:4])
	phrase := string(header[4:])
	if _, ok := tokenBytes(phrase, 32); !ok || size == 0 || size > 12*1024*1024 {
		return "", errors.New("收到的连接包格式或大小无效")
	}
	bundle := make([]byte, size)
	defer clear(bundle)
	if _, err := io.ReadFull(src, bundle); err != nil {
		return "", lostPairing
	}
	return DecodeBundle(bundle, phrase)
}
