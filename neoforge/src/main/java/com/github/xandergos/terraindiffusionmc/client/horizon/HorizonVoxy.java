package com.github.xandergos.terraindiffusionmc.client.horizon;

import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.Objects;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Optional 0.2.12-alpha adapter. It never acquires a Voxy world, section, or storage handle.
 * The pass runs after Voxy's last visibility traversal. It only fills pixels whose initial
 * depth is 1 (0 belongs to vanilla; any intermediate value belongs to Voxy). The normal
 * water/sky/fog passes then use the real projected distances, including with Photon.
 */
final class HorizonVoxy implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(HorizonVoxy.class);
    // Render thread only. Reloading the shader must not repeat the capture diagnostic.
    private static boolean loggedBuildings;
    private static final String VERTEX = """
            #version 450 core
            layout(location=0) in ivec4 vertex;
            layout(location=0) uniform mat4 transform;
            layout(location=1) uniform vec3 offset;
            out vec3 position;
            flat out vec3 colour;
            void main() {
                position = vec3(vertex.xyz) + offset;
                colour = unpackUnorm4x8(uint(vertex.w)).bgr;
                gl_Position = transform * vec4(position,1.0);
            }
            """;
    // Photon uses UNORM16 pairs (red/green, blue/material, octahedral normal, block/sky light).
    // No texture/ID lookup: distant previews have no emissive, reflective or special materials.
    private static final String FRAGMENT = """
            #version 450 core
            layout(binding=0) uniform sampler2D priorDepth;
            layout(location=2) uniform float daylight;
            layout(location=3) uniform int photon;
            in vec3 position;
            flat in vec3 colour;
            layout(location=0) out vec4 target;
            float pair8(float lo, float hi) {
                return float(packUnorm4x8(vec4(lo,hi,0.,0.))) / 65535.;
            }
            void main() {
                vec3 n = normalize(cross(dFdx(position),dFdy(position)));
                if (texelFetch(priorDepth,ivec2(gl_FragCoord.xy),0).r != 1.) discard;
                if (photon == 0) {
                    float diffuse = 0.74 + 0.26 * max(0.,dot(n,vec3(0.38,0.87,0.31)));
                    target = vec4(colour * diffuse * daylight,1.);
                } else {
                    vec2 oct = n.xy / dot(abs(n),vec3(1.));
                    if (n.z < 0.) oct = (1.-abs(oct.yx)) * mix(vec2(-1.),vec2(1.),greaterThanEqual(oct,vec2(0.)));
                    vec2 normal = 0.5 * oct + 0.5;
                    target = vec4(pair8(colour.r,colour.g), pair8(colour.b,0.),
                                  pair8(normal.x,normal.y), pair8(0.,1.));
                }
            }
            """;

    private final Field mvp, cameraX, cameraY, cameraZ, width, height;
    private final float[] transform = new float[16];
    private final int framebuffer, transientFramebuffer;
    private int program, vao, buffer, scratch, scratchWidth, scratchHeight, query;
    private HorizonTriangles uploaded;
    private boolean visible;
    private long nextQuery;

    /** Identity is only retained on the render thread until reload or world exit. */
    final Object pipeline;

    HorizonVoxy(Object pipeline, Object viewport) throws ReflectiveOperationException {
        this.pipeline = pipeline;
        String name = pipeline.getClass().getName();
        if (name.equals("me.cortex.voxy.client.core.IrisVoxyRenderPipeline")) {
            Object pack = Class.forName("net.irisshaders.iris.Iris").getMethod("getCurrentPackName").invoke(null);
            if (!Objects.equals(pack, "photon-voxy-outlines.zip"))
                throw new IllegalStateException("No audited horizon material format for " + pack);
            transientFramebuffer = framebuffer(pipeline, "fbTranslucent");
        } else if (name.equals("me.cortex.voxy.client.core.NormalRenderPipeline")) {
            transientFramebuffer = 0;
        } else throw new IllegalStateException("Unsupported Voxy renderer " + name);
        framebuffer = framebuffer(pipeline, "fb");
        if (framebuffer == 0 || framebuffer == transientFramebuffer)
            throw new IllegalStateException("Voxy framebuffers unavailable");
        Class<?> type = viewport.getClass();
        mvp = type.getField("MVP");
        cameraX = type.getField("cameraX"); cameraY = type.getField("cameraY"); cameraZ = type.getField("cameraZ");
        width = type.getField("width"); height = type.getField("height");
    }

    private static int framebuffer(Object owner, String name) throws ReflectiveOperationException {
        Object target = owner.getClass().getField(name).get(owner);
        Object fb = target.getClass().getField("framebuffer").get(target);
        return fb.getClass().getField("id").getInt(fb);
    }

    private void initialize() {
        program = glCreateProgram();
        attach(GL_VERTEX_SHADER, VERTEX);
        attach(GL_FRAGMENT_SHADER, FRAGMENT);
        glLinkProgram(program);
        if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
            throw new IllegalStateException(glGetProgramInfoLog(program));
        vao = glCreateVertexArrays();
        buffer = glCreateBuffers();
        glVertexArrayVertexBuffer(vao, 0, buffer, 0, 16);
        glVertexArrayAttribIFormat(vao, 0, 4, GL_INT, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glEnableVertexArrayAttrib(vao, 0);
        LOG.info("TD horizon ready: Voxy {} / {} / depth-masked gaps only",
                HorizonMixinPlugin.VERSION, transientFramebuffer == 0 ? "normal" : "Photon");
    }

    private void attach(int stage, String source) {
        int shader = glCreateShader(stage);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
                throw new IllegalStateException(glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
        } finally { glDeleteShader(shader); }
    }

    private static int depth(int fb, int w, int h) {
        int texture = glGetNamedFramebufferAttachmentParameteri(fb, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (texture == 0 || glGetTextureLevelParameteri(texture,0,GL_TEXTURE_INTERNAL_FORMAT) != GL_DEPTH24_STENCIL8
                || glGetTextureLevelParameteri(texture,0,GL_TEXTURE_WIDTH) != w
                || glGetTextureLevelParameteri(texture,0,GL_TEXTURE_HEIGHT) != h)
            throw new IllegalStateException("Unsupported Voxy depth attachment");
        return texture;
    }

    private int depthMask(int w, int h) {
        int original = depth(framebuffer, w, h);
        int copy;
        if (transientFramebuffer != 0) {
            // Iris already reserves a same-size depth copy. Voxy overwrites this attachment
            // unconditionally immediately after our draw, before any translucent pass.
            copy = depth(transientFramebuffer, w, h);
            if (original == copy) throw new IllegalStateException("Voxy depth textures alias");
        } else {
            if (w != scratchWidth || h != scratchHeight) {
                if (scratch != 0) glDeleteTextures(scratch);
                scratch = glCreateTextures(GL_TEXTURE_2D);
                glTextureStorage2D(scratch, 1, GL_DEPTH24_STENCIL8, w, h);
                glTextureParameteri(scratch, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                glTextureParameteri(scratch, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                scratchWidth = w;
                scratchHeight = h;
            }
            copy = scratch;
        }
        glCopyImageSubData(original, GL_TEXTURE_2D,0,0,0,0,copy, GL_TEXTURE_2D,0,0,0,0,w,h,1);
        return copy;
    }

    void draw(Object viewport, HorizonTriangles mesh, float daylight) throws IllegalAccessException {
        int w = width.getInt(viewport), h = height.getInt(viewport);
        if (w <= 0 || h <= 0 || (long)w*h > 4096L*2304 || mesh.vertices.length == 0) return;
        if (program == 0) initialize();
        if (uploaded != mesh) {
            glNamedBufferData(buffer, mesh.vertices, GL_DYNAMIC_DRAW);
            uploaded = mesh;
        }
        int copy = depthMask(w,h);
        ((Matrix4f)mvp.get(viewport)).get(transform);
        glProgramUniformMatrix4fv(program, 0, false, transform);
        double cx = cameraX.getDouble(viewport), cy = cameraY.getDouble(viewport), cz = cameraZ.getDouble(viewport);
        glProgramUniform3f(program,1,(float)(mesh.x-cx),(float)(mesh.y-cy),(float)(mesh.z-cz));
        glProgramUniform1f(program,2,daylight);
        glProgramUniform1i(program,3,transientFramebuffer == 0 ? 0 : 1);
        int oldTarget = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING), oldFn = glGetInteger(GL_DEPTH_FUNC);
        boolean depthTest = glIsEnabled(GL_DEPTH_TEST), write = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean cull = glIsEnabled(GL_CULL_FACE), blend = glIsEnabledi(GL_BLEND,0);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int oldTexture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
        try {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glBindTexture(GL_TEXTURE_2D, copy);
            glBindSampler(0, 0);
            glUseProgram(program);
            glBindVertexArray(vao);
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LESS);
            glDepthMask(true);
            glDisable(GL_CULL_FACE);
            glDisablei(GL_BLEND,0);
            boolean measure = beginVisibilityCheck();
            try { glDrawArrays(GL_TRIANGLES, 0, mesh.vertices.length/4); }
            finally { if (measure) glEndQuery(GL_ANY_SAMPLES_PASSED); }
        } finally {
            glBindVertexArray(oldVao);
            glUseProgram(oldProgram);
            glBindTexture(GL_TEXTURE_2D, oldTexture);
            glBindSampler(0, sampler);
            glActiveTexture(active);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER,oldTarget);
            glDepthFunc(oldFn);
            glDepthMask(write);
            if (!depthTest) glDisable(GL_DEPTH_TEST);
            if (cull) glEnable(GL_CULL_FACE);
            if (blend) glEnablei(GL_BLEND,0);
        }
        // This draw includes terrain and vegetation. Its occlusion query cannot identify building pixels.
        if (HorizonTriangles.TRACE && !loggedBuildings && mesh.buildings != null) {
            loggedBuildings = true;
            var b = mesh.buildings;
            LOG.info("TD horizon building batch submitted: buildings={} firstBaseXYZ=({},{},{}) cameraXYZ=({},{},{}) buildingVisibility=unchecked",
                    b.count(), b.x(), b.y(), b.z(), cx, cy, cz);
        }
    }

    /** Only report success after the GPU accepted at least one uncovered sample. Never wait for it. */
    private boolean beginVisibilityCheck() {
        if (visible) return false;
        if (query != 0) {
            if (glGetQueryObjecti(query, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE) return false;
            visible = glGetQueryObjecti(query, GL_QUERY_RESULT) != 0;
            glDeleteQueries(query);
            query = 0;
            if (visible) {
                LOG.info("TD horizon visible: Voxy gap pixels passed depth/stencil tests");
                return false;
            }
        }
        long now = System.nanoTime();
        if ((nextQuery != 0 && now < nextQuery) || glGetQueryi(GL_ANY_SAMPLES_PASSED,GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_SAMPLES_PASSED,GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_ANY_SAMPLES_PASSED_CONSERVATIVE,GL_CURRENT_QUERY) != 0) return false;
        nextQuery = now + 2_000_000_000L;
        query = glGenQueries();
        glBeginQuery(GL_ANY_SAMPLES_PASSED,query);
        return true;
    }

    @Override public void close() {
        if (query != 0) glDeleteQueries(query);
        if (scratch != 0) glDeleteTextures(scratch);
        if (program != 0) glDeleteProgram(program);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (buffer != 0) glDeleteBuffers(buffer);
    }
}
