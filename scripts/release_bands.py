"""
What SlashRails ships, in one place: the release jars, the Minecraft versions each is advertised
for, the loaders it is tagged with, and which ones publish as beta. Shared by publish-modrinth.py,
publish-curseforge.py, verify-release-jars.py and upload-release-assets.py, so the stores, the
GitHub release and the checks can't disagree about the jar set.

Adding a band: add it to `bands` (or `nestedBands`) in build.gradle and a row here; verify-release-
jars.py fails until both agree.
"""

from __future__ import annotations

import os
import re
import sys
from datetime import datetime
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent

# Keyed by (band, loader): the band is the MC version a jar is compiled against (its file name), the
# list is every MC version it is advertised for. Adjacent versions share a jar only where they share
# the API the mod touches (see CLAUDE.md "Bands").
BAND_GAME_VERSIONS: dict[tuple[str, str], list[str]] = {
    ("1.20.1",  "fabric"):   ["1.20.1"],
    ("1.20.2",  "fabric"):   ["1.20.2"],
    ("1.20.4",  "fabric"):   ["1.20.3", "1.20.4"],
    ("1.20.5",  "fabric"):   ["1.20.5", "1.20.6"],
    ("1.21",    "fabric"):   ["1.21"],
    ("1.21.1",  "fabric"):   ["1.21.1"],
    ("1.21.2",  "fabric"):   ["1.21.2", "1.21.3"],
    ("1.21.4",  "fabric"):   ["1.21.4"],
    ("1.21.5",  "fabric"):   ["1.21.5"],
    ("1.21.6",  "fabric"):   ["1.21.6", "1.21.7", "1.21.8"],
    ("1.21.9",  "fabric"):   ["1.21.9", "1.21.10"],
    ("1.21.11", "fabric"):   ["1.21.11"],
    ("26.1.2",  "fabric"):   ["26.1.2"],
    ("26.2",    "fabric"):   ["26.2"],
    ("26.3",    "fabric"):   ["26.3"],

    ("1.20.4",  "neoforge"): ["1.20.4"],
    ("1.20.6",  "neoforge"): ["1.20.6"],
    ("1.21.1",  "neoforge"): ["1.21.1"],
    ("1.21.3",  "neoforge"): ["1.21.2", "1.21.3"],
    ("1.21.4",  "neoforge"): ["1.21.4"],
    ("1.21.5",  "neoforge"): ["1.21.5"],
    ("1.21.8",  "neoforge"): ["1.21.6", "1.21.7", "1.21.8"],
    ("1.21.10", "neoforge"): ["1.21.9", "1.21.10"],
    ("1.21.11", "neoforge"): ["1.21.11"],
    ("26.1.2",  "neoforge"): ["26.1.2"],
    ("26.2",    "neoforge"): ["26.2"],
    ("26.3",    "neoforge"): ["26.3"],

    # One jar for MinecraftForge 1.20.1 and NeoForge 1.20.1 (built against Forge 47.1.3, the API
    # NeoForge's 1.20.1 line froze at).
    ("1.20.1",  "forge"):    ["1.20.1"],
}

# Loaders each jar is tagged with on the stores. The Forge 1.20.1 jar also runs on NeoForge 1.20.1.
PUBLISH_LOADERS = {
    "fabric": ["fabric"],
    "neoforge": ["neoforge"],
    "forge": ["forge", "neoforge"],
}

# (band, loader) pairs built on a beta loader. These always publish as `beta`, whatever --type says,
# so a stable release never advertises a jar whose loader can still break underneath it.
BETA_ONLY_BANDS = {
    ("26.3", "neoforge"),  # built against NeoForge 26.3.0.6-beta (versions/26.3/gradle.properties)
}

# Bands that nest Polymer and run server-only (CLAUDE.md "Scope"); every other jar nests nothing.
POLYMER_BANDS = {("26.2", "fabric")}

LOADERS = ("fabric", "neoforge", "forge")

JAR_RE = re.compile(r"^slashrails-([^+]+)\+mc([0-9.]+)-(fabric|neoforge|forge)\.jar$")


def game_versions_for(band: str, loader: str) -> list[str]:
    """MC versions a (band, loader) jar is advertised for."""
    return BAND_GAME_VERSIONS[(band, loader)]


def release_type_for(band: str, loader: str, requested: str) -> str:
    """--type, downgraded to `beta` for bands whose loader is itself beta-only."""
    if (band, loader) in BETA_ONLY_BANDS and requested == "release":
        return "beta"
    return requested


def jar_name(version: str, band: str, loader: str) -> str:
    return f"slashrails-{version}+mc{band}-{loader}.jar"


def expected_jars(version: str) -> dict[tuple[str, str], str]:
    return {key: jar_name(version, *key) for key in BAND_GAME_VERSIONS}


def parse_jar_name(name: str) -> tuple[str, str, str] | None:
    """slashrails-<ver>+mc<band>-<loader>.jar -> (ver, band, loader), or None."""
    m = JAR_RE.match(name)
    return (m.group(1), m.group(2), m.group(3)) if m else None


def mod_version() -> str:
    """mod_version from gradle.properties."""
    text = (PROJECT_ROOT / "gradle.properties").read_text(encoding="utf-8")
    m = re.search(r"^mod_version=(\S+)", text, re.M)
    if not m:
        raise SystemExit("ERR no mod_version in gradle.properties")
    return m.group(1)


def discover_jars(release_dir: Path, version: str, strict: bool = True) -> dict[tuple[str, str], Path]:
    """{(band, loader): jar} for `version`. strict: every expected jar must be there and nothing else
    of that version (a missing jar is a release that ships short; an unknown one has no store row)."""
    found: dict[tuple[str, str], Path] = {}
    unknown: list[str] = []
    for jar in sorted(release_dir.glob(f"slashrails-{version}+mc*.jar")):
        parsed = parse_jar_name(jar.name)
        if not parsed or parsed[0] != version:
            continue
        key = (parsed[1], parsed[2])
        if key in BAND_GAME_VERSIONS:
            found[key] = jar
        else:
            unknown.append(jar.name)
    if strict:
        missing = sorted(set(BAND_GAME_VERSIONS) - set(found))
        problems = []
        if missing:
            problems.append("missing: " + ", ".join(jar_name(version, *k) for k in missing))
        if unknown:
            problems.append("not in release_bands.BAND_GAME_VERSIONS: " + ", ".join(unknown))
        if problems:
            raise SystemExit(f"ERR jar set in {release_dir} is not the release set\n  " + "\n  ".join(problems))
    return found


def select(found: dict, bands: str | None, loaders: str | None) -> dict:
    """Narrow found jars by comma-separated --bands / --loaders; unknown names are an error."""
    if bands:
        wanted = {b.strip() for b in bands.split(",") if b.strip()}
        unknown = wanted - {k[0] for k in BAND_GAME_VERSIONS}
        if unknown:
            raise SystemExit(f"ERR unknown band(s): {sorted(unknown)}")
        found = {k: v for k, v in found.items() if k[0] in wanted}
    if loaders:
        wanted = {l.strip().lower() for l in loaders.split(",") if l.strip()}
        unknown = wanted - set(LOADERS)
        if unknown:
            raise SystemExit(f"ERR unknown loader(s): {sorted(unknown)}")
        found = {k: v for k, v in found.items() if k[1] in wanted}
    if not found:
        raise SystemExit("ERR nothing left after --bands/--loaders")
    return found


def read_changelog(path: Path, version: str) -> str:
    """The text a store shows for this version. A release-notes file is used whole; CHANGELOG.md
    is cut to its `## <version>` section. Empty or missing is an error: a store version without
    its notes can't be edited into place on CurseForge."""
    if not path.exists():
        raise SystemExit(f"ERR changelog file not found: {path}")
    text = path.read_text(encoding="utf-8")
    if path.name != "CHANGELOG.md":
        text = text.strip()
    else:
        m = re.search(rf"## v?{re.escape(version)}\b.*?(?=\n## v?\d|\Z)", text, re.DOTALL)
        text = m.group(0).strip() if m else ""
    if not text:
        raise SystemExit(f"ERR no notes for {version} in {path}")
    if f"SlashRails {version}" not in text and path.name != "CHANGELOG.md":
        raise SystemExit(f"ERR {path.name} doesn't name SlashRails {version}: wrong notes file?")
    return text


def load_dotenv(path: Path = PROJECT_ROOT / ".env") -> None:
    """Minimal .env loader: KEY=VALUE per line, no quoting/expansion; the environment wins."""
    if not path.exists():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        key, value = key.strip(), value.strip()
        if key and value and key not in os.environ:
            os.environ[key] = value


class Tee:
    """Copies stdout and stderr to a log under build/ for the whole run (keep all errors: a failed
    upload must leave its message, not just the fact that it failed)."""

    def __init__(self, name: str):
        log_dir = PROJECT_ROOT / "build" / "publish-logs"
        log_dir.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
        self.path = log_dir / f"{stamp}-{name}.log"
        self._fh = self.path.open("a", encoding="utf-8")
        self._out, self._err = sys.stdout, sys.stderr
        sys.stdout = _Split(self._out, self._fh)
        sys.stderr = _Split(self._err, self._fh)
        print(f"log: {self.path}")

    def close(self) -> None:
        sys.stdout, sys.stderr = self._out, self._err
        self._fh.close()


class _Split:
    def __init__(self, a, b):
        self.a, self.b = a, b

    def write(self, s):
        self.a.write(s)
        self.b.write(s)
        self.b.flush()
        return len(s)

    def flush(self):
        self.a.flush()
        self.b.flush()
