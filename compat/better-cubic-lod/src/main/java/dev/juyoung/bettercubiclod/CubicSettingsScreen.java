package dev.juyoung.bettercubiclod;

import dev.fallingcloud.bettercubicchunks.client.VerticalDistanceOption;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;

final class CubicSettingsScreen extends Screen {
    private static final String KEY = "bettercubiclod.configuration.";
    private final Screen parent;
    private boolean enabled = CubicConfig.defaultCubic();
    private boolean bridge = CubicConfig.voxyBridgeEnabled();
    private int distance = VerticalDistanceOption.get();

    CubicSettingsScreen(Screen parent) {
        super(Component.translatable(KEY + "title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = width / 2 - 145;
        int y = height / 2 - 51;
        var cubic = addRenderableWidget(CycleButton.onOffBuilder(enabled).create(x, y, 290, 20,
                Component.translatable(KEY + "defaultCubic"), (button, value) -> enabled = value));
        cubic.setTooltip(Tooltip.create(Component.translatable(KEY + "defaultCubic.tooltip")));
        cubic.active = ModList.get().isLoaded("terrain_diffusion_mc");

        var slider = addRenderableWidget(new VerticalSlider(x, y + 25));
        slider.setTooltip(Tooltip.create(Component.translatable(KEY + "vertical.tooltip")));

        var voxy = addRenderableWidget(CycleButton.onOffBuilder(bridge).create(x, y + 50, 290, 20,
                Component.translatable(KEY + "voxyBridge"), (button, value) -> bridge = value));
        voxy.setTooltip(Tooltip.create(Component.translatable(KEY + "voxyBridge.tooltip")));
        voxy.active = ModList.get().isLoaded("voxy");

        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
                .bounds(x + 45, y + 103, 200, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 75, 0xFFFFFF);
        graphics.drawCenteredString(font, Component.translatable(KEY + "horizontal"),
                width / 2, height / 2 + 30, 0xCCCCCC);
    }

    @Override
    public void onClose() {
        CubicConfig.save(enabled, bridge);
        // BCC persists the value and sends its settings packet. Avoid a packet on every drag step.
        if (distance != VerticalDistanceOption.get()) VerticalDistanceOption.set(distance);
        minecraft.setScreen(parent);
    }

    private final class VerticalSlider extends AbstractSliderButton {
        private static final int MIN = VerticalDistanceOption.MIN;
        private static final int SPAN = VerticalDistanceOption.MAX - MIN;

        VerticalSlider(int x, int y) {
            super(x, y, 290, 20, Component.empty(), (double) (distance - MIN) / SPAN);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable(KEY + "vertical", distance * 16, distance));
        }

        @Override
        protected void applyValue() {
            distance = MIN + (int) Math.round(value * SPAN);
        }
    }
}
