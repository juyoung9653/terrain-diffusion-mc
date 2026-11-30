"""Exercise the real asset manager through its bundled manifest, using a local HTTP server."""
import argparse
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[2]
PAYLOAD = bytes(range(251)) * 101
DIGEST = hashlib.sha256(PAYLOAD).hexdigest()
PREFIX = 1201
OLD_ASSET = b"previous local model"

class FixtureServer(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        mode = self.path.strip("/")
        header = self.headers.get("Range")
        self.server.requests.append(header)
        size = len(PAYLOAD)
        start = int(header[6:-1]) if header else 0
        if mode == "offline" or (mode == "reject" and header):
            self.send_response(503 if mode == "offline" else 416)
            self.end_headers()
            return
        if mode == "bad-range" and header:
            self.send_response(206)
            self.send_header("Content-Range", f"bytes 0-2/{size}")
            self.end_headers()
            self.wfile.write(PAYLOAD[:3])
            return
        if mode == "disconnect":
            self.send_response(200)
            self.send_header("Content-Length", str(size))
            self.end_headers()
            self.wfile.write(PAYLOAD[:PREFIX])
            return
        if mode == "ignore":
            start = 0
        ranged = bool(header) and mode != "ignore"
        end = min(size, start + 4000) if ranged and mode == "segments" else size
        self.send_response(206 if ranged else 200)
        self.send_header("Content-Length", str(end - start))
        if ranged:
            self.send_header("Content-Range", f"bytes {start}-{end - 1}/{size}")
        self.end_headers()
        self.wfile.write(PAYLOAD[start:end])

def main():
    options = argparse.ArgumentParser(description=__doc__)
    options.add_argument("--java-home", type=Path, required=True)
    options.add_argument("--gson", type=Path, required=True)
    options.add_argument("--slf4j", type=Path, required=True)
    args = options.parse_args()
    ext = ".exe" if os.name == "nt" else ""
    cp = os.pathsep.join(str(p.resolve()) for p in (args.gson, args.slf4j))
    work_root = ROOT / "build/onnx-asset-test"
    work_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work_root) as tmp, ThreadingHTTPServer(("127.0.0.1", 0), FixtureServer) as server:
        work = Path(tmp)
        classes = work / "classes"
        classes.mkdir()
        config = work / "TerrainDiffusionConfig.java"
        config.write_text("""package com.github.xandergos.terraindiffusionmc.config;
            public class TerrainDiffusionConfig {
                public static boolean validateModel() { return !Boolean.getBoolean("test.customModel"); }
                public static String decoderPrecision() { return "fp32"; }
            }""", encoding="utf-8")
        platform = work / "PlatformPaths.java"
        platform.write_text("""package com.github.xandergos.terraindiffusionmc.platform;
            public class PlatformPaths {
                public static java.nio.file.Path gameDir() { return java.nio.file.Path.of(System.getProperty("test.game")); }
            }""", encoding="utf-8")
        runner = work / "Fetch.java"
        runner.write_text("""import com.github.xandergos.terraindiffusionmc.pipeline.ModelAssetManager;
            class Fetch { public static void main(String[] args) {
                ModelAssetManager.ensureAssetsReady();
                if (args.length == 1 && !args[0].equals(ModelAssetManager.decoderIdentity()))
                    throw new AssertionError("unexpected active decoder " + ModelAssetManager.decoderIdentity());
            } }""", encoding="utf-8")
        prod = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline/ModelAssetManager.java"
        subprocess.run([args.java_home / "bin" / ("javac" + ext), "--release", "21", "-d", classes, "-cp", cp,
                        prod, config, platform, runner], check=True)
        server.requests = []
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()

        def prepare(game, mode, asset_name="model.onnx"):
            game.mkdir(exist_ok=True)
            manifest = {"repositorySlug": "test/local", "revision": "fixture", "assets": {
                asset_name: {"sha256": DIGEST, "sizeBytes": len(PAYLOAD),
                               "url": f"http://127.0.0.1:{server.server_port}/{mode}"}}}
            (game / "model-assets-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            directory = game / "terrain-diffusion-models"
            directory.mkdir(exist_ok=True)
            return directory / asset_name, directory / (asset_name + "." + DIGEST + ".part")

        def launch(game, expected_decoder=None, custom=False):
            return subprocess.Popen([args.java_home / "bin" / ("java" + ext), "-Dtest.game=" + str(game),
                                     "-Dtest.customModel=" + str(custom).lower(), "-cp",
                                     os.pathsep.join((str(game), str(classes), cp)), "Fetch",
                                     *([expected_decoder] if expected_decoder is not None else [])],
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)

        def finish(process, should_pass=True):
            output, _ = process.communicate(timeout=30)
            if (process.returncode == 0) != should_pass:
                raise AssertionError(output)

        try:
            for mode in ("resume", "ignore", "reject", "bad-range", "segments", "bad-prefix", "complete", "offline"):
                game = work / mode
                target, part = prepare(game, mode)
                target.write_bytes(OLD_ASSET)
                prefix = b"x" * PREFIX if mode == "bad-prefix" else PAYLOAD[:PREFIX]
                part.write_bytes(PAYLOAD if mode == "complete" else prefix)
                server.requests.clear()
                finish(launch(game), mode != "offline")
                if mode == "offline":
                    assert target.read_bytes() == OLD_ASSET and part.read_bytes() == prefix
                    continue
                assert target.read_bytes() == PAYLOAD and not part.exists(), mode
                if mode == "complete":
                    assert not server.requests
                else:
                    assert server.requests[0] == f"bytes={PREFIX}-"
                    if mode in ("reject", "bad-range", "bad-prefix"):
                        assert server.requests == [f"bytes={PREFIX}-", None]
                    if mode == "segments":
                        assert len(server.requests) > 2 and all(server.requests)
            game = work / "interrupted"
            target, part = prepare(game, "disconnect")
            target.write_bytes(OLD_ASSET)
            finish(launch(game), False)
            assert target.read_bytes() == OLD_ASSET and part.read_bytes() == PAYLOAD[:PREFIX]
            prepare(game, "resume")
            server.requests.clear()
            processes = [launch(game), launch(game)]
            for process in processes:
                finish(process)
            assert target.read_bytes() == PAYLOAD and not part.exists()
            assert server.requests == [f"bytes={PREFIX}-"], server.requests
            print("PASS model downloads: resumable, segmented, ignored/invalid range, corrupt/complete partials, offline, concurrent publication")
            game = work / "decoder"
            target, _ = prepare(game, "offline", "decoder_model.onnx")
            target.write_bytes(PAYLOAD)
            server.requests.clear()
            finish(launch(game, "fp32:" + DIGEST))
            target.write_bytes(OLD_ASSET)
            finish(launch(game, "fp32:" + hashlib.sha256(OLD_ASSET).hexdigest(), custom=True))
            assert not server.requests and target.read_bytes() == OLD_ASSET
            print("PASS active FP32 decoder identity for verified stock and custom local graphs")
        finally:
            server.shutdown()
            thread.join()

if __name__ == "__main__":
    main()
