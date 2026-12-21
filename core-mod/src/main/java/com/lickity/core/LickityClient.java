package com.lickity.core;

import com.lickity.core.config.LickityConfig;
import com.lickity.core.hud.HudOverlay;
import com.lickity.core.screen.LickityConfigScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/** Client entrypoint: keybinds, config load, and HUD registration. */
public final class LickityClient implements ClientModInitializer {
    public static final String MOD_ID = "lickity-core";
    private static final String CATEGORY = "key.categories.lickity";

    private static KeyBinding toggleHudKey;
    private static KeyBinding openConfigKey;

    @Override
    public void onInitializeClient() {
        LickityConfig.load();

        toggleHudKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.lickity.toggle_hud", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8, CATEGORY));
        openConfigKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.lickity.open_config", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleHudKey.wasPressed()) {
                LickityConfig config = LickityConfig.get();
                config.hudEnabled = !config.hudEnabled;
                LickityConfig.save();
            }
            while (openConfigKey.wasPressed()) {
                client.setScreen(new LickityConfigScreen(client.currentScreen));
            }
        });

        HudRenderCallback.EVENT.register(HudOverlay::render);
    }

    /** Convenience accessor so other classes don't repeat the lookup. */
    public static MinecraftClient client() {
        return MinecraftClient.getInstance();
    }
}
