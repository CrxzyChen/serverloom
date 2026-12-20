package mobilecore

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

// Link is single-use and belongs to one immutable connection snapshot. Close
// interrupts a dial, handshake, collector request, file operation or terminal.
// Except Close, ReadTerminal and WriteTerminal, calls are serialized by the UI.
type Link struct {
	target       endpoint
	ctx          context.Context
	cancel       context.CancelFunc
	mu           sync.Mutex
	started      bool
	wire         net.Conn
	ssh          *ssh.Client
	files        *sftp.Client
	listing      []os.FileInfo
	directory    string
	terminal     *ssh.Session
	input        io.WriteCloser
	output       *io.PipeReader
	file         *sftp.File
	upload       *uploadState
	filePath     string
	signature    string
	offset, size int64
}

func NewLink(raw string) (*Link, error) {
	var target endpoint
	if json.Unmarshal([]byte(raw), &target) != nil {
		return nil, errors.New("无效的服务器配置")
	}
	if err := target.validate(); err != nil {
		return nil, err
	}
	target.Key = ""
	target.Notes = ""
	ctx, cancel := context.WithCancel(context.Background())
	return &Link{target: target, ctx: ctx, cancel: cancel}, nil
}
func (l *Link) Close() {
	l.cancel()
	l.mu.Lock()
	wire, out := l.wire, l.output
	l.mu.Unlock()
	if wire != nil {
		_ = wire.Close()
	}
	if out != nil {
		_ = out.Close()
	}
}

// The desktop and mobile SSH clients can prefer different keys on the same
// server. Move only algorithms for pinned public keys to the front of the
// supported list. Neither a hint nor the negotiated algorithm grants trust.
func (e endpoint) hostKeyAlgorithms(supported []string) []string {
	if len(e.Pins) == 0 || len(e.HostBlobs) == 0 || len(e.HostBlobs) > 20 {
		return supported
	}
	preferred := make(map[string]bool)
	for _, encoded := range e.HostBlobs {
		blob, err := unbase(encoded, 12288)
		if err != nil {
			continue
		}
		key, err := ssh.ParsePublicKey(blob)
		if err != nil || !slices.Contains(e.Pins, ssh.FingerprintSHA256(key)) {
			continue
		}
		switch key.Type() {
		case ssh.KeyAlgoRSA:
			preferred[ssh.KeyAlgoRSASHA256] = true
			preferred[ssh.KeyAlgoRSASHA512] = true
		case ssh.CertAlgoRSAv01:
			preferred[ssh.CertAlgoRSASHA256v01] = true
			preferred[ssh.CertAlgoRSASHA512v01] = true
		default:
			preferred[key.Type()] = true
		}
	}
	order := make([]string, 0, len(supported))
	for _, first := range []bool{true, false} {
		for _, algo := range supported {
			if preferred[algo] == first {
				order = append(order, algo)
			}
		}
	}
	return order
}

func (l *Link) connect(probe bool, key []byte, pass string) (string, error) {
	l.mu.Lock()
	if l.started {
		l.mu.Unlock()
		return "", errors.New("请重新建立 SSH 会话")
	}
	l.started = true
	l.mu.Unlock()
	e := l.target
	address := net.JoinHostPort(e.Host, strconv.Itoa(e.Port))
	var auth []ssh.AuthMethod
	if !probe {
		if e.User == "" {
			return "", errors.New("请先设置 SSH 用户名")
		}
		if len(e.Pins) == 0 {
			return "", errors.New("请先核对并信任主机指纹")
		}
		s, err := signer(key, pass)
		if err != nil {
			return "", err
		}
		auth = []ssh.AuthMethod{ssh.PublicKeys(s)}
	}
	var fp string
	var algo string
	var blob string
	rejectProbe := errors.New("fingerprint probe complete")
	rejectPin := errors.New("主机指纹已变更，已阻止连接，请独立核实后更新")
	supported := ssh.SupportedAlgorithms()
	config := &ssh.ClientConfig{
		User: e.User, Auth: auth, HostKeyAlgorithms: e.hostKeyAlgorithms(supported.HostKeys),
		Config: ssh.Config{KeyExchanges: supported.KeyExchanges, Ciphers: supported.Ciphers, MACs: supported.MACs},
		HostKeyCallback: func(_ string, _ net.Addr, p ssh.PublicKey) error {
			fp = ssh.FingerprintSHA256(p)
			algo = p.Type()
			if probe {
				blob = base64.StdEncoding.EncodeToString(p.Marshal())
				return rejectProbe
			}
			if !slices.Contains(e.Pins, fp) {
				return rejectPin
			}
			return nil
		},
	}
	ctx, cancel := context.WithTimeout(l.ctx, 9*time.Second)
	defer cancel()
	wire, err := (&net.Dialer{KeepAlive: 20 * time.Second}).DialContext(ctx, "tcp", address)
	if err != nil {
		return "", safeNet(err)
	}
	l.mu.Lock()
	l.wire = wire
	l.mu.Unlock()
	if l.ctx.Err() != nil {
		l.Close()
		return "", errors.New("已取消")
	}
	deadline, _ := ctx.Deadline()
	_ = wire.SetDeadline(deadline)
	conn, ch, req, err := ssh.NewClientConn(wire, address, config)
	if err != nil {
		l.Close()
		if probe && fp != "" && errors.Is(err, rejectProbe) {
			return toJSON(map[string]string{"fingerprint": fp, "algorithm": algo, "hostBlob": blob}), nil
		}
		if errors.Is(err, rejectPin) {
			return "", rejectPin
		}
		if strings.Contains(err.Error(), "unable to authenticate") {
			return "", errors.New("SSH 公钥认证失败，请核对用户名和授权公钥")
		}
		if strings.Contains(err.Error(), "no common algorithm") {
			return "", errors.New("SSH 算法不兼容，未启用过时算法")
		}
		return "", safeNet(err)
	}
	if probe {
		l.Close()
		return "", errors.New("未取得可信主机指纹")
	}
	_ = wire.SetDeadline(time.Time{})
	l.ssh = ssh.NewClient(conn, ch, req)
	return fp, nil
}

func safeNet(err error) error {
	var ne net.Error
	var dns *net.DNSError
	switch {
	case errors.Is(err, context.Canceled):
		return errors.New("检查已取消")
	case errors.As(err, &dns):
		return errors.New("无法解析主机名，请检查 DNS 或 VPN")
	case errors.As(err, &ne) && ne.Timeout(), errors.Is(err, context.DeadlineExceeded):
		return errors.New("SSH 连接或查询超时")
	case errors.Is(err, os.ErrPermission), strings.Contains(err.Error(), "Permission denied"):
		return errors.New("访问被拒绝，请核对服务器或本机网络权限")
	default:
		return errors.New("SSH 连接中断或目标不可达，请检查网络、端口和 VPN")
	}
}

// Probe stops before user authentication. Its result is never auto-enrolled.
func (l *Link) Probe() (string, error)                          { return l.connect(true, nil, "") }
func (l *Link) Connect(key []byte, pass string) (string, error) { return l.connect(false, key, pass) }
func (l *Link) deadline(duration time.Duration) error {
	if l.ctx.Err() != nil || l.ssh == nil {
		return errors.New("连接已断开")
	}
	return l.wire.SetDeadline(time.Now().Add(duration))
}

func (l *Link) OpenTerminal(cols, rows int) error {
	if l.terminal != nil || l.files != nil {
		return errors.New("会话已被占用")
	}
	if !validSize(cols, rows) {
		return errors.New("终端尺寸无效")
	}
	if err := l.deadline(10 * time.Second); err != nil {
		return err
	}
	s, err := l.ssh.NewSession()
	if err != nil {
		return safeNet(err)
	}
	reader, writer := io.Pipe()
	s.Stdout = writer
	s.Stderr = writer
	input, err := s.StdinPipe()
	if err != nil {
		return safeNet(err)
	}
	if err = s.RequestPty("xterm-256color", rows, cols, ssh.TerminalModes{ssh.ECHO: 1, ssh.TTY_OP_ISPEED: 14400, ssh.TTY_OP_OSPEED: 14400}); err != nil {
		return errors.New("远端拒绝分配交互终端")
	}
	if err = s.Shell(); err != nil {
		return errors.New("远端拒绝启动 shell")
	}
	_ = l.wire.SetDeadline(time.Time{})
	l.mu.Lock()
	l.terminal = s
	l.input = input
	l.output = reader
	l.mu.Unlock()
	if l.ctx.Err() != nil {
		l.Close()
		return errors.New("已断开 SSH 会话")
	}
	go func() {
		_ = s.Wait()
		_ = writer.Close()
		_ = l.wire.Close()
	}()
	return nil
}
func validSize(cols, rows int) bool { return cols >= 2 && cols <= 1000 && rows >= 1 && rows <= 500 }
func (l *Link) Resize(cols, rows int) error {
	if !validSize(cols, rows) || l.terminal == nil {
		return errors.New("终端尚未初始化")
	}
	if err := l.terminal.WindowChange(rows, cols); err != nil {
		return safeNet(err)
	}
	return nil
}
func (l *Link) ReadTerminal() ([]byte, error) {
	if l.output == nil {
		return nil, errors.New("终端尚未初始化")
	}
	buf := make([]byte, 16384)
	n, err := l.output.Read(buf)
	if n > 0 {
		return buf[:n], nil
	}
	if err == io.EOF {
		return nil, nil
	}
	if err != nil {
		return nil, safeNet(err)
	}
	return nil, nil
}
func (l *Link) WriteTerminal(data []byte) error {
	if len(data) > 65536 || l.input == nil {
		return errors.New("终端输入已拒绝")
	}
	_ = l.wire.SetWriteDeadline(time.Now().Add(10 * time.Second))
	defer l.wire.SetWriteDeadline(time.Time{})
	n, err := l.input.Write(data)
	if err != nil || n != len(data) {
		return fmt.Errorf("输入未确认，已停止重试")
	}
	return nil
}
