package com.lickity.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * User settings, stored as JSON in the game's config directory.
 *
 * Defaults match vanilla, as docs/PROFILING.md requires: nothing changes until the user opts in.
 * Values of 0 mean "unlimited" for the two performance caps.
 */
public final class LickityConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("lickity-core");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("lickity.json");
    private static LickityConfig instance = new LickityConfig();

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

    public static LickityConfig get() {
        return instance;
    }

    /**
     * Loads from disk. Falls back to defaults if the file is missing or invalid. An invalid file is
     * moved aside, never overwritten, so the user can recover their settings by hand.
     */
    public static void load() {
        if (!Files.exists(FILE)) {
            save();
            return;
        }
        try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
            LickityConfig loaded = GSON.fromJson(reader, LickityConfig.class);
            if (loaded != null) {
                instance = loaded;
            }
        } catch (IOException | RuntimeException e) {
            instance = new LickityConfig();
            moveAsideCorrupt();
            LOGGER.warn("Lickity settings file was invalid; using defaults. Details: {}", e.getMessage());
        }
    }

    private static void moveAsideCorrupt() {
        for (int n = 1; n < 1000; n++) {
            Path aside = FILE.resolveSibling(FILE.getFileName() + ".corrupt-" + n);
            if (!Files.exists(aside)) {
                try {
                    Files.move(FILE, aside);
                    LOGGER.warn("Moved the invalid settings file to {}", aside.getFileName());
                } catch (IOException e) {
                    LOGGER.warn("Could not move the invalid settings file aside: {}", e.getMessage());
                }
                return;
            }
        }
    }

    /**
     * Writes the current settings to disk. The file is written to a temp name first and then moved
     * into place, so a crash mid-write cannot leave an empty or half-written settings file.
     * Failures are logged and otherwise ignored so the game keeps running.
     */
    public static void save() {
        Path temp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(instance, writer);
            }
            Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOGGER.warn("Could not save Lickity settings: {}", e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // Best effort: a leftover temp file is harmless and replaced on the next save.
            }
        }
    }
}
