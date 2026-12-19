package mobilecore

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/pkg/sftp"
)

func pathOK(p string) bool {
	return (path.IsAbs(p) || p == ".") && labelOK(p, 4096) && path.Clean(p) == p
}
func fileError(err error) error {
	switch {
	case os.IsPermission(err):
		return errors.New("当前 SSH 用户没有相应的文件权限")
	case os.IsNotExist(err):
		return errors.New("远端条目已不存在，请刷新")
	default:
		return errors.New("SFTP 操作失败或超时，请刷新核实")
	}
}

// List snapshots a directory only after the complete response is received. The
// wire limit applies while parsing, before an unbounded list can exhaust RAM.
func (l *Link) List(dir string) (string, error) {
	if !pathOK(dir) {
		return "", errors.New("目录路径无效")
	}
	if err := l.deadline(16 * time.Second); err != nil {
		return "", err
	}
	defer l.wire.SetDeadline(time.Time{})
	s, err := l.ssh.NewSession()
	if err != nil {
		return "", safeNet(err)
	}
	defer s.Close()
	w, err := s.StdinPipe()
	if err != nil {
		return "", fileError(err)
	}
	r, err := s.StdoutPipe()
	if err != nil {
		return "", fileError(err)
	}
	s.Stderr = io.Discard
	if s.RequestSubsystem("sftp") != nil {
		return "", errors.New("服务器不支持 SFTP 或账户受限")
	}
	rd := &io.LimitedReader{R: r, N: 12 << 20}
	fs, err := sftp.NewClientPipe(rd, w)
	if err != nil {
		return "", fileError(err)
	}
	defer fs.Close()
	absolute, err := fs.RealPath(dir)
	if err != nil {
		return "", fileError(err)
	}
	if !path.IsAbs(absolute) || !pathOK(absolute) {
		return "", errors.New("服务器未返回有效的绝对路径")
	}
	all, err := fs.ReadDirContext(l.ctx, absolute)
	if rd.N == 0 || len(all) > 50000 {
		return "", errors.New("目录超过 5 万项或响应超过 12 MiB，已停止读取")
	}
	if err != nil {
		return "", fileError(err)
	}
	seen := map[string]bool{}
	for _, entry := range all {
		name := entry.Name()
		if !labelOK(name, 1024) || name == "." || name == ".." || strings.Contains(name, "/") || seen[name] {
			return "", errors.New("目录含重复或不安全名称，请在终端核实")
		}
		seen[name] = true
	}
	sort.SliceStable(all, func(i, j int) bool {
		a, b := all[i], all[j]
		if a.IsDir() != b.IsDir() {
			return a.IsDir()
		}
		return a.Name() < b.Name()
	})
	l.listing = all
	l.directory = absolute
	return l.Page("", 0)
}
func stamp(f os.FileInfo) string {
	data := fmt.Sprintf("%v/%v/%d", f.Size(), f.Mode(), f.ModTime().Unix())
	if st, ok := f.Sys().(*sftp.FileStat); ok {
		data += fmt.Sprintf("/%d/%d", st.UID, st.GID)
	}
	return fmt.Sprintf("%x", sha256.Sum256([]byte(data)))
}
func (l *Link) Page(filter string, start int) (string, error) {
	if l.directory == "" || start < 0 || len(filter) > 512 {
		return "", errors.New("无效目录或页码")
	}
	filter = strings.ToLower(filter)
	rows := []map[string]any{}
	n := 0
	for _, f := range l.listing {
		if filter != "" && !strings.Contains(strings.ToLower(f.Name()), filter) {
			continue
		}
		if n >= start && n < start+100 {
			kind := "other"
			if f.IsDir() {
				kind = "dir"
			} else if f.Mode().IsRegular() {
				kind = "file"
			} else if f.Mode()&os.ModeSymlink != 0 {
				kind = "link"
			}
			rows = append(rows, map[string]any{"name": f.Name(), "kind": kind, "size": f.Size(), "time": f.ModTime().Unix(), "mode": f.Mode().String(), "revision": stamp(f)})
		}
		n++
	}
	if start > n {
		return "", errors.New("页码已变更，请返回第一页")
	}
	return toJSON(map[string]any{"path": l.directory, "rows": rows, "total": n, "offset": start}), nil
}

// VerifyDirectory rechecks an approved folder, including an empty one, before
// creating its counterpart. Never follow a changed parent or a symlink.
func (l *Link) VerifyDirectory(dir, revision string) error {
	fs, err := l.fileChannel(dir)
	if err != nil {
		return err
	}
	defer l.wire.SetDeadline(time.Time{})
	info, err := fs.Lstat(dir)
	if err != nil {
		return fileError(err)
	}
	if !info.IsDir() || revision == "" || stamp(info) != revision {
		return errors.New("目录版本已变化，请重新核对清单")
	}
	return nil
}

func (l *Link) FileOpen(p, rev string, start int64) (int64, error) {
	if !pathOK(p) || !path.IsAbs(p) || rev == "" {
		return 0, errors.New("请选择有效的远端文件")
	}
	if err := l.deadline(16 * time.Second); err != nil {
		return 0, err
	}
	defer l.wire.SetDeadline(time.Time{})
	if l.files == nil {
		c, err := sftp.NewClient(l.ssh, sftp.UseConcurrentReads(false))
		if err != nil {
			return 0, fileError(err)
		}
		l.files = c
	}
	if l.file != nil {
		_ = l.file.Close()
		l.file = nil
	}
	if err := checkParent(l.files, path.Dir(p)); err != nil {
		return 0, err
	}
	st, err := l.files.Lstat(p)
	if err != nil {
		return 0, fileError(err)
	}
	if !st.Mode().IsRegular() || st.Size() < 0 || stamp(st) != rev {
		return 0, errors.New("文件类型或版本已变化，请刷新目录")
	}
	fh, err := l.files.Open(p)
	if err != nil {
		return 0, fileError(err)
	}
	stat, err := fh.Stat()
	if err != nil || !stat.Mode().IsRegular() || stamp(stat) != rev {
		_ = fh.Close()
		return 0, errors.New("打开时文件已变化，请重新选择")
	}
	l.file = fh
	l.filePath = p
	l.signature = rev
	l.size = stat.Size()
	if start < 0 {
		start = max(int64(0), l.size+start)
	}
	l.offset = min(start, l.size)
	return l.size, nil
}
func (l *Link) FileClose() {
	if l.file != nil {
		if l.deadline(5*time.Second) == nil {
			defer l.wire.SetDeadline(time.Time{})
			_ = l.file.Close()
		}
		l.file = nil
	}
}
func (l *Link) FileRead(limit int) ([]byte, error) {
	if l.file == nil || limit < 1 || limit > 262144 {
		return nil, errors.New("读取范围无效")
	}
	if err := l.deadline(16 * time.Second); err != nil {
		return nil, err
	}
	defer l.wire.SetDeadline(time.Time{})
	n := min(l.size-l.offset, int64(limit))
	if n == 0 {
		return nil, nil
	}
	buf := make([]byte, n)
	read, err := io.ReadFull(io.NewSectionReader(l.file, l.offset, n), buf)
	if err != nil || int64(read) != n {
		return nil, errors.New("读取中断或提前到达文件尾，未完成")
	}
	l.offset += n
	return buf, nil
}
func (l *Link) FileVerify() error {
	if l.file == nil || l.offset != l.size {
		return errors.New("文件尚未读完")
	}
	if err := l.deadline(16 * time.Second); err != nil {
		return err
	}
	defer l.wire.SetDeadline(time.Time{})
	check, err := l.file.Stat()
	if err != nil || stamp(check) != l.signature {
		return errors.New("读取期间文件已变化")
	}
	fresh, err := l.files.Lstat(l.filePath)
	if err != nil || !fresh.Mode().IsRegular() || stamp(fresh) != l.signature {
		return errors.New("目标文件已被替换或修改")
	}
	return nil
}

// ReadApprovedFile resolves only the approved path. This does not require
// listing unapproved siblings and works even in very large directories.
func (l *Link) ReadApprovedFile(p string) (string, error) {
	if !path.IsAbs(p) || !pathOK(p) || p == "/" {
		return "", errors.New("请选择绝对文件路径")
	}
	fs, err := l.fileChannel(path.Dir(p))
	if err != nil {
		return "", err
	}
	st, err := fs.Lstat(p)
	if err != nil || !st.Mode().IsRegular() || st.Size() < 0 || st.Size() > 16384 {
		return "", errors.New("限读取 16 KiB 以内的普通文本文件")
	}
	return l.readCompleteText(p, stamp(st), 16384)
}

// EditableText requires the directory's exact revision and the entire file.
// Never turn a log page or partial read into a replacement document.
func (l *Link) EditableText(p, rev string) (string, error) {
	return l.readCompleteText(p, rev, maxEditable)
}

func (l *Link) readCompleteText(p, rev string, limit int) (string, error) {
	size, err := l.FileOpen(p, rev, 0)
	if err != nil {
		return "", err
	}
	defer l.FileClose()
	if size > int64(limit) {
		return "", errors.New("超出可读取的文本大小")
	}
	body, err := l.FileRead(limit)
	if err != nil {
		return "", err
	}
	defer clear(body)
	if err = l.FileVerify(); err != nil {
		return "", err
	}
	if !utf8.Valid(body) || bytesContainZero(body) {
		return "", errors.New("仅支持完整 UTF-8 纯文本")
	}
	return string(body), nil
}

// TestSFTP only negotiates the subsystem and verifies the default directory.
// It never reads a directory listing or opens a remote file.
func (l *Link) TestSFTP() error {
	if err := l.deadline(12 * time.Second); err != nil {
		return err
	}
	defer l.wire.SetDeadline(time.Time{})
	c, err := sftp.NewClient(l.ssh, sftp.UseConcurrentReads(false))
	if err != nil {
		return errors.New("无法启动 SFTP 子系统，请核对服务配置和账户限制")
	}
	defer c.Close()
	root, err := c.RealPath(".")
	if err != nil || !path.IsAbs(root) || !pathOK(root) {
		return errors.New("无法确认 SFTP 默认目录")
	}
	return checkParent(c, root)
}

// FollowTail accepts the previous *complete* tail, rather than silently
// following an arbitrary replacement at the same path. This is a rolling
// view, not a durable, lossless log transfer.
func (l *Link) FollowTail(p string, prior int64, tail string) (string, error) {
	if !path.IsAbs(p) || !pathOK(p) || p == "/" || prior < 0 || !utf8.ValidString(tail) ||
		int64(len(tail)) > prior || len(tail) > 32768 || int64(len(tail)) < min(prior, 32765) {
		return "", errors.New("上一段日志不完整，请重新打开文件")
	}
	fs, err := l.fileChannel(path.Dir(p))
	if err != nil {
		return "", err
	}
	st, err := fs.Lstat(p)
	if err != nil {
		return "", fileError(err)
	}
	changed := errors.New("检测到日志截断、轮转或原有内容变化，已停止跟随，请刷新目录")
	if !st.Mode().IsRegular() || st.Size() < prior {
		return "", changed
	}
	rev := stamp(st)
	if len(tail) > 0 {
		if _, err = l.FileOpen(p, rev, prior-int64(len(tail))); err != nil {
			return "", err
		}
		original, readErr := l.FileRead(len(tail))
		l.FileClose()
		defer clear(original)
		if readErr != nil || !bytes.Equal(original, []byte(tail)) {
			return "", changed
		}
	}
	raw, err := l.Preview(p, rev, -1)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]any{"page": raw, "revision": rev, "mode": st.Mode().String(), "time": st.ModTime().Unix()}), nil
}

func (l *Link) Preview(p, rev string, start int64) (string, error) {
	const length = 32768
	if start < 0 {
		start = -length
	}
	size, err := l.FileOpen(p, rev, start)
	if err != nil {
		return "", err
	}
	defer l.FileClose()
	offset := l.offset
	b, err := l.FileRead(length)
	if err != nil {
		return "", err
	}
	if l.offset == size {
		if err = l.FileVerify(); err != nil {
			return "", err
		}
	}
	b, offset, err = textWindow(b, offset, l.offset < size)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]any{"offset": offset, "end": offset + int64(len(b)), "size": size, "text": string(b)}), nil
}

func textWindow(b []byte, offset int64, more bool) ([]byte, int64, error) {
	original := len(b)
	if offset > 0 {
		for i := 0; i < utf8.UTFMax-1 && len(b) > 0 && !utf8.RuneStart(b[0]); i++ {
			b = b[1:]
			offset++
		}
	}
	if more && len(b) > 0 {
		start := len(b) - 1
		for start > 0 && !utf8.RuneStart(b[start]) && len(b)-start < utf8.UTFMax {
			start--
		}
		if !utf8.FullRune(b[start:]) {
			b = b[:start]
		}
	}
	if (original > 0 && len(b) == 0) || !utf8.Valid(b) || bytesContainZero(b) {
		return nil, 0, errors.New("仅支持预览 UTF-8 文本，二进制文件可下载")
	}
	return b, offset, nil
}
func bytesContainZero(b []byte) bool {
	for _, v := range b {
		if v == 0 {
			return true
		}
	}
	return false
}
