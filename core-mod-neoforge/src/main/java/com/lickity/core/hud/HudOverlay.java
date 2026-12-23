package com.lickity.core.hud;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.BlockPos;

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

    public static void render(GuiGraphics graphics) {
        LickityConfig config = LickityConfig.get();
        if (!config.hudEnabled) {
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.options.hideGui) {
            return;
        }

        List<String> lines = new ArrayList<>();
        if (config.hudFps) {
            lines.add(client.getFps() + " FPS");
        }
        if (config.hudPing) {
            ClientPacketListener connection = client.getConnection();
            if (connection != null) {
                PlayerInfo info = connection.getPlayerInfo(client.player.getUUID());
                if (info != null) {
                    lines.add(info.getLatency() + " ms");
                }
            }
        }
        // The client's own reduced-debug check: true when the server asks for reduced debug info or the local
        // Reduced Debug Info option is on. Servers use that request to hide coordinates from players.
        if (config.hudCoords && !client.showOnlyReducedInfo()) {
            BlockPos pos = client.player.blockPosition();
            lines.add("XYZ " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
        }

        int y = TOP;
        for (String line : lines) {
            graphics.drawString(client.font, line, X, y, COLOR);
            y += LINE_HEIGHT;
        }
    }
}
