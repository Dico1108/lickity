package com.lickity.core.config;

import com.lickity.core.platform.Platform;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * User settings, stored as JSON in the game's config directory.
 *
 * The performance caps and the compat-patch switch default to vanilla behavior. The HUD (FPS and ping)
 * is on by default, and coordinates are off by default. Values of 0 mean "unlimited" for the two
 * performance caps.
 *
 * Shared by the Fabric and NeoForge builds. The loader is reached only through Platform.
 */
public final class LickityConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("lickity-core");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = Platform.configDir().resolve("lickity.json");
    /** Null until the first get() or load(). Volatile so get() can read it without taking the lock. */
    private static volatile LickityConfig instance;
    /**
     * Why saving is blocked, or null when it is allowed. It is set when the file exists but could not be read or
     * moved aside, or when it is a link to a file that does not exist, so the file is not overwritten.
     */
    private static volatile String saveBlockedReason;
    /** A real settings file is a few hundred bytes. A larger file is treated as damaged and is never read into memory. */
    private static final long MAX_FILE_BYTES = 1024L * 1024L;

    // HUD. Coordinates are off by default: the game hides them from players on some servers.
    public boolean hudEnabled = true;
    public boolean hudFps = true;
    public boolean hudPing = true;
    public boolean hudCoords = false;

    // Performance caps (0 = unlimited, the vanilla behavior)
    public int particleLimit = 0;
    public int blockEntityRenderDistance = 0;
    /** Run rain splash particles every N client ticks. 1 = vanilla (every tick). */
    public int rainSplashInterval = 1;

    // Per-mod compat patches (see compat.CompatRegistry)
    public boolean compatPatchesEnabled = true;

    /**
     * Returns the current settings. The first call loads them from disk, so code that runs before client
     * initialization (the compat mixin plugin) sees the saved values, not the defaults.
     */
    public static LickityConfig get() {
        LickityConfig current = instance;
        if (current != null) {
            return current;
        }
        return loadIfMissing();
    }

    /** Reads the file on the first call only. Synchronized so concurrent first calls read it once. */
    private static synchronized LickityConfig loadIfMissing() {
        if (instance == null) {
            instance = readFromDisk();
        }
        return instance;
    }

    /**
     * Loads the settings from disk. Only the first call reads the file, and later calls do nothing, so get()
     * and the client's load() see the same settings. A file that cannot be parsed is moved aside and defaults
     * are used. A file that cannot be read is kept, defaults are used, and saving is blocked for the rest of
     * the session so the file is not overwritten.
     */
    public static synchronized void load() {
        if (instance == null) {
            instance = readFromDisk();
        }
    }

    /** Reads the settings file. Called with the class lock held, once per run. Never returns null. */
    private static LickityConfig readFromDisk() {
        // A link whose target is missing (for example on a drive that is not mounted) is left alone, as a link is elsewhere.
        // Writing defaults would fail at the link on every start, so saving is blocked instead.
        if (Files.isSymbolicLink(FILE) && !Files.exists(FILE)) {
            saveBlockedReason = "the settings file is a link to a file that does not exist, so it was kept as it is";
            LOGGER.warn("The Lickity settings file is a link to a file that does not exist. Using defaults and not saving. "
                    + "Restore the file it points to, then restart the game.");
            return new LickityConfig();
        }
        if (!Files.exists(FILE)) {
            LickityConfig created = new LickityConfig();
            instance = created;
            save();
            return created;
        }

        String text;
        try {
            if (Files.size(FILE) > MAX_FILE_BYTES) {
                return recoverFromCorruptFile("file is larger than " + MAX_FILE_BYTES + " bytes");
            }
            text = Files.readString(FILE, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            return recoverFromCorruptFile("file is not valid UTF-8");
        } catch (IOException e) {
            saveBlockedReason = "the settings file could not be read at startup, so it was kept as it is";
            LOGGER.warn("Could not read the Lickity settings file; using defaults and not overwriting it. Details: {}",
                    e.getMessage());
            return new LickityConfig();
        }

        // Some editors write a UTF-8 byte-order mark that Gson does not skip. Strip it, or the file is
        // treated as corrupt.
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        if (text.isBlank()) {
            return recoverFromCorruptFile("file is empty");
        }

        LickityConfig loaded;
        try {
            loaded = GSON.fromJson(text, LickityConfig.class);
        } catch (RuntimeException e) {
            // Gson reports bad JSON with several unchecked types. get() can run on the render thread, so any of them
            // must be handled here rather than escape.
            return recoverFromCorruptFile(e.getMessage());
        }
        if (loaded == null) {
            return recoverFromCorruptFile("file has no settings object");
        }
        return loaded;
    }

    /** Moves an unparseable file aside and returns defaults. Saving is blocked if the file cannot be moved. */
    private static LickityConfig recoverFromCorruptFile(String details) {
        if (!moveAsideCorrupt()) {
            saveBlockedReason = "the invalid settings file could not be moved aside, so it was kept as it is";
        }
        LOGGER.warn("Lickity settings file was invalid; using defaults. Details: {}", details);
        return new LickityConfig();
    }

    /**
     * Moves the settings file to the first free "lickity.json.corrupt-N" name. Returns false if the file
     * could not be moved. A settings file that is a link is not moved. Moving it would rename the link only, the
     * file it points to would stay corrupt, and a new regular file would take the link's place. The link and its
     * target are left as they are, and saving is blocked.
     */
    private static boolean moveAsideCorrupt() {
        if (Files.isSymbolicLink(FILE)) {
            LOGGER.warn("The Lickity settings file is a link, so it was not moved aside. Fix the file it points to.");
            return false;
        }
        for (int n = 1; n < 1000; n++) {
            Path aside = FILE.resolveSibling(FILE.getFileName() + ".corrupt-" + n);
            // A dangling link also holds its name, so the name is checked without following the link.
            if (!Files.exists(aside, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.move(FILE, aside);
                    LOGGER.warn("Moved the invalid settings file to {}", aside.getFileName());
                    return true;
                } catch (IOException e) {
                    LOGGER.warn("Could not move the invalid settings file aside: {}", e.getMessage());
                    return false;
                }
            }
        }
        LOGGER.warn("Could not move the invalid settings file aside: no free file name was found");
        return false;
    }

    /**
     * Writes the current settings to disk. The data goes to a temp file first and is then moved into place, so a
     * crash of the game cannot leave a half-written settings file under the real name. The data is not flushed to
     * disk, because a flush here would stall the game's tick thread: this runs on the F8 key and when the settings
     * screen closes. After a power cut the file can be empty, and the next start moves such a file aside and uses
     * defaults. Nothing is written while saving is blocked. Failures are logged and otherwise ignored so the game
     * keeps running.
     */
    public static void save() {
        String blocked = saveBlockedReason;
        if (blocked != null) {
            LOGGER.warn("Not saving Lickity settings this session: {}. Resolve that, then restart the game.", blocked);
            return;
        }
        LickityConfig current = instance;
        if (current == null) {
            return;
        }
        Path temp = null;
        try {
            // A symbolic link is followed, so the link stays in place and the file it points to is the one updated.
            Path target = Files.isSymbolicLink(FILE) ? FILE.toRealPath() : FILE;
            Files.createDirectories(target.getParent());
            byte[] bytes = GSON.toJson(current).getBytes(StandardCharsets.UTF_8);
            temp = Files.createTempFile(target.getParent(), "lickity-", ".tmp");
            Files.write(temp, bytes);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOGGER.warn("Could not save Lickity settings: {}", e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best effort: a leftover temp file is harmless. It has a unique name and is never read.
                }
            }
        }
    }
}
