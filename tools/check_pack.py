"""Offline validation for the packwiz metadata in pack/ and pack-neoforge/.

Checks that:
  * every TOML file parses,
  * index.toml's sha256 matches the hash recorded in pack.toml,
  * every file listed in index.toml exists and matches its recorded sha256,
  * every mod file is listed in index.toml,
  * every mod has a sha512 download hash and a Modrinth mod-id/version,
  * every mod has a license entry in THIRD_PARTY.md,
  * both packs offer the same mods, apart from each loader's own API mod,
  * the launcher's manifests match the packs.

Exits non-zero on the first category of failure so CI goes red.
"""
import hashlib
import os
import sys
import tomllib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Mods that exist for one loader only.
LOADER_ONLY = {"fabric-api.pw.toml"}


def load(path):
    with open(path, "rb") as fh:
        return tomllib.load(fh)


def sha(path, algo):
    h = hashlib.new(algo)
    with open(path, "rb") as fh:
        h.update(fh.read())
    return h.hexdigest()


def check_folder(folder, errors):
    """Checks one packwiz pack, and returns the names of its mod files."""
    label = os.path.basename(folder)
    pack = load(os.path.join(folder, "pack.toml"))
    index_path = os.path.join(folder, pack["index"]["file"])
    index = load(index_path)

    if sha(index_path, pack["index"]["hash-format"]) != pack["index"]["hash"]:
        errors.append(f"{label}: pack.toml index hash does not match index.toml")

    listed = set()
    for entry in index.get("files", []):
        rel = entry["file"]
        listed.add(rel)
        full = os.path.join(folder, rel)
        if not os.path.isfile(full):
            errors.append(f"{label}: index lists missing file: {rel}")
            continue
        if sha(full, index["hash-format"]) != entry["hash"]:
            errors.append(f"{label}: hash mismatch in index for {rel}")

    mods_dir = os.path.join(folder, "mods")
    mod_files = sorted(f for f in os.listdir(mods_dir) if f.endswith(".pw.toml"))
    third_party_path = os.path.join(ROOT, "THIRD_PARTY.md")
    third_party = open(third_party_path, encoding="utf-8").read() if os.path.isfile(third_party_path) else ""

    for name in mod_files:
        rel = f"mods/{name}"
        where = f"{label}/{rel}"
        if rel not in listed:
            errors.append(f"{where} is not listed in index.toml")
        mod = load(os.path.join(mods_dir, name))
        dl = mod.get("download", {})
        if dl.get("hash-format") != "sha512" or len(dl.get("hash", "")) != 128:
            errors.append(f"{where}: download hash must be sha512")
        if not dl.get("url", "").startswith("https://cdn.modrinth.com/"):
            errors.append(f"{where}: download url must be on cdn.modrinth.com")
        upd = mod.get("update", {}).get("modrinth", {})
        if not upd.get("mod-id") or not upd.get("version"):
            errors.append(f"{where}: missing Modrinth mod-id or version")
        if mod.get("name", "") not in third_party:
            errors.append(f"{where}: '{mod.get('name')}' is not recorded in THIRD_PARTY.md")
    return set(mod_files)


def main():
    errors = []
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import export_launcher_pack  # noqa: E402

    mods_by_loader = {}
    for loader, folder, manifest in export_launcher_pack.PACKS:
        mods_by_loader[loader] = check_folder(folder, errors)
        # The launcher's pinned manifest must match the packwiz pack exactly.
        expected = export_launcher_pack.render(export_launcher_pack.build_manifest(loader, folder))
        actual = open(manifest, encoding="utf-8").read() if os.path.isfile(manifest) else ""
        if actual != expected:
            errors.append(
                f"launcher {os.path.basename(manifest)} is out of date (run: python tools/export_launcher_pack.py)"
            )

    differing = (mods_by_loader["fabric"] ^ mods_by_loader["neoforge"]) - LOADER_ONLY
    for name in sorted(differing):
        errors.append(f"{name} is in only one of the two packs")

    if errors:
        print("pack check FAILED:")
        for e in errors:
            print(f"  - {e}")
        return 1
    counts = ", ".join(f"{loader} {len(mods)} mods" for loader, mods in mods_by_loader.items())
    print(f"pack check OK: {counts}, index hashes verified")
    return 0


if __name__ == "__main__":
    sys.exit(main())
