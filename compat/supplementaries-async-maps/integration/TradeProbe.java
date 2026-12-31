package dev.juyoung.tradetest;

import com.google.gson.JsonObject;
import net.mehvahdjukaar.supplementaries.common.entities.trades.RandomAdventurerMapListing;
import net.mehvahdjukaar.supplementaries.reg.ModTags;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Runs only inside the isolated, explicitly armed copy created by run.py. */
@Mod("td_map_test")
public final class TradeProbe {
    private static final String WORLD = "TD-Map-Test";
    private static final ChunkPos SHIP = new ChunkPos(325, -104);
    private static final TicketType<Long> TICKET =
            TicketType.create("trade-test", Comparator.<Long>naturalOrder());
    private final Path run = Path.of("").toAbsolutePath().normalize();
    private final JsonObject receipt = new JsonObject();
    private volatile boolean opening, checkingLight, done;
    private volatile Throwable clientFailure;
    private int start, pending;
    private long waitStart, startNanos, lastNanos, longestGap;
    private Villager seller;
    private MerchantOffer offer;

    public TradeProbe() {
        if (!run.toString().equals(System.getProperty("td.mapProbe.dir"))
                || !Files.isRegularFile(run.resolve("map-test-inputs.json"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        if (done) return;
        Minecraft mc = Minecraft.getInstance();
        if (checkingLight) {
            try {
                LightProbe.clientTick(mc);
            } catch (Throwable t) {
                clientFailure = t;
            }
            return;
        }
        if (opening || mc.level != null || !(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) return;
        if (!mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(run)
                || !mc.getLevelSource().levelExists(WORLD)) return;
        opening = true;
        mc.options.pauseOnLostFocus = false;
        mc.createWorldOpenFlows().openWorld(WORLD, () -> finish(new IllegalStateException("Open failed")));
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (done || !opening || !server.isSingleplayer() || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            if (clientFailure != null) throw clientFailure;
            if (checkingLight) {
                var result = LightProbe.tick(server);
                if (result != null) {
                    receipt.add("light", result);
                    require("passed".equals(result.get("status").getAsString()), "Lighting check failed");
                    finish(null);
                }
                return;
            }
            if (offer == null) {
                if (waitStart == 0) {
                    require(server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                            run.resolve("saves").resolve(WORLD).toRealPath()), "Wrong save");
                    waitStart = System.nanoTime();
                    server.overworld().getChunkSource().addRegionTicket(TICKET, SHIP, 2, 1L);
                    System.out.println("[trade-test] awaiting loaded shipwreck " + SHIP);
                }
                require(System.nanoTime() - waitStart < TimeUnit.SECONDS.toNanos(180), "Shipwreck not loaded");
                if (server.overworld().getChunkSource().getChunkNow(SHIP.x, SHIP.z) == null) return;
                request(server);
                return;
            }
            check(server);
        } catch (Throwable t) {
            finish(t);
        }
    }

    private void request(MinecraftServer server) {
        ServerLevel level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        require(player.level() == level && player.isCreative(), "Unexpected player");
        receipt.addProperty("playerPosition", player.blockPosition().toShortString());
        var destinations = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getTag(ModTags.ADVENTURE_MAP_DESTINATIONS).orElseThrow();
        require(destinations.size() == 1 && destinations.get(0).unwrapKey().orElseThrow().location()
                .toString().equals("minecraft:shipwreck"), "Unexpected test destination tag");
        var saved = level.getChunkSource().getChunkNow(SHIP.x, SHIP.z)
                .getStartForStructure(destinations.get(0).value());
        require(saved != null && saved.isValid() && saved.canBeReferenced(), "No unexplored shipwreck");
        receipt.addProperty("destination", "minecraft:shipwreck");
        receipt.addProperty("destinationChunk", SHIP.toString());
        receipt.addProperty("structurePieces", saved.getPieces().size());
        seller = new Villager(EntityType.VILLAGER, level);
        seller.moveTo(SHIP.getMiddleBlockX(), 90, SHIP.getMiddleBlockZ(), 0, 0);
        receipt.addProperty("sellerPosition", seller.blockPosition().toShortString());
        seller.setNoAi(true);
        seller.setNoGravity(true);
        seller.setInvulnerable(true);
        seller.setInvisible(true);
        seller.setVillagerData(seller.getVillagerData().setProfession(VillagerProfession.CARTOGRAPHER).setLevel(2));
        require(level.addFreshEntity(seller), "Could not add test cartographer");
        seller.overrideOffers(new MerchantOffers());
        var listing = new RandomAdventurerMapListing(Items.EMERALD, 6, 11,
                Optional.of(new ItemCost(Items.COMPASS, 1)), 2, 0.2F, 2);
        start = server.getTickCount();
        long before = startNanos = System.nanoTime();
        offer = listing.getOffer(seller, RandomSource.create(493L));
        lastNanos = System.nanoTime();
        receipt.addProperty("startTick", start);
        receipt.addProperty("requestMillis", (lastNanos - before) / 1e6);
        require(offer != null && offer.getResult().is(Items.MAP) && offer.isOutOfStock()
                && !offer.satisfiedBy(offer.getCostA().copy(), offer.getCostB().copy()), "Pending trade was available");
        receipt.addProperty("pendingBlocked", true);
        seller.getOffers().add(offer);
        require(listing.getOffer(seller, RandomSource.create(494L)) == null, "Duplicate offer queued");
        receipt.addProperty("duplicateRejected", true);
        System.out.println("[trade-test] pending " + receipt);
    }

    private void check(MinecraftServer server) {
        long now = System.nanoTime();
        longestGap = Math.max(longestGap, now - lastNanos);
        lastNanos = now;
        require(seller.isAlive() && seller.getOffers().contains(offer), "Offer lost before completion");
        ItemStack result = offer.getResult();
        receipt.addProperty("endTick", server.getTickCount());
        receipt.addProperty("maxTickGapMillis", longestGap / 1e6);
        receipt.addProperty("elapsedMillis", (now - startNanos) / 1e6);
        if (result.is(Items.MAP)) {
            require(offer.isOutOfStock(), "Pending trade became available");
            require(now - startNanos < TimeUnit.SECONDS.toNanos(240), "Map did not complete");
            receipt.addProperty("pendingTicks", ++pending);
            if (pending % 200 == 0) System.out.println("[trade-test] progress " + receipt);
            return;
        }
        var id = result.get(DataComponents.MAP_ID);
        require(result.is(Items.FILLED_MAP) && id != null && server.overworld().getMapData(id) != null,
                "Missing saved map data");
        require(!offer.isOutOfStock() && offer.satisfiedBy(offer.getCostA().copy(), offer.getCostB().copy())
                && offer.getCostA().is(Items.EMERALD) && offer.getCostA().getCount() >= 6
                && offer.getCostA().getCount() <= 11 && offer.getCostB().is(Items.COMPASS)
                && offer.getMaxUses() == 2, "Completed trade is not available at original price");
        receipt.addProperty("readyAvailable", true);
        receipt.addProperty("mapId", id.id());
        receipt.addProperty("mapItem", result.save(server.overworld().registryAccess()).toString());
        require(server.getTickCount() > start && longestGap < TimeUnit.SECONDS.toNanos(40)
                && receipt.get("requestMillis").getAsDouble() < 1000, "Trade blocked server");
        seller.discard();
        server.overworld().getChunkSource().removeRegionTicket(TICKET, SHIP, 2, 1L);
        System.out.println("[trade-test] ready " + receipt);
        checkingLight = true;
    }

    private static void require(boolean condition, String error) {
        if (!condition) throw new IllegalStateException(error);
    }

    private synchronized void finish(Throwable failure) {
        if (done) return;
        done = true;
        receipt.addProperty("status", failure == null ? "passed" : "failed");
        if (failure != null) {
            receipt.addProperty("failure", failure.toString());
            failure.printStackTrace();
        }
        try {
            Files.writeString(run.resolve("trade-receipt.json"), receipt.toString(), StandardOpenOption.CREATE_NEW);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        Minecraft mc = Minecraft.getInstance();
        mc.execute(mc::stop);
    }
}
