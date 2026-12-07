//go:build linux

package main

import "golang.org/x/sys/unix"

func freeSpace(path string) (uint64, error) {
	var stat unix.Statfs_t
	e := unix.Statfs(path, &stat)
	return stat.Bavail * uint64(stat.Bsize), e
}
