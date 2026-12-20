// Package testhost is a loopback-only fixture. It never starts a system shell,
// executes input, reads a real home directory, or exposes the device filesystem.
package testhost

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"math"
	"net"
	"os"
	"os/exec"
	"path"
	"strings"
	"sync/atomic"
	"testing/fstest"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/serviceview"
	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

type Host struct {
	net.Listener
	Key          []byte
	Pin          string
	port         int
	hostKey      ssh.PublicKey
	Login        atomic.Int32
	Checks       atomic.Int32
	Shells       atomic.Int32
	Commands     atomic.Int32
	ServiceReads atomic.Int32
	dockerReads  atomic.Int32
	serviceCycle atomic.Int32
	cycle        atomic.Int32
	writable     sftp.Handlers
	query        func([]byte) ([]byte, error)
}

func Start(port int) (*Host, error) {
	return StartWithQuery(port, nil)
}

// StartMultiKey also offers ECDSA, while the desktop bundle pins only Ed25519.
func StartMultiKey(port int) (*Host, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	extra, err := ssh.NewSignerFromKey(key)
	if err != nil {
		return nil, err
	}
	return StartWithQuery(port, nil, extra)
}

// StartWithQuery substitutes a fixed collector JSON transport in the Linux
// contract test. A remote client cannot select a program, argument or path.
func StartWithQuery(port int, query func([]byte) ([]byte, error), extra ...ssh.Signer) (*Host, error) {
	_, id, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	_, private, _ := ed25519.GenerateKey(rand.Reader)
	signer, _ := ssh.NewSignerFromKey(private)
	auth, _ := ssh.NewSignerFromKey(id)
	key, _ := ssh.MarshalPrivateKey(id, "NodeTern isolated test")
	l, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		return nil, err
	}
	h := &Host{Listener: l, Key: pem.EncodeToMemory(key), Pin: ssh.FingerprintSHA256(signer.PublicKey()), port: l.Addr().(*net.TCPAddr).Port, hostKey: signer.PublicKey(), query: query}
	h.writable = sftp.InMemHandler()
	c := &ssh.ServerConfig{PublicKeyCallback: func(m ssh.ConnMetadata, k ssh.PublicKey) (*ssh.Permissions, error) {
		h.Login.Add(1)
		if !bytes.Equal(auth.PublicKey().Marshal(), k.Marshal()) {
			return nil, errors.New("wrong identity")
		}
		return nil, nil
	}}
	c.AddHostKey(signer)
	for _, key := range extra {
		c.AddHostKey(key)
	}
	go func() {
		for {
			conn, err := l.Accept()
			if err != nil {
				return
			}
			go h.serve(conn, c)
		}
	}()
	return h, nil
}
func (h *Host) Target(user string) map[string]any {
	return map[string]any{"name": "edge-01", "host": "127.0.0.1", "port": h.port, "user": user, "pins": []string{h.Pin}, "authType": "privateKey", "group": "实验组"}
}

const Phrase = " 手机互通 Synthetic 2026 "

func (h *Host) Bundle(module string, all bool) ([]byte, error) {
	rows := []any{}
	for i, user := range []string{"demo", "db", "clock", "stale", "missing", "empty", "legacy", "limited"} {
		cfg := h.Target(user)
		cfg["name"] = []string{"edge-01", "db-02", "clock-03", "cache-04", "app-05", "ops-06", "api-07", "batch-08"}[i]
		delete(cfg, "pins")
		rows = append(rows, map[string]any{"config": cfg, "privateKey": base64.StdEncoding.EncodeToString(h.Key), "hostKeys": []any{map[string]any{"type": h.hostKey.Type(), "data": base64.StdEncoding.EncodeToString(h.hostKey.Marshal())}}})
		if !all {
			break
		}
	}
	b, _ := json.Marshal(map[string]any{"version": 1, "servers": rows})
	cmd := exec.Command("node", "-e", "require(process.argv[1]).seal(JSON.parse(require('fs').readFileSync(0,'utf8')),process.argv[2]).then(x=>process.stdout.write(x))", module, Phrase)
	cmd.Stdin = bytes.NewReader(b)
	return cmd.Output()
}
func (h *Host) serve(c net.Conn, config *ssh.ServerConfig) {
	defer c.Close()
	conn, channels, reqs, err := ssh.NewServerConn(c, config)
	if err != nil {
		return
	}
	defer conn.Close()
	go ssh.DiscardRequests(reqs)
	for ch := range channels {
		if ch.ChannelType() != "session" {
			_ = ch.Reject(ssh.UnknownChannelType, "not a session")
			continue
		}
		channel, requests, err := ch.Accept()
		if err != nil {
			continue
		}
		go h.handle(conn, channel, requests)
	}
}
func (h *Host) handle(conn *ssh.ServerConn, c ssh.Channel, reqs <-chan *ssh.Request) {
	defer c.Close()
	user := conn.User()
	for r := range reqs {
		var arg struct{ Value string }
		_ = ssh.Unmarshal(r.Payload, &arg)
		switch r.Type {
		case "pty-req", "window-change":
			_ = r.Reply(true, nil)
		case "shell":
			h.Shells.Add(1)
			_ = r.Reply(true, nil)
			go ssh.DiscardRequests(reqs)
			io.WriteString(c, "NodeTern test PTY\r\n$ ")
			io.Copy(c, c)
			return
		case "subsystem":
			if arg.Value != "sftp" {
				_ = r.Reply(false, nil)
				return
			}
			_ = r.Reply(true, nil)
			f := files{fs: fixtureFiles()}
			handlers := sftp.Handlers{FileGet: f, FileList: f, FilePut: f, FileCmd: f}
			if user == "editor" || user == "disk-full" || user == "no-backup" {
				handlers = h.writable
				handlers.FileList = ownerList{handlers.FileList}
				handlers.FileGet = retainedDownloads{handlers.FileGet}
				handlers.FilePut = retainedUploads{handlers.FilePut, user == "disk-full"}
				if user == "no-backup" {
					handlers.FileCmd = noBackup{handlers.FileCmd}
				}
			} else if user == "ignores-mode" {
				handlers = h.writable
			}
			srv := sftp.NewRequestServer(c, handlers)
			_ = srv.Serve()
			_ = srv.Close()
			return
		case "exec":
			_ = r.Reply(true, nil)
			if arg.Value == "uptime" {
				h.Commands.Add(1)
				io.WriteString(c, "fixture uptime 5 days")
			} else if arg.Value == "fixture-exit" {
				h.Commands.Add(1)
				io.WriteString(c.Stderr(), "fixture failure")
				_, _ = c.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{7}))
				return
			} else if arg.Value == "fixture-over" {
				h.Commands.Add(1)
				io.WriteString(c, strings.Repeat("x", 26000))
			} else if arg.Value == "fixture-drop" {
				// Apply the synthetic action and sever the transport before exit status.
				h.Commands.Add(1)
				_ = conn.Close()
				return
			} else if arg.Value == "fixture-count" {
				fmt.Fprint(c, h.Commands.Load())
			} else if arg.Value == serviceview.Docker() || arg.Value == serviceview.Systemd() {
				h.ServiceReads.Add(1)
				code := h.serviceStatus(user, arg.Value == serviceview.Docker(), c)
				_, _ = c.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{code}))
				return
			} else if strings.HasPrefix(arg.Value, "if [ -x /usr/local/lib/serverloom-collector/collector ];") {
				if user == "missing" {
					io.WriteString(c, "absent")
				} else {
					io.WriteString(c, "installed")
				}
			} else if arg.Value == "/usr/local/lib/serverloom-collector/collector query" {
				h.Checks.Add(1)
				var q map[string]any
				if json.NewDecoder(io.LimitReader(c, 4096)).Decode(&q) != nil {
					return
				}
				if user == "slow" {
					time.Sleep(2 * time.Second)
				}
				if h.query != nil {
					raw, _ := json.Marshal(q)
					output, err := h.query(raw)
					if err != nil {
						return
					}
					_, _ = c.Write(output)
				} else {
					// A fresh cycle account goes from 94% to 63% disk after two
					// samples for on-device periodic recovery tests.
					if user == "cycle" && q["op"] == "status" && h.cycle.Add(1) > 2 {
						user = "db"
					}
					result := answer(user, q)
					_ = json.NewEncoder(c).Encode(map[string]any{"protocol": 1, "ok": true, "data": result})
				}
			} else {
				return
			}
			_, _ = c.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{0}))
			return
		default:
			_ = r.Reply(false, nil)
		}
	}
}
func answer(user string, q map[string]any) any {
	now := time.Now().Unix()
	switch q["op"] {
	case "status":
		switch user {
		case "clock":
			now += 70
		case "stale":
			now -= 100
		case "empty":
			now = 0
		}
		d := float64(94)
		if user == "db" {
			d = 63
		}
		module := map[string]any{"available": true, "collectedAt": now}
		data := map[string]any{"protocol": 1, "schema": 2, "version": "0.1.0-alpha.6", "capabilities": []string{"resources.v1", "resources.history.v1"}, "lastSample": now,
			"config":    map[string]any{"intervalSeconds": 5, "modules": []string{"system", "network"}},
			"modules":   map[string]any{"system": module, "network": module},
			"resources": map[string]any{"sampledAt": now, "cpuPercent": 23.4, "memoryPercent": 61.7, "disks": []any{map[string]any{"mount": "/", "usedPercent": d}, map[string]any{"mount": "/data", "usedPercent": 46}}, "network": []any{map[string]any{"name": "eth0", "rxBytesPerSecond": 387500, "txBytesPerSecond": 975000}}}}
		if user == "legacy" {
			data["capabilities"] = []string{"history"}
			delete(data, "resources")
		}
		if user == "limited" {
			data["error"] = "low_disk_space"
		}
		return data
	case "catalog":
		return []any{map[string]any{"name": "network.rx_bytes", "entity": "eth0"}}
	case "history":
		from, to := int64(q["from"].(float64)), int64(q["to"].(float64))
		step := max(int64(1), (to-from+119)/120)
		points := []any{}
		for t := from; t < to; t += step {
			v := 37 + 14*math.Sin(float64(t-from)/float64(step)*0.18) + 9*math.Cos(float64(t-from)/float64(step)*0.37)
			if strings.HasPrefix(q["metric"].(string), "network.") {
				v *= 125000
			}
			points = append(points, map[string]any{"time": t, "value": v, "peak": v + 4})
		}
		return map[string]any{"metric": q["metric"], "entity": q["entity"], "from": from, "to": to, "stepSeconds": step, "points": points}
	}
	return nil
}
func fixtureFiles() fstest.MapFS {
	files := fstest.MapFS{
		"service.log": {Data: []byte(strings.Repeat("系统 service started\n", 4500))},
		"binary.dat":  {Data: []byte{0, 255, 1, 2}},
		"empty.txt":   {Data: []byte{}},
	}
	for i := 0; i < 205; i++ {
		files[fmt.Sprintf("logs/task-%03d.txt", i)] = &fstest.MapFile{Data: []byte("ok\n")}
	}
	return files
}

type files struct{ fs fstest.MapFS }
type list []os.FileInfo

func (l list) ListAt(dest []os.FileInfo, off int64) (int, error) {
	if off >= int64(len(l)) {
		return 0, io.EOF
	}
	n := copy(dest, l[off:])
	if n < len(dest) {
		return n, io.EOF
	}
	return n, nil
}

// The in-memory SFTP fixture always reports 0644 and ignores chmod. For
// the editor account emulate a private umask. Keep the unmodified behavior
// for the separate ignores-mode account to exercise the permission check.
type ownerList struct{ sftp.FileLister }

// A cancelled read should not damage an otherwise unchanged remote file.
type retainedDownloads struct{ sftp.FileReader }

func (d retainedDownloads) Fileread(r *sftp.Request) (io.ReaderAt, error) {
	reader, err := d.FileReader.Fileread(r)
	if err != nil {
		return nil, err
	}
	return struct{ io.ReaderAt }{reader}, nil
}

// InMemHandler poisons the entire file on a lost connection. Model an ordinary
// filesystem where interrupted writes leave the acknowledged prefix readable.
type retainedUploads struct {
	sftp.FileWriter
	full bool
}

func (u retainedUploads) Filewrite(r *sftp.Request) (io.WriterAt, error) {
	w, err := u.FileWriter.Filewrite(r)
	if err != nil {
		return nil, err
	}
	return stagedWriter{w, u.full}, nil
}

type stagedWriter struct {
	io.WriterAt
	full bool
}

func (w stagedWriter) WriteAt(b []byte, off int64) (int, error) {
	if w.full {
		return 0, errors.New("no space left on device")
	}
	return w.WriterAt.WriteAt(b, off)
}

type noBackup struct{ sftp.FileCmder }

func (c noBackup) Filecmd(r *sftp.Request) error {
	if r.Method == "Link" {
		return os.ErrPermission
	}
	return c.FileCmder.Filecmd(r)
}

type ownerRows struct{ sftp.ListerAt }
type ownerInfo struct{ os.FileInfo }

func (f ownerInfo) Mode() os.FileMode { return 0600 }
func (l ownerList) Filelist(r *sftp.Request) (sftp.ListerAt, error) {
	rows, err := l.FileLister.Filelist(r)
	if err != nil {
		return nil, err
	}
	return ownerRows{rows}, nil
}
func (l ownerRows) ListAt(out []os.FileInfo, off int64) (int, error) {
	n, err := l.ListerAt.ListAt(out, off)
	for i := 0; i < n; i++ {
		if out[i].Mode().IsRegular() {
			out[i] = ownerInfo{out[i]}
		}
	}
	return n, err
}

func (f files) Filecmd(*sftp.Request) error                  { return os.ErrPermission }
func (f files) Filewrite(*sftp.Request) (io.WriterAt, error) { return nil, os.ErrPermission }
func name(r *sftp.Request) string                            { return path.Clean(strings.TrimPrefix(r.Filepath, "/")) }
func (f files) Fileread(r *sftp.Request) (io.ReaderAt, error) {
	b, e := fs.ReadFile(f.fs, name(r))
	return bytes.NewReader(b), e
}
func (f files) Filelist(r *sftp.Request) (sftp.ListerAt, error) {
	p := name(r)
	if r.Method == "List" {
		rows, err := fs.ReadDir(f.fs, p)
		if err != nil {
			return nil, err
		}
		items := list{}
		for _, row := range rows {
			info, _ := row.Info()
			items = append(items, info)
		}
		return items, nil
	}
	st, err := fs.Stat(f.fs, p)
	if err != nil {
		return nil, err
	}
	return list{st}, nil
}
