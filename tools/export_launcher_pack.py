"""Export the packwiz pack in pack/ to the launcher's pinned manifest.

The launcher reads launcher/src/main/resources/pack.json at runtime. That file is generated from
pack/pack.toml and pack/mods/*.pw.toml, so the launcher and the packwiz pack can never disagree
about which mods, versions, or hashes to install.

Usage:
    python tools/export_launcher_pack.py          # write pack.json
    python tools/export_launcher_pack.py --check  # exit 1 if pack.json is out of date
"""
import json
import os
import sys
import tomllib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK = os.path.join(ROOT, "pack")
OUT = os.path.join(ROOT, "launcher", "src", "main", "resources", "pack.json")


def load(path):
    with open(path, "rb") as fh:
        return tomllib.load(fh)


def build_manifest():
    pack = load(os.path.join(PACK, "pack.toml"))
    mods = []
    mods_dir = os.path.join(PACK, "mods")
    for name in sorted(os.listdir(mods_dir)):
        if not name.endswith(".pw.toml"):
            continue
        mod = load(os.path.join(mods_dir, name))
        dl = mod["download"]
        if dl.get("hash-format") != "sha512":
            raise SystemExit(f"{name}: launcher requires sha512 download hashes")
        option = mod.get("option", {})
        optional = bool(option.get("optional", False))
        mods.append({
            "id": name[: -len(".pw.toml")],
            "name": mod["name"],
            "filename": mod["filename"],
            "url": dl["url"],
            "sha512": dl["hash"],
            "side": mod.get("side", "both"),
            "optional": optional,
            # Optional mods are off unless the user turns them on; the default is in default_on.
            "defaultOn": bool(option.get("default", True)) if optional else True,
        })
    return {
        "minecraft": pack["versions"]["minecraft"],
        "fabric": pack["versions"]["fabric"],
        "mods": mods,
    }


def render(manifest):
    return json.dumps(manifest, indent=2) + "\n"


def main():
    text = render(build_manifest())
    if "--check" in sys.argv:
        current = open(OUT, encoding="utf-8").read() if os.path.isfile(OUT) else ""
        if current != text:
            print("pack.json is out of date; run: python tools/export_launcher_pack.py")
            return 1
        print("pack.json is up to date")
        return 0
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    print(f"wrote {os.path.relpath(OUT, ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
