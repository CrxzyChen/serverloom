//go:build windows

package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"unsafe"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/relay"
	"golang.org/x/sys/windows"
)

func protect(data []byte, seal bool) ([]byte, error) {
	if len(data) == 0 || len(data) > 4<<20 {
		return nil, errors.New("无效的本地配对数据")
	}
	in := windows.DataBlob{Size: uint32(len(data)), Data: &data[0]}
	var out windows.DataBlob
	var err error
	if seal {
		err = windows.CryptProtectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	} else {
		err = windows.CryptUnprotectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	}
	if err != nil {
		return nil, errors.New("Windows 无法保护或读取配对数据，请核对当前登录账户")
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	p := unsafe.Slice(out.Data, int(out.Size))
	defer clear(p)
	return bytes.Clone(p), nil
}

// A single lock covers reading the durable queue, committing new records and
// publishing a batch. -forget cannot race an in-flight save and resurrect keys.
type storage struct{ dir string }

func (d storage) file() string { return filepath.Join(d.dir, "mobile.dpapi") }
func (d storage) load() (relay.State, error) {
	var s relay.State
	b, err := relay.ReadFile(d.file(), 4<<20)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return s, errors.New("无法打开本地配对记录")
	}
	raw, err := protect(b, false)
	if err != nil {
		return s, err
	}
	defer clear(raw)
	if json.Unmarshal(raw, &s) != nil || (s.Active() && (s.Pair.Check() != nil || len(s.Pins) != len(s.Pair.Hosts) || len(s.Epoch) != 32)) {
		return s, errors.New("无法验证本地配对记录")
	}
	return s, nil
}
func (d storage) save(s relay.State) error {
	b, err := json.Marshal(&s)
	if err != nil {
		return errors.New("无法编码通知队列")
	}
	defer clear(b)
	raw, err := protect(b, true)
	if err != nil {
		return err
	}
	temp := d.file() + ".new"
	fail := errors.New("写入通知队列失败，请检查磁盘空间和目录权限")
	f, err := os.OpenFile(temp, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0600)
	if err != nil {
		return fail
	}
	if _, err = f.Write(raw); err == nil {
		err = f.Sync()
	}
	if f.Close() != nil || err != nil {
		return fail
	}
	from, _ := windows.UTF16PtrFromString(temp)
	to, _ := windows.UTF16PtrFromString(d.file())
	if windows.MoveFileEx(from, to, windows.MOVEFILE_REPLACE_EXISTING|windows.MOVEFILE_WRITE_THROUGH) != nil {
		return fail
	}
	return nil
}
func (d storage) locked(job func() error) error {
	if err := os.MkdirAll(d.dir, 0700); err != nil {
		return errors.New("无法打开本地程序目录")
	}
	lock, err := os.OpenFile(filepath.Join(d.dir, "write.lock"), os.O_RDWR|os.O_CREATE, 0600)
	if err != nil {
		return errors.New("无法访问配对锁")
	}
	defer lock.Close()
	handle := windows.Handle(lock.Fd())
	var pos windows.Overlapped
	if windows.LockFileEx(handle, windows.LOCKFILE_EXCLUSIVE_LOCK, 0, 1, 0, &pos) != nil {
		return errors.New("无法锁定配对数据")
	}
	defer windows.UnlockFileEx(handle, 0, 1, 0, &pos)
	return job()
}

// Paired devices may receive the Android and Windows upgrades in either order.
func desktopExecutable(name string) bool {
	return strings.EqualFold(name, "NodeTern.exe") || strings.EqualFold(name, "ServerLoom.exe")
}

func desktopRunning() bool {
	h, err := windows.CreateToolhelp32Snapshot(windows.TH32CS_SNAPPROCESS, 0)
	if err != nil {
		return false
	}
	defer windows.CloseHandle(h)
	var p windows.ProcessEntry32
	p.Size = uint32(unsafe.Sizeof(p))
	var current uint32
	if windows.ProcessIdToSessionId(windows.GetCurrentProcessId(), &current) != nil {
		return false
	}
	for e := windows.Process32First(h, &p); e == nil; e = windows.Process32Next(h, &p) {
		if desktopExecutable(windows.UTF16ToString(p.ExeFile[:])) {
			var id uint32
			if windows.ProcessIdToSessionId(p.ProcessID, &id) == nil && id == current {
				return true
			}
		}
	}
	return false
}
