# nx2androidX — Agent Guide

> This file is the repository's **authoritative context for AI agents**. `CLAUDE.md` only points here and does not duplicate this content.
>
> **In one sentence: this fork is Android-only, and the product is a mobile app (APK).** PC / iOS-related directories in the repository do not mean the project is moving in either direction.

## 1. Project identity

**nx2androidX has exactly one product: an Android mobile app (APK).**

- Lineage: `shirai91/nx2android` (a desktop tool that ports games on a PC and produces data packs) → this fork moves porting into the mobile app. Porting, game execution, and data-pack management all happen on the phone, with no computer in between. The engine comes from `seedds/nxnative` (the Apple/iOS line) and is forked under `nxnative/`.
- There is no "PC version of nx2androidX" product and no PC roadmap.

PC / iOS-related directories in the repository **do not** imply that the project should move in those directions:

| Location | What it is | Status in this fork |
|---|---|---|
| `android/` | Gradle + Kotlin mobile app | **The product itself** |
| `nxnative/dm/android/` | Android runtime (Vulkan backend, Horizon host, input, overlays, pause menu) | **The product itself** |
| `nxnative/dm/games/<title ID>/` | Game profiles; the Android-relevant key is `android.tsv` | **The product itself** |
| `porter/` | Porting pipeline (Python) | Active code: shared by the player desktop tool and the mobile app |
| `phone_tools/` | Small on-device tools (Python) | Shipped in the phone payload (`tool/tools/`); invoked by name by the assistant and players, versioned with the pipeline |
| `gui/` | Desktop shell (PySide/Tk) | Player-facing tool, not the development focus |
| `packaging/` | Player desktop zip + `android-apk/` APK builds | The desktop zip is a player distribution; **the APK is this fork's product** |
| `nxnative/` (the rest) | Upstream engine fork | Runtime work belongs in `dm/android/`; `nxnative/AGENTS.md` and `nxnative/docs/` describe the upstream Apple/iOS line, not this fork's direction |
| `nxnative/dm/ios/` | Upstream iOS code | Upstream legacy; this fork does not modify it |

## 2. Questions about running, packaging, releasing, or installing always mean Android

Players install the **APK** on their phones. Porting, data packs, and game execution all happen on the phone.

- ✅ Build an APK: `bash packaging/android-apk/build_apk.sh [debug|release]`
  (Requires the `gh` CLI to be authenticated. The payload comes from the public `NixPort/nixport-rootfs` release and needs no extra token. Downloads are cached in `packaging/android-apk/.cache` and are not committed.)
- ✅ CI: `.github/workflows/android-apk.yml` — **builds are triggered only by tags** (`workflow_dispatch` can produce a manual build artifact; branch pushes do not build). Once a tag is pushed, the build starts and automatically attaches the APK to the release after the release is created.
- ✅ On-device installation and debugging: adb; device details are in `devtools/device.json`; see `.claude/skills/switch-android-port`.
- ✅ Rebuild after host/shader changes: `nxnative/dm/android/build.py`.
- ❌ Do not answer Android questions with instructions to download `nx2android-<version>-windows-x64.zip` and run the desktop version.
- ❌ Do not present `python packaging/build_bundle.py` (the player desktop zip) as this fork's packaging/release process.
- ❌ Do not cite upstream iOS / IPA / Metal workflows (`nxnative/AGENTS.md`, `nxnative/docs/agents/`) as this fork's process.

The README's "For players" section describes the desktop tool. That remains a real player distribution; it is simply not this fork's development target.

## 3. Releases (single source of truth)

This line's version is **its own** since 1.0.0: `porter/__init__.py` holds it (`1.0.0`), and an upstream sync does not change it. The last digit is the working number: it goes up on every release until a major or minor change is forced. A release tag is the version itself (`v1.0.0`, `v1.0.1`); the older prerelease shape (`v<version>-alphaNN`) is still read. The repository's release namespace is shared with the nx2Arm line, so a release is only ours when its assets carry this line's APK (`nx2a-ijw-*.apk`) or profile pack (`nx2a-profiles-*.zip`).

- Step-by-step instructions are in the [nx2android-release skill](.claude/skills/nx2android-release/SKILL.md): command order, tag-only builds, artifact verification, promoting an alpha to current, and pitfalls.
- **A QQ-group announcement is sent after a release**: after the APK is attached to the release, `.github/workflows/android-apk.yml` runs `devtools/qq_release_announce.py`, which sends the version, the release notes' changelog lines, release link, and Quark Netdisk link to the group. The release notes are English only now, so the script falls back to the English bullets of the release's `CHANGELOG.md` section. The bot credentials are repository secrets (`QQBOT_APP_ID` / `QQBOT_APP_SECRET` / `QQBOT_GROUP_OPENID`). If they are not configured, only the announcement is skipped; the release proceeds normally. **Announcement failure does not fail the pipeline** (that step uses `continue-on-error`), and a missing group announcement does not affect the release itself.
  `QQBOT_GROUP_OPENID` may contain multiple groups (comma-separated). Send to each group independently and tolerate failures per group; one rejected group does not affect the others. The announcement includes links; if the platform rejects them (`40054010`), the script removes links and retries once, so the announcement is not lost.
- **Netdisk upload is triggered by a release, or run manually by a maintainer**: `.github/workflows/netdisk.yml` runs **after a release is published** (`on: release: [published]`). A maintainer can also run it manually (Actions → Netdisk → Run workflow; **only `zFitness` can run it**). **Pushing a tag does not publish to Netdisk** — `android-apk.yml` only builds. It places the APK and profile pack in the Quark Netdisk folder `nx2AndroidX` under the account's own root (the client labels that root "Mine") and moves files that are not from that version into `旧版本` ("Old versions") there (**move only, never delete**). The release is published immediately after the tag, while the APK is attached by that build later, so the workflow waits for all files (`--wait`) before proceeding.
  Pipeline code is under `devtools/netdisk/`: each Netdisk target is an independent module with its own credentials, tool, and thread. **A failure in one target does not affect the others**. By default it uploads "the most recently cut version"; `--tag` selects a specific version. Add a target by adding a module under `devtools/netdisk/targets/` and one registry entry. The tool is the `kuake` CLI (`python3 -m devtools.netdisk install` installs it under `tools/kuake/`); credentials are repository secret `NX2A_KUAKE_COOKIE` (the full cookie from pan.quark.cn). If absent, only that target is skipped and the others proceed.
  The older manual process is in the [nx2android-quark-upload skill](.claude/skills/nx2android-quark-upload/SKILL.md).
- Publish prereleases as GitHub **pre-releases** (`--prerelease`). The app's update check reads "Latest", so stable players are not pushed onto alpha versions.
  **GitHub does not allow a prerelease to become "Latest"** (API: drafts and prereleases cannot be set as latest). To make an alpha current, clear its prerelease marker (`gh release edit <tag> --prerelease=false`); `alpha` remains in the tag name, and later prereleases do not take that position automatically. **Clearing the marker alone may not move "Latest"**: GitHub fixes `make_latest` at creation time, so explicitly target it afterward: `gh api -X PATCH repos/MWadstein/nx2a-ijw/releases/<id> -F make_latest=true`.
  Current state: `v1.0.1` is this line's newest release (Latest on `MWadstein/nx2a-ijw`); the nx2Arm line's `v0.4.1-alpha04` remains Latest on `zFitness/nx2androidX`.
- **Builds are triggered only by tags**: pushing a branch builds nothing. Pushing a tag starts the build (artifacts come from that tag's commit), which waits for the release to be created before attaching the APK (`gh release create` immediately after the tag is sufficient). **To rebuild, force-push the same tag** (`git tag -f` + `git push --force`) and the build follows the new commit.
- **Every build carries this line's own signing key**, so a release installs over the build before it. The keystore is `~/.android/nx2a-ijw.keystore` here (alias `nx2a-ijw`; never in the repository) and CI restores it from the secrets `NX2A_KEYSTORE_B64` and `NX2A_KEYSTORE_PASSWORD` (`NX2A_KEYSTORE_ALIAS` / `NX2A_KEY_PASSWORD` optional). A tag build without the secrets fails on purpose. Without the keystore locally, Gradle falls back to the machine's debug key — fine for a look, but such a build cannot install over a signed one, so use the key for anything a phone keeps. Lose the keystore and every later release needs an uninstall first.
- **Returning a published release to draft and republishing clears its prerelease marker**: the release step (`--draft=false`) does not pass `--prerelease=true`, so the release becomes stable and "Latest", exposing stable players to alpha. Write the commands as `gh release edit <tag> --draft=true --prerelease=true`, then `gh release edit <tag> --draft=false --prerelease=true`; verify with `gh release view <tag> --json isPrerelease` afterward (the guard also rejects a markerless `--draft`).
- Steps: commit `chore(release): version <x.y.z>` → create annotated tag `v<version>` → push both → `gh release create v<version> --verify-tag --notes-file <notes> --repo MWadstein/nx2a-ijw`, **without a zip**. (A staged tag, `v<version>-alphaNN`, is published with `--prerelease`.)
- **Notes must include a `Community ports` section** naming the community contributions involved in the release (who ported which game and who fixed what). Get the list with `python3 devtools/release_contributors.py` (PRs and authors since the previous tag) and paste it into the notes. Game-level attribution also goes on the corresponding row in `docs/PORT_CHECKLIST.md` (`ported by @handle`); `python3 docs/gen_tables.py` generates that table from profiles and takes attribution from the GitHub account that added the profile.
- The app's `versionName` is in `android/app/build.gradle.kts` (currently `1.0.1`) and must match the tag without `v`.
- **One release carries the phone APK, the game-profile pack and the assistant's engine package, nothing else**. The app does not bundle game profiles (hundreds of MB of shader tables); players import them. The second attachment is `nx2a-profiles-r<revision>-<commit>-<digest>.zip` (cut by CI with `devtools/profiles_zip.py`), and the same file goes to Quark Netdisk. The third is `pi-agent-<version>-<n>.zip`, the optional assistant's engine, which the app downloads only when a player installs the assistant.
- Every `gh` command must include `--repo MWadstein/nx2a-ijw` (the local `gh` default points to a different repository). `zFitness/nx2androidX` is where the nx2Arm line also publishes; this account has pull-only access there, so this line's releases go to `MWadstein/nx2a-ijw`, the page the app's update check reads.
- **The release namespace is shared with the nx2Arm line.** That line publishes plain `v<version>-alphaNN` tags in `zFitness/nx2androidX` (its releases carry `nx2arm-*` assets, `targetCommitish` `arm`; v0.4.1-alpha04 became "Latest" that way). This line now publishes its own releases to `MWadstein/nx2a-ijw`, so its update check reads that page; the asset rule (`nx2a-ijw-*.apk` or `nx2a-profiles-*.zip`) stays as the guard that tells the two lines' releases apart if the check is ever pointed at the shared page again.
- The hook `.claude/hooks/release_guard.py` (configured in `.claude/settings.json`) rejects noncompliant `gh release create|upload|edit` commands.
- **A release does not retest old games**: check only games added or fixed in this release. Problems discovered later in old games belong to a later patch release.
- Bump the version when this line starts a new release line (`1.0.0` → `1.1.0`); an alpha only moves its number. Picking up an upstream base is not a version change any more: the app's version tells players which release they run, not which upstream it was forked from.
- Publish a pre-release as a GitHub pre-release. An alpha that must be the repository's "Latest" (to reach players whose app predates the asset check) has to clear the marker explicitly and set `make_latest`; with the asset-based update check this is no longer needed for our own builds.

## 4. Hard constraints

- **Game files belong only under `.gamedump/<App>/`** (inside the main checkout, git-ignored; `<App>` is the APK name, for example `HadesII`): hard-link downloaded NSP / NSZ / XCI files into it. Do not copy them and do not write them to the download directory; the porter unpacks NSZ / XCZ itself. Debug artifacts (pass dumps, frame captures, recordings, port output) also belong only there. Delete them when finished (port committed and test app uninstalled). Before deleting, confirm that each dump file has at least two hard links (one link means it is the only copy; ask the user first). **Handle `.gamedump` in worktrees the same way**; do not perform ports in session temporary directories.
- **Screenshots and debug captures do not outlive the work.** Take a screen with `python devtools/device_cli.py shot <file>` (streamed with `exec-out`: nothing is written on the device), or delete the device copy right after a raw `screencap` + `pull`. Never leave them at the device's storage root (`/sdcard`) or in `/data/local/tmp` — a raw `screencap -p /sdcard/...` writes straight into the file explorer. Keep the files under `.gamedump/<App>/` and delete them with the other debug artifacts; do not leave images in the OS temp folder either — an agent's session temp folder is not cleaned up. Before ending a session, delete any screenshots you wrote there.
- **Before ending a session**, if it created a `.gamedump` directory or wrote more than 1 GB anywhere, list the remaining directories and why they were kept.
- **`prod.keys` and game files must not enter the repository or chat**; print only key names, never values.
- **Worktree discipline**: `tools/` (NDK, .NET SDK, platform-tools, prod.keys) exists only in the main checkout and is git-ignored. Porter configuration points to it by absolute path. **Never create any link to `tools/` inside a worktree** (including symlinks): recursively deleting the worktree can follow the link and delete the real files in the main checkout — this happened on 2026-10-31 and erased the NDK, .NET SDK, and prod.keys. Before deleting a worktree, list its links and remove each link itself (**without `-r` / `/s`**), then delete the worktree.
- **After merging a branch**, clean up its worktree and delete the merged branch (`git branch -d`).
- **Close out what you finish.** When every step of an OpenChamber todo's plan is ticked (including the device check where the plan requires one), do all three before reporting: mark the todo completed (`openchamber_knowledge` `knowledge.save`, kind `todo`, `completed: true`), re-save the plan (kind `plan`) with the text of `PLAN.md` so the panel's copy shows every tick, and update any note that still calls the work unfinished. `PLAN.md` and the panel's copy are separate files: updating one does not update the other. Every plan written for a todo ends with the checklist step `- [ ] Close out: mark todo <id> complete and re-save this plan`.
- **A core change must affect only the games it actually fixes**; prefer general rules over game-specific rules.
- **The on-device engine tree is not a version-controlled repository**: `files/tool/nxnative` is a copy that is replaced wholesale during upstream sync, so local changes can silently disappear (three fixes were lost on the night of 2026-11-23: MGFX v10 reader, online SDK opt-in, and compute warm-up). Engine changes made on the phone must also land on a branch in this repository, one `case/<title ID>-<slug>` per case. Fixes made on the phone by subagents must at least have their diff recorded in that game's case profile (`gamespec/<title ID>/files/`), because that is player-owned data that survives every update.
- **Porting changes require physical-device validation** (live-device behavior / screenshots / FPS data). Reasoning and inference do not count as validation.
- **Fixes must be permanent and clean-install-ready**: never leave a game depending on temporary debugging artifacts (`lazy_shaders/`, `DM_VK_LAZY_SHADERS=1`, hand-edited `env.txt` overrides, `ctl-*.txt`, `pass_*.ppm`, or uncommitted `/tmp` profiles). If runtime `captured_shaders/` appear, fix the root cause in `shader_split.py` / `uepak.py` / the translator so a fresh port extracts and translates 100% of them into `shaders.dmsv`. Any required per-game settings must be committed in `nxnative/dm/games/<TITLE_ID>/` or baked into engine/profile defaults, and verified on device after removing all temporary debug files and overrides.
- **Commit only when asked**, using the checkout's own Git identity. Commit messages follow Conventional Commits (English, lowercase), enforced by `.githooks/commit-msg`.

## 5. Development machine: macOS

- **Hard links**: `ln <src> <dst>` (must be on the same volume; APFS allows this). Check link counts with `ls -l <file>` (second column) or `stat -f %l <file>`.
- **No junctions**; symlinks use `ln -s` and carry the same deletion risk. Find them with `find <worktree> -maxdepth 2 -type l`; remove the link itself with `rm <link>` (without `-r`; on Windows use `cmd /c rmdir <link>`, also without `/s`).
- **adb**: `tools/platform-tools/adb` (not `adb.exe`). The Windows Git Bash `MSYS_NO_PATHCONV` rule does not apply on macOS.
- **Player configuration**: `~/Library/Application Support/nx2android/config.json` (overridable with `NX2A_HOME`), containing toolchain paths, prod.keys, output directory, and device.
- **Android SDK** (if present): `~/Library/Android/sdk`.
- **JDK** (Kotlin, resources, any Gradle task): Android Studio's own runtime, `/Applications/Android Studio.app/Contents/jbr/Contents/Home`. `packaging/android-apk/build_apk.sh` finds it itself (`NX2A_JDK` overrides); a direct `./gradlew` needs `JAVA_HOME` exported to it. Without a JDK no Gradle step runs, and the Java-fixture Python tests fail for want of `javac`.
- **Python**: `python3`; set `PYTHONUTF8=1` when output contains non-ASCII text (the porter already sets this internally).
- **zsh heredocs expand variables and backslashes**: use `<<'EOF'` when literal text is required; otherwise write a temporary `.py` file.
- If the toolchain is missing: `python -m porter tools --download` (about 1 GB).

## 6. Language

- Write **all agent-authored content in English**: repository documentation, code comments, logs and errors, commit messages, script output, chat responses, and OpenChamber notes, todos, plans, and saved memory.
- **Answer in English even when the context is not English**: a Chinese word in the repository, a tool output, a game string or a compaction summary is never a request to answer in Chinese, and a long session does not change the reply language. If a reply ever comes out in another language, restate it in English in the same turn instead of leaving it.
- Keep user-facing localization resources bilingual where the product requires them (for example, English/Chinese strings). This rule does not remove translations or translate text supplied by games. **Release notes and CHANGELOG entries are the exception: English only** (no bilingual headings or `(Chinese)` bullets).
- When matching non-ASCII text supplied by a game, use escapes (for example, `"\xE8\xB5\xB7"`), not the literal characters.
- Prefix log lines for unimplemented or clearly incorrect behavior with `[RED] `.

## 7. Further guides

| Task | Read |
|---|---|
| Add a game profile / change shared core (host, Vulkan, shaders, input, overlays) | `.claude/skills/nx2android-dev` |
| On-device troubleshooting (flicker, crashes, frame drops, stress tests, live validation) | `.claude/skills/switch-android-port` |
| Submit upstream (open PR, rebase, merge, address review) | `.claude/skills/nx2android-upstream-pr` |
| Sync upstream (mirror fast-forward, merge, resolve conflicts, validate) | `.claude/skills/nx2android-upstream-sync` |
| Layers, contracts, and directory responsibilities | `docs/ARCHITECTURE.md` |
| Repository running, building, testing, and commit messages | `docs/DEVELOPMENT_GUIDE.md` |
| Game progress lists | `docs/PORT_CHECKLIST.md`, `docs/PORT_STATUS.md` |
| Synced upstream profiles (unported profiles, sources, known gaps) | `docs/UPSTREAM_PROFILES.md` |
| Profile packs (not bundled in the app; also a release attachment) | `docs/UPSTREAM_PROFILES.md`, `porter/profiles_layer.py`, `devtools/profiles_zip.py` |
| Upstream engine (Apple-line) profile format and investigation manual | `nxnative/AGENTS.md`, `nxnative/docs/agents/` |
