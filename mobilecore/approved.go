package mobilecore

import (
	"errors"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"golang.org/x/crypto/ssh"
)

// An approved command uses a fresh, pinned, non-interactive session. The app
// displays and authorizes this exact UTF-8 string. Nothing is prepended, no
// password or terminal input is provided, and a failure is never retried.
func (l *Link) RunApproved(command string) (string, error) {
	if len(command) > 4096 || strings.TrimSpace(command) == "" || !utf8.ValidString(command) ||
		strings.IndexFunc(command, func(r rune) bool {
			return r != '\n' && (unicode.IsControl(r) || unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp))
		}) >= 0 {
		return "", errors.New("命令为空、过长或含隐藏控制字符")
	}
	if l.terminal != nil || l.files != nil || l.directory != "" {
		return "", errors.New("命令必须使用独立连接")
	}
	if err := l.deadline(30 * time.Second); err != nil {
		return "", err
	}
	defer l.Close()
	session, err := l.ssh.NewSession()
	if err != nil {
		return "", safeNet(err)
	}
	defer session.Close()
	out := &boundedOutput{limit: 16384, stop: l.Close}
	stderr := &boundedOutput{limit: 8192, stop: l.Close}
	session.Stdout, session.Stderr = out, stderr
	err = session.Run(command)
	if out.over || stderr.over {
		return "", errors.New("输出超限，已断开连接。远端可能仍在运行，请先核实")
	}
	code := 0
	if err != nil {
		var exit *ssh.ExitError
		if !errors.As(err, &exit) {
			return "", errors.New("命令超时或连接中断，远端执行情况未知，请先核实")
		}
		code = exit.ExitStatus()
	}
	return toJSON(map[string]any{"stdout": out.String(), "stderr": stderr.String(), "exitCode": code}), nil
}
