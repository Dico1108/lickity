package com.lickity.core;

import com.lickity.core.config.LickityConfig;
import com.lickity.core.hud.HudOverlay;
import com.lickity.core.screen.LickityConfigScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/** Client entrypoint: keybinds, config load, HUD, and the Config button in the mods list. */
@Mod(value = LickityClient.MOD_ID, dist = Dist.CLIENT)
public final class LickityClient {
    /** The Fabric build uses "lickity-core", but NeoForge mod IDs cannot contain a hyphen. */
    public static final String MOD_ID = "lickity_core";
    private static final String CATEGORY = "key.categories.lickity";

    private final KeyMapping toggleHudKey =
            new KeyMapping("key.lickity.toggle_hud", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, CATEGORY);
    private final KeyMapping openConfigKey =
            new KeyMapping("key.lickity.open_config", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY);

    public LickityClient(IEventBus modBus, ModContainer container) {
        LickityConfig.load();

        modBus.addListener(this::registerKeys);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        // Fires after all HUD layers, also while F1 hides the HUD, so HudOverlay checks that itself.
        NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Post event) -> HudOverlay.render(event.getGuiGraphics()));

        container.registerExtensionPoint(IConfigScreenFactory.class,
                (mod, parent) -> new LickityConfigScreen(parent));
    }

    private void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(toggleHudKey);
        event.register(openConfigKey);
    }

    private void onClientTick(ClientTickEvent.Post event) {
        while (toggleHudKey.consumeClick()) {
            LickityConfig config = LickityConfig.get();
            config.hudEnabled = !config.hudEnabled;
            LickityConfig.save();
        }
        Minecraft client = Minecraft.getInstance();
        while (openConfigKey.consumeClick()) {
            client.setScreen(new LickityConfigScreen(client.screen));
        }
    }
}
