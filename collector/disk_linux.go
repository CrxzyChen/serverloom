//go:build linux

package main

import (
	"context"
	"os"
	"path/filepath"

	"golang.org/x/sys/unix"
)

func freeSpace(path string) (uint64, error) {
	var stat unix.Statfs_t
	e := unix.Statfs(path, &stat)
	return stat.Bavail * uint64(stat.Bsize), e
}

func diskUsage(ctx context.Context, root string) ([]diskReading, bool) {
	mounts, partial := []string{"/"}, true
	if f, err := os.Open(filepath.Join(root, "proc/self/mountinfo")); err == nil {
		mounts, partial = localMounts(f)
		f.Close()
	}
	readings := make([]diskReading, 0, len(mounts))
	for _, mount := range mounts {
		if ctx.Err() != nil {
			return readings, true
		}
		var stat unix.Statfs_t
		if err := unix.Statfs(filepath.Join(root, mount), &stat); err != nil {
			partial = true
			continue
		}
		if used, ok := diskPercent(stat.Blocks, stat.Bfree, stat.Bavail); ok {
			readings = append(readings, diskReading{Mount: mount, Percent: used})
		} else {
			partial = true
		}
	}
	return readings, partial
}
