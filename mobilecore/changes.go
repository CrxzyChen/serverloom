package mobilecore

import (
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"hash"
	"io"
	"os"
	"path"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/pkg/sftp"
)

const maxMobileUpload = 256 << 20
const maxEditable = 256 << 10

var transferID = regexp.MustCompile("^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$")

type uploadState struct {
	f              *sftp.File
	tmp, final     string
	declared, sent int64
	digest         hash.Hash
}

func childPath(dir, name string) (string, error) {
	if !pathOK(dir) || !path.IsAbs(dir) || !labelOK(name, 255) ||
		strings.TrimSpace(name) != name || name == "." || name == ".." || strings.ContainsAny(name, "/\\") {
		return "", errors.New("请输入当前目录内的单个文件名，不含路径或首尾空格")
	}
	p := path.Join(dir, name)
	if !pathOK(p) || path.Dir(p) != dir {
		return "", errors.New("文件路径无效")
	}
	return p, nil
}

func (l *Link) fileChannel(dir string) (*sftp.Client, error) {
	if l.terminal != nil || l.upload != nil || !path.IsAbs(dir) || !pathOK(dir) {
		return nil, errors.New("请选择绝对目录并使用独立连接")
	}
	if err := l.deadline(20 * time.Second); err != nil {
		return nil, err
	}
	if l.files == nil {
		fs, err := sftp.NewClient(l.ssh, sftp.UseConcurrentReads(false))
		if err != nil {
			return nil, fileError(err)
		}
		l.files = fs
	}
	if err := checkParent(l.files, dir); err != nil {
		return nil, err
	}
	return l.files, nil
}

func checkParent(fs *sftp.Client, dir string) error {
	real, err := fs.RealPath(dir)
	if err != nil {
		return fileError(err)
	}
	st, err := fs.Lstat(dir)
	if err != nil {
		return fileError(err)
	}
	if real != dir || !st.IsDir() {
		return errors.New("目标目录路径已变化，请刷新核实")
	}
	return nil
}

func absent(fs *sftp.Client, p string) error {
	_, err := fs.Lstat(p)
	if err == nil {
		return errors.New("目标已存在，未覆盖任何文件")
	}
	if !os.IsNotExist(err) {
		return fileError(err)
	}
	return nil
}

func (l *Link) CreateDirectory(dir, name string) error {
	p, err := childPath(dir, name)
	if err != nil {
		return err
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return err
	}
	if err = absent(fs, p); err != nil {
		return err
	}
	if err = fs.Mkdir(p); err != nil {
		return fileError(err)
	}
	st, err := fs.Lstat(p)
	if err != nil || !st.IsDir() {
		return errors.New("无法确认新目录，请刷新核实")
	}
	return nil
}

func (l *Link) RenameEntry(dir, name, revision, next string) error {
	src, err := childPath(dir, name)
	if err != nil {
		return err
	}
	dest, err := childPath(dir, next)
	if err != nil {
		return err
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return err
	}
	if err = absent(fs, dest); err != nil {
		return err
	}
	st, err := fs.Lstat(src)
	if err != nil {
		return fileError(err)
	}
	if (!st.IsDir() && !st.Mode().IsRegular()) || stamp(st) != revision {
		return errors.New("源条目类型或版本已变化，请刷新")
	}
	// Standard SFTP v3 rename rejects existing destinations. Never substitute
	// posix-rename here, as that extension replaces an existing file.
	if err = fs.Rename(src, dest); err != nil {
		return fileError(err)
	}
	fresh, err := fs.Lstat(dest)
	if err != nil || fresh.Mode().Type() != st.Mode().Type() {
		return errors.New("重命名结果未确认，请刷新核实")
	}
	return nil
}

// Uploads and edits first write a unique, private sibling. Uncertain outcomes
// leave it available for inspection. No code path removes a remote path.
func begin(fs *sftp.Client, dir, final, token string, declared int64) (*uploadState, error) {
	if !transferID.MatchString(token) || declared < -1 || declared > maxMobileUpload {
		return nil, errors.New("单个上传文件不能超过 256 MiB")
	}
	tmp := path.Join(dir, ".serverloom-"+token+".part")
	if tmp == final || !pathOK(tmp) {
		return nil, errors.New("暂存路径无效")
	}
	f, err := fs.OpenFile(tmp, os.O_WRONLY|os.O_CREATE|os.O_EXCL)
	if err != nil {
		return nil, fileError(err)
	}
	if err = f.Chmod(0600); err != nil {
		_ = f.Close()
		return nil, errors.New("无法设置暂存文件权限，已停止写入")
	}
	// Some SFTP implementations acknowledge FSETSTAT but ignore the mode.
	// Check both the open handle and the sibling name before sending bytes.
	handle, e1 := f.Stat()
	entry, e2 := fs.Lstat(tmp)
	if e1 != nil || e2 != nil || handle.Mode() != 0600 || entry.Mode() != 0600 ||
		handle.Size() != 0 || stamp(handle) != stamp(entry) {
		_ = f.Close()
		return nil, errors.New("无法确认暂存文件仅本人可读写，未发送文件内容")
	}
	return &uploadState{f: f, tmp: tmp, final: final, declared: declared, digest: sha256.New()}, nil
}
func (l *Link) UploadStart(dir, name, token string, size int64) error {
	final, err := childPath(dir, name)
	if err != nil {
		return err
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return err
	}
	if err = absent(fs, final); err != nil {
		return err
	}
	l.upload, err = begin(fs, dir, final, token, size)
	return err
}
func (l *Link) UploadWrite(chunk []byte) error {
	u := l.upload
	if u == nil {
		return errors.New("没有进行中的上传")
	}
	if err := l.deadline(20 * time.Second); err != nil {
		return err
	}
	end := u.sent + int64(len(chunk))
	if len(chunk) == 0 || len(chunk) > 262144 || end > maxMobileUpload || (u.declared >= 0 && end > u.declared) {
		l.Close()
		return errors.New("源文件长度已变化或超过 256 MiB，已停止上传")
	}
	n, err := u.f.Write(chunk)
	if err != nil || n != len(chunk) {
		l.Close()
		return errors.New("上传中断，未提交目标文件")
	}
	u.digest.Write(chunk)
	u.sent = end
	return nil
}

func verifyUpload(fs *sftp.Client, u *uploadState) error {
	if err := u.f.Close(); err != nil {
		return fileError(err)
	}
	if u.declared >= 0 && u.declared != u.sent {
		return errors.New("源文件提前结束，未提交目标文件")
	}
	if err := checkParent(fs, path.Dir(u.final)); err != nil {
		return err
	}
	st, err := fs.Lstat(u.tmp)
	if err != nil || st.Mode() != 0600 || st.Size() != u.sent {
		return errors.New("暂存文件类型、权限或大小不符")
	}
	f, err := fs.Open(u.tmp)
	if err != nil {
		return fileError(err)
	}
	defer f.Close()
	sum := sha256.New()
	n, err := io.Copy(sum, io.LimitReader(f, u.sent+1))
	if err != nil || n != u.sent || !bytes.Equal(sum.Sum(nil), u.digest.Sum(nil)) {
		return errors.New("远端 SHA-256 校验未通过，未提交目标文件")
	}
	handle, e1 := f.Stat()
	entry, e2 := fs.Lstat(u.tmp)
	if e1 != nil || e2 != nil || stamp(handle) != stamp(st) || stamp(entry) != stamp(st) {
		return errors.New("校验期间暂存文件已变化，请核实")
	}
	return nil
}
func (l *Link) UploadFinish() (string, error) {
	u := l.upload
	if u == nil {
		return "", errors.New("没有进行中的上传")
	}
	defer l.Close()
	if err := l.deadline(3 * time.Minute); err != nil {
		return "", err
	}
	if err := verifyUpload(l.files, u); err != nil {
		return "", err
	}
	if err := absent(l.files, u.final); err != nil {
		return "", err
	}
	if err := l.files.Rename(u.tmp, u.final); err != nil {
		return "", fileError(err)
	}
	return fmt.Sprintf("%x", u.digest.Sum(nil)), nil
}

func sameText(fs *sftp.Client, p, revision, original string) (os.FileInfo, error) {
	changed := errors.New("文件内容、类型或权限已改变，请保留草稿并刷新")
	st, err := fs.Lstat(p)
	if err != nil || !st.Mode().IsRegular() || stamp(st) != revision || st.Size() != int64(len(original)) {
		return nil, changed
	}
	f, err := fs.Open(p)
	if err != nil {
		return nil, fileError(err)
	}
	defer f.Close()
	body, err := io.ReadAll(io.LimitReader(f, maxEditable+1))
	if err != nil || !bytes.Equal(body, []byte(original)) {
		return nil, changed
	}
	return st, nil
}

// SaveText keeps the original inode as an exclusive hard-link backup. There
// is no destructive fallback on servers without both OpenSSH extensions.
func (l *Link) SaveText(dir, name, revision, original, updated, token string) (string, error) {
	if !utf8.ValidString(original) || !utf8.ValidString(updated) || len(original) > maxEditable || len(updated) > maxEditable ||
		strings.ContainsRune(original, 0) || strings.ContainsRune(updated, 0) || original == updated || !transferID.MatchString(token) {
		return "", errors.New("只支持修改不超过 256 KiB 的 UTF-8 文本")
	}
	p, err := childPath(dir, name)
	if err != nil {
		return "", err
	}
	backup, err := childPath(dir, ".serverloom-"+token+".bak")
	if err != nil {
		return "", err
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return "", err
	}
	defer l.Close()
	for _, ext := range []string{"posix-rename@openssh.com", "hardlink@openssh.com"} {
		if _, ok := fs.HasExtension(ext); !ok {
			return "", errors.New("服务器缺少安全替换所需的扩展，请另存为新文件")
		}
	}
	st, err := sameText(fs, p, revision, original)
	if err != nil {
		return "", err
	}
	if st.Mode()&(os.ModeSetuid|os.ModeSetgid|os.ModeSticky) != 0 {
		return "", errors.New("不支持替换带特殊权限的文件")
	}
	if err = absent(fs, backup); err != nil {
		return "", err
	}
	l.upload, err = begin(fs, dir, p, token, int64(len(updated)))
	if err != nil {
		return "", err
	}
	if len(updated) > 0 {
		if err = l.UploadWrite([]byte(updated)); err != nil {
			return "", err
		}
	}
	if err = verifyUpload(fs, l.upload); err != nil {
		return "", err
	}
	if err = fs.Chmod(l.upload.tmp, st.Mode().Perm()); err != nil {
		return "", errors.New("无法保留文件权限，请另存为新文件")
	}
	info, err := fs.Lstat(l.upload.tmp)
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm() != st.Mode().Perm() {
		return "", errors.New("无法确认替换文件权限")
	}
	oldStat, ok1 := st.Sys().(*sftp.FileStat)
	newStat, ok2 := info.Sys().(*sftp.FileStat)
	if !ok1 || !ok2 || oldStat.UID != newStat.UID || oldStat.GID != newStat.GID {
		return "", errors.New("替换会改变属主或属组，请另存为新文件")
	}
	if _, err = sameText(fs, p, revision, original); err != nil {
		return "", err
	}
	if err = fs.Link(p, backup); err != nil {
		return "", errors.New("未能保留原件，已停止替换")
	}
	if _, err = sameText(fs, backup, revision, original); err != nil {
		return "", err
	}
	if _, err = sameText(fs, p, revision, original); err != nil {
		return "", err
	}
	if err = fs.PosixRename(l.upload.tmp, p); err != nil {
		return "", errors.New("替换状态未确认，请核对原文件和备份")
	}
	return backup, nil
}
