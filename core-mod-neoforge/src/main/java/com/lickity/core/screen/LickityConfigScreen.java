package com.lickity.core.screen;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Settings screen built from vanilla widgets, so Lickity needs no config library. */
public final class LickityConfigScreen extends Screen {
    private static final int[] PARTICLE_LIMITS = {0, 1000, 2000, 4000, 8000};
    private static final int[] BE_DISTANCES = {0, 48, 64, 96, 128};
    private static final int[] RAIN_INTERVALS = {1, 2, 4, 8};

    private final Screen parent;

    public LickityConfigScreen(Screen parent) {
        super(Component.literal("Lickity Core"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        LickityConfig config = LickityConfig.get();
        int x = width / 2 - 100;
        int y = height / 4;
        int w = 200;
        int h = 20;
        int gap = 24;

        addRenderableWidget(toggle(x, y, "HUD", () -> config.hudEnabled, v -> config.hudEnabled = v));
        addRenderableWidget(toggle(x, y + gap, "HUD: FPS", () -> config.hudFps, v -> config.hudFps = v));
        addRenderableWidget(toggle(x, y + gap * 2, "HUD: Ping", () -> config.hudPing, v -> config.hudPing = v));
        addRenderableWidget(toggle(x, y + gap * 3, "HUD: Coordinates", () -> config.hudCoords, v -> config.hudCoords = v));

        addRenderableWidget(Button.builder(
                        cycleLabel("Particle limit", config.particleLimit),
                        button -> {
                            config.particleLimit = next(PARTICLE_LIMITS, config.particleLimit);
                            button.setMessage(cycleLabel("Particle limit", config.particleLimit));
                        })
                .bounds(x, y + gap * 4, w, h)
                .build());

        addRenderableWidget(Button.builder(
                        cycleLabel("Block-entity distance", config.blockEntityRenderDistance),
                        button -> {
                            config.blockEntityRenderDistance = next(BE_DISTANCES, config.blockEntityRenderDistance);
                            button.setMessage(cycleLabel("Block-entity distance", config.blockEntityRenderDistance));
                        })
                .bounds(x, y + gap * 5, w, h)
                .build());

        addRenderableWidget(Button.builder(
                        Component.literal("Rain splash interval: " + config.rainSplashInterval),
                        button -> {
                            config.rainSplashInterval = next(RAIN_INTERVALS, config.rainSplashInterval);
                            button.setMessage(Component.literal("Rain splash interval: " + config.rainSplashInterval));
                        })
                .bounds(x, y + gap * 6, w, h)
                .build());

        addRenderableWidget(toggle(x, y + gap * 7, "Compat patches", () -> config.compatPatchesEnabled,
                v -> config.compatPatchesEnabled = v));

        addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose())
                .bounds(x, y + gap * 8 + 8, w, h)
                .build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.render(graphics, mouseX, mouseY, delta);
        graphics.drawCenteredString(font, title, width / 2, 20, 0xFFFFFFFF);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    // Minecraft.setScreen calls removed() on the screen it replaces, so this saves when the screen is left
    // with Done or Escape. Closing the game window also saves: when the game exits, Minecraft.destroy() calls
    // removed() on the screen that is still open. save() writes nothing while saving is blocked (LickityConfig logs
    // why), and a failed write is logged, so in those cases the changes are not kept. A forced end of the process
    // skips removed(), so the changes made on this screen are lost too.
    @Override
    public void removed() {
        LickityConfig.save();
    }

    private Button toggle(int x, int y, String label, java.util.function.BooleanSupplier getter,
                                java.util.function.Consumer<Boolean> setter) {
        return Button.builder(onOff(label, getter.getAsBoolean()), button -> {
                    boolean value = !getter.getAsBoolean();
                    setter.accept(value);
                    button.setMessage(onOff(label, value));
                })
                .bounds(x, y, 200, 20)
                .build();
    }

    private static Component onOff(String label, boolean value) {
        return Component.literal(label + ": " + (value ? "On" : "Off"));
    }

    private static Component cycleLabel(String label, int value) {
        return Component.literal(label + ": " + (value == 0 ? "Unlimited" : Integer.toString(value)));
    }

    /** Returns the option after {@code current}, wrapping around. Unknown values reset to the first option. */
    private static int next(int[] options, int current) {
        for (int i = 0; i < options.length; i++) {
            if (options[i] == current) {
                return options[(i + 1) % options.length];
            }
        }
        return options[0];
    }
}
