#!/usr/bin/env python3
"""
Check the release jars before any upload (publishing step 0). Do not publish on a red run.

    py -3 scripts/verify-release-jars.py                     # build/release/, mod_version from gradle.properties
    py -3 scripts/verify-release-jars.py --dir <folder> --version 0.4.0

Reads the jars only (stdlib, no Gradle, nothing runs), so it is fine on the orchestrating PC.
prodtest proves each jar loads on its loader; this catches what prodtest can't see or doesn't run:

- the jar set is exactly the 28 in release_bands.py, all of one version, and the table agrees with
  the band lists in build.gradle;
- the version is expanded in the mod metadata, and the metadata is the right kind for the loader
  (fabric.mod.json; mods.toml for Forge 1.20.1 and NeoForge 1.20.4; neoforge.mods.toml after);
- the Minecraft range a jar declares covers every version the stores advertise it for, and no
  more than one band further;
- every mixin config the metadata names is in the jar, every mixin class it lists is too, and a
  named refmap exists (Forge 1.20.1 is SRG, so it must have one); Forge 1.20.1 names its configs
  in the manifest; Fabric jars below 26.x are intermediary with Loom's static mixin remap;
- class files target the band's Java (17 up to 1.20.4, 21 up to 1.21.11, 25 on 26.x);
- NeoForge 26.2+ uses iconFile, not logoFile (logoFile shows NeoForge's warning screen);
- the Polymer band nests Polymer core, resource pack and AutoHost, and no other jar nests anything;
- the store-gallery demo recorder (devtools) is only in the primary band;
- assets: icon, en_us lang, item model, recipe, LICENSE.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_bands as rb  # noqa: E402

PRIMARY_BAND = ("1.21.1", "fabric")
POLYMER_PARTS = ("polymer-core-", "polymer-resource-pack-", "polymer-autohost-")


def vkey(v: str) -> tuple[int, ...]:
    return tuple(int(x) for x in v.split("."))


def java_major(band: str) -> int:
    if band.startswith("26."):
        return 69
    return 61 if vkey(band) <= (1, 20, 4) else 65


def all_known_versions() -> list[str]:
    return sorted({v for vs in rb.BAND_GAME_VERSIONS.values() for v in vs}, key=vkey)


def fabric_accepts(dep: str, v: str) -> bool:
    """fabric.mod.json "minecraft": an exact version or a space-separated list of >=, <=, <, >."""
    parts = dep.split()
    if len(parts) == 1 and not re.match(r"[<>=~^]", parts[0]):
        return v == parts[0]
    for p in parts:
        m = re.match(r"(>=|<=|>|<|=)?(.+)", p)
        op, ref = m.group(1) or "=", m.group(2)
        a, b = vkey(v), vkey(ref)
        ok = {">=": a >= b, "<=": a <= b, ">": a > b, "<": a < b, "=": a == b}[op]
        if not ok:
            return False
    return True


def toml_accepts(rng: str, v: str) -> bool:
    """Maven range like [1.21.2,1.21.4) or [1.20.1,1.20.2)."""
    m = re.match(r"^([\[(])\s*([^,]*)\s*,\s*([^\])]*)\s*([\])])$", rng.strip())
    if not m:
        return False
    a = vkey(v)
    lo, hi = m.group(2), m.group(3)
    if lo and (a < vkey(lo) or (m.group(1) == "(" and a == vkey(lo))):
        return False
    if hi and (a > vkey(hi) or (m.group(4) == ")" and a == vkey(hi))):
        return False
    return True


def check_range(accepts, advertised: list[str], errors: list[str], what: str) -> None:
    known = all_known_versions()
    for v in advertised:
        if not accepts(v):
            errors.append(f"{what} doesn't accept {v}, which the stores advertise")
    # Anything accepted beyond the advertised list must not be another band's version.
    extra = [v for v in known if v not in advertised and accepts(v)]
    if extra:
        errors.append(f"{what} also accepts {extra}, which another jar covers")


def mixin_configs_from_toml(toml: str) -> list[str]:
    return re.findall(r'^\s*config\s*=\s*"([^"]+)"', toml, re.M)


def check_jar(path: Path, version: str, band: str, loader: str) -> list[str]:
    errors: list[str] = []
    with zipfile.ZipFile(path) as z:
        names = set(z.namelist())
        read = lambda n: z.read(n).decode("utf-8")  # noqa: E731
        advertised = rb.game_versions_for(band, loader)
        is26 = band.startswith("26.")
        manifest = read("META-INF/MANIFEST.MF") if "META-INF/MANIFEST.MF" in names else ""
        manifest = manifest.replace("\r\n ", "").replace("\n ", "")

        # Metadata and declared versions.
        configs: list[str] = []
        if loader == "fabric":
            if "fabric.mod.json" not in names:
                return ["no fabric.mod.json"]
            meta = json.loads(read("fabric.mod.json"))
            if meta.get("version") != version:
                errors.append(f"fabric.mod.json version {meta.get('version')!r}, want {version}")
            dep = meta.get("depends", {}).get("minecraft", "")
            check_range(lambda v: fabric_accepts(dep, v), advertised, errors, f'depends.minecraft "{dep}"')
            for c in meta.get("mixins", []):
                configs.append(c if isinstance(c, str) else c["config"])
            if "fabric-api" not in meta.get("depends", {}):
                errors.append("fabric.mod.json doesn't depend on fabric-api (the stores say it does)")
            ns = re.search(r"^Fabric-Mapping-Namespace:\s*(\S+)", manifest, re.M)
            if not is26:
                if not ns or ns.group(1) != "intermediary":
                    errors.append("manifest: not remapped to intermediary")
                if not re.search(r"^Fabric-Loom-Mixin-Remap-Type:\s*static", manifest, re.M):
                    errors.append("manifest: mixins not statically remapped (and no refmap)")
        else:
            toml_name = ("META-INF/mods.toml" if loader == "forge" or vkey(band) <= (1, 20, 4)
                         else "META-INF/neoforge.mods.toml")
            if toml_name not in names:
                return [f"no {toml_name}"]
            toml = read(toml_name)
            if "${" in toml:
                errors.append(f"{toml_name} has an unexpanded ${{...}}")
            versions = re.findall(r'^\s*version\s*=\s*"([^"]+)"', toml, re.M)
            if version not in versions:
                errors.append(f"{toml_name} version {versions}, want {version}")
            mc = re.search(r'modId\s*=\s*"minecraft"[^\[]*?versionRange\s*=\s*"([^"]+)"', toml, re.S)
            if not mc:
                errors.append(f"{toml_name}: no minecraft versionRange")
            else:
                check_range(lambda v: toml_accepts(mc.group(1), v), advertised, errors,
                            f"minecraft versionRange {mc.group(1)}")
            if loader == "neoforge" and (is26 and vkey(band) >= (26, 2)):
                if re.search(r"^\s*logoFile\s*=", toml, re.M) or not re.search(r"^\s*iconFile\s*=", toml, re.M):
                    errors.append(f"{toml_name}: NeoForge 26.2+ needs iconFile, not logoFile")
            if loader == "forge":
                m = re.search(r"^MixinConfigs:\s*(.+)$", manifest, re.M)
                if not m:
                    errors.append("manifest: no MixinConfigs (Forge 1.20.1 reads mixins only from there)")
                else:
                    configs = [c.strip() for c in m.group(1).split(",")]
            else:
                configs = mixin_configs_from_toml(toml)

        # Mixins.
        if not configs:
            errors.append("no mixin configs named")
        for c in configs:
            if c not in names:
                errors.append(f"mixin config {c} named but not in the jar")
                continue
            cfg = json.loads(read(c))
            pkg = cfg.get("package", "").replace(".", "/")
            for key in ("mixins", "client", "server"):
                for cls in cfg.get(key, []):
                    if f"{pkg}/{cls.replace('.', '/')}.class" not in names:
                        errors.append(f"{c}: mixin {cls} not in the jar")
            ref = cfg.get("refmap")
            if ref and ref not in names:
                errors.append(f"{c}: refmap {ref} not in the jar")
            if loader == "forge" and cfg.get("mixins") and not ref:
                errors.append(f"{c}: no refmap on an SRG jar")

        # Java target.
        want = java_major(band)
        majors = set()
        for n in names:
            if n.endswith(".class") and n.startswith("com/slashrails/"):
                head = z.read(n)[:8]
                majors.add(int.from_bytes(head[6:8], "big"))
        if not majors:
            errors.append("no SlashRails classes")
        elif max(majors) != want:
            errors.append(f"class files target {sorted(majors)}, want {want}")

        # Nested jars.
        nested = sorted(n for n in names if n.startswith("META-INF/jars/") and n.endswith(".jar"))
        if (band, loader) in rb.POLYMER_BANDS:
            for part in POLYMER_PARTS:
                if not any(Path(n).name.startswith(part) for n in nested):
                    errors.append(f"doesn't nest {part}*")
        elif nested:
            errors.append(f"nests {nested}, expected nothing")

        # Devtools only in the primary band.
        if (band, loader) != PRIMARY_BAND and any(n.startswith("com/slashrails/client/demo/") for n in names):
            errors.append("contains the devtools demo recorder (primary band only)")

        # Assets.
        recipe_dir = "recipes" if vkey(band) < (1, 21) else "recipe"
        for need in ("assets/slashrails/icon.png", "assets/slashrails/lang/en_us.json",
                     "assets/slashrails/models/item/track_smoother.json",
                     f"data/slashrails/{recipe_dir}/track_smoother.json", "LICENSE_slashrails"):
            if need not in names:
                errors.append(f"missing {need}")
    return errors


def check_build_gradle(errors: list[str]) -> None:
    """release_bands.BAND_GAME_VERSIONS must name exactly the bands build.gradle builds."""
    text = (rb.PROJECT_ROOT / "build.gradle").read_text(encoding="utf-8")
    m = re.search(r"def bands = \[(.*?)\]", text, re.S)
    n = re.search(r"def nestedBands = \[(.*?)\]", text, re.S)
    if not m or not n:
        errors.append("build.gradle: can't find bands / nestedBands")
        return
    built = set()
    for b in re.findall(r'"([^"]+)"', m.group(1)):
        mc, _, loader = b.rpartition("-")
        built.add((mc, loader))
    for mc in re.findall(r'"([^"]+)"', n.group(1)):
        built |= {(mc, "fabric"), (mc, "neoforge")}
    table = set(rb.BAND_GAME_VERSIONS)
    if built != table:
        errors.append(f"build.gradle builds {sorted(built - table)} not in release_bands; "
                      f"release_bands lists {sorted(table - built)} that build.gradle doesn't build")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--dir", default=str(rb.PROJECT_ROOT / "build" / "release"))
    p.add_argument("--version", default=None, help="default: mod_version in gradle.properties")
    args = p.parse_args()
    version = args.version or rb.mod_version()
    release_dir = Path(args.dir)

    errors: list[str] = []
    check_build_gradle(errors)
    for e in errors:
        print(f"FAIL  {e}")

    found = rb.discover_jars(release_dir, version, strict=True)
    stray = [j.name for j in release_dir.glob("slashrails-*.jar") if f"-{version}+" not in j.name]
    if stray:
        print(f"note  {len(stray)} jar(s) of other versions in {release_dir} (ignored)")

    bad = 0
    for (band, loader), jar in sorted(found.items(), key=lambda kv: (kv[0][1], vkey(kv[0][0]))):
        errs = check_jar(jar, version, band, loader)
        status = "PASS" if not errs else "FAIL"
        print(f"{status}  {jar.name}  ({jar.stat().st_size // 1024} KiB)")
        for e in errs:
            print(f"        {e}")
        bad += bool(errs)
    total = len(found)
    print(f"\n{total - bad}/{total} jars pass" + ("" if not errors else f"; {len(errors)} table problem(s)"))
    return 1 if bad or errors else 0


if __name__ == "__main__":
    sys.exit(main())
