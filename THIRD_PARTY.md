# Third-party software

Lickity does **not** bundle any third-party mod jars, Minecraft assets, or Mojang code.
Every mod listed in `pack/mods/` (Fabric) and `pack-neoforge/mods/` (NeoForge) is referenced by its Modrinth project ID, version ID,
and SHA-512 hash. Packwiz, or the Lickity launcher, downloads the file on the user's machine at
install time and verifies the hash.

Licenses below are as reported by Modrinth for each project. Re-check each project page
before a release.

## Included in pack

| Mod | Modrinth | Version (1.21.1, Fabric and NeoForge) | License | Side |
|-----|----------|---------------------------------------|---------|------|
| Lithium | https://modrinth.com/mod/lithium | 0.15.4 | LGPL-3.0-only | both |
| FerriteCore | https://modrinth.com/mod/ferrite-core | 7.0.3 | MIT | both |
| ModernFix | https://modrinth.com/mod/modernfix | 5.25.1 | LGPL-3.0-only | both |
| ImmediatelyFast | https://modrinth.com/mod/immediatelyfast | 1.6.15 | LGPL-3.0-or-later | client |
| spark | https://modrinth.com/mod/spark | 1.10.109 (Fabric), 1.10.124 (NeoForge) | GPL-3.0-only | both |
| Fabric API | https://modrinth.com/mod/fabric-api | 0.116.19 (Fabric only) | Apache-2.0 | both |

Fabric API is required by Entity Culling and by `core-mod`, so it is always installed with Fabric.
The NeoForge pack does not need it. Every other mod has a build for both loaders, from the same project and under
the same license.

## Included as optional, off by default (non-OSI license)

| Mod | Modrinth | Version (1.21.1, Fabric and NeoForge) | License | Side |
|-----|----------|---------------------------------------|---------|------|
| Sodium | https://modrinth.com/mod/sodium | 0.8.15 | LicenseRef-Polyform-Shield-1.0.0 | client |

**License:** PolyForm Shield License 1.0.0. Full text: https://polyformproject.org/licenses/shield/1.0.0
(also in Sodium's repository: https://github.com/CaffeineMC/sodium-fabric/blob/dev/LICENSE.md).
This is a source-available license, not an open-source license. Its key terms:

- **Noncompete:** Sodium may be used for any purpose except providing a product that competes
  with Sodium or with a product its licensor (CaffeineMC) or affiliates provide.
  Products that compete include free products, and any product marketed as a practical
  substitute for Sodium.
- **Distribution:** copies may be distributed only under these same terms, with the
  license text or its URL attached.
- **Not GPL-compatible:** Sodium can't be relicensed under GPL-3.0 and is not covered by
  this project's license.

**How Lickity handles it:**
- Sodium is **optional and off by default** (`sodium.pw.toml` in both packs, `[option] default = false`).
  The default pack contains no Sodium code and no PolyForm Shield obligations.
- Lickity does **not** bundle Sodium. It only references the Modrinth file by hash, and does not
  copy it into this repository or into any release.
- Lickity does **not** market itself as a Sodium substitute or replacement, and must not.
  Its docs describe it as a performance pack that can optionally include Sodium.
- Open risk: the noncompete clause is interpreted by the licensor. I have not had a lawyer
  review this. Get a legal opinion before a public release that promotes Sodium as part
  of Lickity.

## Included as optional, off by default (use-restricted license)

| Mod | Modrinth | Version (1.21.1, Fabric and NeoForge) | License | Side |
|-----|----------|---------------------------------------|---------|------|
| Entity Culling | https://modrinth.com/mod/entityculling | 1.12.3 | LicenseRef-tr7zw-Protective-License | client |

**License:** tr7zw Protective License (copyright tr7zw, 2021). Full text:
https://github.com/tr7zw/EntityCulling/blob/master/LICENSE-EntityCulling. Its key terms:

- Use, modify, and compile are permitted, **but the software may not be used to get
  a) a commercial advantage, or b) monetary compensation.**
- It is not an open-source license. The use restriction is more restrictive than GPL-3.0, so
  Lickity's GPL-3.0 cannot cover it.

**How Lickity handles it:**
- Entity Culling is **optional and off by default** (`entityculling.pw.toml` in both packs,
  `[option] default = false`).
- Lickity does **not** bundle it. It references the Modrinth file by hash.
- Lickity is free, accepts no money, and runs no paid service. Under that reading it stays
  within the license. The term "commercial advantage" is undefined, so any future sponsorship,
  paid tier, or commercial use would need a new review first.

## Excluded

None of the candidate mods are currently excluded.

## Launcher dependencies

The launcher uses these libraries. Gradle downloads them at build time, and they are not copied
into this repository. The installers built from this repository (MSI, DMG, DEB) do include them,
together with a Java runtime that Compose for Desktop packages. The runtime carries its own legal
notices. Most of the library jars do not contain their license texts, so the installers do not yet
carry every license text these libraries require. Adding them is open work.

| Library | License |
|---------|---------|
| Kotlin (kotlin-stdlib, Gradle plugin) | Apache-2.0 |
| Compose Multiplatform (desktop, material3) | Apache-2.0 |
| Skiko (Skia bindings used by Compose for Desktop) | Apache-2.0 |
| Skia (rendering library inside Skiko) | BSD-3-Clause |
| kotlinx-serialization-json | Apache-2.0 |
| kotlinx-coroutines-core | Apache-2.0 |
| Gradle wrapper (`gradle-wrapper.jar`) | Apache-2.0 |
| Java runtime packaged into the installers (Temurin 21 modules) | GPL-2.0 with Classpath Exception |

## Runtime downloads (fetched by the launcher, never committed)

| Software | Source | License |
|----------|--------|---------|
| Temurin JDK 21 | Adoptium API. The archive is checked against the SHA-256 that the same API publishes. That catches corruption but not a compromised API. | GPL-2.0 with Classpath Exception |
| Minecraft client, libraries, assets | Mojang. Each file is checked against the SHA-1 in Mojang's version metadata. | Mojang EULA; not redistributed by Lickity |
| Fabric Loader 0.20.1 and its libraries | Fabric meta and Maven. Each file is checked against the hash in the Fabric profile, or against a pinned SHA-256 where the profile has none. | Apache-2.0 |
| NeoForge 21.1.268, its libraries, and its install tools (only when NeoForge is chosen) | NeoForge and Mojang Maven. The installer is checked against a pinned SHA-256, and each library and tool against the SHA-1 inside it. See [docs/NEOFORGE.md](docs/NEOFORGE.md). | NeoForge: LGPL-2.1. The libraries and tools keep their own licenses. |

NeoForge patches Minecraft on the player's own computer, from the client that Mojang serves. The patched files stay
there, and Lickity never uploads or shares them.

Minecraft itself is Mojang's property. Lickity never ships it, and users need their own
Minecraft Java Edition license.

## Lickity's own code

Lickity's own code is licensed under GPL-3.0 (see `LICENSE`).
