---
name: slashrails-testkit
description: Build and test the SlashRails mod (smooth vanilla rail curves, 28 jars from MC 1.20.1 to 26.3 on Fabric, NeoForge and Forge 1.20.1) on a fleet test node (default the MacBook Pro, node mbp), never on the Windows business PC. One script ships the working tree as a git bundle, builds there with the right JDK (17/21/25, downloaded if missing), and runs the existing checks - core JUnit, the golden flat-curve check against 0.3.1, /slashrails selftest per band, the visual test (client window, ask first), persistence, multiplayer sync, the production release gate (prodtest) and the 26.2 server-only build - plus a decompile verb for vanilla/loader sources per band. Returns a PASS/FAIL table with logs and screenshots. Use for any SlashRails change, before a release, for the slope-smoothing work (docs/PLAN-slopes.md), or when a player reports a SlashRails bug.
---

# SlashRails testkit

Code: `SlashRails/scripts/testkit.py` (stdlib; the node side runs on macOS Python 3.9+), settings
`SlashRails/testkit/config.json`. Machines come from fleet's registry (`Projects/fleet/nodes.json`);
the testkit imports fleet's Python API for the lease gate, the working-tree sync and ssh.

Run everything from `SlashRails/` on the Windows PC: `py -3 scripts/testkit.py <verb> [--node mbp] [--no-sync]`.

## Verbs

| Verb | What it runs on the node |
|---|---|
| `doctor` | OS, disk, lease state, JDKs 17/21/25, ports 25591/25596/25597, screen lock, leftover testkit processes. Takes no lease. |
| `jdks` | Finds JDKs (the testkit's `~/srtk/jdks`, Prism's runtimes, system JDKs); downloads a missing one from Adoptium (Temurin, SHA-256 checked) into `~/srtk/jdks/<major>`. mbp already has all three in Prism. |
| `core` | `:core:test` (JUnit). |
| `golden capture [--ref v0.3.1]` | Checks the tag out in a node worktree, dumps every flat fixture's curve twice (must be byte-identical) and copies the dump to `core/src/test/resources/golden/flat-0.3.1.txt`. Commit it. |
| `golden check` | `GoldenCurves` on the working tree: flat curves must be bit-identical to 0.3.1. |
| `build <band…\|all>` | One band (`-PnoRelease`), or `buildAll` (all 28 jars into the node's `build/release`). |
| `selftest <band…\|all>` | `scripts/selftest.sh`, one band at a time; each case line is reported. |
| `visual <band…\|default> --yes` | `scripts/visualtest.sh` (23 screenshots per band: 11 flat, 8 slope, 4 climb and helix); runs the band's self-test first if it has no world. On macOS nodes it also records the whole screen (`screencapture -v`, shrunk to `visual-<band>.mp4` with `avconvert`, about 120 MB a band). **Opens a client window on the node: ask the owner first.** The default set is in `config.json`. |
| `persist <fabric\|neoforge>` | `scripts/persist-test.sh` (a flat run and a hill survive a restart). |
| `downgrade [--ref v0.3.1]` | `persist fabric`, then that release (a node worktree) loads the saved world: it keeps the flat run, ignores the sloped one, logs no errors (`scripts/downgrade-test.sh`). |
| `mp --yes` | `scripts/mp-test.sh` (client window). |
| `prodtest <targets…\|--all> [--jar <node path>]` | `scripts/prodtest.py` on the jars in the node's `build/release` (run `build all` first). The release gate, about two hours for `--all`. |
| `server-only` | `prodtest 26.2-fabric` (Polymer build). The vanilla-client join check stays manual (`docs/PLAN-server-only.md`). |
| `decompile <band…\|default> [--class A,B]` | `genSources` (Fabric) or `createMinecraftArtifacts` (NeoForge/Forge), then extracts the named classes (default: the slope classes in `config.json`) to `src/<band>/`. |
| `collect [run]` | Fetches a run folder; if that job is still running it follows its console until it ends. |
| `jars [version]` | Copies the node's release jars (default: `mod_version`) into `build/release/` here and runs `scripts/verify-release-jars.py` on them: the publishing step after `build all` + `prodtest --all` (CLAUDE.md, Publishing). |
| `review [run] [--crop W:H:X:Y]` | On this PC, no node: the shareable review video of a visual run (see "Sharing visual-test videos"). |
| `clean [--keep-lease]` | Stops processes started from `~/srtk`, `gradlew --stop`, deletes build output, run folders and test worlds under `~/srtk/SlashRails` and the node's run folders, reports the space freed, and releases the lease. Keeps `~/.gradle`, `~/srtk/jdks` and the synced tree. |

Jobs run **detached** on the node (`nohup`), and the orchestrator only follows their console. If
your side stops (a tool time limit: `selftest all` takes about 3 hours cold), the job still
finishes on the node: run `collect <run>` (the id is printed at the start) to wait for it and
fetch it. Don't start a second job meanwhile: the node lock refuses it.

Every verb except `doctor`, `collect`, `clean`, `review` and `jars` syncs the working tree first (tracked and
untracked, `.gitignore` respected; HEAD, the index and GitHub are untouched). Results land in
`SlashRails/build/testkit/<run>/`: `report.txt`, `report.json`, logs, test XML, screenshots,
decompiled sources.

## Rules

- **Never on this PC.** Node verbs refuse to run on the orchestrator.
- **Lease gate.** The first driving verb takes the node's fleet lease (or marks this session's
  lease active). Anyone else's lease stops the run. There is no override: ask the holder, or pick
  another `--node`.
- **One job at a time per node.** A node-side lock covers every verb: a Gradle build beside a
  running self-test killed its server once. The self-tests share RCON port 25591, so they always
  run one after another.
- **Client windows** (`visual`, `mp`) need `--yes`, which you only pass after the owner says
  yes. They also need the node unlocked: `doctor` shows the lock state.
- **End every job with `clean`.** It frees the node, releases the lease and reports the space
  freed (`Projects/CLAUDE.md` cleanup rule).
- A FAIL can come from the mod or from the testkit. Read the band's `selftest-<band>-console.log`
  (the `[selftest]` lines and any `at com.slashrails` frames) before deciding which.

## Sharing visual-test videos

The raw recordings show the whole desktop: the node's menu bar, the Claude app (the owner's account)
and, before the game window opens, the Tailscale menu with machine names and IPs. Never share a raw
`visual-*.mp4`. Make the shareable cut on this PC with `py -3 scripts/testkit.py review [run]`
(ffmpeg from `FFMPEG`, `~/tools/ffmpeg` or PATH). Per band it starts at the red Mojang screen and
ends a quarter second before the window closes (the last drop from a lit frame to near black: the
desktop behind it is about as bright as a game frame, so brightness alone can't find the end). It
crops to the game window (`--crop`, default `948:560:486:324`, mbp's game window in its 1920x1240
recording), labels each band, joins them into `slashrails-visual-review.mp4` (x264 CRF 23) and
writes `review-sheet.jpg`, one frame every 3 s. Check the sheet before sending the video: no frame
may show the desktop.

