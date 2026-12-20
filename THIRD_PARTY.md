# Third-party software

Lickity does **not** bundle any third-party mod jars, Minecraft assets, or Mojang code.
Every mod listed in `pack/mods/` is referenced by its Modrinth project ID, version ID,
and SHA-512 hash. Packwiz downloads the file on the user's machine at install time and
verifies the hash.

Licenses below are as reported by Modrinth for each project. Re-check each project page
before a release.

## Included in pack

| Mod | Modrinth | Version (1.21.1, Fabric) | License | Side |
|-----|----------|--------------------------|---------|------|
| Lithium | https://modrinth.com/mod/lithium | 0.15.4 | LGPL-3.0-only | both |
| FerriteCore | https://modrinth.com/mod/ferrite-core | 7.0.3 | MIT | both |
| ModernFix | https://modrinth.com/mod/modernfix | 5.25.1 | LGPL-3.0-only | both |
| ImmediatelyFast | https://modrinth.com/mod/immediatelyfast | 1.6.15 | LGPL-3.0-or-later | client |
| spark | https://modrinth.com/mod/spark | 1.10.109 | GPL-3.0-only | both |

## Flagged, not included (license review needed)

These projects were checked and are **not** in the pack. Lickity will not add them until
their license has been reviewed.

| Mod | Modrinth | License reported | Reason |
|-----|----------|------------------|--------|
| Sodium | https://modrinth.com/mod/sodium | LicenseRef-Polyform-Shield-1.0.0 | Source-available license with competing-use restrictions. Not an OSI open-source license. Needs review before it can be referenced. |
| Entity Culling | https://modrinth.com/mod/entityculling | LicenseRef-tr7zw-Protective-License | Custom license that the maintainer has not been verified to allow redistribution or referencing. Needs review. |

Sodium is the largest rendering-performance mod on Fabric, so this decision affects Phase 1
significantly. See the README and the project notes before deciding.

## Lickity's own code

Lickity's own code is licensed under GPL-3.0 (see `LICENSE`).
