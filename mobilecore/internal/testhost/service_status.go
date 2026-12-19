package testhost

import (
	"fmt"
	"io"
	"strings"
	"time"

	"golang.org/x/crypto/ssh"
)

// Only exact packaged commands arrive here. The simulator never runs them.
func (h *Host) serviceStatus(user string, docker bool, c ssh.Channel) uint32 {
	if user == "slow" {
		time.Sleep(3 * time.Second)
	}
	if user == "missing" && docker {
		return 127
	}
	if user == "limited" && docker {
		io.WriteString(c.Stderr(), "permission denied while trying to connect to the Docker daemon: private-fixture")
		return 1
	}
	if user == "oversize" && docker {
		io.WriteString(c, strings.Repeat("x", 300000))
		return 0
	}
	now := time.Now().UTC()
	if user == "clock" {
		now = now.Add(-time.Hour)
	}
	fmt.Fprintf(c, "NT6 %d\n", now.Unix())
	if docker {
		health := "unhealthy"
		// An opt-in isolated WorkManager test observes one ongoing health
		// failure and a sustained recovery on the same container ID.
		if user == "service-cycle" {
			if h.serviceCycle.Add(1) > 3 {
				health = "healthy"
			}
		} else if h.dockerReads.Add(1)%2 == 0 {
			health = "healthy"
		}
		fmt.Fprintf(c, "%s|edge-api|running|Up 3 minutes (%s)\n", strings.Repeat("edffa138", 8), health)
		fmt.Fprintf(c, "%s|jobs-worker|exited|Exited (137) 2 minutes ago\n", strings.Repeat("2fde40ca", 8))
		fmt.Fprintf(c, "%s|postgres|running|Up 2 days (healthy)\n", strings.Repeat("077ac3ff", 8))
		fmt.Fprintf(c, "%s|nightly-export|exited|Exited (0) 4 hours ago\n", strings.Repeat("49eb9821", 8))
		return 0
	}
	if user == "legacy" {
		// A large, truncated interval must not generate false disappearances.
		for i := 0; i < 520; i++ {
			fmt.Fprintf(c, "Id=queue@%03d.service\nLoadState=loaded\nActiveState=active\nSubState=running\nResult=success\n\n", i)
		}
		return 0
	}
	for _, row := range []struct {
		name, state, sub, result string
		n, min                   int
	}{
		{"sync-worker", "failed", "failed", "exit-code", 3, 2},
		{"nginx", "active", "running", "success", 0, 280},
		{"backup", "inactive", "dead", "success", 0, 520},
		{"init-db", "active", "exited", "success", 0, 960},
	} {
		fmt.Fprintf(c, "Id=%s.service\nLoadState=loaded\nActiveState=%s\nSubState=%s\nResult=%s\nNRestarts=%d\nStateChangeTimestamp=%s\n\n", row.name, row.state, row.sub, row.result, row.n, now.Add(-time.Duration(row.min)*time.Minute).Format("Mon 2006-01-02 15:04:05 UTC"))
	}
	return 0
}
