package mobilecore

import (
	"bytes"
	"encoding/json"
	"os/exec"
	"testing"

	"github.com/CrxzyChen/serverloom/mobilecore/internal/testhost"
)

func TestMobileBundleReadByDesktop(t *testing.T) {
	h := host(t)
	original, err := h.Bundle("../electron/migration.cjs", false)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := DecodeBundle(original, testhost.Phrase)
	if err != nil {
		t.Fatal(err)
	}
	var rows []endpoint
	if json.Unmarshal([]byte(decoded), &rows) != nil || len(rows) != 1 || len(rows[0].HostBlobs) != 1 || rows[0].Key == "" {
		t.Fatal("missing test host key")
	}
	rows[0].Notes = "演示备注"
	raw := toJSON(rows)
	for _, include := range []bool{false, true} {
		sealed, err := EncodeBundle(raw, testhost.Phrase, include)
		if err != nil {
			t.Fatal(err)
		}
		if bytes.Contains(sealed, []byte("edge-01")) {
			t.Fatal("plaintext endpoint")
		}
		// Use the shipping Electron decoder and its validator, not a copied test decoder.
		js := "const m=require('../electron/migration.cjs');m.unseal(require('fs').readFileSync(0),process.argv[1]).then(p=>{const [r]=m.validatePayload(p);if(r.config.name!=='edge-01'||r.config.group!=='实验组'||r.privateKey||r.hostKeys.length!==1||m.fingerprint(r.hostKeys[0])!==process.argv[2]||r.config.notes!==process.argv[3])throw Error('desktop payload')})"
		expected := ""
		if include {
			expected = rows[0].Notes
		}
		cmd := exec.Command("node", "-e", js, testhost.Phrase, h.Pin, expected)
		cmd.Stdin = bytes.NewReader(sealed)
		if output, err := cmd.CombinedOutput(); err != nil {
			t.Fatal(err, string(output))
		}
	}
	if _, err := EncodeBundle(raw, "short", false); err == nil {
		t.Fatal("weak passphrase")
	}
	if _, err := EncodeBundle(toJSON(append(rows, rows...)), testhost.Phrase, false); err == nil {
		t.Fatal("duplicate accepted")
	}
	rows[0].Pins = nil
	if _, err := EncodeBundle(toJSON(rows), testhost.Phrase, false); err == nil {
		t.Fatal("unpinned blob exported")
	}
}
