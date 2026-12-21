package com.lickity.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * User settings, stored as JSON in the game's config directory.
 *
 * Values of 0 mean "unlimited" for the two performance caps.
 */
public final class LickityConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("lickity.json");
    private static LickityConfig instance = new LickityConfig();

    // HUD
    public boolean hudEnabled = true;
    public boolean hudFps = true;
    public boolean hudPing = true;
    public boolean hudCoords = true;

    // Performance caps (0 = unlimited)
    public int particleLimit = 4000;
    public int blockEntityRenderDistance = 96;
    /** Run rain splash particles every N client ticks. 1 = vanilla (every tick). */
    public int rainSplashInterval = 1;

    // Per-mod compat patches (see compat.CompatRegistry)
    public boolean compatPatchesEnabled = true;

    public static LickityConfig get() {
        return instance;
    }

    /** Loads from disk. Falls back to defaults if the file is missing or invalid. */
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
        }
    }

    /** Writes the current settings to disk. Failures are ignored so the game keeps running. */
    public static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer writer = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
                GSON.toJson(instance, writer);
            }
        } catch (IOException ignored) {
            // Settings are optional; a failed save must not crash the client.
        }
    }
}
