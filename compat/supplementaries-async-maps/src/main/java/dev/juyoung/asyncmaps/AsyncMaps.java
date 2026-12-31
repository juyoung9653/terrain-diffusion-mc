package dev.juyoung.asyncmaps;

import com.mojang.logging.LogUtils;
import dev.juyoung.asyncmaps.mixin.LockedOffersAccess;
import dev.juyoung.asyncmaps.mixin.VillagerAccess;
import net.mehvahdjukaar.supplementaries.configs.CommonConfigs;
import net.mehvahdjukaar.supplementaries.integration.CompatHandler;
import net.mehvahdjukaar.supplementaries.integration.QuarkCompat;
import net.mehvahdjukaar.supplementaries.reg.ModTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.ramixin.visibletraders.ServerPlayerDuck;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Mod("supplementaries_async_maps")
public final class AsyncMaps {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String MARK = "supplementaries_async_maps:pending";
    private static AsyncMaps instance;
    private MinecraftServer server;
    private ExecutorService previews;
    private final LinkedHashMap<AbstractVillager, MerchantOffer> queue = new LinkedHashMap<>();
    private DestinationSearch search;

    public interface Result {
        void asyncMaps$complete(ItemStack map);
    }

    public AsyncMaps() {
        instance = this;
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::start);
        bus.addListener(this::tick);
        bus.addListener(this::join);
        bus.addListener(this::leave);
        bus.addListener(this::stop);
    }

    private void start(ServerAboutToStartEvent event) {
        server = event.getServer();
        previews = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Adventure map preview").factory());
    }

    private void stop(ServerStoppingEvent event) {
        if (event.getServer() != server) return;
        server = null;
        cancelSearch();
        queue.clear();
        previews.shutdownNow();
    }

    public static boolean pending(ItemStack stack) {
        return stack.is(Items.MAP) && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(MARK);
    }

    public static ItemStack prepare(Entity entity, ServerLevel level, BlockPos origin, HolderSet<Structure> structures,
                                    int radius, boolean unexplored,
                                    int zoom, ResourceLocation icon, String name, int tint, boolean quill) {
        if (!(entity instanceof AbstractVillager owner) || !level.getServer().isSameThread()
                || instance.server != level.getServer() || !level.getServer().getWorldData().worldGenOptions().generateStructures())
            return ItemStack.EMPTY;
        var destinations = structures != null ? structures : level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getTag(ModTags.ADVENTURE_MAP_DESTINATIONS).orElse(null);
        if (destinations == null || destinations.size() == 0) return ItemStack.EMPTY;
        if (quill && CompatHandler.QUARK) {
            ItemStack item = QuarkCompat.makeAdventurerQuill(level, destinations, radius, unexplored, zoom, icon, name, tint);
            if (item != null && !item.isEmpty()) return item;
        }
        if (instance.queue.containsKey(owner)) return ItemStack.EMPTY;
        ItemStack item = new ItemStack(Items.MAP);
        item.set(DataComponents.ITEM_NAME, Component.literal("모험 지도 준비 중"));
        // Keep the original listing parameters across a save/reload. This listing
        // always supplies null structures in 4.1.1, meaning the adventure map tag.
        var request = new CompoundTag();
        request.putLong("origin", origin.asLong());
        request.putInt("radius", radius);
        request.putInt("limit", CommonConfigs.Tweaks.RANDOM_ADVENTURER_MAPS_MAX_SEARCHES.get());
        request.putBoolean("unexplored", unexplored);
        request.putInt("zoom", zoom);
        request.putInt("tint", tint);
        if (icon != null) request.putString("icon", icon.toString());
        if (name != null) request.putString("name", name);
        CustomData.update(DataComponents.CUSTOM_DATA, item, tag -> tag.put(MARK, request));
        return item;
    }

    public static void enqueue(Entity entity, MerchantOffer offer) {
        if (entity instanceof AbstractVillager owner && pending(offer.getResult())
                && entity.level() instanceof ServerLevel level && level.getServer().isSameThread()
                && level.getServer() == instance.server) {
            instance.queue.putIfAbsent(owner, offer);
        }
    }

    private static List<MerchantOffers> groups(AbstractVillager owner) {
        var groups = new ArrayList<MerchantOffers>();
        var active = ((VillagerAccess) owner).asyncMaps$offers();
        if (active != null) groups.add(active);
        if (owner instanceof LockedOffersAccess visible && visible.asyncMaps$locked() != null)
            groups.addAll(visible.asyncMaps$locked());
        return groups;
    }

    private void join(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof AbstractVillager owner && event.getLevel() instanceof ServerLevel level) {
            level.getServer().execute(() -> {
                if (server != level.getServer() || owner.isRemoved()) return;
                for (var group : groups(owner)) {
                    for (var offer : group) if (pending(offer.getResult())) enqueue(owner, offer);
                }
            });
        }
    }

    private void leave(EntityLeaveLevelEvent event) {
        if (event.getEntity() instanceof AbstractVillager owner && event.getLevel() instanceof ServerLevel level) {
            level.getServer().execute(() -> {
                if (server == level.getServer() && queue.remove(owner) != null && search != null && search.owner == owner)
                    cancelSearch();
            });
        }
    }

    private void cancelSearch() {
        if (search != null) search.close();
        search = null;
    }

    private void tick(ServerTickEvent.Post event) {
        if (server != event.getServer() || queue.isEmpty()) return;
        // One search at a time. There is never a server-thread wait for world generation or preview sampling.
        var job = queue.firstEntry();
        var owner = job.getKey();
        var offer = job.getValue();
        var group = groups(owner).stream().filter(g -> g.contains(offer)).findFirst().orElse(null);
        if (group == null || !pending(offer.getResult()) || !owner.isAlive() || owner.isRemoved()
                || !(owner.level() instanceof ServerLevel level) || server.getLevel(level.dimension()) != level
                || level.getEntity(owner.getUUID()) != owner) {
            queue.remove(owner);
            cancelSearch();
            return;
        }
        try {
            if (search == null) {
                var request = offer.getResult().get(DataComponents.CUSTOM_DATA).copyTag().getCompound(MARK);
                search = new DestinationSearch(owner, level, request);
                LOG.debug("Preparing adventure map for {}", owner.getUUID());
            }
            ItemStack map = search.step(previews);
            if (map == null) return;
            if (map.isEmpty()) group.remove(offer);
            else ((Result) offer).asyncMaps$complete(map);
        } catch (RuntimeException failure) {
            LOG.warn("Adventure map search failed for {}", owner.getUUID(), failure);
            group.remove(offer);
        }
        queue.remove(owner);
        cancelSearch();
        if (owner.getTradingPlayer() instanceof ServerPlayer player && player.containerMenu instanceof MerchantMenu menu) {
            int rank = owner instanceof Villager v ? v.getVillagerData().getLevel() : 1;
            ((ServerPlayerDuck) player).visibleTraders$wrapAndSendMerchantOffers(owner, menu.containerId,
                    owner.getOffers(), rank, owner.getVillagerXp(), owner.showProgressBar(), owner.canRestock());
        }
    }
}
