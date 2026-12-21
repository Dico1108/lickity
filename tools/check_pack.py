"""Offline validation for the packwiz metadata in pack/.

Checks that:
  * every TOML file parses,
  * index.toml's sha256 matches the hash recorded in pack.toml,
  * every file listed in index.toml exists and matches its recorded sha256,
  * every mod file is listed in index.toml,
  * every mod has a sha512 download hash and a Modrinth mod-id/version,
  * every mod has a license entry in THIRD_PARTY.md.

Exits non-zero on the first category of failure so CI goes red.
"""
import hashlib
import os
import sys
import tomllib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK = os.path.join(ROOT, "pack")


def load(path):
    with open(path, "rb") as fh:
        return tomllib.load(fh)


def sha(path, algo):
    h = hashlib.new(algo)
    with open(path, "rb") as fh:
        h.update(fh.read())
    return h.hexdigest()


def main():
    errors = []

    pack = load(os.path.join(PACK, "pack.toml"))
    index_path = os.path.join(PACK, pack["index"]["file"])
    index = load(index_path)

    if sha(index_path, pack["index"]["hash-format"]) != pack["index"]["hash"]:
        errors.append("pack.toml index hash does not match index.toml")

    listed = {}
    for entry in index.get("files", []):
        rel = entry["file"]
        listed[rel] = entry
        full = os.path.join(PACK, rel)
        if not os.path.isfile(full):
            errors.append(f"index lists missing file: {rel}")
            continue
        if sha(full, index["hash-format"]) != entry["hash"]:
            errors.append(f"hash mismatch in index for {rel}")

    mods_dir = os.path.join(PACK, "mods")
    mod_files = sorted(f for f in os.listdir(mods_dir) if f.endswith(".pw.toml"))
    third_party_path = os.path.join(ROOT, "THIRD_PARTY.md")
    third_party = open(third_party_path, encoding="utf-8").read() if os.path.isfile(third_party_path) else ""

    for name in mod_files:
        rel = f"mods/{name}"
        if rel not in listed:
            errors.append(f"{rel} is not listed in index.toml")
        mod = load(os.path.join(mods_dir, name))
        dl = mod.get("download", {})
        if dl.get("hash-format") != "sha512" or len(dl.get("hash", "")) != 128:
            errors.append(f"{rel}: download hash must be sha512")
        if not dl.get("url", "").startswith("https://cdn.modrinth.com/"):
            errors.append(f"{rel}: download url must be on cdn.modrinth.com")
        upd = mod.get("update", {}).get("modrinth", {})
        if not upd.get("mod-id") or not upd.get("version"):
            errors.append(f"{rel}: missing Modrinth mod-id or version")
        if mod.get("name", "") not in third_party:
            errors.append(f"{rel}: '{mod.get('name')}' is not recorded in THIRD_PARTY.md")

    # The launcher's pinned manifest must match the packwiz pack exactly.
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import export_launcher_pack  # noqa: E402

    expected = export_launcher_pack.render(export_launcher_pack.build_manifest())
    launcher_pack = os.path.join(ROOT, "launcher", "src", "main", "resources", "pack.json")
    actual = open(launcher_pack, encoding="utf-8").read() if os.path.isfile(launcher_pack) else ""
    if actual != expected:
        errors.append("launcher pack.json is out of date (run: python tools/export_launcher_pack.py)")

    if errors:
        print("pack check FAILED:")
        for e in errors:
            print(f"  - {e}")
        return 1
    print(f"pack check OK: {len(mod_files)} mods, index hash verified")
    return 0


if __name__ == "__main__":
    sys.exit(main())
