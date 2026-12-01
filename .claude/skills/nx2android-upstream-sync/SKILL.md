---
name: nx2android-upstream-sync
description: How to fold the upstream engine (shirai91/nx2android) into this line's main without losing local work: the surface report, the porter pick list settled before the merge, the inventory of our own commits in the range, the merge script and the two-worlds rule, the hand conflicts, the loss audit, the validation on the phone, and the record a sweep leaves (docs/UPSTREAM_SYNC.md's "Local work replaced"). Use whenever the task is to sync the upstream, merge upstream main, take a new upstream release, check whether a sweep dropped something of ours, or write the record of a sweep.
---

# nx2android: folding the upstream into main

The upstream is **shirai91/nx2android** (remote `upstream-nx2android`, read-only). Its engine
core is merged into this line whole; its porter's pipeline and its front are two different
worlds, taken one commit at a time or not at all. A sweep's failure mode is not a bad merge:
it is **our own feature going quiet** because the upstream built the same thing, or because a
plan's table said "theirs" and nobody wrote down that ours was replaced.

The 2026-11-29 sweep is the case to learn from: it replaced our shader build progress
(`89c454094`) with the upstream's #653 and the record never said so in plain words; the plan
had decided it, the merge message did not carry it, and the owner found the count "overwritten"
two days later. The steps below exist so that cannot happen silently again.

## The shape

| Path | In a sweep |
|---|---|
| `nxnative/dm/host/`, `gfx/`, `tools/`, `games/`, `third_party/`, `android/`, `tests/`, `nxnative/dm/settings.tsv` | shared: the merge takes them |
| `porter/`, `android/`, `nxnative/dm/android/apk/`, `nxnative/dm/ios/`, `phone_tools/`, `devtools/`, `gui/`, `packaging/`, `docs/`, `probes/`, the root READMEs, `AGENTS.md` | ours: the merge puts ours back (`--apply-skip`), and the upstream's work there arrives as a picked commit or a named adaptation |

`devtools/upstream_conflict_surface.py` is the classifier for that table; the merge script and
the report use the same rules, so they never disagree.

## The procedure

### 1. See the range and the surface

```bash
git fetch upstream-nx2android main
git log --oneline <last-sweep-base>..upstream-nx2android/main | wc -l
python3 devtools/upstream_conflict_surface.py --upstream upstream-nx2android/main --ours main
```

`<last-sweep-base>` is the upstream commit the previous sweep merged (its sha is in
`docs/UPSTREAM_SYNC.md` and in the merge message). The report's **attention** list — sync
files both sides changed — is the only place a hand decision can be needed.

### 2. Settle the porter pick list, before anything else

```bash
python3 devtools/upstream_conflict_surface.py --upstream upstream-nx2android/main --ours main \
  --porter-only --pick-list docs/UPSTREAM_SYNC.md
```

One verdict per upstream porter commit, written into `docs/UPSTREAM_SYNC.md`'s pick-list
section as `- \`<sha>\`: <verdict> — why`:

- **picked** — re-applied here (name our commit), with its test.
- **already ours** — the behaviour was here before the sweep.
- **not applicable** — the change touches something this line does not have.
- **declined** — it would apply, and we chose not to take it: say why, in one line, and
  point at the file that would have to change.

The tool exits 1 while a commit has no verdict, and `devtools/upstream_merge.sh` runs this
gate itself, so the merge stops until the list is settled. Settle it *before* the merge
commit, never after.

### 3. Inventory our own work in the range

```bash
git log --oneline <last-sweep-base>..main
```

For every commit of ours that touches a shared path (the sync column above), write one line:
what the feature is, and one of

- **only here** — it must survive the merge; the loss audit in step 6 checks it.
- **upstream built the same thing** — decide which version wins *now*, on purpose. If theirs
  wins, say so out loud to the owner before merging, and record it in
  `docs/UPSTREAM_SYNC.md`'s **Local work replaced** section as `<path>: <reason>` lines.
- **superseded by our own later work** — say which commit.

A plan's per-file table is a proposal, not a decision: a "theirs" cell that deletes a feature
of ours has to become a sentence in the merge message and an entry in the record.

### 4. Run the merge

On `main` (or a worktree of it), with a clean tree:

```bash
devtools/upstream_merge.sh --upstream upstream-nx2android/main --ours main
```

It refreshes the mirror, merges with `--no-commit`, puts ours back on the two-worlds paths,
regenerates the tables, and stops before the commit.

### 5. Resolve the hand conflicts

Work the attention list. Start from the upstream's version and put our hunks of step 3 back on
top; keep our `compact_bindings`, our profile keys, our progress semantics. Every hunk of ours
that survives goes into the merge message.

A sweep that changes `nxnative/dm/games/` (an upstream profile, a port of ours) bumps
`PROFILES_REVISION` in `porter/revision.py`: the number orders the packages a player imports,
and the import keeps a profile of an older revision (`docs/UPSTREAM_PROFILES.md`).

### 6. Audit the losses

```bash
python3 devtools/upstream_loss_audit.py --base <last-sweep-base> --ours <merge>^1 --result <merge> \
  --named docs/UPSTREAM_SYNC.md
```

It lists, per file, the lines our line added since the base that the result no longer has.
Every `[RED]` file is either an accident (restore it) or a replacement of ours (add its
`<path>: <reason>` line to **Local work replaced**, and name it in the merge message). The
tool exits 1 while one is unnamed — that is the gate that the 2026-11-29 sweep did not have.

### 7. Validate on the phone

The suite and the build are the floor:

```bash
PYTHONDONTWRITEBYTECODE=1 .venv/bin/python -m unittest discover tests
cd android && ./gradlew :app:testDebugUnitTest && cd ..
bash packaging/android-apk/build_apk.sh debug
```

Then a run on the device that exercises **the features of ours in the range**, not only the
upstream's changes: the build page's count and stage titles for a shader change, the
controller prompt for an input change, the overlay for a front change. For a shader-tool
change, build one game from scratch and compare the bundle hash with the previous sweep's
(`shaders.dmsv` must stay byte-identical when the engine's output should not move). A plan's
device step that only lists the upstream's games does not cover our work.

### 8. Write the record

- `docs/UPSTREAM_SYNC.md`: the sweep's section (what was merged, what was resolved by hand),
  the pick-list verdicts, and every entry of **Local work replaced**.
- The merge message: the same three, in plain words, including "our X is replaced by
  upstream's Y" when that happened.
- The panel note and todo for the sweep (Project knowledge), if the owner keeps one.

## Traps

- **"Merged whole" is not "the engine is whole."** The merge takes the engine's core; a
  feature of ours that the upstream also built is replaced unless step 3 and step 6 catch it.
- **A plan's prediction is not a rule.** "Nothing under `android/` changes in this plan" was
  wrong the moment an engine change reached the app's stage titles. When the merge touches
  `android/`, edit it deliberately, add a Kotlin test, and say so.
- **The remote is `upstream-nx2android`**, not `upstream`; `devtools/upstream_merge.sh`
  defaults to `upstream/main` and `devtools/upstream_conflict_surface.py` to `upstream/main`
  too — pass `--upstream upstream-nx2android/main` when the remote is named that.
- **Python versions differ by purpose.** The devtools must stay 3.9-compatible (the Mac's
  `/usr/bin/python3` runs them); the porter needs 3.12+ (nested-quote f-strings), so run tests
  with `.venv/bin/python`.
- **A direct `./gradlew` needs a JDK.** Export
  `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"` (`build_apk.sh` finds it
  itself). `:app:processDebugResources` is the quick proof that a string, layout or icon compiles;
  `:app:testDebugUnitTest` runs the Kotlin tests, two of which fail off-machine
  (`AppNameTest.theAppHasOneName`, `PiSessionCatalogTest`), not in the code.
- **Do not run `docs/gen_tables.py` outside the sweep.** It refreshes the credits table from
  GitHub and would add unrelated attributions to an otherwise small change.
- **A sync does not retest old games.** Validate the games the sweep or our own commits touch;
  problems in old games belong to a later patch.
