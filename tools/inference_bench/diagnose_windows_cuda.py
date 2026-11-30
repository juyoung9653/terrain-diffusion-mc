"""Report Windows CUDA 12 / cuDNN 9 DLL candidates and the provider recorded by TD."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re


LIBRARIES = ("cudart64_12.dll", "cublas64_12.dll", "cublasLt64_12.dll", "cudnn64_9.dll")
PROVIDER = re.compile(r"Terrain diffusion inference:\s*(CUDA|DirectML|CoreML|CPU)\b", re.IGNORECASE)
LOAD_ERROR = re.compile(r"LoadLibrary(?:Ex)?[^\r\n]{0,110}?error\s*(\d+)", re.IGNORECASE)


def diagnose(search_path: str, log: str = "") -> dict:
    directories = []
    seen = set()
    for item in search_path.split(";"):
        item = item.strip().strip('"')
        if not item:
            continue
        path = Path(os.path.expandvars(item)).resolve()
        if path not in seen:
            seen.add(path)
            directories.append(path)

    libraries = {}
    for name in LIBRARIES:
        copies = [str(folder / name) for folder in directories if (folder / name).is_file()]
        status = "missing" if not copies else "multiple" if len(copies) > 1 else "present"
        libraries[name] = {"status": status, "candidatesInPathOrder": copies}
    providers = [match.group(1) for match in PROVIDER.finditer(log)]
    return {"searchScope": "supplied Windows PATH", "libraries": libraries,
            "providerFromLog": providers[-1] if providers else None,
            "loadLibraryErrorCodes": sorted({int(match.group(1)) for match in LOAD_ERROR.finditer(log)})}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", type=Path, help="Minecraft latest.log from the matching launch")
    parser.add_argument("--path", default=os.environ.get("PATH", ""), help="PATH as seen by that launcher or JVM")
    parser.add_argument("--output", type=Path, help="optional JSON output file")
    args = parser.parse_args()
    log = args.log.read_text(encoding="utf-8", errors="replace") if args.log else ""
    result = json.dumps(diagnose(args.path, log), ensure_ascii=False, indent=2) + "\n"
    if args.output:
        args.output.write_text(result, encoding="utf-8")
    else:
        print(result, end="")


if __name__ == "__main__":
    main()
