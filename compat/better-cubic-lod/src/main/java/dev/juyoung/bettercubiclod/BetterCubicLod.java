package dev.juyoung.bettercubiclod;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

@Mod(value = "bettercubiclod", dist = Dist.CLIENT)
public final class BetterCubicLod {
    public BetterCubicLod(ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, CubicConfig.SPEC);
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new CubicSettingsScreen(parent));
    }
}
