package com.github.xandergos.terraindiffusionmc.client.horizon;

import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** No hard reference to the optional renderer. Other versions may change the depth contract. */
public final class HorizonMixinPlugin implements IMixinConfigPlugin {
    static final String VERSION = "0.2.12-alpha";

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return Boolean.parseBoolean(System.getProperty("td.realism.horizon", "true"))
                && Boolean.parseBoolean(System.getProperty("td.realism.horizon.voxy", "true"))
                && FMLLoader.getLoadingModList() != null
                && FMLLoader.getLoadingModList().getMods().stream().anyMatch(m ->
                "voxy".equals(m.getModId()) && VERSION.equals(m.getVersion().toString()));
    }

    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) { }
    @Override public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) { }
}
