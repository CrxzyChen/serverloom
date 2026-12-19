package mobilecore

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"strings"
	"testing"
)

func testDigest(s string) string { return fmt.Sprintf("%x", sha256.Sum256([]byte(s))) }

func TestVerifyDownloadDirectoryRevision(t *testing.T) {
	l := connected(t, host(t), "editor")
	if err := l.CreateDirectory("/", "tree"); err != nil {
		t.Fatal(err)
	}
	raw, err := l.List("/")
	var listing struct {
		Rows []struct{ Name, Revision string }
	}
	if err != nil || json.Unmarshal([]byte(raw), &listing) != nil {
		t.Fatal("missing directory snapshot", err)
	}
	for _, entry := range listing.Rows {
		if entry.Name == "tree" {
			if err := l.VerifyDirectory("/tree", entry.Revision); err != nil {
				t.Fatal(err)
			}
			if l.VerifyDirectory("/tree", "stale") == nil || l.VerifyDirectory("/missing", entry.Revision) == nil {
				t.Fatal("changed folder accepted")
			}
			return
		}
	}
	t.Fatal("new folder not found")
}

func TestStorageFailureNeverPublishesOrReplaces(t *testing.T) {
	h := host(t)
	full := connected(t, h, "disk-full")
	if err := full.UploadStart("/", "example", token1, 5); err != nil {
		t.Fatal(err)
	}
	if err := full.UploadWrite([]byte("hello")); err == nil {
		t.Fatal("missing failure on full volume")
	}
	u := connected(t, h, "editor")
	if err := u.UploadStart("/", "example", token2, 5); err != nil {
		t.Fatal(err)
	}
	if err := u.UploadWrite([]byte("hello")); err != nil {
		t.Fatal(err)
	}
	if _, err := u.UploadCommit(testDigest("hello")); err != nil {
		t.Fatal(err)
	}
	raw, err := connected(t, h, "editor").List("/")
	var listing struct {
		Rows []struct{ Name, Revision string }
	}
	if err != nil || json.Unmarshal([]byte(raw), &listing) != nil {
		t.Fatal("missing list", err)
	}
	for _, item := range listing.Rows {
		if item.Name != "example" {
			continue
		}
		_, err := connected(t, h, "no-backup").SaveText("/", "example", item.Revision, "hello", "after", token3)
		if err == nil || !strings.Contains(err.Error(), "原件") {
			t.Fatal("expected backup failure", err)
		}
		body, err := connected(t, h, "editor").ReadApprovedFile("/example")
		if err != nil || body != "hello" {
			t.Fatal("original damaged")
		}
		return
	}
	t.Fatal("expected example")
}

func TestInterruptedUploadReviewAndResume(t *testing.T) {
	h := host(t)
	open := func() *Link { return connected(t, h, "editor") }
	prefix := strings.Repeat("界", 32000)
	body := prefix + "last chunk"
	full := testDigest(body)
	size, offset := int64(len(body)), int64(len(prefix))
	u := open()
	if err := u.UploadStart("/", "target", token1, size); err != nil {
		t.Fatal(err)
	}
	if err := u.UploadWrite([]byte(prefix)); err != nil {
		t.Fatal(err)
	}
	u.Close()
	var result struct {
		Target, Part, PartRevision string
		PartSize                   int64
	}
	raw, err := open().ReviewWrite("/", "target", token1, full, "")
	if err != nil || json.Unmarshal([]byte(raw), &result) != nil || result.Target != "absent" ||
		result.Part != "different" || result.PartSize != offset || !validDigest(result.PartRevision) {
		t.Fatal("invalid checkpoint", err, raw)
	}
	if err := open().UploadResume("/", "target", token1, size, offset, result.PartRevision, full); err == nil {
		t.Fatal("wrong prefix allowed")
	}
	if err := open().UploadResume("/", "target", token1, size, offset, testDigest("other"), testDigest(prefix)); err == nil {
		t.Fatal("wrong revision allowed")
	}
	if err := open().UploadResume("/", "target", token1, size, offset-1, result.PartRevision, testDigest(prefix)); err == nil {
		t.Fatal("wrong offset allowed")
	}
	resume := open()
	if err := resume.UploadResume("/", "target", token1, size, offset, result.PartRevision, testDigest(prefix)); err != nil {
		t.Fatal(err)
	}
	if err := resume.UploadWrite([]byte("last chunk")); err != nil {
		t.Fatal(err)
	}
	if _, err = resume.UploadCommit(full); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		raw, err := open().ReviewWrite("/", "target", token1, full, "")
		if err != nil || json.Unmarshal([]byte(raw), &result) != nil || result.Target != "matches" || result.Part != "absent" {
			t.Fatal("review after lost response", err, raw)
		}
	}
	if err := open().UploadResume("/", "target", token1, size, offset, result.PartRevision, testDigest(prefix)); err == nil {
		t.Fatal("existing target accepted")
	}
}

func TestReviewBackupChangedSourceAndRecycle(t *testing.T) {
	h := host(t)
	open := func() *Link { return connected(t, h, "editor") }
	digest := testDigest("before")
	for i, token := range []string{token1, token2} {
		u := open()
		if err := u.UploadStart("/", "example", token, 6); err != nil {
			t.Fatal(err)
		}
		if err := u.UploadWrite([]byte("before")); err != nil {
			t.Fatal(err)
		}
		if i == 0 {
			if _, err := u.UploadCommit(testDigest("different")); err == nil {
				t.Fatal("source changed")
			}
			continue
		}
		if _, err := u.UploadCommit(digest); err != nil {
			t.Fatal(err)
		}
	}
	revision := func() string {
		var list struct {
			Rows []struct{ Name, Revision string }
		}
		raw, err := open().List("/")
		if err != nil || json.Unmarshal([]byte(raw), &list) != nil {
			t.Fatal("list", err)
		}
		for _, item := range list.Rows {
			if item.Name == "example" {
				return item.Revision
			}
		}
		t.Fatal("example not found")
		return ""
	}
	if _, err := open().SaveText("/", "example", revision(), "before", "after", token3); err != nil {
		t.Fatal(err)
	}
	raw, err := open().ReviewWrite("/", "example", token3, testDigest("after"), digest)
	var check struct{ Target, Backup, Part, Recycled string }
	if err != nil || json.Unmarshal([]byte(raw), &check) != nil || check.Backup != "original" ||
		check.Target != "matches" || check.Part != "absent" || strings.Contains(raw, "before") {
		t.Fatal(raw, err)
	}
	rev := revision()
	recycled := ".serverloom-" + token3 + ".recycle"
	if err := open().RenameEntry("/", "example", rev, recycled); err != nil {
		t.Fatal(err)
	}
	raw, err = open().ReviewMove("/", "example", token3, rev)
	if err != nil || json.Unmarshal([]byte(raw), &check) != nil || check.Target != "absent" || check.Recycled != "matches" {
		t.Fatal(raw, err)
	}
	if err := open().RenameEntry("/", recycled, rev, "example"); err != nil {
		t.Fatal(err)
	}
	raw, err = open().ReviewMove("/", "example", token3, rev)
	if err != nil || json.Unmarshal([]byte(raw), &check) != nil || check.Target != "matches" || check.Recycled != "absent" {
		t.Fatal(raw, err)
	}
	for _, name := range []string{".", "..", "a/b", ".serverloom-" + token3 + ".part"} {
		if _, err := open().ReviewWrite("/", name, token3, digest, ""); err == nil {
			t.Fatal("invalid path accepted")
		}
	}
}
