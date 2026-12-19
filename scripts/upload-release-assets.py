#!/usr/bin/env python3
"""
Put the release jars on the GitHub release and prove they are all there (adapted from StreamCraft).

    py -3 scripts/upload-release-assets.py --version 0.4.0 --notes docs/release-notes-v0.4.0.md
    py -3 scripts/upload-release-assets.py --version 0.4.0 --check     # verify only, upload nothing

- The tag v<version> must already be pushed (the release is made from it, never from a local
  commit). A missing release is created with the notes file as its body and "SlashRails <version>"
  as its title; an existing one keeps its text.
- The jar set must be exactly the 28 in release_bands.py (a release never ships short).
- Skips a jar the release already has at the same size, so a re-run resumes where it stopped;
  retries a failed upload with a growing wait (30, 60, 120, 240 s).
- Keeps every error: each gh call's stdout and stderr go to build/publish-logs/, and the last error
  of each failed jar is printed again at the end.
- Ends by comparing every jar's name and size with the release and exits non-zero on any gap, so
  "done" means "28 of 28 verified", never "the loop ended". Assets that are not this version's
  jars are reported (not deleted).

The GitHub release is the first channel: the CurseForge workflow downloads its jars from here.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_bands as rb  # noqa: E402

REPO = "slashdaemon/SlashRails"
WAITS = [30, 60, 120, 240]


def gh(args: list[str]) -> subprocess.CompletedProcess:
    p = subprocess.run(["gh", *args], capture_output=True, text=True, encoding="utf-8", errors="replace")
    # Every byte gh printed goes to the log (Tee), both streams.
    for name, data in (("stdout", p.stdout), ("stderr", p.stderr)):
        data = (data or "").rstrip()
        if data and (p.returncode or name == "stderr"):
            print(f"    gh {args[0]} {args[1] if len(args) > 1 else ''} {name} (exit {p.returncode}):")
            for line in data.splitlines():
                print(f"      {line}")
    return p


def release_assets(tag: str) -> dict[str, int] | None:
    p = gh(["release", "view", tag, "--repo", REPO, "--json", "assets"])
    if p.returncode:
        if "release not found" in (p.stderr or "").lower():
            return None
        raise SystemExit(f"ERR cannot read release {tag} (exit {p.returncode})")
    return {a["name"]: a["size"] for a in json.loads(p.stdout)["assets"]}


def tag_pushed(tag: str) -> bool:
    p = subprocess.run(["gh", "api", f"repos/{REPO}/git/ref/tags/{tag}"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return p.returncode == 0


def upload(tag: str, jar: Path) -> str | None:
    """None on success, else the last error text."""
    last = None
    for attempt in range(len(WAITS) + 1):
        t0 = time.time()
        p = gh(["release", "upload", tag, str(jar), "--repo", REPO, "--clobber"])
        if p.returncode == 0:
            print(f"  uploaded {jar.name} in {time.time() - t0:.0f} s")
            return None
        last = (p.stderr or p.stdout or f"exit {p.returncode}").strip().splitlines()[-1]
        if attempt < len(WAITS):
            print(f"  {jar.name}: attempt {attempt + 1} failed ({last}); retrying in {WAITS[attempt]} s")
            time.sleep(WAITS[attempt])
    return last


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--version", default=None, help="default: mod_version in gradle.properties")
    p.add_argument("--notes", help="release notes file, used as the body when the release is created")
    p.add_argument("--dir", default=str(rb.PROJECT_ROOT / "build" / "release"))
    p.add_argument("--check", action="store_true", help="verify the release against the jars; upload nothing")
    args = p.parse_args()
    version = args.version or rb.mod_version()
    tag = f"v{version}"
    tee = rb.Tee(f"github-{tag}")
    try:
        found = rb.discover_jars(Path(args.dir), version, strict=True)
        jars = sorted(found.values(), key=lambda j: j.name)

        have = release_assets(tag)
        if have is None:
            if args.check:
                print(f"FAIL release {tag} doesn't exist")
                return 1
            if not tag_pushed(tag):
                print(f"ERR tag {tag} is not on {REPO}: push the tag first")
                return 1
            if not args.notes:
                print("ERR the release doesn't exist yet: pass --notes <release notes file> to create it")
                return 1
            rb.read_changelog(rb.PROJECT_ROOT / args.notes, version)  # refuses empty or wrong notes
            p = gh(["release", "create", tag, "--repo", REPO, "--verify-tag",
                    "--title", f"SlashRails {version}", "--notes-file", str(rb.PROJECT_ROOT / args.notes)])
            if p.returncode:
                print(f"ERR could not create release {tag}")
                return 1
            print(f"created release {tag}")
            have = {}

        failed: dict[str, str] = {}
        if not args.check:
            for jar in jars:
                if have.get(jar.name) == jar.stat().st_size:
                    print(f"  have {jar.name}")
                    continue
                err = upload(tag, jar)
                if err:
                    failed[jar.name] = err

        # Prove it.
        have = release_assets(tag) or {}
        gaps = []
        for jar in jars:
            size = have.get(jar.name)
            if size != jar.stat().st_size:
                gaps.append(f"{jar.name}: release has {size}, local {jar.stat().st_size}")
        extra = sorted(set(have) - {j.name for j in jars})
        print(f"\n{len(jars) - len(gaps)} of {len(jars)} jars verified on {REPO} {tag}")
        for g in gaps:
            print(f"  GAP {g}")
        for name, err in failed.items():
            print(f"  last error for {name}: {err}")
        if extra:
            print(f"  note: other assets on the release: {extra}")
        return 1 if gaps else 0
    finally:
        tee.close()


if __name__ == "__main__":
    sys.exit(main())
