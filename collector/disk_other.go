//go:build !linux

package main

import "context"

// Production artifacts target Linux; portable unit tests exercise storage on Windows.
func freeSpace(string) (uint64, error)                        { return ^uint64(0), nil }
func diskUsage(context.Context, string) ([]diskReading, bool) { return nil, true }
