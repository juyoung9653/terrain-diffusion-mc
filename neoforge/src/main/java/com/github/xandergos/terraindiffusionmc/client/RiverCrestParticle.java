package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents.Entry;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.Random;

/** A shaded ripple drifting with the current when water shading hides the flowing sprite. */
@EventBusSubscriber(modid = TerrainDiffusionMc.FML_MOD_ID, value = Dist.CLIENT)
public final class RiverCrestParticle extends Particle {
    private static final ResourceLocation WHITE = ResourceLocation.withDefaultNamespace("generic_0");
    private static final Random RANDOM = new Random();
    private static final BlockPos.MutableBlockPos SAMPLE = new BlockPos.MutableBlockPos();
    private static long emitted, rendered;

    /** Client-thread diagnostics. Submission counts do not measure occlusion or visual acceptance. */
    public static long emittedCount() { return emitted; }
    public static long renderedCount() { return rendered; }

    private final int waterY;
    private final float u, v, size, phase, drift;
    private float dx, dz, strength;
    private int light;

    @SubscribeEvent
    public static void emit(ClientTickEvent.Post event) {
        if (!RiverCrest.ENABLED) return;
        var game = Minecraft.getInstance();
        if (game.level == null || game.isPaused()) return;
        var camera = game.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        Vec3 eye = camera.getPosition();
        int attempts = switch (game.options.particles().get()) {
            case ALL -> 3;
            case DECREASED -> 1;
            case MINIMAL -> 0;
        };
        for (int i = 0; i < attempts; i++) {
            double range = i == 0 ? 10 : 20;
            double x = eye.x + RANDOM.nextDouble(-range, range);
            double z = eye.z + RANDOM.nextDouble(-range, range);
            var current = ClientRiverCurrents.get(SAMPLE.set(x, eye.y, z));
            if (current == null || !close(eye, x, current.waterY(), z)) continue;
            if (!RiverWaterRenderer.needsCrests()) return;
            if (!clear(game.level, x, current.waterY(), z)) continue;
            game.particleEngine.add(new RiverCrestParticle(game, game.level, x, z, current));
            emitted++;
        }
    }

    private RiverCrestParticle(Minecraft game, ClientLevel level, double x, double z, Entry current) {
        super(level, x, RiverWaterRenderer.surface(level, x, current.waterY(), z), z);
        waterY = current.waterY();
        hasPhysics = false;
        lifetime = RANDOM.nextInt(32, RiverCrest.MAX_TICKS + 1);
        size = RANDOM.nextFloat(.30f, .44f);
        phase = RANDOM.nextFloat() * Mth.TWO_PI;
        // Only sample an opaque white texel. The shape is constructed below, without a new atlas.
        var atlas = (TextureAtlas) game.getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES);
        var sprite = atlas.getSprite(WHITE);
        u = sprite.getU(.5f);
        v = sprite.getV(.5f);
        velocity(current);
        // Keep phase continuous even when the current changes at a column boundary.
        drift = .018f + .02f * strength;
    }

    private static boolean close(Vec3 eye, double x, int y, double z) {
        return eye.y > y + .88 && eye.distanceToSqr(x, y + .89, z) < RiverCrest.RANGE * RiverCrest.RANGE;
    }

    // Every point of the curve, including its tips, must stay on exposed, marked source water.
    private static boolean clear(ClientLevel level, double x, int y, double z) {
        for (int bx = Mth.floor(x - RiverCrest.RADIUS); bx <= Mth.floor(x + RiverCrest.RADIUS); bx++) {
            for (int bz = Mth.floor(z - RiverCrest.RADIUS); bz <= Mth.floor(z + RiverCrest.RADIUS); bz++) {
                var current = ClientRiverCurrents.get(SAMPLE.set(bx, y, bz));
                if (current == null || current.waterY() != y) return false;
                var state = level.getBlockState(SAMPLE);
                if (!SurfaceRiverCurrents.carriesWater(state) || !state.getFluidState().isSource()
                        || !level.getBlockState(SAMPLE.setY(y + 1)).isAir()
                        || !level.getBlockState(SAMPLE.setY(current.bedY())).isSolid()) return false;
            }
        }
        return true;
    }

    private void velocity(Entry current) {
        double speed = Math.hypot(current.flowX(), current.flowZ());
        double step = RiverCrest.step(speed);
        float ux = (float) (current.flowX() / speed);
        float uz = (float) (current.flowZ() / speed);
        xd = ux * step;
        zd = uz * step;
        // Smooth only the orientation as we cross quantized column boundaries.
        // The centre always moves with this column's actual flow.
        if (ux * dx + uz * dz > 0) {
            ux = Mth.lerp(.35f, dx, ux);
            uz = Mth.lerp(.35f, dz, uz);
        }
        float norm = Mth.sqrt(ux * ux + uz * uz);
        dx = ux / norm;
        dz = uz / norm;
        strength = (float) speed;
    }

    @Override
    public void tick() {
        Vec3 eye = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        var current = ClientRiverCurrents.get(SAMPLE.set(x, waterY, z));
        if (++age >= lifetime || current == null || current.waterY() != waterY || !close(eye, x, waterY, z)) {
            remove();
            return;
        }
        velocity(current);
        double nx = x + xd, nz = z + zd;
        if (!clear(level, nx, waterY, nz)) {
            remove();
            return;
        }
        xo = x;
        yo = y;
        zo = z;
        setPos(nx, RiverWaterRenderer.surface(level, nx, waterY, nz), nz);
        light = LevelRenderer.getLightColor(level, SAMPLE.set(nx, waterY + 1, nz));
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }

    @Override
    public void render(VertexConsumer buffer, Camera camera, float partial) {
        Vec3 eye = camera.getPosition();
        float cx = (float) (Mth.lerp(partial, xo, x) - eye.x);
        float cy = (float) (Mth.lerp(partial, yo, y) - eye.y);
        float cz = (float) (Mth.lerp(partial, zo, z) - eye.z);
        if (cy >= 0 || age == 0) return;
        float ageTicks = age - 1 + partial;
        float fade = RiverCrest.envelope(ageTicks / (lifetime - 1), cx * cx + cy * cy + cz * cz);
        if (fade <= 0) return;
        rendered++;
        float time = phase + ageTicks * drift;
        float growth = Mth.sqrt(fade);
        float lastX = 0, lastZ = 0, lastWidth = 0, lastAlpha = 0;
        // Two adjoining strips. The dark trailing half stays legible in sky reflections,
        // the lighter leading half in shade. The cross-stream edges fade into the water.
        for (int i = -2; i <= 2; i++) {
            float s = i * .5f;
            float across = RiverCrest.bend(s, time);
            float px = cx + s * size * dx - across * dz;
            float pz = cz + s * size * dz + across * dx;
            float width = RiverCrest.halfWidth(s, time) * growth;
            float alpha = RiverCrest.opacity(s, strength) * growth;
            if (i > -2) {
                vertex(buffer, lastX, cy, lastZ, -lastWidth, 0, 0);
                vertex(buffer, lastX, cy, lastZ, 0, lastAlpha, s - .5f);
                vertex(buffer, px, cy, pz, 0, alpha, s);
                vertex(buffer, px, cy, pz, -width, 0, 0);

                vertex(buffer, lastX, cy, lastZ, 0, lastAlpha, s - .5f);
                vertex(buffer, lastX, cy, lastZ, lastWidth, 0, 0);
                vertex(buffer, px, cy, pz, width, 0, 0);
                vertex(buffer, px, cy, pz, 0, alpha, s);
            }
            lastX = px;
            lastZ = pz;
            lastWidth = width;
            lastAlpha = alpha;
        }
    }

    private void vertex(VertexConsumer buffer, float px, float py, float pz, float offset, float alpha, float along) {
        float shade = Math.clamp(along, -.5f, .5f);
        buffer.addVertex(px - offset * dz, py, pz + offset * dx)
                .setUv(u, v).setColor(.41f + .56f * shade, .54f + .56f * shade, .59f + .54f * shade, alpha)
                .setLight(light);
    }
}
