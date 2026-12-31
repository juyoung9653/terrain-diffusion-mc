package com.github.xandergos.terraindiffusionmc.client.horizon;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState;
import com.github.xandergos.terraindiffusionmc.world.structure.SavedStructureIndex;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

/** An integrated-world preview. All server interaction is a read of completed, immutable fields. */
public final class HorizonPreview {
    // Keep the preview off the game bus entirely unless explicitly requested.
    @EventBusSubscriber(modid = TerrainDiffusionMc.FML_MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class Registration {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            if (HorizonOptions.CURRENT.enabled()) {
                event.enqueueWork(() -> NeoForge.EVENT_BUS.register(HorizonPreview.class));
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(HorizonPreview.class);
    private static boolean option(String name) {
        return Boolean.parseBoolean(System.getProperty("td.realism.horizon" + name, "true"));
    }
    private static final boolean ENABLED = HorizonOptions.CURRENT.enabled();
    private static final boolean TREES = option(".trees"), BUILDINGS = option(".buildings");
    private static final boolean FORECAST = option(".prefetch"), VOXY = HorizonOptions.CURRENT.hookVoxy();
    private static final boolean PANORAMA = HorizonOptions.CURRENT.panorama();
    private static volatile Session session;
    private static ClientLevel client;
    private static Thread worker;
    private record Frame(Session session, ClientLevel level, HorizonMesh mesh, HorizonTriangles triangles,
                         long generation, int scale, Overview overview, long built) {}
    private static volatile Frame frame;
    private static long refresh, nextOverview;
    private static boolean voxy, supportedVoxy;
    private static long lastPass, waitingSince;
    private static HorizonVoxy bridge;
    private static Object unsupported;

    private static final class Session {
        final ServerLevel level;
        final Object registry;
        final long seed;
        final boolean independent;
        volatile boolean warned, ready;
        boolean inactive;
        volatile Overview overview;
        final java.util.Set<HorizonMesh.Bounds> observed = ConcurrentHashMap.newKeySet();

        Session(ServerLevel level, boolean independent) {
            this.level = level;
            this.independent = independent;
            registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            seed = level.getSeed();
        }
    }

    @SubscribeEvent
    public static void load(LevelEvent.Load event) {
        if (ENABLED && event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD) {
            var source = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
            if (source != null && source.naturalTerrainProfile() >= 3)
                session = new Session(level, source.independentBiomes());
        }
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        Session active = session;
        if (active != null && event.getLevel() == active.level) session = null;
    }

    @SubscribeEvent
    public static void loadedChunk(ChunkEvent.Load event) {
        Session active = session;
        if (!BUILDINGS || active == null || event.getLevel() != active.level) return;
        // Only completed starts in this chunk, including revisited settlements. Never generate a start.
        for (var start : event.getChunk().getAllStarts().values()) {
            if (!start.isValid() || start.getStructure().step() != GenerationStep.Decoration.SURFACE_STRUCTURES) continue;
            for (var piece : start.getPieces()) {
                var b = piece.getBoundingBox();
                if (b.getYSpan() < 5 || b.getXSpan() < 4 || b.getZSpan() < 4 || b.getXSpan() > 64 || b.getZSpan() > 64)
                    continue;
                active.observed.add(new HorizonMesh.Bounds(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()));
                if (active.observed.size() > 1024) {
                    var it = active.observed.iterator();
                    if (it.hasNext()) active.observed.remove(it.next());
                }
            }
        }
    }

    private static int inner(Minecraft mc) {
        int view = mc.options.getEffectiveRenderDistance();
        // The Voxy pass has an exact foreground mask, including corners of the circular view.
        return voxy && !PANORAMA ? Math.max(80, (view-1)*11) : (view+4)*16;
    }

    private static HorizonMesh.Sample groundSample(int y, float trees, float temperature, boolean independent) {
        if (!independent) return new HorizonMesh.Sample(y, trees, temperature);
        // The horizon has no per-column snow-retention halo. Use the same climate transition
        // as the close surface with neutral exposure, including on the first dry coastal block.
        return new HorizonMesh.Sample(y, trees, temperature, y < 63,
                Float.isFinite(temperature) ? EcologyClassifier.naturalSnowCoverage(temperature, 0) : 0);
    }

    private record Overview(int x, int z, int scale, long generation, boolean independent, HorizonField.Prior prior,
                            BroadEcologyClimate climate, HorizonMesh.Sample[] cached) {
        static final int HALF = 2304;
        static final int SIDE = 2 * HALF / 16 + 1;
        boolean covers(int px, int pz, int s, long g) {
            return s == scale && g == generation && Math.max(Math.abs(px-x),Math.abs(pz-z)) <= HALF - HorizonMesh.RANGE - 64;
        }

        HorizonMesh.Sample sample(int x, int z) {
            // Only the single mesh worker reads/writes this fixed 16-block lattice.
            int index = ((z-this.z+HALF)/16)*SIDE + (x-this.x+HALF)/16;
            if (cached[index] != null) return cached[index];
            float meters = prior.at(x,z);
            if (!Float.isFinite(meters)) return null;
            int y = HeightConverter.convertToMinecraftHeight((short)Math.floor(meters), scale);
            return cached[index] = ecology(x,z,meters,y);
        }

        HorizonMesh.Sample ecology(int x, int z, float meters, int y) {
            if (independent ? meters < 0 : y <= 63) return new HorizonMesh.Sample(63,0,Float.NaN,true);
            var values = climate.sample(x,z);
            var habitat = EcologyClassifier.select(x,z,meters,0,false,values.temperature(),
                    values.precipitation(),values.elevation(),independent).sample();
            return groundSample(y,habitat.treeCover(),habitat.temperature(),independent);
        }
    }

    private static Overview overview(LocalTerrainProvider provider, Session active, long generation,
                                     int x, int z, int scale, long now) {
        Overview prior = active.overview;
        if (!FORECAST) return null;
        if (prior != null && prior.covers(x,z,scale,generation)) return prior;
        if (nextOverview != 0 && now < nextOverview) return null;
        int cx = (x+128) & ~255, cz = (z+128) & ~255, half = Overview.HALF;
        boolean admitted = provider.tryIdleOverview(cx-half, cz-half, cx+half+1, cz+half+1, scale, 1, true, data -> {
            if (active != session) return;
            int stride = WorldPipelineModelConfig.latentCompression()*32*scale;
            var elevation = new HorizonField.Prior(data.raw().data,data.column(),data.row(),data.width(),data.height(),stride);
            active.overview = new Overview(cx,cz,scale,generation,active.independent,elevation,data.climate(),
                    new HorizonMesh.Sample[Overview.SIDE * Overview.SIDE]);
        });
        nextOverview = now + (admitted ? 1_500_000_000L : 300_000_000L);
        return null;
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        var mc = Minecraft.getInstance();
        Session active = session;
        ClientLevel current = active != null && mc.level != null && mc.level.dimension() == Level.OVERWORLD
                && mc.getSingleplayerServer() == active.level.getServer() ? mc.level : null;
        if (client != current) {
            if (worker != null) worker.interrupt();
            client = current;
            frame = null;
            refresh = nextOverview = 0;
            if (bridge != null) { bridge.close(); bridge = null; }
            unsupported = null;
            voxy = ModList.get().isLoaded("voxy");
            supportedVoxy = VOXY && voxy && supported();
            lastPass = 0;
            waitingSince = System.nanoTime();
            if (current != null && voxy && !PANORAMA && !supportedVoxy) {
                LOG.info("TD horizon skipped: Voxy integration disabled or unsupported version");
            }
        }
        if (current == null || mc.isPaused() || worker != null && worker.isAlive()
                || voxy && !PANORAMA && (!supportedVoxy || unsupported != null)) return;
        var camera = mc.gameRenderer.getMainCamera();
        long now = System.nanoTime();
        if (!camera.isInitialized() || refresh != 0 && now < refresh) return;
        if (voxy && !PANORAMA && (lastPass == 0 || now - lastPass > 2_000_000_000L)) {
            if (!active.inactive && now - waitingSince > 10_000_000_000L) {
                active.inactive = true;
                LOG.info("TD horizon idle: no active Voxy render pass");
            }
            return;
        }
        var provider = LocalTerrainProvider.peekInstance();
        if (provider == null || LocalTerrainProvider.getSeed() != active.seed) return;
        int scale = WorldScaleManager.getCurrentScale(), radius = inner(mc);
        var eye = camera.getBlockPosition().immutable();
        int x = eye.getX(), y = eye.getY(), z = eye.getZ();
        boolean reduced = mc.getFps() > 0 && mc.getFps() < 42;
        long generation;
        Overview broad;
        try {
            generation = provider.terrainGeneration();
            broad = overview(provider,active,generation,x,z,scale,now);
        } catch (CancellationException closing) { return; }
        Frame last = frame;
        if (last != null && (last.generation != generation || last.scale != scale)) frame = last = null;
        boolean stationary = last != null && last.generation == generation && last.scale == scale
                && last.overview == broad && last.mesh.inner == radius
                && Math.max(Math.abs(last.mesh.x-x),Math.abs(last.mesh.z-z)) < 32 && Math.abs(last.mesh.y-y) < 32;
        if (stationary && now - last.built < (reduced ? 10_000_000_000L : 5_000_000_000L)) return;
        refresh = now + (reduced ? 1_250_000_000L : 550_000_000L);
        boolean useVoxy = voxy && !PANORAMA;
        worker = Thread.ofVirtual().name("TD horizon snapshot").start(() -> {
            try {
                var heights = provider.horizonView(scale);
                var river = WorldSurfaceRiverState.horizonGround(active.level);
                var starts = new LinkedHashSet<>(active.observed);
                if (BUILDINGS) for (var saved : SavedStructureIndex.horizonBounds(active.registry,x,z,HorizonMesh.RANGE)) {
                    var b = saved.box();
                    starts.add(new HorizonMesh.Bounds(b.minX(), saved.low(), b.minZ(), b.maxX(), saved.high(), b.maxZ()));
                }
                var field = new HorizonField(x,z,(px,pz) -> {
                    int r = river.applyAsInt(px,pz);
                    if (r > 0 && (r & 0x40000000) != 0)
                        return new HorizonMesh.Sample(r & ~0x40000000,0,Float.NaN,true);
                    var point = heights.sample(px,pz);
                    if (r == Integer.MIN_VALUE && point == null) return null;
                    int ground = point == null ? r : HeightConverter.convertToMinecraftHeight(point.meters(),scale);
                    if (point != null && point.water() > ground) return new HorizonMesh.Sample(point.water(),0,Float.NaN,true);
                    if (point != null && Float.isFinite(point.temperature()))
                        return groundSample(ground,point.canopy(),point.temperature(),active.independent);
                    if (broad == null) return groundSample(ground,0,Float.NaN,active.independent);
                    float meters = point == null ? (ground-63)*WorldPipelineModelConfig.nativeResolution()/scale : point.meters();
                    return broad.ecology(px,pz,meters,ground);
                },broad == null ? null : broad::sample);
                var result = HorizonMesh.build(x,y,z,radius,active.seed,field,starts,
                        new HorizonMesh.Options(TREES,BUILDINGS,reduced));
                var triangles = useVoxy ? new HorizonTriangles(result) : null;
                if (session == active && !Thread.currentThread().isInterrupted() && LocalTerrainProvider.peekInstance() == provider
                        && generation == provider.terrainGeneration() && WorldScaleManager.getCurrentScale() == scale) {
                    frame = new Frame(active,current,result,triangles,generation,scale,broad,System.nanoTime());
                    if (!active.ready && !result.cells().isEmpty() && (broad != null || !FORECAST)) {
                        active.ready = true;
                        LOG.info("TD horizon mesh: confirmed={} forecast={} cells={} stands={} buildings={} reduced={}",
                                field.known,field.estimated,result.cells().size(),result.shapes().stream().filter(HorizonMesh.Shape::tree).count(),
                                result.shapes().stream().filter(s -> !s.tree()).count(),reduced);
                    }
                }
            } catch (CancellationException ignored) {
                // Closing an integrated world invalidates the previous viewer.
            } catch (RuntimeException error) {
                if (session == active && !Thread.currentThread().isInterrupted() && !active.warned) {
                    active.warned = true;
                    LOG.warn("Skipped unavailable TD horizon snapshot", error);
                }
            }
        });
    }

    private static boolean supported() {
        return ModList.get().getModContainerById("voxy").map(c ->
                HorizonMixinPlugin.VERSION.equals(c.getModInfo().getVersion().toString())).orElse(false);
    }

    private static Frame current(Minecraft mc) {
        Frame published = frame;
        if (published == null || published.session != session || mc.level != published.level) return null;
        var data = published.mesh;
        if (inner(mc) != data.inner) return null;
        var p = mc.gameRenderer.getMainCamera().getPosition();
        return Math.max(Math.abs(p.x-data.x),Math.abs(p.z-data.z)) <= 80 && Math.abs(p.y-data.y) <= 80 ? published : null;
    }

    public static void drawVoxy(Object pipeline, Object viewport) {
        if (!ENABLED || PANORAMA || !supportedVoxy || session == null || unsupported == pipeline) return;
        lastPass = System.nanoTime();
        if (unsupported != null) unsupported = null;
        var mc = Minecraft.getInstance();
        Frame data = current(mc);
        if (data == null || data.triangles == null || data.triangles.vertices.length == 0) return;
        try {
            if (bridge != null && bridge.pipeline != pipeline) { bridge.close(); bridge = null; }
            if (bridge == null) bridge = new HorizonVoxy(pipeline, viewport);
            bridge.draw(viewport,data.triangles,.2f+.8f*mc.level.getSkyDarken(1));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            unsupported = pipeline;
            if (bridge != null) { bridge.close(); bridge = null; }
            LOG.warn("TD horizon skipped for incompatible Voxy rendering pass",failure);
        }
    }

    @SubscribeEvent
    public static void draw(RenderLevelStageEvent event) {
        if (!ENABLED || voxy || PANORAMA || event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft mc = Minecraft.getInstance();
        var current = current(mc);
        var data = current == null ? null : current.mesh;
        if (data == null || data.cells().isEmpty()) return;
        var eye = event.getCamera().getPosition();
        var source = mc.renderBuffers().bufferSource();
        var type = RenderType.debugQuads();
        var buffer = source.getBuffer(type);
        // This stage already has the view rotation. Submit camera-relative vertices, retaining depth testing.
        double far = mc.gameRenderer.getDepthFar();
        for (var c : data.cells()) {
            int step = c.size();
            if (!HorizonMesh.outside(eye.x, eye.z, data.inner, c.x(), c.z(), step)) continue;
            float x = (float)(c.x() - eye.x), z = (float)(c.z() - eye.z);
            if (Math.abs(x) > far + step || Math.abs(z) > far + step) continue;
            buffer.addVertex(x, (float)(c.nw() - eye.y), z).setColor(c.color());
            buffer.addVertex(x, (float)(c.sw() - eye.y), z + step).setColor(c.color());
            buffer.addVertex(x + step, (float)(c.se() - eye.y), z + step).setColor(c.color());
            buffer.addVertex(x + step, (float)(c.ne() - eye.y), z).setColor(c.color());
        }
        for (var s : data.shapes()) {
            int r = s.width() / 2;
            if (!HorizonMesh.outside(eye.x, eye.z, data.inner, s.x() - r, s.z() - r, s.width())) continue;
            float x = (float)(s.x() - eye.x), y = (float)(s.y() - eye.y), z = (float)(s.z() - eye.z);
            if (Math.abs(x) > far || Math.abs(z) > far) continue;
            float top = y + s.height();
            int shade = s.tree() ? 0xff355744 : 0xff846855;
            int sun = s.tree() ? 0xff476949 : 0xffad9272;
            wall(buffer, x - r, z - r, x + r, z - r, y - 2, top, shade);
            wall(buffer, x + r, z - r, x + r, z + r, y - 2, top, sun);
            wall(buffer, x + r, z + r, x - r, z + r, y - 2, top, sun);
            wall(buffer, x - r, z + r, x - r, z - r, y - 2, top, shade);
            int cap = s.tree() ? 0xff567b52 : 0xff844c3b;
            buffer.addVertex(x - r, top, z - r).setColor(cap);
            buffer.addVertex(x - r, top, z + r).setColor(cap);
            buffer.addVertex(x + r, top, z + r).setColor(cap);
            buffer.addVertex(x + r, top, z - r).setColor(cap);
        }
        source.endBatch(type);
    }

    private static void wall(VertexConsumer buffer, float a, float b, float c, float d, float y, float top, int color) {
        buffer.addVertex(a, y, b).setColor(color);
        buffer.addVertex(a, top, b).setColor(color);
        buffer.addVertex(c, top, d).setColor(color);
        buffer.addVertex(c, y, d).setColor(color);
    }

    @SubscribeEvent
    public static void drawPanorama(RenderGuiEvent.Post event) {
        if (!ENABLED || !PANORAMA) return;
        Minecraft mc = Minecraft.getInstance();
        var current = current(mc);
        HorizonMesh data = current == null ? null : current.mesh;
        if (data == null || mc.options.hideGui || mc.screen != null) return;
        var gui = event.getGuiGraphics();
        int width = Math.min(216, gui.guiWidth() - 24);
        int left = (gui.guiWidth() - width) / 2, mid = left + width / 2;
        int yaw = Math.round(mc.gameRenderer.getMainCamera().getYRot() * HorizonMesh.RAYS / 360F);
        gui.fill(left - 2, 7, left + width + 2, 60, 0xba18242d);
        gui.fillGradient(left, 19, left + width, 58, 0xdd57758d, 0xddbecfce);
        boolean seen = false;
        for (int x = left; x < left + width; x++) {
            var ray = data.ray(yaw + x - mid);
            if (ray == null) continue;
            seen = true;
            int ground = Math.clamp(40 - ray.surface(), 19, 57);
            int top = Math.clamp(40 - ray.crown(), 19, 57);
            gui.fill(x, ground, x + 1, 58, ray.color());
            if (top < ground) gui.fill(x, top, x + 1, ground, ray.crownColor());
        }
        gui.drawString(mc.font, seen ? "먼 지형 미리보기" : "이 방향은 지형 자료가 없습니다", left + 3, 9, 0xffe7f3f4, false);
        gui.fill(mid, 19, mid + 1, 24, 0xffffdb95);
    }
}
