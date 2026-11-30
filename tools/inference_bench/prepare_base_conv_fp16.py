"""Derive a standalone Conv-only FP16 graph from the base graph used by the Java runtime."""
from collections import Counter
import argparse
import hashlib
import json
from pathlib import Path


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="CPU-optimized production FP32 base model")
    parser.add_argument("output", type=Path, help="new experiment directory")
    args = parser.parse_args()
    import numpy as np
    import onnx
    from onnx import TensorProto, helper, numpy_helper

    model = onnx.load(args.source)
    graph = model.graph
    if {item.name for item in graph.input} != {"x", "noise_labels", "cond_0"}:
        raise ValueError("Expected the terrain base graph")
    conv = [node for node in graph.node if node.op_type == "Conv" and node.domain in ("", "ai.onnx")]
    if not conv:
        raise ValueError("No standard Conv nodes")
    initial = {item.name: item for item in graph.initializer}
    consumers = Counter(value for node in graph.node for value in node.input)
    conv_parameters = Counter(value for node in conv for value in node.input[1:])
    names = set(initial) | {value for node in graph.node for value in node.output}

    def unique(stem):
        while stem in names:
            stem += "_"
        names.add(stem)
        return stem

    floating = {value: key for key, value in TensorProto.DataType.items()}
    half = {}
    for name, count in conv_parameters.items():
        source = initial.get(name)
        if source is None or source.data_type != TensorProto.FLOAT:
            raise ValueError(f"Expected materialized FLOAT Conv parameter {name}")
        full = numpy_helper.to_array(source)
        converted = full.astype("<f2")
        if not np.isfinite(converted).all():
            raise ValueError(f"Conv parameter overflows FP16: {name}")
        shared = count != consumers[name] or any(item.name == name for item in list(graph.input) + list(graph.output))
        target = unique(name + "_conv_fp16") if shared else name
        item = numpy_helper.from_array(converted, target)
        if shared:
            graph.initializer.append(item)
        else:
            source.CopyFrom(item)
        half[name] = target

    nodes = []
    for node in graph.node:
        if node.op_type != "Conv" or node.domain not in ("", "ai.onnx"):
            nodes.append(node)
            continue
        activation, result = node.input[0], node.output[0]
        h_input, h_output = unique(activation + "_conv_input"), unique(result + "_conv_output")
        nodes.append(helper.make_node("Cast", [activation], [h_input], to=TensorProto.FLOAT16))
        node.input[0] = h_input
        for i in range(1, len(node.input)):
            node.input[i] = half[node.input[i]]
        node.output[0] = h_output
        nodes.append(node)
        nodes.append(helper.make_node("Cast", [h_output], [result], to=TensorProto.FLOAT))
    del graph.node[:]
    graph.node.extend(nodes)
    args.output.mkdir(parents=True, exist_ok=False)
    path = args.output / "base_conv_fp16.onnx"
    onnx.save(model, path)
    onnx.checker.check_model(str(path))
    receipt = {"sourceSha256": sha(args.source), "graphSha256": sha(path), "bytes": path.stat().st_size,
               "convNodes": len(conv), "convertedParameters": len(half),
               "outputTypes": [floating[item.type.tensor_type.elem_type] for item in graph.output]}
    (args.output / "conversion.json").write_text(json.dumps(receipt, indent=2), encoding="utf-8")
    print(receipt)


if __name__ == "__main__":
    main()
