"""Measure a base graph on latent/noise/58-channel conditioning captured from WorldPipeline."""
import argparse
import hashlib
import json
from pathlib import Path
import statistics
import subprocess
import time


def gpu_memory():
    process = subprocess.run(["nvidia-smi", "--query-gpu=memory.used", "--format=csv,noheader,nounits", "-i", "0"],
                             capture_output=True, text=True, check=True)
    return int(process.stdout.strip())


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model",type=Path)
    parser.add_argument("capture",type=Path)
    parser.add_argument("output",type=Path)
    parser.add_argument("--repeat",type=int,default=9)
    args=parser.parse_args()
    import numpy as np
    import onnxruntime as ort

    if args.repeat < 1:
        raise ValueError("repeat must be positive")
    args.output.mkdir(parents=True,exist_ok=False)
    before=gpu_memory()
    with args.model.open("rb") as stream:
        graph=hashlib.file_digest(stream,"sha256").hexdigest()
    opts={"cudnn_conv_algo_search":"HEURISTIC","arena_extend_strategy":"kSameAsRequested","do_copy_in_default_stream":"1"}
    session=ort.InferenceSession(str(args.model),providers=[("CUDAExecutionProvider",opts)])
    session.disable_fallback()
    if session.get_providers()[0]!="CUDAExecutionProvider":
        raise ValueError("CUDA provider unavailable")
    rows={}
    for batch in (1,4):
        def data(suffix,shape):
            return np.fromfile(args.capture/f"base-{batch}-{suffix}.f32","<f4").reshape(shape)
        feed={"x":data("x",(batch,5,64,64)),"noise_labels":data("label",(batch,)),"cond_0":data("cond",(batch,58))}
        expected=session.run(None,feed)[0]
        if not np.isfinite(expected).all():
            raise ValueError(f"Nonfinite output in batch {batch}")
        expected.tofile(args.output/f"batch-{batch}.f32")
        times=[]
        for _ in range(args.repeat):
            start=time.perf_counter_ns()
            result=session.run(None,feed)[0]
            times.append((time.perf_counter_ns()-start)/1e6)
            if not np.array_equal(expected.view("u4"),result.view("u4")):
                raise ValueError(f"Unstable output in batch {batch}")
        rows[batch]={"medianMs":statistics.median(times),"p95Ms":float(np.percentile(times,95)),
                     "deviceUsedMiB":gpu_memory(),"inputs":{k:hashlib.sha256(v.tobytes()).hexdigest() for k,v in feed.items()}}
    receipt={"modelSha256":graph,"onnxruntime":ort.__version__,"idleDeviceUsedMiB":before,"batches":rows}
    (args.output/"result.json").write_text(json.dumps(receipt,indent=2),encoding="utf-8")
    print(args.output/"result.json")


if __name__=="__main__":
    main()
