#!/usr/bin/env python3
"""
Publish SlashRails per-band JARs to Modrinth.

One JAR per (MC version band, loader). Each becomes one Modrinth version,
tagged with its own loader. The jar set, version table and beta bands come from
scripts/release_bands.py; run scripts/verify-release-jars.py first. Every run
logs to build/publish-logs/.

Usage:
    # Dry-run all bands to inspect metadata
    python scripts/publish-modrinth.py --project slashrails --version 0.1.0 --dry-run

    # Publish all bands as a release
    python scripts/publish-modrinth.py --project slashrails --version 0.1.0

    # Publish a subset as a beta
    python scripts/publish-modrinth.py --project slashrails --version 0.1.0 \\
        --bands 1.21.9 --type beta

Auth via MODRINTH_TOKEN env var or .env file in the repo root. PAT scope:
"Create version". Get one at https://modrinth.com/settings/pats.

Project slug or ID via --project. Modrinth resolves either, but the JSON
body for POST /version requires the base62 ID — the script does the lookup.

Idempotent: existing Modrinth versions matching the version_number are
skipped, so re-running after a partial failure won't double-upload.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

try:
    import requests
except ImportError:
    print("ERR: requests not installed. Install with: pip install requests")
    sys.exit(1)


sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_bands as rb  # noqa: E402
from release_bands import PUBLISH_LOADERS, game_versions_for, release_type_for  # noqa: E402

MODRINTH_API = "https://api.modrinth.com/v2"

# Fabric API (Modrinth project ID P7dR8mSH) is required on Fabric only — the NeoForge
# builds reach the same events through NeoForge's own bus and depend on nothing extra.
FABRIC_DEPENDENCIES = [
    {"project_id": "P7dR8mSH", "dependency_type": "required"},  # fabric-api
]

def fetch_known_game_versions() -> set[str]:
    r = requests.get(f"{MODRINTH_API}/tag/game_version", timeout=30)
    r.raise_for_status()
    return {v["version"] for v in r.json()}


def resolve_project_id(slug_or_id: str, token: str) -> str:
    """POST /version requires the base62 ID, not the slug. Look it up."""
    r = requests.get(
        f"{MODRINTH_API}/project/{slug_or_id}",
        headers={"Authorization": token},
        timeout=30,
    )
    if r.status_code == 404:
        raise SystemExit(
            f"ERR: Modrinth project '{slug_or_id}' not found. Create the project at "
            f"https://modrinth.com/mods, then pass its slug or ID via --project."
        )
    r.raise_for_status()
    return r.json()["id"]


def find_existing_version(project: str, version_number: str, token: str) -> str | None:
    r = requests.get(
        f"{MODRINTH_API}/project/{project}/version",
        headers={"Authorization": token},
        timeout=30,
    )
    if r.status_code == 404:
        raise SystemExit(
            f"ERR: Modrinth project '{project}' not found. Create the project at "
            f"https://modrinth.com/mods, then pass its slug or ID via --project."
        )
    r.raise_for_status()
    for v in r.json():
        if v["version_number"] == version_number:
            return v["id"]
    return None


def upload_version(
    project: str,
    project_id: str,
    mod_version: str,
    band: str,
    loader: str,
    jar: Path,
    game_versions: list[str],
    version_type: str,
    changelog: str,
    token: str,
    dry_run: bool,
) -> bool:
    """Returns True on successful upload, False on skip."""
    version_number = f"{mod_version}+mc{band}-{loader}"
    display = {"fabric": "Fabric", "neoforge": "NeoForge", "forge": "Forge + NeoForge"}[loader]
    name = f"v{mod_version} (MC {band} {display})"

    print(f"\n=== {version_number} ===")
    print(f"  game_versions: {game_versions}")
    print(f"  file: {jar.name}")

    if not dry_run:
        existing = find_existing_version(project, version_number, token)
        if existing:
            print(f"  SKIP - already published (id={existing})")
            return False

    metadata = {
        "name": name,
        "version_number": version_number,
        "changelog": changelog,
        "dependencies": FABRIC_DEPENDENCIES if loader == "fabric" else [],
        "game_versions": game_versions,
        "version_type": version_type,
        "loaders": PUBLISH_LOADERS[loader],
        "featured": False,
        "project_id": project_id,
        "file_parts": [jar.name],
        "primary_file": jar.name,
    }

    if dry_run:
        print(f"  DRY-RUN metadata:\n{json.dumps(metadata, indent=2)}")
        return False

    with jar.open("rb") as fh:
        files = [
            ("data", (None, json.dumps(metadata), "application/json")),
            (jar.name, (jar.name, fh, "application/java-archive")),
        ]
        size_mb = jar.stat().st_size / 1_000_000
        print(f"  POST {MODRINTH_API}/version ({size_mb:.2f} MB) ...")
        r = requests.post(
            f"{MODRINTH_API}/version",
            headers={"Authorization": token},
            files=files,
            timeout=600,
        )

    if r.status_code >= 400:
        raise RuntimeError(f"Modrinth {r.status_code}: {r.text}")

    data = r.json()
    print(f"  OK id={data['id']}, url=https://modrinth.com/mod/{project}/version/{version_number}")
    return True


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--project", default=None,
                   help="Modrinth project slug or ID. Falls back to $MODRINTH_PROJECT_SLUG.")
    p.add_argument("--version", required=True, help="Mod version (e.g. 0.1.0)")
    p.add_argument("--type", default="release", choices=["release", "beta", "alpha"])
    p.add_argument("--release-dir", default="build/release", help="Directory containing JARs")
    p.add_argument("--changelog-file", default="CHANGELOG.md", help="Path to changelog file")
    p.add_argument("--bands", help="Comma-separated MC bands to upload (default: all discovered)")
    p.add_argument("--loaders", help="Comma-separated loaders to upload: fabric,neoforge,forge (default: all discovered)")
    p.add_argument("--dry-run", action="store_true", help="Print metadata without uploading")
    args = p.parse_args()

    project_root = rb.PROJECT_ROOT
    rb.load_dotenv()
    tee = rb.Tee(f"modrinth-v{args.version}")

    token = os.environ.get("MODRINTH_TOKEN", "")
    if not token and not args.dry_run:
        print("ERR MODRINTH_TOKEN not set (env var or .env file)")
        return 1

    if args.project is None:
        args.project = os.environ.get("MODRINTH_PROJECT_SLUG", "").strip()
        if not args.project:
            print("ERR --project not given and MODRINTH_PROJECT_SLUG not set in env/.env")
            return 1
        print(f"Using MODRINTH_PROJECT_SLUG={args.project} from .env")

    release_dir = (project_root / args.release_dir).resolve()
    if not release_dir.is_dir():
        print(f"ERR release dir not found: {release_dir}")
        return 1

    # The whole release set must be there even for a partial run, so a retry can't go out from a
    # folder holding some other build's jars.
    found = rb.discover_jars(release_dir, args.version, strict=True)
    found = rb.select(found, args.bands, args.loaders) if (args.bands or args.loaders) else found
    print(f"{len(found)} file(s) for v{args.version}: "
          f"{[f'{b}-{l}' for b, l in sorted(found)]}")

    changelog = rb.read_changelog(project_root / args.changelog_file, args.version)
    print(f"Changelog: {changelog.splitlines()[0]} ({len(changelog)} chars)")

    project_id = args.project
    if not args.dry_run:
        project_id = resolve_project_id(args.project, token)
        print(f"Project: {args.project} -> id={project_id}")
        try:
            known = fetch_known_game_versions()
            for band, loader in sorted(found):
                requested = game_versions_for(band, loader)
                missing = [v for v in requested if v not in known]
                if missing:
                    print(f"WARN {band}-{loader}: Modrinth doesn't recognize {missing}; "
                          f"those entries will be silently dropped on upload")
        except Exception as e:
            print(f"WARN could not fetch known game versions: {e}")

    failures = 0
    successes = 0
    for band, loader in sorted(found):
        jar = found[(band, loader)]
        game_versions = game_versions_for(band, loader)
        try:
            if upload_version(
                project=args.project,
                project_id=project_id,
                mod_version=args.version,
                band=band,
                loader=loader,
                jar=jar,
                game_versions=game_versions,
                version_type=release_type_for(band, loader, args.type),
                changelog=changelog,
                token=token,
                dry_run=args.dry_run,
            ):
                successes += 1
        except Exception as e:
            print(f"  FAILED {band}-{loader}: {e}")
            failures += 1

    skipped = len(found) - successes - failures
    print(f"\nDone - {successes} uploaded, {failures} failed, {skipped} skipped")
    tee.close()
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
