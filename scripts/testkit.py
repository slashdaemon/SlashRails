#!/usr/bin/env python3
"""
slashrails-testkit: build and test SlashRails on a fleet node (default mbp), never on this PC.

The orchestrator (this PC) checks the node's fleet lease, ships the working tree as a git bundle
(fleet sync: HEAD, the index and GitHub are untouched), runs the node side of this script over
ssh, and brings the run folder back to build/testkit/<run>/ (report.txt, report.json, logs,
screenshots, decompiled sources).

    py -3 scripts/testkit.py doctor                          (no lease taken, no sync)
    py -3 scripts/testkit.py jdks                            find JDK 17/21/25; download missing ones (Temurin -> ~/srtk/jdks)
    py -3 scripts/testkit.py core                            JUnit suite (core/)
    py -3 scripts/testkit.py build <band...|all>             all = buildAll (28 jars -> build/release on the node)
    py -3 scripts/testkit.py selftest <band...|all>          scripts/selftest.sh, one band at a time
    py -3 scripts/testkit.py visual <band...|default> --yes  scripts/visualtest.sh; OPENS A CLIENT WINDOW: ask the owner first
    py -3 scripts/testkit.py persist <fabric|neoforge>       scripts/persist-test.sh
    py -3 scripts/testkit.py downgrade [--ref v0.3.1]        persist (fabric), then that release loads the world (scripts/downgrade-test.sh)
    py -3 scripts/testkit.py mp --yes                        scripts/mp-test.sh (client window)
    py -3 scripts/testkit.py prodtest <targets...|--all> [--jar <node path>]   shipped jars on real servers
    py -3 scripts/testkit.py server-only                     prodtest 26.2-fabric (the Polymer build)
    py -3 scripts/testkit.py decompile <band...|default> [--class A,B]   sources of the slope classes per band
    py -3 scripts/testkit.py golden capture [--ref v0.3.1]   flat-curve dump from a release tag -> core/src/test/resources/golden/
    py -3 scripts/testkit.py golden check                    GoldenCurves on the working tree
    py -3 scripts/testkit.py collect [run]                   fetch a run folder again
    py -3 scripts/testkit.py jars [version]                  fetch the node's release jars into build/release/, then verify them
    py -3 scripts/testkit.py review [run] [--crop W:H:X:Y]   on this PC: shareable review video of a visual run's recordings
    py -3 scripts/testkit.py clean [--keep-lease]            stop what the testkit started, delete build output, release the lease

Options: --node <name> (a fleet node; default from testkit/config.json), --no-sync.
Node layout: ~/srtk/SlashRails (synced tree), ~/srtk/runs/<run>/, ~/srtk/jdks/<major>/. ~/.gradle is
shared with other jobs and kept.
"""
from __future__ import annotations

import datetime
import glob
import hashlib
import json
import os
import platform
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import tarfile
import time
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CFG = json.loads((ROOT / "testkit" / "config.json").read_text(encoding="utf-8"))
NESTED = ("26.1.2", "26.2", "26.3")
VISUAL_SHOTS = 23  # screenshots VisualTest takes per band (11 flat + 8 slope + 4 climb/helix)


def log(msg: str) -> None:
    print(msg, flush=True)


def die(msg: str, code: int = 2) -> None:
    print(f"testkit: {msg}", file=sys.stderr, flush=True)
    sys.exit(code)


def all_bands() -> list[str]:
    text = (ROOT / "build.gradle").read_text(encoding="utf-8")
    block = text[text.index("def bands = ["):]
    block = block[:block.index("]")]
    flat = re.findall(r'"([^"]+)"', block)
    return flat + [f"{mc}-{ld}" for mc in NESTED for ld in ("fabric", "neoforge")]


# =====================================================================================================
# Orchestrator (this PC)
# =====================================================================================================

class Remote:
    def __init__(self, name: str):
        sys.path.insert(0, str(Path(os.environ.get("FLEET_HOME", ROOT.parent / "fleet"))))
        try:
            from fleet import lease, registry, remote, sync
        except Exception as e:  # noqa: BLE001
            die(f"fleet is required (Projects/fleet, or FLEET_HOME): {e}")
        self.lease, self.registry, self.remote, self.fsync = lease, registry, remote, sync
        spec = registry.find(name)
        if not spec:
            die(f"no fleet node named {name}")
        names = {spec["name"], *spec.get("aliases", [])}
        if spec.get("shell") == "local" or names & set(CFG["orchestrator_only_hosts"]):
            die(f"{spec['name']} is the orchestrator: SlashRails never builds or tests here")
        self.node = remote.Node(spec)
        if self.node.is_windows:
            die(f"{spec['name']} is a Windows node; the testkit needs macOS or Linux (fleet sync)")
        self.name = spec["name"]

    def gate(self, verb: str) -> None:
        """fleet decides: my lease is marked active, a free node becomes mine, anyone else's lease stops the run."""
        try:
            self.lease.use(self.node, CFG["holder"], gate=True, purpose=f"SlashRails testkit {verb}")
        except self.lease.FleetError as e:
            die(f"lease: {e}")
        except Exception as e:  # noqa: BLE001
            die(f"lease: the check on {self.name} failed ({e}); not driving the node")

    def release(self) -> None:
        try:
            self.lease.release(self.node, CFG["holder"])
            self.lease.forget(self.node, CFG["holder"])
            log(f"lease on {self.name} released")
        except Exception as e:  # noqa: BLE001
            log(f"note: lease not released ({e})")

    def sync(self) -> None:
        r = self.fsync.sync(self.node, ROOT, CFG["repo_dir"])
        repo = CFG["repo_dir"]
        self.node.sh(f"cd ~/{repo} && chmod +x gradlew versions/*/gradlew scripts/*.sh scripts/*.py", check=True)
        log(f"synced working tree {r['commit'][:10]} (HEAD {r['head'][:10]}) to {self.name}:~/{repo}")

    def stream(self, cmd: str) -> int:
        """Run on the node with output streamed here (long builds and tests)."""
        argv = [self.remote._ssh(), *self.node._ssh_opts(), self.node.target(), cmd]
        return subprocess.run(argv).returncode

    def node_py(self, args: list[str], run_id: str | None = None) -> int:
        """Run a node verb. With a run id it runs detached (nohup) on the node and its console is
        followed from here: if this side stops (a session time limit, a closed laptop), the job
        still finishes on the node, and `collect <run>` fetches it later."""
        q = " ".join(shlex.quote(a) for a in args)
        base = f"cd ~/{CFG['repo_dir']} && "
        if not run_id:
            return self.stream(base + f"python3 scripts/testkit.py node {q}")
        con = f"~/{CFG['node_dir']}/runs/{run_id}.console"
        rcf = f"~/{CFG['node_dir']}/runs/{run_id}.rc"
        start = (base + f"mkdir -p ~/{CFG['node_dir']}/runs && "
                 f"nohup sh -c 'python3 scripts/testkit.py node {q} --run {run_id}; echo $? > {rcf}' "
                 f"> {con} 2>&1 < /dev/null & echo started")
        if "started" not in self.node.sh(start, timeout=60).stdout:
            die("could not start the job on the node")
        log(f"job {run_id} running on {self.name} (detached; `collect {run_id}` if this side stops)")
        return self.follow(run_id)

    def follow(self, run_id: str) -> int:
        """Print a detached job's console until it ends; returns its exit code."""
        con = f"~/{CFG['node_dir']}/runs/{run_id}.console"
        rcf = f"~/{CFG['node_dir']}/runs/{run_id}.rc"
        if self.node.sh(f"test -f {con}").returncode != 0:
            return 0
        offset = 0
        while True:
            # Read the exit code, then the size, then exactly the bytes up to it (an exit code
            # means the job's output is complete): the offset stays in bytes on the
            # node whatever this side's text encoding does to them.
            r = self.node.sh(f"rc=$(cat {rcf} 2>/dev/null); sz=$(wc -c < {con} 2>/dev/null || echo 0); "
                             f"tail -c +{offset + 1} {con} 2>/dev/null | head -c $((sz - {offset})); "
                             f"echo; echo __SRTK__ $sz $rc", timeout=120)
            out, _, tail = r.stdout.rpartition("__SRTK__")
            chunk = out[:-1] if out.endswith("\n") else out
            if chunk:
                sys.stdout.write(chunk)
                sys.stdout.flush()
            parts = tail.split()
            if parts and parts[0].isdigit():
                offset = int(parts[0])
            if len(parts) > 1:
                return int(parts[1])
            time.sleep(5)

    def collect(self, run_id: str) -> Path | None:
        dest = ROOT / "build" / "testkit"
        dest.mkdir(parents=True, exist_ok=True)
        argv = [self.remote._ssh(), *self.node._ssh_opts(), self.node.target(),
                f"tar -C ~/{CFG['node_dir']}/runs -czf - {shlex.quote(run_id)}"]
        p = subprocess.Popen(argv, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        try:
            with tarfile.open(fileobj=p.stdout, mode="r|gz") as tf:
                for m in tf:
                    if m.name.startswith("/") or ".." in Path(m.name).parts:
                        continue
                    tf.extract(m, dest)
        except tarfile.ReadError:
            p.wait()
            return None
        p.wait()
        return dest / run_id

    def fetch(self, remote_dir: str, pattern: str, dest: Path) -> list[Path]:
        """Copy remote_dir/pattern (a shell glob, no subfolders) into dest; returns what arrived."""
        argv = [self.remote._ssh(), *self.node._ssh_opts(), self.node.target(),
                f"cd {remote_dir} && tar -czf - {pattern}"]
        p = subprocess.Popen(argv, stdout=subprocess.PIPE)
        got: list[Path] = []
        try:
            with tarfile.open(fileobj=p.stdout, mode="r|gz") as tf:
                for m in tf:
                    if not m.isfile() or "/" in m.name or "\\" in m.name or m.name.startswith("."):
                        continue
                    tf.extract(m, dest)
                    got.append(dest / m.name)
        except tarfile.ReadError:
            pass
        p.wait()
        return got

    def latest_run(self) -> str:
        r = self.node.sh(f"ls -1td ~/{CFG['node_dir']}/runs/*/ 2>/dev/null | head -1")
        return Path(r.stdout.strip().rstrip("/")).name if r.stdout.strip() else ""


def orchestrate(argv: list[str]) -> int:
    verbs = {"doctor", "sync", "jdks", "core", "build", "selftest", "visual", "persist", "downgrade", "mp", "prodtest",
             "server-only", "decompile", "golden", "collect", "clean", "review", "jars"}
    argv = list(argv)
    if not argv or argv[0] not in verbs:
        print(__doc__)
        return 2

    def opt(name: str, default: str | None = None) -> str | None:
        if name in argv:
            i = argv.index(name)
            if i + 1 >= len(argv):
                die(f"{name} needs a value")
            v = argv[i + 1]
            del argv[i:i + 2]
            return v
        return default

    def flag(name: str) -> bool:
        if name in argv:
            argv.remove(name)
            return True
        return False

    node_name = opt("--node", CFG["default_node"])
    opt_crop = opt("--crop")
    no_sync = flag("--no-sync")
    yes = flag("--yes")
    keep_lease = flag("--keep-lease")
    verb, rest = argv[0], argv[1:]

    if verb == "review":
        return review(rest[0] if rest else None, opt_crop or CFG.get("review_crop", REVIEW_CROP))

    if verb in ("visual", "mp") and not yes:
        die(f"`{verb}` opens a Minecraft client window on {node_name}. Ask the owner, then re-run with --yes.")

    r = Remote(node_name)
    log(f"node {r.name}")

    if verb == "doctor":
        r.stream("uname -sm; sw_vers -productVersion 2>/dev/null; df -h ~ | tail -1")
        try:
            st = r.lease.use(r.node, CFG["holder"], gate=False)
            log(f"lease: {st['status']}")
        except r.lease.FleetError as e:
            log(f"lease: NOT FREE: {e}")
        rc = r.stream(f"test -f ~/{CFG['repo_dir']}/scripts/testkit.py && cd ~/{CFG['repo_dir']} && "
                      f"python3 scripts/testkit.py node doctor || echo '(node side not synced yet: run any verb, or sync)'")
        return rc
    if verb == "collect":
        run_id = rest[0] if rest else r.latest_run()
        if run_id:
            r.follow(run_id)  # still running: wait for it
        path = r.collect(run_id) if run_id else None
        log(f"run folder: {path}" if path else "nothing to collect")
        return 0 if path else 1

    if verb == "jars":
        return fetch_jars(r, rest[0] if rest else None)

    r.gate(verb)
    if verb == "clean":
        rc = r.node_py(["clean"]) if r.node.sh(f"test -f ~/{CFG['repo_dir']}/scripts/testkit.py").returncode == 0 else 0
        r.node.sh(f"rm -rf ~/fleet-work/.bundles/{ROOT.name}.bundle")
        if not keep_lease:
            r.release()
        return rc
    if not no_sync:
        r.sync()
    if verb == "sync":
        return 0

    node_args = [verb, *rest]
    if verb == "golden" and rest[:1] == ["capture"]:
        ref = rest[rest.index("--ref") + 1] if "--ref" in rest else CFG["golden_ref"]
        sha = subprocess.run(["git", "-C", str(ROOT), "rev-parse", f"{ref}^{{commit}}"],
                             capture_output=True, text=True).stdout.strip()
        if not sha:
            die(f"unknown ref {ref}")
        node_args = ["golden", "capture", "--ref", ref, "--sha", sha]
    if verb == "downgrade":
        ref = rest[rest.index("--ref") + 1] if "--ref" in rest else CFG["golden_ref"]
        sha = subprocess.run(["git", "-C", str(ROOT), "rev-parse", f"{ref}^{{commit}}"],
                             capture_output=True, text=True).stdout.strip()
        if not sha:
            die(f"unknown ref {ref}")
        node_args = ["downgrade", "--ref", ref, "--sha", sha]

    run_id = datetime.datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + verb
    rc = r.node_py(node_args, run_id)
    path = r.collect(run_id)
    if path:
        log(f"\nrun folder: {path}")
        report = path / "report.txt"
        if report.exists():
            log(report.read_text(encoding="utf-8"))
        if verb == "golden" and rest[:1] == ["capture"] and rc == 0:
            dumps = sorted(path.glob("flat-*.txt"))
            if dumps:
                dest = ROOT / CFG["golden_file"]
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(dumps[0], dest)
                log(f"golden dump -> {dest.relative_to(ROOT)} (commit it)")
    return rc


def fetch_jars(r: "Remote", version: str | None) -> int:
    """The release jars live on the node after `build all`; publishing runs from here. Replace this
    version's local jars with the node's, then run verify-release-jars.py on them."""
    import re as _re
    if not version:
        m = _re.search(r"^mod_version=(\S+)", (ROOT / "gradle.properties").read_text(encoding="utf-8"), _re.M)
        version = m.group(1)
    dest = ROOT / "build" / "release"
    dest.mkdir(parents=True, exist_ok=True)
    for old in dest.glob(f"slashrails-{version}+mc*.jar"):
        old.unlink()
    got = r.fetch(f"~/{CFG['repo_dir']}/build/release", shlex.quote(f"slashrails-{version}+mc") + "*.jar", dest)
    log(f"fetched {len(got)} jar(s) for {version} from {r.name} into {dest}")
    if not got:
        return 1
    return subprocess.run([sys.executable, str(ROOT / "scripts" / "verify-release-jars.py"),
                           "--dir", str(dest), "--version", version]).returncode


# Review videos (this PC, ffmpeg only): the raw recordings show the node's desktop (menu bar, the
# Claude app, the Tailscale menu), so only a cropped and trimmed cut is ever shared.
REVIEW_CROP = "948:560:486:324"  # the game window in mbp's 1920x1240 recording


def ffmpeg_bin() -> str:
    env = os.environ.get("FFMPEG")
    if env:
        return env
    for cand in (Path.home() / "tools" / "ffmpeg" / "bin" / "ffmpeg.exe", Path.home() / "tools" / "ffmpeg" / "ffmpeg.exe"):
        if cand.exists():
            return str(cand)
    found = shutil.which("ffmpeg")
    if not found:
        die("ffmpeg not found: set FFMPEG or install it under ~/tools/ffmpeg")
    return found


def cut_points(ff: str, video: Path, crop: str) -> tuple[float, float] | None:
    """Start at the red Mojang screen; end just before the window closes. The close is the last
    drop from a lit frame to near black: after it the desktop shows through (on mbp the Tailscale
    menu, with machine names and IPs, at about the brightness of a game frame), so brightness alone
    can't find the end."""
    r = subprocess.run([ff, "-v", "error", "-i", str(video), "-vf",
                        f"crop={crop},fps=4,signalstats,metadata=print:file=-", "-f", "null", "-"],
                       capture_output=True, text=True)
    frames: list[tuple[float, float, float]] = []  # (t, YAVG, VAVG)
    t = y = None
    for line in r.stdout.splitlines():
        if "pts_time:" in line:
            t = float(line.split("pts_time:")[1].split()[0])
            y = None
        elif "lavfi.signalstats.YAVG=" in line:
            y = float(line.split("=")[1])
        elif "lavfi.signalstats.VAVG=" in line and t is not None and y is not None:
            frames.append((t, y, float(line.split("=")[1])))
    start = next((f[0] for f in frames if f[2] > 170 and f[1] > 40), None)
    if start is None:
        return None
    end = None
    for prev, cur in zip(frames, frames[1:]):
        if prev[0] > start and cur[1] < 40 and prev[1] - cur[1] > 50:
            end = prev[0] - 0.25
    if end is None or end <= start:
        return None
    return start, end


def review(run: str | None, crop: str) -> int:
    base = ROOT / "build" / "testkit"
    if run:
        folder = Path(run) if Path(run).is_dir() else base / run
    else:
        runs = sorted(p for p in base.glob("*-visual") if any(p.glob("visual-*.mp4")))
        if not runs:
            die("no visual run with recordings under build/testkit/")
        folder = runs[-1]
    videos = sorted(folder.glob("visual-*.mp4"))
    if not videos:
        die(f"no visual-*.mp4 in {folder}")
    ff = ffmpeg_bin()
    font = "C\\:/Windows/Fonts/arialbd.ttf" if os.name == "nt" else "/System/Library/Fonts/Helvetica.ttc"
    inputs: list[str] = []
    parts: list[str] = []
    total = 0.0
    for v in videos:
        band = v.stem[len("visual-"):]
        cut = cut_points(ff, v, crop)
        if not cut:
            log(f"{band}: no Mojang screen / game frames found, skipped")
            continue
        s0, s1 = cut
        total += s1 - s0
        log(f"{band}: {s0:.2f}s to {s1:.2f}s")
        i = len(inputs) // 2
        inputs += ["-i", str(v)]
        parts.append(f"[{i}:v]trim=start={s0}:end={s1},setpts=PTS-STARTPTS,crop={crop},fps=30,"
                     f"drawtext=fontfile='{font}':text='{band}':x=w-tw-12:y=h-th-12:fontsize=22:"
                     f"fontcolor=white:box=1:boxcolor=black@0.6:boxborderw=6[v{i}]")
    if not parts:
        return 1
    n = len(parts)
    graph = ";".join(parts) + ";" + "".join(f"[v{i}]" for i in range(n)) + f"concat=n={n}:v=1:a=0[out]"
    out = folder / "slashrails-visual-review.mp4"
    rc = subprocess.run([ff, "-v", "error", "-y", *inputs, "-filter_complex", graph, "-map", "[out]",
                         "-c:v", "libx264", "-crf", "23", "-preset", "medium", "-pix_fmt", "yuv420p",
                         "-movflags", "+faststart", str(out)]).returncode
    if rc != 0 or not out.exists():
        log("ffmpeg failed")
        return 1
    sheet = folder / "review-sheet.jpg"
    subprocess.run([ff, "-v", "error", "-y", "-i", str(out), "-vf", f"fps=1/3,scale=240:-1,tile=6x{max(1, -(-int(total) // 18))}",
                    "-frames:v", "1", str(sheet)])
    log(f"review video: {out} ({out.stat().st_size / 2**20:.1f} MiB)")
    log(f"contact sheet: {sheet} (check it before sharing the video)")
    return 0


# =====================================================================================================
# Node side (runs on the test node, Python 3.9+)
# =====================================================================================================

HOME = Path.home()
NODE_HOME = HOME / CFG["node_dir"]
RUNS = NODE_HOME / "runs"
JDKS = NODE_HOME / "jdks"


class Run:
    def __init__(self, run_id: str):
        self.dir = RUNS / run_id
        self.dir.mkdir(parents=True, exist_ok=True)
        self.rows: list[dict] = []
        self.t0 = time.time()

    def add(self, name: str, ok: bool | None, detail: str = "", secs: float | None = None) -> None:
        status = "PASS" if ok else ("SKIP" if ok is None else "FAIL")
        self.rows.append({"name": name, "status": status, "detail": detail,
                          "secs": round(secs, 1) if secs is not None else None})
        log(f"[srtk] {status} {name} {detail}".rstrip())

    def finish(self) -> int:
        failed = [r for r in self.rows if r["status"] == "FAIL"]
        (self.dir / "report.json").write_text(json.dumps({"rows": self.rows, "failed": len(failed),
                                                          "secs": round(time.time() - self.t0)}, indent=1))
        width = max([len(r["name"]) for r in self.rows] + [4])
        lines = [f"{r['status']:4}  {r['name']:{width}}  {r['detail']}".rstrip() for r in self.rows]
        lines.append(f"{len(self.rows) - len(failed)}/{len(self.rows)} passed"
                     + (f", {len(failed)} FAILED" if failed else "") + f" in {round(time.time() - self.t0)} s")
        (self.dir / "report.txt").write_text("\n".join(lines) + "\n")
        return 1 if failed else 0


class NodeLock:
    """One Gradle-driving job at a time on the node: a build beside a self-test killed its server."""

    def __enter__(self):
        import fcntl
        NODE_HOME.mkdir(parents=True, exist_ok=True)
        self.f = open(NODE_HOME / "job.lock", "w")
        try:
            fcntl.flock(self.f, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            die("another slashrails-testkit job is running on this node")
        return self

    def __exit__(self, *exc):
        self.f.close()


# ---- JDKs --------------------------------------------------------------------------------------------

def jdk_major(home: Path) -> int | None:
    try:
        text = (home / "release").read_text(errors="replace")
    except OSError:
        return None
    m = re.search(r'JAVA_VERSION="(\d+)(?:\.(\d+))?', text)
    if not m:
        return None
    major = int(m.group(1))
    return int(m.group(2)) if major == 1 and m.group(2) else major


def jdk_homes() -> list[Path]:
    bases = [JDKS / "*", HOME / "Library/Application Support/PrismLauncher/java/*",
             HOME / ".local/share/PrismLauncher/java/*", Path("/Library/Java/JavaVirtualMachines/*"),
             Path("/usr/lib/jvm/*")]
    out = []
    for b in bases:
        for d in sorted(glob.glob(str(b))):
            for sub in ("", "Contents/Home", "jre.bundle/Contents/Home"):
                h = Path(d) / sub if sub else Path(d)
                if (h / "release").exists() and (h / "bin" / "java").exists():
                    out.append(h)
    return out


def find_jdks() -> dict[int, dict]:
    """major -> {home, javac}. The testkit's own downloads win, then Prism's runtimes, then system JDKs;
    a full JDK (javac) beats a runtime of the same major."""
    found: dict[int, dict] = {}
    for h in jdk_homes():
        major = jdk_major(h)
        if major is None:
            continue
        javac = (h / "bin" / "javac").exists()
        cur = found.get(major)
        if cur is None or (javac and not cur["javac"]):
            found[major] = {"home": str(h), "javac": javac}
    return found


def jdk_needs() -> dict[int, bool]:
    """major -> needs javac. 21 builds the main tree, 25 the nested 26.x builds; 17 only runs 1.20.1-1.20.4 servers."""
    return {17: False, 21: True, 25: True}


def jdk_missing() -> list[int]:
    found = find_jdks()
    return [m for m, javac in jdk_needs().items() if m not in found or (javac and not found[m]["javac"])]


def install_jdk(major: int) -> None:
    os_name = {"darwin": "mac", "linux": "linux"}.get(sys.platform)
    arch = {"arm64": "aarch64", "aarch64": "aarch64", "x86_64": "x64", "amd64": "x64"}.get(platform.machine().lower())
    if not os_name or not arch:
        die(f"no Temurin download for {sys.platform}/{platform.machine()}")
    api = (f"https://api.adoptium.net/v3/assets/latest/{major}/hotspot?architecture={arch}"
           f"&image_type=jdk&os={os_name}&vendor=eclipse")
    req = urllib.request.Request(api, headers={"User-Agent": "slashrails-testkit"})
    with urllib.request.urlopen(req, timeout=60) as r:
        assets = json.load(r)
    if not assets:
        die(f"Adoptium has no JDK {major} for {os_name}/{arch}")
    pkg = assets[0]["binary"]["package"]
    url, sha, name = pkg["link"], pkg["checksum"], pkg["name"]
    JDKS.mkdir(parents=True, exist_ok=True)
    tmp = JDKS / name
    log(f"downloading {name}")
    h = hashlib.sha256()
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "slashrails-testkit"}), timeout=600) as r, \
            open(tmp, "wb") as f:
        while True:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            h.update(chunk)
            f.write(chunk)
    if h.hexdigest() != sha:
        tmp.unlink()
        die(f"checksum mismatch for {name}")
    dest = JDKS / str(major)
    shutil.rmtree(dest, ignore_errors=True)
    staging = JDKS / f".{major}-staging"
    shutil.rmtree(staging, ignore_errors=True)
    staging.mkdir()
    with tarfile.open(tmp) as tf:
        for m in tf.getmembers():
            if m.name.startswith("/") or ".." in Path(m.name).parts:
                die(f"unsafe path in {name}: {m.name}")
        tf.extractall(staging)
    tops = list(staging.iterdir())
    (tops[0] if len(tops) == 1 else staging).rename(dest)
    shutil.rmtree(staging, ignore_errors=True)
    tmp.unlink()
    log(f"JDK {major} -> {dest} (temurin {assets[0].get('version', {}).get('openjdk_version', '?')})")


def java_env() -> dict:
    missing = jdk_missing()
    if missing:
        die(f"JDK {', '.join(map(str, missing))} missing on this node: run `testkit.py jdks`")
    found = find_jdks()
    env = dict(os.environ)
    for m in (17, 21, 25):
        env[f"JAVA{m}_HOME"] = found[m]["home"]
    env["JAVA_HOME"] = found[21]["home"]
    env["PATH"] = f"{found[21]['home']}/bin:{env.get('PATH', '')}"
    env["PYTHON"] = sys.executable
    env["OFFLINE"] = ""  # the scripts default to --offline; a node resolves online
    return env


# ---- helpers -----------------------------------------------------------------------------------------

def sh(cmd: list[str] | str, run: Run, logname: str, env: dict | None = None, cwd: Path = ROOT,
       timeout: int | None = None) -> int:
    """Run with output both streamed and saved to the run folder."""
    path = run.dir / logname
    with open(path, "ab") as out:
        p = subprocess.Popen(cmd, cwd=str(cwd), env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                             shell=isinstance(cmd, str))
        assert p.stdout
        start = time.time()
        for line in p.stdout:
            out.write(line)
            sys.stdout.write(line.decode(errors="replace"))
            sys.stdout.flush()
            if timeout and time.time() - start > timeout:
                p.kill()
                out.write(b"\n[srtk] TIMEOUT\n")
                return 124
        return p.wait()


def band_parts(band: str) -> tuple[str, str]:
    mc, loader = band.rsplit("-", 1)
    return mc, loader


def run_dir(band: str) -> Path:
    mc, loader = band_parts(band)
    return ROOT / "versions" / mc / f"band-{loader}" / "run" if mc in NESTED else ROOT / "versions" / band / "run"


def expand(names: list[str], default_key: str | None = None) -> list[str]:
    bands = all_bands()
    if not names or names == ["default"]:
        if not default_key:
            die("name at least one band")
        names = CFG[default_key]
    if names == ["all"]:
        return bands
    out = []
    for n in names:
        n = {"fabric": "1.21.1-fabric", "neoforge": "1.21.1-neoforge"}.get(n, n)
        if n not in bands:
            die(f"unknown band {n} (bands: {', '.join(bands)})")
        out.append(n)
    return out


def ensure_run_props(band: str) -> None:
    rd = run_dir(band)
    if not (rd / "server.properties").exists():
        rd.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / "scripts" / "dev-server.properties", rd / "server.properties")
        (rd / "eula.txt").write_text("eula=true\n")


def port_free(port: int) -> bool:
    with socket.socket() as s:
        try:
            s.bind(("127.0.0.1", port))
            return True
        except OSError:
            return False


def screen_locked() -> bool | None:
    if sys.platform != "darwin":
        return None
    r = subprocess.run(["ioreg", "-n", "Root", "-d1", "-a"], capture_output=True, text=True)
    m = re.search(r"<key>CGSSessionScreenIsLocked</key>\s*<(true|false)/>", r.stdout)
    return bool(m and m.group(1) == "true")


def own_procs() -> list[tuple[int, str]]:
    """Processes started from this testkit's tree (servers, clients, Gradle daemons it launched)."""
    r = subprocess.run(["ps", "-axo", "pid=,command="], capture_output=True, text=True)
    out = []
    for line in r.stdout.splitlines():
        line = line.strip()
        if not line:
            continue
        pid, cmd = line.split(None, 1)
        if str(NODE_HOME) in cmd and "testkit.py" not in cmd and int(pid) != os.getpid():
            out.append((int(pid), cmd))
    return out


# ---- verbs -------------------------------------------------------------------------------------------

def v_doctor() -> int:
    log(f"python {platform.python_version()}  {platform.platform()}")
    total, used, free = shutil.disk_usage(HOME)
    log(f"disk free {free // 2**30} GB")
    found = find_jdks()
    for m, javac in jdk_needs().items():
        f = found.get(m)
        state = "missing" if not f else ("ok" if (f["javac"] or not javac) else "runtime only (needs a JDK)")
        log(f"JDK {m}: {state}{'  ' + f['home'] if f else ''}")
    for name, port in CFG["ports"].items():
        log(f"port {port} ({name}): {'free' if port_free(port) else 'IN USE'}")
    locked = screen_locked()
    if locked is not None:
        log(f"screen: {'LOCKED (visual/mp will refuse)' if locked else 'unlocked'}")
    procs = own_procs()
    log(f"testkit processes: {len(procs)}")
    for pid, cmd in procs[:10]:
        log(f"  {pid} {cmd[:140]}")
    return 0 if not jdk_missing() else 1


def v_jdks(run: Run) -> int:
    for m in jdk_missing():
        t = time.time()
        install_jdk(m)
        run.add(f"install JDK {m}", True, "", time.time() - t)
    for m, f in sorted(find_jdks().items()):
        if m in jdk_needs():
            run.add(f"JDK {m}", True, f"{f['home']}{'' if f['javac'] else ' (runtime)'}")
    return run.finish()


def v_core(run: Run, only: str | None = None) -> int:
    env = java_env()
    args = ["bash", "./gradlew", ":core:test"] + (["--tests", only] if only else [])
    t = time.time()
    rc = sh(args, run, "core.log", env=env)
    results = ROOT / "core" / "build" / "test-results" / "test"
    tests = fails = skipped = 0
    for x in results.glob("*.xml"):
        root = ET.parse(x).getroot()
        tests += int(root.get("tests", 0))
        fails += int(root.get("failures", 0)) + int(root.get("errors", 0))
        skipped += int(root.get("skipped", 0))
        shutil.copy2(x, run.dir / x.name)
    run.add("core JUnit" + (f" ({only})" if only else ""), rc == 0,
            f"{tests} tests, {fails} failed, {skipped} skipped", time.time() - t)
    return rc


def build_band(band: str, run: Run, env: dict) -> int:
    mc, loader = band_parts(band)
    t = time.time()
    if mc in NESTED:
        e = dict(env, JAVA_HOME=env["JAVA25_HOME"], PATH=f"{env['JAVA25_HOME']}/bin:{env['PATH']}")
        rc = sh(["bash", "./gradlew", f":band-{loader}:build"], run, f"build-{band}.log", env=e,
                cwd=ROOT / "versions" / mc)
    else:
        rc = sh(["bash", "./gradlew", f":versions:{band}:build", "-PnoRelease"], run, f"build-{band}.log", env=env)
    run.add(f"build {band}", rc == 0, "", time.time() - t)
    return rc


def v_build(run: Run, names: list[str]) -> int:
    env = java_env()
    if names == ["all"]:
        t = time.time()
        rc = sh(["bash", "./gradlew", "buildAll", "--continue"], run, "buildAll.log", env=env)
        jars = sorted(p.name for p in (ROOT / "build" / "release").glob("*.jar"))
        (run.dir / "release-jars.txt").write_text("\n".join(jars) + "\n")
        run.add("buildAll", rc == 0 and len(jars) == len(all_bands()), f"{len(jars)} jars", time.time() - t)
        return run.finish()
    for b in expand(names):
        build_band(b, run, env)
    return run.finish()


SELFTEST_LINE = re.compile(r"\[selftest\]\s*(PASS|FAIL)\s+(.*)")


def selftest_band(band: str, run: Run, env: dict) -> bool:
    ensure_run_props(band)
    t = time.time()
    mc, _ = band_parts(band)
    e = env
    if mc in NESTED:
        e = dict(env, JAVA_HOME=env["JAVA25_HOME"], PATH=f"{env['JAVA25_HOME']}/bin:{env['PATH']}")
    rc = sh(["bash", "scripts/selftest.sh", band], run, f"selftest-{band}.out", env=e)
    console = run_dir(band) / "selftest-console.log"
    cases = ok_cases = 0
    if console.exists():
        shutil.copy2(console, run.dir / f"selftest-{band}-console.log")
        for line in console.read_text(errors="replace").splitlines():
            m = SELFTEST_LINE.search(line)
            if m:
                cases += 1
                ok_cases += m.group(1) == "PASS"
                if m.group(1) == "FAIL":
                    run.add(f"  {band}: {m.group(2)[:90]}", False)
    run.add(f"selftest {band}", rc == 0, f"{ok_cases}/{cases} cases", time.time() - t)
    return rc == 0


def v_selftest(run: Run, names: list[str]) -> int:
    env = java_env()
    for b in expand(names):
        selftest_band(b, run, env)
    return run.finish()


def need_unlocked() -> None:
    if screen_locked():
        die("the node's screen is locked: a client window can't take focus. Unlock it and re-run.")


def start_recording(mov: Path):
    """Record the node's whole screen while a client test runs (macOS screencapture), so the owner
    can review the run remotely. Returns None where there is no recorder."""
    if platform.system() != "Darwin":
        log("video: no screen recorder on this node (macOS only)")
        return None
    p = subprocess.Popen(["screencapture", "-v", "-x", "-k", str(mov)],
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
    time.sleep(2)
    if p.poll() is not None:
        log("video: screencapture exited at once (Screen Recording permission?); no video")
        return None
    return p, mov


def stop_recording(rec) -> Path | None:
    """Stop with SIGINT (screencapture then writes the file), shrink to a 1080p MP4 with avconvert."""
    if not rec:
        return None
    p, mov = rec
    p.send_signal(signal.SIGINT)
    try:
        p.wait(timeout=60)
    except subprocess.TimeoutExpired:
        p.kill()
    if not mov.exists():
        log("video: screencapture wrote no file")
        return None
    mp4 = mov.with_suffix(".mp4")
    r = subprocess.run(["avconvert", "-s", str(mov), "-o", str(mp4), "-p", "Preset1920x1080"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
    if r.returncode == 0 and mp4.exists() and mp4.stat().st_size > 0:
        mov.unlink()
        return mp4
    log("video: avconvert failed; keeping the full-size .mov")
    return mov


def v_visual(run: Run, names: list[str]) -> int:
    need_unlocked()
    env = java_env()
    for b in expand(names, "visual_bands"):
        mc, _ = band_parts(b)
        if not (run_dir(b) / "selftest-world").is_dir():
            if not selftest_band(b, run, env):
                continue
        e = env if mc not in NESTED else dict(env, JAVA_HOME=env["JAVA25_HOME"],
                                                 PATH=f"{env['JAVA25_HOME']}/bin:{env['PATH']}")
        t = time.time()
        rec = start_recording(run.dir / f"visual-{b}.mov")
        try:
            rc = sh(["bash", "scripts/visualtest.sh", b], run, f"visual-{b}.out", env=e)
        finally:
            video = stop_recording(rec)
        if video:
            log(f"video: {video.name} ({video.stat().st_size / 2**20:.1f} MB)")
        shots = sorted((run_dir(b) / "screenshots").glob("slashrails-*.png"))
        dest = run.dir / "screenshots" / b
        dest.mkdir(parents=True, exist_ok=True)
        for s in shots:
            shutil.copy2(s, dest / s.name)
        run.add(f"visual {b}", rc == 0 and len(shots) >= VISUAL_SHOTS, f"{len(shots)} screenshots", time.time() - t)
    return run.finish()


def v_persist(run: Run, loader: str) -> int:
    env = java_env()
    ensure_run_props(f"1.21.1-{loader}")
    t = time.time()
    rc = sh(["bash", "scripts/persist-test.sh", loader], run, f"persist-{loader}.out", env=env)
    run.add(f"persist {loader}", rc == 0, "", time.time() - t)
    return run.finish()


def v_downgrade(run: Run, args: list[str]) -> int:
    """persist-test.sh fabric, then the old release (a node worktree) loads the saved world."""
    env = java_env()
    sha = args[args.index("--sha") + 1]
    ref = args[args.index("--ref") + 1]
    ensure_run_props("1.21.1-fabric")
    t = time.time()
    rc = sh(["bash", "scripts/persist-test.sh", "fabric"], run, "persist-fabric.out", env=env)
    run.add("persist fabric (flat + hill)", rc == 0, "", time.time() - t)
    if rc != 0:
        return run.finish()
    wt = NODE_HOME / "downgrade-worktree"
    subprocess.run(["git", "worktree", "remove", "--force", str(wt)], cwd=ROOT, capture_output=True)
    shutil.rmtree(wt, ignore_errors=True)
    subprocess.run(["git", "worktree", "prune"], cwd=ROOT, capture_output=True)
    if subprocess.run(["git", "worktree", "add", "--detach", str(wt), sha], cwd=ROOT).returncode != 0:
        die(f"cannot check out {ref} ({sha}) on the node")
    try:
        t = time.time()
        rc = sh(["bash", "scripts/downgrade-test.sh", str(wt)], run, "downgrade.out", env=env)
        log_file = wt / "versions" / "1.21.1-fabric" / "run" / "downgrade-console.log"
        if log_file.exists():
            shutil.copy2(log_file, run.dir / "downgrade-console.log")
        run.add(f"{ref} loads the world", rc == 0, "keeps the flat run, ignores the sloped one", time.time() - t)
    finally:
        subprocess.run(["bash", "./gradlew", "--stop"], cwd=str(wt), capture_output=True)
        subprocess.run(["git", "worktree", "remove", "--force", str(wt)], cwd=ROOT, capture_output=True)
        shutil.rmtree(wt, ignore_errors=True)
    return run.finish()


def v_mp(run: Run) -> int:
    need_unlocked()
    env = java_env()
    ensure_run_props("1.21.1-fabric")
    t = time.time()
    rc = sh(["bash", "scripts/mp-test.sh"], run, "mp.out", env=env)
    for p in (ROOT / "versions/1.21.1-fabric/run-client/screenshots").glob("slashrails-mp-*.png"):
        shutil.copy2(p, run.dir / p.name)
    run.add("multiplayer sync", rc == 0, "", time.time() - t)
    return run.finish()


def v_prodtest(run: Run, args: list[str]) -> int:
    env = java_env()
    if "--jar" not in args and not list((ROOT / "build" / "release").glob("*.jar")):
        die("build/release is empty on the node: run `testkit.py build all` first (or pass --jar)")
    t = time.time()
    rc = sh([sys.executable, "scripts/prodtest.py", *args], run, "prodtest.out", env=env)
    out = (run.dir / "prodtest.out").read_text(errors="replace")
    for line in out.splitlines():
        m = re.match(r"(\d[\w.]*-(?:fabric|neoforge|forge)): (.*)", line)
        if m:
            ok = m.group(2).startswith("SELFTEST PASSED") and "FAILED" not in m.group(2)
            run.add(f"prodtest {m.group(1)}", ok, m.group(2)[:90])
    run.add("prodtest", rc == 0, " ".join(args), time.time() - t)
    return run.finish()


def sources_jars(band: str, since: float) -> list[Path]:
    mc, loader = band_parts(band)
    base = ROOT / "versions" / mc / f"band-{loader}" if mc in NESTED else ROOT / "versions" / band
    pats = [str(base / "build" / "moddev" / "artifacts" / "*sources*.jar")]
    if loader == "fabric":
        for cache in (HOME / ".gradle/caches/fabric-loom", ROOT / ".gradle/loom-cache", base / ".gradle/loom-cache",
                      ROOT / "versions" / mc / ".gradle/loom-cache"):
            pats.append(str(cache / "**" / f"*{mc}*sources.jar"))
    jars = []
    for p in pats:
        jars += [Path(j) for j in glob.glob(p, recursive=True)]
    jars = sorted(set(jars), key=lambda j: j.stat().st_mtime, reverse=True)
    fresh = [j for j in jars if j.stat().st_mtime >= since - 5]
    return fresh or jars[:1]


def v_decompile(run: Run, names: list[str], classes: list[str]) -> int:
    env = java_env()
    for b in expand(names, "decompile_bands"):
        mc, loader = band_parts(b)
        nested = mc in NESTED
        e = env if not nested else dict(env, JAVA_HOME=env["JAVA25_HOME"], PATH=f"{env['JAVA25_HOME']}/bin:{env['PATH']}")
        cwd = ROOT / "versions" / mc if nested else ROOT
        proj = f":band-{loader}" if nested else f":versions:{b}"
        task = "genSources" if loader == "fabric" else "createMinecraftArtifacts"
        t = time.time()
        rc = sh(["bash", "./gradlew", f"{proj}:{task}"], run, f"decompile-{b}.log", env=e, cwd=cwd)
        jars = sources_jars(b, t)
        got = []
        dest = run.dir / "src" / b
        for jar in jars:
            with zipfile.ZipFile(jar) as z:
                for n in z.namelist():
                    base = n.rsplit("/", 1)[-1]
                    if base.endswith(".java") and base[:-5] in classes:
                        target = dest / n
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_bytes(z.read(n))
                        got.append(base[:-5])
        dest.mkdir(parents=True, exist_ok=True)
        (dest / "SOURCES.txt").write_text("\n".join(str(j) for j in jars) + "\n")
        missing = sorted(set(classes) - set(got))
        run.add(f"decompile {b}", rc == 0 and bool(got),
                f"{len(set(got))} classes" + (f"; not in this band: {', '.join(missing)}" if missing else ""),
                time.time() - t)
    return run.finish()


MINI_SETTINGS = """pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        maven { url = 'https://maven.neoforged.net/releases' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'slashrails'
include 'core'
"""


def v_golden(run: Run, args: list[str]) -> int:
    env = java_env()
    if args[:1] == ["check"]:
        v_core(run, "com.slashrails.core.GoldenCurves")
        return run.finish()
    if args[:1] != ["capture"] or "--sha" not in args:
        die("golden capture --sha <commit> | golden check")
    sha = args[args.index("--sha") + 1]
    ref = args[args.index("--ref") + 1] if "--ref" in args else sha[:10]
    wt = NODE_HOME / "golden-worktree"
    subprocess.run(["git", "worktree", "remove", "--force", str(wt)], cwd=ROOT, capture_output=True)
    shutil.rmtree(wt, ignore_errors=True)
    subprocess.run(["git", "worktree", "prune"], cwd=ROOT, capture_output=True)
    if subprocess.run(["git", "worktree", "add", "--detach", str(wt), sha], cwd=ROOT).returncode != 0:
        die(f"cannot check out {ref} ({sha}) on the node")
    try:
        test = "core/src/test/java/com/slashrails/core/GoldenCurves.java"
        shutil.copy2(ROOT / test, wt / test)
        (wt / "settings.gradle").write_text(MINI_SETTINGS)  # only :core; the bands aren't needed
        os.chmod(wt / "gradlew", 0o755)
        dumps = []
        for i in (1, 2):
            out = run.dir / (f"flat-{ref.lstrip('v')}.txt" if i == 1 else "flat-recapture.txt")
            e = dict(env, SLASHRAILS_GOLDEN_WRITE=str(out))
            t = time.time()
            rc = sh(["bash", "./gradlew", ":core:test", "--tests", "com.slashrails.core.GoldenCurves",
                     "--rerun-tasks"], run, f"golden-{i}.log", env=e, cwd=wt)
            ok = rc == 0 and out.exists()
            run.add(f"golden capture {ref} #{i}", ok, f"{out.stat().st_size} bytes" if ok else "", time.time() - t)
            dumps.append(out.read_bytes() if ok else None)
        same = dumps[0] is not None and dumps[0] == dumps[1]
        run.add("golden capture is deterministic", same)
        (run.dir / "flat-recapture.txt").unlink(missing_ok=True)
    finally:
        subprocess.run(["git", "worktree", "remove", "--force", str(wt)], cwd=ROOT, capture_output=True)
        shutil.rmtree(wt, ignore_errors=True)
    return run.finish()


def dir_size(p: Path) -> int:
    total = 0
    for root, _, files in os.walk(p):
        for f in files:
            try:
                total += os.lstat(os.path.join(root, f)).st_size
            except OSError:
                pass
    return total


def v_clean() -> int:
    for wrapper_dir in [ROOT, *(ROOT / "versions" / mc for mc in NESTED)]:
        if (wrapper_dir / "gradlew").exists():
            subprocess.run(["bash", "./gradlew", "--stop"], cwd=str(wrapper_dir), capture_output=True)
    for pid, cmd in own_procs():
        log(f"stopping {pid} {cmd[:100]}")
        try:
            os.kill(pid, 15)
        except OSError:
            pass
    time.sleep(3)
    for pid, _ in own_procs():
        try:
            os.kill(pid, 9)
        except OSError:
            pass
    targets = [ROOT / "build", ROOT / "core" / "build"]
    targets += [Path(p) for p in glob.glob(str(ROOT / "versions" / "*" / "build"))]
    targets += [Path(p) for p in glob.glob(str(ROOT / "versions" / "*" / "run*"))]
    targets += [Path(p) for p in glob.glob(str(ROOT / "versions" / "*" / "band-*" / "build"))]
    targets += [Path(p) for p in glob.glob(str(ROOT / "versions" / "*" / "band-*" / "run*"))]
    targets += [NODE_HOME / "golden-worktree", NODE_HOME / "downgrade-worktree"]
    if RUNS.exists():
        targets += list(RUNS.iterdir())
    freed = 0
    for t in targets:
        if t.is_file():
            freed += t.stat().st_size
            t.unlink()
        elif t.exists():
            freed += dir_size(t)
            shutil.rmtree(t, ignore_errors=True)
    log(f"removed {len(targets)} folders, freed {freed / 2**30:.2f} GB "
        f"(kept ~/.gradle, {JDKS}, the synced tree)")
    return 0


def node_main(argv: list[str]) -> int:
    run_id = None
    if "--run" in argv:
        i = argv.index("--run")
        run_id = argv[i + 1]
        del argv[i:i + 2]
    verb, rest = argv[0], argv[1:]
    if verb == "doctor":
        return v_doctor()
    if verb == "clean":
        with NodeLock():
            return v_clean()
    run = Run(run_id or datetime.datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + verb)
    with NodeLock():
        if verb == "jdks":
            return v_jdks(run)
        if verb == "core":
            v_core(run)
            return run.finish()
        if verb == "build":
            return v_build(run, rest or ["all"])
        if verb == "selftest":
            return v_selftest(run, rest)
        if verb == "visual":
            return v_visual(run, rest)
        if verb == "persist":
            return v_persist(run, (rest or ["fabric"])[0])
        if verb == "downgrade":
            return v_downgrade(run, rest)
        if verb == "mp":
            return v_mp(run)
        if verb == "prodtest":
            return v_prodtest(run, rest)
        if verb == "server-only":
            return v_prodtest(run, ["26.2-fabric"])
        if verb == "decompile":
            classes = CFG["slope_classes"]
            if "--class" in rest:
                i = rest.index("--class")
                classes = rest[i + 1].split(",")
                del rest[i:i + 2]
            return v_decompile(run, rest, classes)
        if verb == "golden":
            return v_golden(run, rest)
    die(f"unknown node verb {verb}")
    return 2


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(errors="replace")  # Gradle prints arrows; a cp1252 console can't
        except AttributeError:
            pass
    if len(sys.argv) > 1 and sys.argv[1] == "node":
        if platform.node().split(".")[0].lower() in CFG["orchestrator_only_hosts"]:
            die("node verbs never run on the orchestrator")
        sys.exit(node_main(sys.argv[2:]))
    if platform.node().split(".")[0].lower() not in CFG["orchestrator_only_hosts"]:
        log("note: orchestrator verbs are meant to run on the owner's PC")
    sys.exit(orchestrate(sys.argv[1:]))
