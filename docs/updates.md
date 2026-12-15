# Software updates

NodeTern supports Windows NSIS installation and in-app updates. The status bar opens **Settings → About and updates**. Checks run 30 seconds after startup and every six hours when enabled. Downloads and installation always require user actions. Closing to the tray or ordinary application exit never installs an update implicitly.

## Distribution and channels

NodeTern keeps the Windows application ID `dev.serverloom.desktop`, user profile `%APPDATA%\serverloom` and existing GitHub feed. The first renamed Windows build is `0.11.0-beta.2`. Its update manifest points to `NodeTern-Setup-0.11.0-beta.2-x64.exe`. The staged build can be tested against an unpacked ServerLoom portable release with `node scripts/smoke-brand-upgrade.mjs <old-exe> <new-exe>`. This check uses one isolated synthetic profile for both executables.

- Installed Windows builds use `electron-updater` with the public GitHub Releases provider for `CrxzyChen/serverloom`.
- Portable builds check public release metadata and open a version download page. Install the NSIS edition once to enable in-app installation. Development builds cannot self-install.
- Stable receives only stable releases. Beta receives Beta and stable releases. Alpha receives Alpha, Beta and stable releases. All three require a higher semantic version. Changing channels clears the previous offer.
- The first launch defaults to the build's channel. An existing selection survives upgrades. To stop receiving newer Alpha builds after moving to Beta, select **Beta · 公测版** in **设置 → 关于与更新**. An app that already has a pending download or installation must finish or cancel that operation first.
- Starting with Beta.1, the main window opens after saved update preferences have loaded. A channel without any eligible public release reports that it is current. Provider errors remain visible.
- The desktop and pinned public Codex runtime are updated together. Authentication, SSH credentials, attachments, conversations and task data remain in the application user-data directory.
- GitHub publication must be completed before real update discovery can succeed. No GitHub access token is shipped in the client.

## Task coordination

Downloading does not suspend work. After the user confirms **Restart and update**, new manual jobs, automatic dispatch, new SSH operations, transfers and imports are held. Existing jobs and transfers finish, including any approvals. Waiting can be canceled. The user's normal scheduler pause preference is unchanged.

Once idle, the application records the IDs of queued, never-started jobs and writes a timestamped snapshot of the JSON store under `userData/update-backups`. It then launches the installer and uses the dedicated quit path so the tray cannot hide the window instead. SSH and SFTP connections close at exit. On startup, only the explicitly preserved queued jobs can resume; uncertain running jobs are interrupted and never replayed. Missed scheduled times follow each task's existing skip/catch-up-once policy.

The backup stays local and covers the JSON ledger. Credentials, attachment files, conversation display storage and encrypted editor drafts are separate. Since alpha.11 snapshots are encrypted for the local OS account. Prior JSON snapshots can be read on this machine. **设置 → 备份与恢复** opens the [restore workflow](workspace.md#备份与故障恢复). A live update can carry queued work across one restart. A historical restore disables schedules and watches, clears resume markers and interrupts incomplete runs. This is data recovery only. If an installer is canceled after exit, restart the existing version. Publish a higher corrected version to fix a defective build.

## Building and publishing

```powershell
npm ci
npm test
npm run privacy:check
npm run runtime:fetch
npm run collector:build
npm run notices
npm run dist
npm run release:check
```

Output in `release-update`: NSIS installer, `.exe.blockmap`, portable ZIP, channel YAML files and SHA256SUMS. The release checker validates the exact version, installer size and SHA-512 against the updater manifests. Upload the generated assets together; never hand-edit download hashes.

The release workflow builds on a version tag matching `package.json`, then creates a **draft** with all allowlisted assets. Preview tags are marked prerelease. A maintainer reviews artifacts and publishes the draft only after all uploads succeed. `workflow_dispatch` builds downloadable CI artifacts without creating a release. Do not upload unpacked build diagnostics or private test artifacts. Source privacy checks and runtime provenance verification run before packaging.

The Windows Beta.1 and Beta.2 releases are unsigned. HTTPS and manifest hashes provide transport and integrity checks. They cannot independently verify the publisher. Production Windows signing requires a publisher certificate configured in the protected build environment. Never commit certificate material or passwords. Keep the publisher identity stable so updater signature validation can work across releases. Validate installed-build upgrades on a clean Windows machine before promoting a stable release.

## Verification

Unit tests cover version/channel selection, failure recovery, waiting for tasks and file operations, cancellation, and queue preservation across restart. `scripts/smoke-updates.mjs` tests real Electron IPC, the settings view, narrow layout, Markdown, progress, cancellation and error handling with synthetic release transport. It does not publish to GitHub or install a production update on the developer machine.


### Local alpha.2 acceptance

- 66 unit tests passed, including 8 new updater/queue recovery cases.
- Production Vite build and NSIS + ZIP packaging passed; five generated assets passed manifest/hash verification.
- Real electron-updater loopback transport rejected a corrupt payload, downloaded valid bytes and emitted the native quit-for-update event. OS installer execution was deliberately substituted in this test.
- Real Electron update UI passed settings persistence, Markdown safety, progress, waiting/cancel, guarded IPC and error recovery. Reviewed at 1360×900 and 960×720 with 125% zoom; the compact capture uses Electron capturePage to avoid Playwright zoom cropping. Visual rubric: 9/10, no zero category.
- Scheduler approval/queue/tray/ordinary-exit regression and packaged application startup passed.
- Source privacy check and portable archive integrity/private-path/private-endpoint scans passed.
- Installer signature status: unsigned. GitHub publication and a complete installed-to-installed production upgrade have not been performed in this workspace.


### alpha.3 migration compatibility fix

The product rename accidentally changed AES-GCM additional authenticated data while retaining connection-package version 1. Original Servers packages therefore failed authentication in alpha.1/alpha.2 even with the correct passphrase. alpha.3 accepts both known historical contexts, requiring full GCM authentication for each, and writes the original immutable protocol context. Passphrases are used exactly as entered, including spaces and Unicode; no trimming, normalization or authentication bypass is applied. Existing files do not need to be re-exported. Import using alpha.3 or later on the destination computer.


### alpha.4 SSH permissions and server context

Windows imported credentials now receive a fresh owner-only protected DACL rather than retaining unrelated explicit access entries. Previously imported application-managed keys are repaired before use, without changing key bytes or remote authorized_keys. External private-key files are not modified automatically. OpenSSH failures distinguish local permissions, unreadable keys, invalid format, passphrase requirements and remote authentication rejection.

The SSH terminal uses ssh2; probes and remote commands use system OpenSSH. Their local private-key permission checks differ. A terminal connection therefore does not prove that OpenSSH can load the same file. Resource shortcuts now bind the selected server to the Copilot conversation, and server-list tool results include the current task's server context.


alpha.4 validation: 69 unit tests passed. A synthetic Windows RSA key with an unrelated explicit read ACE was rejected by the system ssh-keygen, accepted after managed-key preparation, and retained its original content hash. An external fixture's ACL was unchanged. Real Electron tests verified selected-server shortcut binding, target switching and legacy migration import. No production server credentials or ACLs were modified during development.
