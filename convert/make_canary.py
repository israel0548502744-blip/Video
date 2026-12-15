"""Builds the NPU canary shipped inside the APK (app/src/main/assets/canary/).

A small transformer-like block (MatMul, LayerNorm, SiLU, MatMul, Softmax) with fixed weights.
It is compiled for the S25's NPU exactly like the model packs (compile_npu.py: onnxruntime-qnn,
HTP v79 / SM8750, CPU fallback off), and its fp32 CPU output is stored next to it. On the phone
the app runs it on the NPU and compares: this proves ONNX Runtime + QNN reach the NPU, and gives
the benchmark a load/run time even before a model pack is downloaded.

  python make_canary.py out_dir            # then: python compile_npu.py out_dir/canary.onnx out_dir --suffix _sm8750
"""
import os
import sys

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
import onnxruntime as ort

T, D, O = 128, 512, 256


def build(path):
    rng = np.random.default_rng(7)
    w1 = (rng.standard_normal((D, D)) / np.sqrt(D)).astype(np.float32)
    b1 = (rng.standard_normal(D) * 0.02).astype(np.float32)
    g = np.ones(D, np.float32)
    beta = np.zeros(D, np.float32)
    w2 = (rng.standard_normal((D, O)) / np.sqrt(D)).astype(np.float32)
    inits = [numpy_helper.from_array(a, n) for a, n in [(w1, "w1"), (b1, "b1"), (g, "g"), (beta, "beta"), (w2, "w2")]]
    nodes = [
        helper.make_node("MatMul", ["x", "w1"], ["h0"]),
        helper.make_node("Add", ["h0", "b1"], ["h1"]),
        helper.make_node("LayerNormalization", ["h1", "g", "beta"], ["h2"], axis=-1, epsilon=1e-5),
        helper.make_node("Sigmoid", ["h2"], ["s"]),
        helper.make_node("Mul", ["h2", "s"], ["h3"]),
        helper.make_node("MatMul", ["h3", "w2"], ["h4"]),
        helper.make_node("Softmax", ["h4"], ["y"], axis=-1),
    ]
    graph = helper.make_graph(nodes, "canary",
                              [helper.make_tensor_value_info("x", TensorProto.FLOAT, [1, T, D])],
                              [helper.make_tensor_value_info("y", TensorProto.FLOAT, [1, T, O])], inits)
    m = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)])
    m.ir_version = 8
    onnx.checker.check_model(m)
    onnx.save(m, path)


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    path = os.path.join(out, "canary.onnx")
    build(path)
    x = np.random.default_rng(11).standard_normal((1, T, D)).astype(np.float32)
    y = ort.InferenceSession(path, providers=["CPUExecutionProvider"]).run(None, {"x": x})[0]
    x.tofile(os.path.join(out, "canary_in.f32"))
    y.astype(np.float32).tofile(os.path.join(out, "canary_ref.f32"))
    print("canary", x.shape, "->", y.shape, "max", float(y.max()))


if __name__ == "__main__":
    main()
