module github.com/CrxzyChen/serverloom/mobilecore

go 1.26.0

require (
	github.com/SherClockHolmes/webpush-go v1.4.0
	github.com/pkg/sftp v1.13.13
	golang.org/x/crypto v0.61.0
	golang.org/x/sys v0.51.0
	golang.org/x/term v0.49.0
)

require (
	github.com/golang-jwt/jwt/v5 v5.4.0 // indirect
	github.com/kr/fs v0.1.0 // indirect
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
	golang.org/x/mod v0.44.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/tools v0.54.0 // indirect
)

tool (
	golang.org/x/mobile/cmd/gobind
	golang.org/x/mobile/cmd/gomobile
)
