"""Read-only compatibility preflight. No game, native loading, shader compilation, or world access."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tomllib
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise ValueError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("minecraft", type=Path, help="Instance's Minecraft directory")
    parser.add_argument("--javap", type=Path)
    args = parser.parse_args()
    jdk = Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta/bin/javap.exe"
    javap = args.javap or (jdk if jdk.is_file() else shutil.which("javap"))
    require(javap, "A JDK 21 javap is required")
    root = Path(__file__).resolve().parents[3]
    toml = root / "neoforge/src/main/resources/META-INF/neoforge.mods.toml"
    require('.horizon.mixins.json"' in toml.read_text(encoding="utf8"), "No horizon registration")
    mixins = json.loads((toml.parents[1] / "terrain-diffusion-mc.horizon.mixins.json").read_text())
    require(not mixins["required"] and mixins["client"] == ["VoxyHorizonMixin"], "Client-only opt-in mixin missing")

    jars = list((args.minecraft / "mods").glob("voxy-[0-9]*.jar"))
    require(len(jars) == 1, "Expected exactly one installed Voxy renderer")
    with ZipFile(jars[0]) as jar:
        mods = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())["mods"]
    require(any(m["modId"] == "voxy" and m["version"] == "0.2.12-alpha" for m in mods), "Unaudited Voxy version")

    def bytecode(name):
        return subprocess.check_output([javap, "-classpath", jars[0], "-s", "-c", "-p",
                                        "me.cortex.voxy.client.core." + name], text=True, encoding="utf8", errors="replace")

    base = bytecode("AbstractRenderPipeline")
    method = base.split("public void runPipeline(", 1)[1].split("protected void initDepthStencil", 1)[0]
    require("descriptor: (Lme/cortex/voxy/client/core/rendering/Viewport;III)V" in method, "Pipeline entry changed")
    hook = "postOpaquePreTranslucent:(Lme/cortex/voxy/client/core/rendering/Viewport;)V"
    require(method.count(hook) == 1 and method.index("renderOpaque:") < method.index(hook) < method.index("renderTranslucent:"),
            "Expected one transition after opaque and before translucent")
    require("int 35056" in base and "glClearNamedFramebufferfi" in base, "Depth/stencil layout changed")
    viewport = bytecode("rendering.Viewport")
    for field in ("cameraX", "cameraY", "cameraZ", "MVP", "width", "height"):
        require(re.search(r"public [^;\n]+ " + field + ";", viewport), "Viewport contract changed for " + field)
    iris = bytecode("IrisVoxyRenderPipeline")
    copy = iris.split("protected void postOpaquePreTranslucent", 1)[1].split("protected void finish", 1)[0]
    require("fbTranslucent:" in copy and "glBlitNamedFramebuffer:" in copy and "sipush        1280" in copy,
            "Iris no longer replaces the temporary depth attachment before water")

    config = (args.minecraft / "config/iris.properties").read_text(encoding="utf8")
    pack = "photon-voxy-outlines.zip"
    require(("shaderPack=" + pack) in config.splitlines(), "This preflight covers the Photon preset")
    with ZipFile(args.minecraft / "shaderpacks" / pack) as shader:
        manifest = shader.read("shaders/program/voxy.json").decode()
        fragment = shader.read("shaders/program/voxy_opaque.glsl").decode()
        require(re.search(r'"opaqueDrawBuffers"\s*:\s*\[\s*1\s*\]', manifest), "G-buffer location changed")
        require('excludeLodsFromVanillaDepth' in manifest and "encode_unit_vector" in fragment
                and "pack_unorm_2x8" in fragment, "Photon material contract changed")
    print("PASS Voxy 0.2.12-alpha pipeline, depth attachments, viewport, Photon layout (static preflight only)")


if __name__ == "__main__":
    main()
