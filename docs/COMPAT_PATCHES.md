# Compat patches

A compat patch is a performance mixin that applies only when a specific mod is installed at a
specific version. This page describes how the framework works and how to add a patch.

## How a patch is gated

A patch is a mixin under `com.lickity.core.compat.<modid>`. It applies only when all of these
hold:

1. Compat patches are enabled in the config (`compatPatchesEnabled`, on by default).
2. A mod with ID `<modid>` is loaded.
3. That mod's version matches the patch's version range.

The gate lives in [`CompatRegistry`](../core-mod/src/shared/java/com/lickity/core/compat/CompatRegistry.java).
`LickityMixinPlugin` consults it for every mixin under `com.lickity.core.compat`.

Two rules follow from this:

- **Unregistered compat mixins never load.** Each one needs an entry in `CompatRegistry.PATCHES`.
- **Bad version ranges disable the patch.** They never crash the client. A warning is logged.

## Version ranges

A gate has a lowest version, which is included, and an upper limit, which is not. For example,
`Gate("minecraft", "1.21", "1.22")` covers 1.21 and 1.21.1 but not 1.22. Each loader compares the
versions with its own rules, through the `Platform` class of its build.

Set the range to the versions you have actually tested. Don't use an open-ended range for a
patch that touches internal code.

## Adding a patch

1. **Profile first.** Follow [PROFILING.md](PROFILING.md) and confirm the hot spot.
2. **Write the mixin** in `core-mod/src/main/java/com/lickity/core/compat/<modid>/` (Fabric, Yarn
   names), and with the same class name in `core-mod-neoforge/src/main/java/` at the same path
   (NeoForge, Mojang names). The two builds share the list of mixins, so a class that is missing
   from one of them stops that loader's game from starting. Use
   `compat/minecraft/RainSplashThrottleMixin.java` as the template. It is gated on the vanilla
   `minecraft` mod, which is always present.
3. **Verify the target.** Check the target class, method, and descriptor against the mod's
   source or the mapped jar. Mixins fail at runtime, not at build.
4. **Register the mixin** in `core-mod/src/main/resources/lickity-compat.mixins.json` under
   `"client"`, using the path relative to `com.lickity.core.compat` (for example
   `"minecraft.RainSplashThrottleMixin"`). Don't list it in `lickity-core.mixins.json`: that file
   is for mixins that always apply. The plugin decides whether a listed compat mixin applies, so
   listing it doesn't force it on.
5. **Add a `CompatRegistry` entry** with the mod ID and version range.
6. **Build** with `./gradlew build` in both `core-mod/` and `core-mod-neoforge/`.
7. **Test** with the mod installed and at a version inside the range. Test again with the mod
   absent, and with a version outside the range. In both cases the patch should not load.

## Patch checklist

- [ ] The patch is a performance change only. It doesn't change gameplay, hit detection,
      inventory, or information the player can't see normally.
- [ ] The default setting matches vanilla behavior.
- [ ] The target was checked against the mod's actual code for the version range.
- [ ] The mod's license is recorded in `THIRD_PARTY.md`, if the patch copies code from it.
      Don't copy code from mods without checking their license first.
- [ ] Before and after spark reports show the gain.
