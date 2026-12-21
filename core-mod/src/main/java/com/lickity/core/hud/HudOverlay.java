package com.lickity.core.hud;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/** Draws the FPS / ping / coordinates overlay in the top-left corner. */
public final class HudOverlay {
    private static final int X = 4;
    private static final int TOP = 4;
    private static final int LINE_HEIGHT = 10;
    private static final int COLOR = 0xFFFFFFFF;

    private HudOverlay() {
    }

    public static void render(DrawContext context, RenderTickCounter tickCounter) {
        LickityConfig config = LickityConfig.get();
        if (!config.hudEnabled) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden) {
            return;
        }

        List<String> lines = new ArrayList<>();
        if (config.hudFps) {
            lines.add(client.getCurrentFps() + " FPS");
        }
        if (config.hudPing) {
            ClientPlayNetworkHandler handler = client.getNetworkHandler();
            if (handler != null) {
                PlayerListEntry entry = handler.getPlayerListEntry(client.player.getUuid());
                if (entry != null) {
                    lines.add(entry.getLatency() + " ms");
                }
            }
        }
        // The client's own reduced-debug check: true when the server asks for reduced debug info or the local
        // Reduced Debug Info option is on. Servers use that request to hide coordinates from players.
        if (config.hudCoords && !client.hasReducedDebugInfo()) {
            BlockPos pos = client.player.getBlockPos();
            lines.add("XYZ " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
        }

        int y = TOP;
        for (String line : lines) {
            context.drawTextWithShadow(client.textRenderer, line, X, y, COLOR);
            y += LINE_HEIGHT;
        }
    }
}
