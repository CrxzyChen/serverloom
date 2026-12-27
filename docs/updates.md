# Software updates

NodeTern supports Windows NSIS installation and in-app updates. The status bar opens **Settings → About and updates**. Checks run 30 seconds after startup and every six hours when enabled. Downloads and installation always require user actions. Closing to the tray or ordinary application exit never installs an update implicitly.

## Distribution and channels

NodeTern keeps the Windows application ID `dev.serverloom.desktop`, user profile `%APPDATA%\serverloom` and existing GitHub feed. The first renamed Windows build is `0.11.0-beta.2`. Its update manifest points to `NodeTern-Setup-0.11.0-beta.2-x64.exe`. The staged build can be tested against an unpacked ServerLoom portable release with `node scripts/smoke-brand-upgrade.mjs <old-exe> <new-exe>`. This check uses one isolated synthetic profile for both executables.

- Installed Windows builds use `electron-updater` with the public GitHub Releases provider for `CrxzyChen/serverloom`.
- Portable builds check the [public GitHub release index](https://docs.github.com/en/rest/releases/releases#list-releases) and open a version download page. The client considers the latest 100 records, limits the response to 4 MiB and skips drafts and releases without a matching Windows asset. It requires the exact project download URL, filename, version and upload state. When an asset has a SHA-256 digest, **核对下载文件** compares a selected ZIP or EXE locally. Only the native picker supplies the path. The renderer receives the published name on success. The file is never executed by this action.
- Stable receives only stable releases. Beta receives Beta and stable releases. Alpha receives Alpha, Beta and stable releases. All three require a higher semantic version. Changing channels clears the previous offer.
- The first launch defaults to the build's channel. An existing selection survives upgrades. To stop receiving newer Alpha builds after moving to Beta, select **Beta · 公测版** in **设置 → 关于与更新**. An app that already has a pending download or installation must finish or cancel that operation first.
- Starting with Beta.1, the main window opens after saved update preferences have loaded. A channel without any eligible public release reports that it is current. Provider errors remain visible.
- The desktop and pinned public Codex runtime are updated together. Authentication, SSH credentials, attachments, conversations and task data remain in the application user-data directory.
- GitHub publication must be completed before real update discovery can succeed. No GitHub access token is shipped in the client.

Android Beta.11 uses the tag `v0.1.0-beta.11` and ships two APKs. The Windows installer checks the newest eligible tag in GitHub’s Atom feed for `beta.yml`. The manifest attached to this Android release keeps the Windows version, tag, filename, size and SHA-512 on [Windows Beta.9](https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0-beta.9). Portable clients skip the Android release.

## Download and review

Installed builds respect the updater's system and rollout eligibility decision as well as the selected channel. The client accepts one full x64 installer. The legacy and current YAML fields must agree on the filename and SHA-512 digest. A download starts only after a click. **取消下载** cancels the active transfer or verification and keeps the offer for a new attempt. **稍后再说** dismisses the ready state and allows a channel change. Already cached bytes remain under the updater's normal management. No update runs on ordinary quit.

The client hashes the downloaded installer and checks its size, then repeats those checks after the queue and backup are prepared. A changed or missing file stops the handoff, releases the scheduler and requires a new check. The next check creates a fresh updater instance so a cached file is revalidated. A new unsaved edit during final preparation also stops the handoff. The caller must confirm again after saving. File integrity and Windows publisher identity are separate checks.

Android uses the same public release index only on request. The APK filename supplies the Android version independently of the desktop tag. See the [Android guide](android-beta.12.md#选择安装包) for channel selection, local file review and manual installation.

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
npm run release:rehearse
```

The `release-update` directory contains the NSIS installer, `.exe.blockmap`, portable ZIP, channel YAML files and SHA256SUMS. Run the checker on Windows with PowerShell 7.2 or newer and the corresponding `win-unpacked` directory still present. Every required channel must name exactly one installer. Both the modern and legacy metadata must agree with its version, path, size and SHA-512. The checker validates the block map structure and covered length and compares every portable file to the unpacked build by SHA-256. The optional NSIS elevation helper can be absent from the ZIP.

The Windows release workflow builds on a version tag matching `package.json`, then creates a **draft** with all allowlisted assets. Android-only tags matching `v0.1.0-beta.*` skip Windows packaging and still trigger CI. Preview tags are marked prerelease. A maintainer reviews artifacts and publishes the draft only after all uploads succeed. `workflow_dispatch` builds downloadable CI artifacts without creating a release. Do not upload unpacked build diagnostics or private test artifacts. Source privacy checks and runtime provenance verification run before packaging.

### Windows code signing

Windows Beta.12 and the earlier public Windows Betas are unsigned. The project is considering free signing options only. Prerelease builds can continue with an explicit warning and file checksums. Checksums establish file integrity relative to the supplied digest. They cannot identify the publisher. The existing stable release check still requires valid, matching Authenticode signatures on the application and installer.

[SignPath Foundation](https://signpath.org/terms) offers free signing for eligible open-source projects under the foundation's publisher name. Its [application](https://signpath.org/apply) asks for evidence of adoption and a verifiable build process. If pursuing this option, document the review and approval roles and privacy policy, and keep upstream executables outside the project signing scope. No integration is active. [Microsoft Store signing](https://learn.microsoft.com/en-us/windows/apps/package-and-deploy/code-signing-options) covers MSIX distribution through the Store. It does not sign the NSIS installer distributed on GitHub.

For trusted version tags the build step reads optional repository secrets `WINDOWS_CSC_LINK` and `WINDOWS_CSC_KEY_PASSWORD` into the standard builder variables. Configure them only in a protected release environment. Never commit certificate material or passwords. Verify installed-build upgrades on a clean Windows machine before promoting a stable release.

### Portable migration

The portable migration test runs the previous executable and the candidate sequentially in a fresh synthetic profile. It checks the server identity, connection version, paused schedule, saved update channel, disabled automatic checks and both 880 px and 1360 px layouts. Beta.12 adds an upgrade check from Windows Beta.9. Earlier checks covered Beta.1 through Beta.8. The test never invokes an installed user's application or publishes an update.

Beta.4 also handles an application-managed key that already belongs to the current user on a volume granting Modify access. Windows distinguishes [changing permissions and assigning an owner](https://learn.microsoft.com/en-us/windows/win32/secauthz/standard-access-rights). The app requests an owner change only if needed. After writing permissions, it reads them back and verifies the owner and a protected list granting full control exclusively to that user. A failed check stops the connection attempt. External key files remain untouched.

## Verification

To exercise the packaged Windows application over SSH, run `node scripts/smoke-service-ssh.mjs "<unpacked-folder>/NodeTern.exe" "<output-directory>"` in the repository with Go and the development dependencies installed. Use a trusted copy built from the current version. The test creates a fresh application profile and a loopback SSH server with generated sample identities. It imports the synthetic connection bundle and checks the actual service queries, status changes, denied access, clock differences, missing Docker CLI and a truncated list of 520 services. It then restarts the isolated profile and checks the encrypted selections and a two-host refresh. It stops the test server at the end. The output directory retains the isolated fixture and profile for review.

For an upgrade check, append `--from-beta7 "<path-to-trusted-Beta.7>/NodeTern.exe"` after the output directory. The earlier build creates three encrypted follows across two hosts. Before refreshing, the candidate must preserve all three identities and histories with zero background monitors enabled.

Use `--from-beta8 "<path-to-trusted-Beta.8>/NodeTern.exe"` to check a mixed profile. The earlier build enables two synthetic units in record-only mode and pauses one. The candidate checks that the two settings, their scheduled observations and the third unmonitored star all survive. It then pauses the remaining monitor through the batch preview.

For the full service monitoring cycle, append `--period` after the output directory. Allow about 45 minutes and keep the test machine awake. The hidden application monitors a synthetic container in record-only mode. The test uses the normal scheduler and expects cumulative event counts of 0, 1, 1 and 2 after four background checks, with one alert and its matching recovery. It does not advance the clock. Separately, the workspace test exercises sustained failures and a simulated notification to verify deduplication, navigation and compact layouts.

For a local Windows and Android candidate, place the verified Windows assets, their checksums and `更新说明.md` under `Windows/`, then put the output of `scripts/package-android.ps1` under `Android/`. The top-level `README.md` names both versions and the delivered packages. Run `node scripts/check-delivery.cjs <directory> --create` once to create a combined SHA-256 list. The command refuses unexpected files and will never overwrite an existing list. Run the same command without `--create` to compare all files against the saved hashes. Keep the original platform-specific signature checks in the build process.

`npm run test:workspace` includes an isolated loopback test using the real Electron updater and a small fixture. After `npm run release:check`, `npm run release:rehearse` uses the generated installer bytes, channel metadata and SHA256SUMS to exercise the same transport and verify the ZIP and EXE. The test interrupts a transfer, rejects an invalid response, changes a single byte in a private cache copy while work is pending, then requires a fresh download. It substitutes operating-system installation and application exit. The release workflow runs this rehearsal before uploading the build artifacts.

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
