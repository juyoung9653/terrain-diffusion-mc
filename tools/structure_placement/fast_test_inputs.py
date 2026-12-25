"""Audited dependencies and evidence for the offline structure placement checks."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import sys
import threading

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MOD = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
STRUCTURE = MOD / "world/structure"
DATA = ROOT / "common/src/main/resources/data"
CLIENT = "caches/neoformruntime/artifacts/minecraft_1.21.1_client.jar"
GSON = "caches/modules-2/files-2.1/com.google.code.gson/gson/*/*/gson-*.jar"
sys.path.insert(0, str(ROOT.parent / "실험자료/test-runner"))
try:
    import mc_test_runner as runner
finally:
    sys.path.pop(0)

# Drivers select files, toolchains and flags. If a driver changes, run it
# uncached until its selection logic is reviewed. Hash UTF-8 with LF here.
DRIVERS = {
    "run_tests.py": "7e571ac1b52434d2edad5fb5c2340c245355a8e5749d757b8dff229dff569ede",
    "run_village_tests.py": "fe72c72928979be651683b896a4a12510d13deb1eefb59472f07066900f713fe",
    "run_height_cache_tests.py": "d9095e7129963e6995e3387c6693ffb6a8e8bbcddcd4f5a7f79d40823cb16e33",
    "run_foundation_support_tests.py": "c5503229e68cd97198c3c45e606cb9da9abc5ca282cd606a3935d4e503b441f0",
    "run_component_tests.py": "c36fd40175014dbccee83b99f97458d7963258da9de7d864eb22cf9950054d74",
    "run_site_compatibility_tests.py": "3e15bfc4ab7a7d1a1545fa3f572e268a39439c6706ddb4c51b12cf941d5f5607",
    "run_lush_ruins_tests.py": "01e79d60a78b80bb4dcf6a9159dbfcaa775cdc87145def75927f3304a81df098",
    "run_instance_structure_compat_tests.py": "0cf3729d993290be84f4701d95b99bab43f1fb5a95c6b077087120c41a55503c",
    "run_lush_ruins_data_tests.py": "b81e52a6512363bf924cd230dfbdd19118d13e02469bffca3f14679b81af5b02",
    "test_basic_villages.py": "5c7b00129caf9de70b2ce7ea45cc2070df20247aeab6abd3b4713143534ff510",
    "test_config.py": "1014864b817286132d81986a45bbefb3a1b53e72637bed42171390de53a9fefa",
    "run_moss_tests.py": "444021ca7f4c5328b2f67ccbd31b06dc25a8532968d961a1bbcb3c71962cd685",
    "run_preflight_tests.py": "9a974b4b6f0e1888ea4a960a63315e3c3eed22c7e89f7139f10e277709db9b0b",
    "java_test_support.py": "9fd5c908e8d39b05607fcb16e3ee096d76d0b0f5307c4dee6d387379df8d713b",
    "inspect_template.py": "16d50f01e6cd1732f79b4d80db790a27d2a49b813aac083e5537eb970abc2f91",
    "generate_basic_villages.py": "19680a28d957eaab82a88abf8a8e23421f86ddac27a5502e108c087ad1ca166e",
}

# Java harness, production sources, required completion text(s).
TESTS = {
    "placement": ("PlacementGeometry", ["PlacementGeometry"], ["PlacementGeometryTest:", "assertions passed"]),
    "village": ("VillageDistribution", ["PlacementGeometry", "VillageDistributionGeometry"],
                ["VillageDistributionTest:", "assertions passed"]),
    "height-cache": ("StructureHeightCache", ["StructureHeightCache"], ["PASS StructureHeightCacheTest"]),
    "foundation-support": ("FoundationSupport", ["FoundationSupport"], ["FoundationSupportTest: PASS"]),
    "component": ("ComponentGeometry", ["PlacementGeometry", "ComponentGeometry"],
                  ["ComponentGeometryTest:", "assertions passed"]),
    "structure-site": ("StructureSiteCompatibility", ["StructureSiteCompatibility"], ["PASS: Better Ocean Monuments"]),
    "lush-ruins": ("LushCaveRuinsCompatibility", ["LushCaveRuinsCompatibility"],
                   ["LushCaveRuinsCompatibilityTest: PASS", "LushCaveRuinsIntegrationTest: PASS"]),
    "instance-compat": ("InstanceStructureCompatibility", ["InstanceStructureCompatibility"],
                        ["InstanceStructureCompatibilityTest: PASS", "InstanceStructureCompatibilityIntegrationTest: PASS"]),
    "lush-ruins-data": ("LushCaveRuinsLegacyData", ["LushCaveRuinsLegacyData"], ["LushCaveRuinsLegacyDataTest: PASS"]),
    "config": ("StructureConfig", [], ["PASS: config inheritance"]),
    "moss": ("MossProcessorGeometry", ["MossProcessorGeometry"], ["MossProcessorGeometryTest:", "assertions passed"]),
    "preflight": ("PreflightControl", ["PlacementGeometry", "StructurePreflightControl"], ["PreflightControlTest: PASS"]),
}
JBR = {"lush-ruins", "instance-compat", "lush-ruins-data"}


def village_files():
    base = DATA / "terrain-diffusion-mc"
    yield DATA / "minecraft/tags/worldgen/structure/village.json"
    yield base / "worldgen/structure_set/basic_villages.json"
    for kind in ("plains", "desert", "savanna", "snowy", "taiga"):
        yield base / f"worldgen/structure/basic_village_{kind}.json"
        yield base / f"tags/worldgen/biome/has_structure/basic_village_{kind}.json"
    for sub, mask in (("worldgen/template_pool", "*.json"), ("structure", "*.nbt")):
        folder = base / sub / "basic_village"
        if not folder.is_dir():
            raise FileNotFoundError(folder)
        yield from folder.rglob(mask)


def java_files(name, caches, streams):
    harness, classes, _ = TESTS[name]
    yield HERE / (harness + "Test.java")
    for source in classes:
        yield STRUCTURE / (source + ".java")
    if name == "component":
        base = DATA / "terrain-diffusion-mc/structure/basic_village"
        yield base / "savanna/houses/savanna_cartographer_1.nbt"
        yield base / "taiga/taiga_decoration_4.nbt"
    if name in ("lush-ruins", "instance-compat"):
        stubs = list((HERE / "compat_stubs").rglob("*.java"))
        if not stubs:
            raise FileNotFoundError(HERE / "compat_stubs")
        yield from stubs
        yield STRUCTURE / "StructurePlacementRuntime.java"
        yield STRUCTURE / "StructureReservations.java"
        yield MOD / "mixin/ChunkGeneratorStructureStateMixin.java"
        if name == "instance-compat":
            yield MOD / "world/FastLocateCommand.java"
    if name == "config":
        yield MOD / "platform/PlatformPaths.java"
        yield MOD / "config/StructurePlacementConfig.java"
    if name in ("config", "moss", "lush-ruins-data"):
        # Use each driver's first-match ordering, not the newest artifact.
        gson = next((p for cache in caches for p in cache.glob(GSON)), None)
        if gson is None:
            raise FileNotFoundError("Gson JAR")
        yield gson
    if name == "moss":
        client = next((root / CLIENT for root in caches if (root / CLIENT).exists()), None)
        if client is None:
            raise FileNotFoundError(CLIENT)
        yield client
    if name == "preflight":
        if streams is None:
            raise FileNotFoundError("--streams-jar")
        yield streams


def java_tools(name):
    default = "C:/Program Files/Android/Android Studio/jbr" if name in JBR else "C:/Program Files/Java/jdk-21"
    home = Path(os.environ.get("JAVA_HOME", default))
    if not home.is_absolute():
        home = ROOT / home
    suffix = ".exe" if os.name == "nt" or name == "lush-ruins-data" else ""
    result = [home / "bin" / (tool + suffix) for tool in ("java", "javac")]
    result.extend([home / "release", home / "lib/modules"])
    if name in JBR:
        result.append(home / "lib/ct.sym")
    for item in ("bin/server/jvm.dll", "lib/server/libjvm.so", "lib/server/libjvm.dylib"):
        if (home / item).is_file():
            result.append(home / item)
    return result


class Inventory:
    """Share large tool hashes across workers in one invocation, never across runs."""
    def __init__(self, caches):
        self.caches = caches
        self._lock = threading.Lock()
        self._hashes = {}

    def tool(self, path, phase):
        path = path.resolve(strict=True)
        info = path.stat()
        stamp = (phase, path, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)
        with self._lock:
            if stamp not in self._hashes:
                self._hashes[stamp] = runner.sha256(path)
            return self._hashes[stamp]

    def request(self, check, argv, streams, phase="before"):
        name = check.id
        if name not in TESTS and name != "basic-villages":
            return None
        expected = [sys.executable, str(HERE / check.script)]
        if name == "basic-villages":
            expected = [sys.executable, "-m", "tools.structure_placement.test_basic_villages"]
        elif name == "preflight":
            expected.append(str(streams))
        if argv != expected:
            return None
        drivers = [HERE / check.script]
        if name in ("component", "basic-villages"):
            drivers.append(HERE / "inspect_template.py")
        if name == "basic-villages":
            drivers.append(HERE / "generate_basic_villages.py")
        elif name not in ("config", "moss", "preflight", "lush-ruins-data"):
            drivers.append(HERE / "java_test_support.py")
        if any(hashlib.sha256(p.read_text(encoding="utf8").encode()).hexdigest() != DRIVERS.get(p.name)
               for p in drivers):
            return None
        if os.getenv("PYTHONOPTIMIZE", "0") not in ("", "0"):
            raise ValueError("PYTHONOPTIMIZE 설정으로 필수 검증이 생략됩니다")
        if os.getenv("PYTHONPATH") or os.getenv("PYTHONHOME"):
            return None
        files = [*drivers, HERE / "run_fast_tests.py", Path(__file__), Path(runner.__file__)]
        tools = [Path(sys.executable)]
        env = ["PYTHONUTF8", "PYTHONIOENCODING", "PYTHONHASHSEED", "LANG", "LC_ALL", "TZ"]
        if name == "basic-villages":
            files.extend(village_files())
            env.extend(["MINECRAFT_1_21_1_CLIENT_JAR", "EPIC_VILLAGES_JAR"])
            official = Path(os.getenv(env[-2], ROOT / ".gradle-user-home" / CLIENT))
            if not official.is_absolute():
                official = ROOT / official
            if not official.is_file() and env[-2] not in os.environ:
                return None  # vanilla integration would be skipped
            files.append(official)
            if epic := os.getenv("EPIC_VILLAGES_JAR"):
                files.append(ROOT / epic)
        else:
            if any(os.getenv(k) for k in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS",
                                          "_JAVA_OPTIONS", "CLASSPATH")):
                return None  # arbitrary agents, classpaths or argument files
            env.append("JAVA_HOME")
            files.extend(java_files(name, self.caches, streams))
            tools.extend(java_tools(name))
        return dict(id=name, command=argv, cwd=str(ROOT), python=sys.version, platform=sys.platform,
                    environment={k:os.getenv(k) for k in env}, sources=runner.fingerprint(files),
                    tools={str(p):self.tool(p, phase) for p in tools})


def success(name, path):
    data = path.read_text(encoding="utf8", errors="replace")
    if any(bad in data for bad in ("AccessDeniedException", "Traceback (most recent call last)", "AssertionError")):
        return False
    if name == "basic-villages":
        expected = "OK" if os.getenv("EPIC_VILLAGES_JAR") else "OK (skipped=1)"
        return re.search(r"Ran 11 tests? in ", data) is not None and data.rstrip().endswith(expected)
    return all(marker in data for marker in TESTS[name][2])


class ChildFailed(Exception):
    """Keep the child's original nonzero exit code in the aggregate report."""


def execute(check, argv, streams, report_dir, inventory, launch, *, force, plan, require_report):
    """Reuse only the exact successful process and its intact output."""
    name = check.id
    log = report_dir / f"{name}.log"
    inputs = inventory.request(check, argv, streams)
    if inputs is None:
        if plan:
            return dict(status="planned", reason="검사 입력 범위를 확정할 수 없어 매번 실행합니다")
        return dict(status="uncached", exit_code=launch())
    signature = runner.key(inputs)

    def action():
        code = launch()
        if code != 0:
            raise ChildFailed(code)
        if inventory.request(check, argv, streams, "after") != inputs:
            raise RuntimeError("검사 중 소스 또는 의존성이 바뀌었습니다")
        return dict(id=name, inputs=signature, command=argv, log=str(log), exit_code=code, sha256=runner.sha256(log))

    def validate(source):
        try:
            path = Path(source["log"])
            if (path.name != log.name or path.resolve().parent.parent != report_dir.parent.resolve()
                    or source["id"] != name or source["inputs"] != signature or source["command"] != argv
                    or source["exit_code"] != 0 or source["sha256"] != runner.sha256(path) or not success(name, path)):
                return False
            if require_report and path != log:
                report = json.loads((path.parent / "report.json").read_bytes())
                rows = [row for row in report["results"] if row["id"] == name]
                if len(rows) != 1:
                    return False
                row = rows[0]
                return (row["status"] == "passed" and row["exit_code"] == 0 and row["log"] == str(path)
                        and row["verification"] == "ran" and row["source_log"] == str(path)
                        and row["command"] == argv and row["input_key"] == signature and row["log_sha256"] == source["sha256"])
            return True
        except (OSError, ValueError, TypeError, KeyError):
            return False

    try:
        result = runner.execute(store=report_dir.parent / "verified", family="structure-fast/" + name, kind="check",
                                inputs=inputs, action=action, validate=validate, force=force, plan=plan)
    except ChildFailed as exc:
        return dict(status="ran", exit_code=exc.args[0])
    source = result["source"]
    out = dict(status=result["status"], input_key=signature)
    if source:
        out.update(log_sha256=source["sha256"], source_log=source["log"])
    if result["status"] == "reused":
        data = Path(source["log"]).read_bytes()
        if hashlib.sha256(data).hexdigest() != source["sha256"]:
            raise RuntimeError("재사용 중 이전 검사 로그가 바뀌었습니다")
        with log.open("xb") as output:
            output.write(data)
    return out
