"""Compare CUDA decoder transfers, device buffers, graphs and NHWC on real captured inputs."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import statistics
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--mode", choices=("host", "bound", "graph"), required=True)
    parser.add_argument("--nhwc", action="store_true")
    parser.add_argument("--repeat", type=int, default=5)
    args = parser.parse_args()
    import numpy as np
    import onnxruntime as ort

    capture = json.loads(args.manifest.read_text(encoding="utf-8"))
    with args.model.open("rb") as stream:
        model_hash = hashlib.file_digest(stream, "sha256").hexdigest()
    if model_hash != capture["modelSha256"] or args.repeat < 1:
        raise ValueError("Expected the captured decoder and a positive repeat count")
    args.output.mkdir(parents=True, exist_ok=False)
    options = ort.SessionOptions()
    options.enable_profiling = True
    options.profile_file_prefix = str(args.output.resolve() / "profile")
    provider = {"arena_extend_strategy": "kSameAsRequested", "cudnn_conv_algo_search": "HEURISTIC",
                "do_copy_in_default_stream": "1"}
    if args.nhwc:
        provider["prefer_nhwc"] = "1"
    if args.mode == "graph":
        provider["enable_cuda_graph"] = "1"
    session = ort.InferenceSession(str(args.model), options, providers=[("CUDAExecutionProvider", provider)])
    if session.get_providers()[0] != "CUDAExecutionProvider":
        raise RuntimeError(f"CUDA did not start: {session.get_providers()}")
    session.disable_fallback()
    directory = args.manifest.parent
    cases = [(case["id"], {"x": np.fromfile(directory / case["x"], "<f4").reshape(capture["shape"]),
                            "noise_labels": np.fromfile(directory / case["noiseLabels"], "<f4")})
             for case in capture["cases"]]
    output_name = session.get_outputs()[0].name
    device = {}
    if args.mode != "host":
        binding = session.io_binding()
        for name, array in cases[0][1].items():
            device[name] = ort.OrtValue.ortvalue_from_numpy(array, "cuda", 0)
            binding.bind_ortvalue_input(name, device[name])
        output = ort.OrtValue.ortvalue_from_shape_and_type([1, 1, *capture["shape"][2:]], np.float32, "cuda", 0)
        binding.bind_ortvalue_output(output_name, output)
    timings, inner, hashes = [], [], {}
    first_ms = None
    for iteration in range(args.repeat + 1):
        for case_id, arrays in cases:
            started = time.perf_counter_ns()
            if args.mode == "host":
                result = session.run([output_name], arrays)[0]
                compute_ms = None
            else:
                for name, array in arrays.items():
                    device[name].update_inplace(array)
                binding.synchronize_inputs()
                on_device_start = time.perf_counter_ns()
                session.run_with_iobinding(binding)
                binding.synchronize_outputs()
                compute_ms = (time.perf_counter_ns() - on_device_start) / 1e6
                result = output.numpy()
            elapsed = (time.perf_counter_ns() - started) / 1e6
            if first_ms is None:
                first_ms = elapsed
            if iteration:
                timings.append(elapsed)
                if compute_ms is not None:
                    inner.append(compute_ms)
            if not np.isfinite(result).all():
                raise ValueError(f"Nonfinite decoder result for {case_id}")
            digest = hashlib.sha256(result.tobytes()).hexdigest()
            if hashes.setdefault(case_id, digest) != digest:
                raise ValueError(f"Decoder output changed at identical input: {case_id}")
            if iteration == 0:
                result.tofile(args.output / (case_id + ".bin"))
    profile = Path(session.end_profiling())
    nodes, node_us = Counter(), Counter()
    for event in json.loads(profile.read_text(encoding="utf-8")):
        meta = event.get("args", {})
        if event.get("cat") == "Node" and event["name"].endswith("_kernel_time"):
            key = str(meta.get("provider", "unknown"))
            if "memcpy" in str(meta.get("op_name", "")).lower():
                key += "/Memcpy"
            nodes[key] += 1
            node_us[key] += event.get("dur", 0)
    if not any(key.startswith("CUDAExecutionProvider") for key in nodes):
        raise ValueError("No CUDA kernel was measured")
    receipt = {"modelSha256": model_hash, "captureSha256": hashlib.sha256(args.manifest.read_bytes()).hexdigest(),
               "mode": args.mode, "onnxruntime": ort.__version__, "providers": session.get_provider_options(),
               "firstMilliseconds": first_ms, "medianMilliseconds": statistics.median(timings),
               "p95Milliseconds": float(np.percentile(timings, 95)),
               "deviceOnlyMedianMilliseconds": statistics.median(inner) if inner else None,
               "callsTimed": len(timings), "kernelEvents": nodes, "profileMicroseconds": node_us, "outputs": hashes}
    (args.output / "result.json").write_text(json.dumps(receipt, indent=2), encoding="utf-8")
    print(args.output / "result.json")


if __name__ == "__main__":
    main()
