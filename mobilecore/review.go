package mobilecore

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"os"
	"time"

	"github.com/pkg/sftp"
)

func validDigest(value string) bool {
	if len(value) != sha256.Size*2 {
		return false
	}
	_, err := hex.DecodeString(value)
	return err == nil
}

// Hash the file selected by Lstat, not a replacement or a link. Bound the
// stream even if the server reports a misleading length. No file data leaves
// the link, only a typed comparison result.
func checkedDigest(fs *sftp.Client, p string, initial os.FileInfo) (hash.Hash, error) {
	changed := errors.New("核对期间文件已变化，请重新读取")
	if !initial.Mode().IsRegular() || initial.Size() < 0 || initial.Size() > maxMobileUpload {
		return nil, errors.New("只支持核对 256 MiB 以内的普通文件")
	}
	f, err := fs.Open(p)
	if err != nil {
		return nil, fileError(err)
	}
	defer f.Close()
	check := func() bool {
		h, e := f.Stat()
		st, se := fs.Lstat(p)
		return e == nil && se == nil && stamp(h) == stamp(initial) && stamp(st) == stamp(initial)
	}
	if !check() {
		return nil, changed
	}
	sum := sha256.New()
	n, err := io.Copy(sum, io.LimitReader(f, initial.Size()+1))
	if err != nil || n != initial.Size() || !check() {
		return nil, changed
	}
	return sum, nil
}

// ReviewWrite is a read-only reconciliation. An identical target proves
// content equality, never who performed a rename. Never replay a write.
func (l *Link) ReviewWrite(dir, name, token, expected, original string) (string, error) {
	if !transferID.MatchString(token) || !validDigest(expected) ||
		(original != "" && !validDigest(original)) {
		return "", errors.New("核对记录无效")
	}
	final, err := childPath(dir, name)
	if err != nil {
		return "", err
	}
	part, err := childPath(dir, ".serverloom-"+token+".part")
	if err != nil {
		return "", err
	}
	backup, err := childPath(dir, ".serverloom-"+token+".bak")
	if err != nil || final == backup || final == part {
		return "", errors.New("核对路径无效")
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return "", err
	}
	defer l.Close()
	if err := l.deadline(3 * time.Minute); err != nil {
		return "", err
	}
	result := map[string]any{}
	inspect := func(key, p string) error {
		st, err := fs.Lstat(p)
		if os.IsNotExist(err) {
			result[key] = "absent"
			return nil
		}
		if err != nil {
			return fileError(err)
		}
		if !st.Mode().IsRegular() || st.Size() < 0 || st.Size() > maxMobileUpload ||
			(key == "backup" && st.Size() > maxEditable) {
			result[key] = "unsafe"
			return nil
		}
		sum, err := checkedDigest(fs, p, st)
		if err != nil {
			return err
		}
		switch fmt.Sprintf("%x", sum.Sum(nil)) {
		case expected:
			result[key] = "matches"
		case original:
			result[key] = "original"
		default:
			result[key] = "different"
		}
		if key == "part" && st.Mode() == 0600 {
			result["partSize"] = st.Size()
			result["partRevision"] = stamp(st)
		}
		return nil
	}
	if err := inspect("target", final); err != nil {
		return "", err
	}
	if err := inspect("part", part); err != nil {
		return "", err
	}
	if original != "" {
		if err := inspect("backup", backup); err != nil {
			return "", err
		}
	}
	if err := checkParent(fs, dir); err != nil {
		return "", err
	}
	return toJSON(result), nil
}

// UploadResume requires the original operation token, current staged revision
// and a hash calculated independently from the same prefix of the local source.
// It never creates, truncates or replaces a path.
func (l *Link) UploadResume(dir, name, token string, size, offset int64, revision, prefix string) error {
	if !transferID.MatchString(token) || !validDigest(prefix) || !validDigest(revision) ||
		offset < 0 || offset > size || size > maxMobileUpload {
		return errors.New("续传记录无效")
	}
	final, err := childPath(dir, name)
	if err != nil {
		return err
	}
	tmp, err := childPath(dir, ".serverloom-"+token+".part")
	if err != nil || tmp == final {
		return errors.New("暂存路径无效")
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return err
	}
	if err := l.deadline(3 * time.Minute); err != nil {
		return err
	}
	if err := absent(fs, final); err != nil {
		return err
	}
	st, err := fs.Lstat(tmp)
	if err != nil || st.Mode() != 0600 || st.Size() != offset || stamp(st) != revision {
		return errors.New("暂存文件、权限或长度已变化，未续传")
	}
	sum, err := checkedDigest(fs, tmp, st)
	if err != nil {
		return err
	}
	expected, _ := hex.DecodeString(prefix)
	if !bytes.Equal(sum.Sum(nil), expected) {
		return errors.New("暂存文件与本机来源前缀不符，未续传")
	}
	if err := checkParent(fs, dir); err != nil {
		return err
	}
	f, err := fs.OpenFile(tmp, os.O_WRONLY)
	if err != nil {
		return fileError(err)
	}
	handle, e1 := f.Stat()
	current, e2 := fs.Lstat(tmp)
	position, e3 := f.Seek(offset, io.SeekStart)
	if e1 != nil || e2 != nil || e3 != nil || position != offset ||
		stamp(handle) != revision || stamp(current) != revision {
		_ = f.Close()
		return errors.New("暂存文件无法继续写入，请重新核对")
	}
	l.upload = &uploadState{f: f, tmp: tmp, final: final, declared: size, sent: offset, digest: sum}
	return nil
}

// UploadCommit binds the bytes read by the uploader to the reviewed local
// source, including when a document provider changes content mid-transfer.
func (l *Link) UploadCommit(digest string) (string, error) {
	if l.upload == nil || !validDigest(digest) || fmt.Sprintf("%x", l.upload.digest.Sum(nil)) != digest {
		l.Close()
		return "", errors.New("本机来源内容已变化，未提交目标文件")
	}
	return l.UploadFinish()
}

// ReviewMove only reads the two exact paths involved in a reversible rename.
func (l *Link) ReviewMove(dir, name, token, revision string) (string, error) {
	if !transferID.MatchString(token) || !validDigest(revision) {
		return "", errors.New("回收记录无效")
	}
	src, err := childPath(dir, name)
	if err != nil {
		return "", err
	}
	tmp, err := childPath(dir, ".serverloom-"+token+".recycle")
	if err != nil || src == tmp {
		return "", errors.New("回收路径无效")
	}
	fs, err := l.fileChannel(dir)
	if err != nil {
		return "", err
	}
	defer l.Close()
	check := func(p string) string {
		st, err := fs.Lstat(p)
		if os.IsNotExist(err) {
			return "absent"
		}
		if err != nil {
			return "unknown"
		}
		if !st.Mode().IsRegular() || stamp(st) != revision {
			return "different"
		}
		return "matches"
	}
	return toJSON(map[string]string{"target": check(src), "recycled": check(tmp)}), nil
}
