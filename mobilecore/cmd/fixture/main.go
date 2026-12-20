// Starts one loopback-only SSH fixture for Android instrumentation over adb reverse.
package main

import (
	"flag"
	"fmt"
	"github.com/CrxzyChen/serverloom/mobilecore/internal/testhost"
	"os"
	"time"
)

func main() {
	port := flag.Int("port", 34227, "loopback port")
	multiKey := flag.Bool("multi-key", false, "also offer ECDSA alongside the pinned Ed25519 host key")
	file := flag.String("bundle", "", "new encrypted test fixture path")
	module := flag.String("module", "../electron/migration.cjs", "desktop migration module")
	flag.Parse()
	start := testhost.Start
	if *multiKey {
		start = testhost.StartMultiKey
	}
	h, err := start(*port)
	if err != nil {
		panic(err)
	}
	defer h.Close()
	b, err := h.Bundle(*module, true)
	if err != nil {
		panic(err)
	}
	f, err := os.OpenFile(*file, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		panic(err)
	}
	if _, err = f.Write(b); err != nil {
		panic(err)
	}
	if err = f.Close(); err != nil {
		panic(err)
	}
	fmt.Println("Loopback fixture ready", *port)
	time.Sleep(3 * time.Hour)
}
