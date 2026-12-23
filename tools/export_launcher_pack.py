"""Export the packwiz packs to the launcher's pinned manifests, one per mod loader.

  pack/           -> launcher/src/main/resources/pack.json           (Fabric)
  pack-neoforge/  -> launcher/src/main/resources/pack-neoforge.json  (NeoForge)

The launcher reads those files at runtime. They are generated from each pack's pack.toml and
mods/*.pw.toml, so the launcher and the packwiz packs can never disagree about which mods,
versions, or hashes to install.

Usage:
    python tools/export_launcher_pack.py          # write the manifests
    python tools/export_launcher_pack.py --check  # exit 1 if one is out of date
"""
import json
import os
import sys
import tomllib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RESOURCES = os.path.join(ROOT, "launcher", "src", "main", "resources")

# (mod loader, as packwiz names it; pack folder; launcher manifest)
PACKS = [
    ("fabric", os.path.join(ROOT, "pack"), os.path.join(RESOURCES, "pack.json")),
    ("neoforge", os.path.join(ROOT, "pack-neoforge"), os.path.join(RESOURCES, "pack-neoforge.json")),
]


def load(path):
    with open(path, "rb") as fh:
        return tomllib.load(fh)


def build_manifest(loader, folder):
    pack = load(os.path.join(folder, "pack.toml"))
    mods = []
    mods_dir = os.path.join(folder, "mods")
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
        "loader": loader,
        "loaderVersion": pack["versions"][loader],
        "mods": mods,
    }


def render(manifest):
    return json.dumps(manifest, indent=2) + "\n"


def main():
    status = 0
    for loader, folder, out in PACKS:
        text = render(build_manifest(loader, folder))
        name = os.path.basename(out)
        if "--check" in sys.argv:
            current = open(out, encoding="utf-8").read() if os.path.isfile(out) else ""
            if current != text:
                print(f"{name} is out of date; run: python tools/export_launcher_pack.py")
                status = 1
            else:
                print(f"{name} is up to date")
            continue
        os.makedirs(os.path.dirname(out), exist_ok=True)
        with open(out, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(text)
        print(f"wrote {os.path.relpath(out, ROOT)}")
    return status


if __name__ == "__main__":
    sys.exit(main())
