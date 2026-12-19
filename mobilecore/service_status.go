package mobilecore

import (
	"errors"
	"sync"
	"time"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/serviceview"
	"golang.org/x/crypto/ssh"
)

// ServiceStatus uses one freshly authenticated link, two independent, bounded
// channels and no request arguments. Never pass remote stderr to the UI.
func (l *Link) ServiceStatus() (string, error) {
	return l.WatchedServices(true, true)
}

// WatchedServices runs only the fixed probes selected for this connection.
// No service name, filter, container ID or user-provided command goes over SSH.
func (l *Link) WatchedServices(readDocker, readSystemd bool) (string, error) {
	if !readDocker && !readSystemd {
		return "", errors.New("尚未选择服务来源")
	}
	if l.files != nil || l.terminal != nil || l.deadline(14*time.Second) != nil {
		return "", errors.New("需要单独建立服务查询连接")
	}
	defer l.wire.SetDeadline(time.Time{})
	start := time.Now()
	query := func(docker bool) serviceview.Source {
		cmd := serviceview.Systemd()
		if docker {
			cmd = serviceview.Docker()
		}
		fail := func() serviceview.Source {
			if time.Since(start) >= 13*time.Second {
				return serviceview.Source{State: "timeout"}
			}
			return serviceview.Source{State: "failed"}
		}
		s, err := l.ssh.NewSession()
		if err != nil {
			return fail()
		}
		defer s.Close()
		stop := func() { _ = s.Close() }
		out, stderr := &boundedOutput{limit: maxReply, stop: stop}, &boundedOutput{limit: 4096, stop: stop}
		s.Stdout = out
		s.Stderr = stderr
		err = s.Run(cmd)
		if out.over || stderr.over {
			return serviceview.Source{State: "oversize"}
		}
		code := 0
		if err != nil {
			var status *ssh.ExitError
			if !errors.As(err, &status) {
				return fail()
			}
			code = status.ExitStatus()
		}
		return serviceview.Parse(docker, code, out.String(), stderr.String(), time.Now().Unix())
	}
	docker, systemd := serviceview.Source{State: "skipped"}, serviceview.Source{State: "skipped"}
	var wg sync.WaitGroup
	if readDocker {
		wg.Add(1)
		go func() { defer wg.Done(); docker = query(true) }()
	}
	if readSystemd {
		wg.Add(1)
		go func() { defer wg.Done(); systemd = query(false) }()
	}
	wg.Wait()
	if l.ctx.Err() != nil {
		return "", errors.New("服务查询已取消")
	}
	return toJSON(map[string]any{"docker": docker, "systemd": systemd, "at": time.Now().Unix()}), nil
}
