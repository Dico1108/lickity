# CurseForge modpacks

The launcher can import modpacks from CurseForge, on the **Add a modpack** page. Lickity includes and suggests none: you choose
the pack. Each imported pack has its own game folder, so its mods, worlds, and options stay apart from Lickity's own packs.
Lickity's performance mods are not added to it.

## What works

- Minecraft 1.21.1 packs for NeoForge 21.1.268 or an earlier 21.1 version, and for Fabric Loader 0.20.1 or earlier. The
  launcher runs them on the version it installs. It refuses a pack that needs a newer loader, another Minecraft version, or
  Forge.
- All the Mods 10 (ATM10) 8.8 asks for NeoForge 21.1.268, so its version is accepted. The full pack has not been tested in
  Lickity yet.

## Two ways to import

CurseForge requires an API key for its downloads, and its terms do not allow a key to be shared. Lickity therefore ships
without one.

### From the CurseForge app (no key)

1. Install the pack in the CurseForge app, and wait until it finishes.
2. In Lickity, open **Add a modpack** and choose **Choose minecraftinstance.json**. The file is in the pack's folder, usually
   `curseforge\minecraft\Instances\<pack>` in your user folder.

Lickity copies the pack. It does not change the CurseForge app's folder. Worlds, screenshots, logs, and links are not copied. To
bring a world along, copy its folder from `saves` yourself.

This also covers mods whose authors allow downloads only through CurseForge itself.

### From a modpack zip (your own key)

1. Get an API key at [console.curseforge.com](https://console.curseforge.com/), and save it on the same page. On Windows
   it is encrypted for your account. On macOS and Linux it is kept only until you close Lickity. You can also set
   `LICKITY_CURSEFORGE_API_KEY`.
2. Download the pack's zip from CurseForge (the client pack, not the server pack), and choose it in Lickity.

Some authors do not let other launchers download their mods. Lickity lists those files with a link to each page. Download
them in your browser, then choose **Continue**. Lickity finds them in your Downloads folder by their SHA-1.

If the import stops, for example because the connection dropped, import the same zip again. It continues with the files it
already has.

## Updating a pack

Import the newer version the same way. The pack is recognized by its name. Back up your worlds first, because the mods of a
new version can change them.

- The new version's mods replace the old ones. Optional mods stay on or off as you left them.
- Your worlds, options, server list, screenshots, schematics, and the maps and waypoints of common map mods are kept.
- A configuration file that you changed is kept, unless the new version changes it too. Then the new one is used, and your
  copy goes to `.lickity-replaced` in the pack's folder.
- Mods that you added yourself are kept, and the launcher names them in the pack's log after the import. If Minecraft does not
  start after an update, turn them off in the pack's list of mods.

## Memory

Large packs such as ATM10 can need more memory than Lickity's default of 6 GB. Change it in Settings. The launcher tells you
after an import if the pack asks for more than Settings allows.

## What is checked

| Input | Checked against |
|-------|-----------------|
| Mods downloaded for a zip | SHA-1 from CurseForge's API |
| Mods that you downloaded by hand | The same SHA-1 |
| Mods copied from the CurseForge app | The SHA-1 the app recorded, unless the app says that you changed the mod |
| Files that the pack brings itself (configuration, scripts, and sometimes jars) | Nothing: CurseForge gives no hashes for them. Their paths are checked, so they cannot be written outside the pack's folder. |

A modpack runs code on your computer, like any mod. Import only packs you trust.
