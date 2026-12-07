//go:build !linux

package main

// Production artifacts target Linux; portable unit tests exercise storage on Windows.
func freeSpace(string) (uint64, error) { return ^uint64(0), nil }
