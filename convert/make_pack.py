#!/usr/bin/env python3
"""Build a Vidzy model pack from precompiled QNN context binaries.

The app runs every Neodragon graph through ONNX Runtime's QNN execution provider. ORT does not
open a bare QNN context binary: it opens a tiny "EPContext" .onnx that names the binary and lists
the graph's inputs and outputs. This script writes one such wrapper per binary (the same thing
ORT's own gen_qnn_ctx_onnx_model.py does), and a manifest.json the app reads at runtime:

    manifest.json   id, version, chip, qairt, license, files [name, size, sha256],
                    graphs {name: {onnx, bin, inputs[], outputs[]}}
                    each input/output: name, dtype, shape, and for quantized tensors scale and
                    offset in QNN's encoding  real = (q + offset) * scale

Inputs:
  --bins     folder of context binaries, one graph each, named <graph>_v79.bin (the community
             build AbrahamPJ/neodragon-npu-s25u uses this naming; QAIRT 2.49, SM8750).
  --assets   folder of the host-side files from the community's export_app_assets.py and
             export_video_structure.py: pipeline_config.json, ssd1b_addembed.ndw, mmdit_temb.ndw,
             video_structure.json, video_structure.ndw, clip_vocab.json, clip_merges.txt,
             t5_unigram.tsv. They are copied into the pack as they are.
  --qairt    QAIRT SDK root. Its bin/x86_64-linux-clang/qnn-context-binary-utility reads each
             binary's graph inputs and outputs (names, types, shapes, quantization).
             Alternatively pass --json with pre-made utility output (<graph>_v79.json files).

  usage: python3 convert/make_pack.py --bins ctx/ --assets app_assets/ --qairt /opt/qairt/2.49 \
             --out pack/neodragon-sm8750 [--version 1]

Then copy the --out folder to a web server (the app's "download" field takes its URL) or onto
the phone (the app's "import from folder").

Requires: pip install onnx==1.17.*  (the wrapper must be IR 10..13: the phone's ORT 1.29 refuses
IR 14, which newer onnx writes by default; this script pins ir_version to 10).
"""
import argparse
import hashlib
import json
import shutil
import subprocess
import sys
from pathlib import Path

GRAPHS = ["cliplp", "clipg", "distilt5f", "ctxadaptfp16", "vaeenc", "mmdit_s0fs", "mmdit_s1fs",
          "mmdit_s2fs", "vaedecsn", "quicksrm2x", "clipl", "ssd1bunet", "ssd1bvaedec"]
ASSETS = ["pipeline_config.json", "ssd1b_addembed.ndw", "mmdit_temb.ndw", "video_structure.json",
          "video_structure.ndw", "clip_vocab.json", "clip_merges.txt", "t5_unigram.tsv"]

# QNN data types, by number (Qnn_DataType_t) and by name (the utility prints either, by version).
QNN_TYPES = {
    562: "float32", 534: "float16", 50: "int32", 306: "uint32", 1046: "uint16", 1032: "uint8",
    790: "int16", 776: "int8", 22: "int16", 8: "int8", 264: "uint8", 278: "uint16", 1288: "bool",
    "QNN_DATATYPE_FLOAT_32": "float32", "QNN_DATATYPE_FLOAT_16": "float16",
    "QNN_DATATYPE_INT_32": "int32", "QNN_DATATYPE_UINT_32": "uint32",
    "QNN_DATATYPE_UFIXED_POINT_16": "uint16", "QNN_DATATYPE_UFIXED_POINT_8": "uint8",
    "QNN_DATATYPE_SFIXED_POINT_16": "int16", "QNN_DATATYPE_SFIXED_POINT_8": "int8",
    "QNN_DATATYPE_INT_16": "int16", "QNN_DATATYPE_INT_8": "int8",
    "QNN_DATATYPE_UINT_16": "uint16", "QNN_DATATYPE_UINT_8": "uint8",
}
QUANTIZED = {1046, 1032, 790, 776, "QNN_DATATYPE_UFIXED_POINT_16", "QNN_DATATYPE_UFIXED_POINT_8",
             "QNN_DATATYPE_SFIXED_POINT_16", "QNN_DATATYPE_SFIXED_POINT_8"}


def sha256(p: Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def utility_json(binary: Path, qairt: Path | None, json_dir: Path | None, work: Path) -> dict:
    if json_dir is not None:
        return json.loads((json_dir / (binary.stem + ".json")).read_text())
    tool = qairt / "bin" / "x86_64-linux-clang" / "qnn-context-binary-utility"
    out = work / (binary.stem + ".json")
    subprocess.run([str(tool), "--context_binary", str(binary), "--json_file", str(out)], check=True)
    return json.loads(out.read_text())


def tensor_spec(t: dict) -> dict:
    info = t.get("info", t)
    dt = info["dataType"]
    if dt not in QNN_TYPES:
        sys.exit(f"unknown QNN data type {dt} on tensor {info.get('name')}")
    spec = {"name": info["name"], "dtype": QNN_TYPES[dt], "shape": [int(d) for d in info["dimensions"]]}
    if dt in QUANTIZED:
        q = info.get("quantizeParams", {})
        so = q.get("scaleOffset")
        if so is None:
            sys.exit(f"{spec['name']}: quantized tensor without a per-tensor scale/offset "
                     f"(per-channel encodings at graph boundaries are not supported)")
        spec["scale"] = float(so["scale"])
        spec["offset"] = float(so["offset"])
    return spec


def graph_specs(j: dict) -> tuple[str, list, list]:
    graphs = j.get("info", j)["graphs"]
    if len(graphs) != 1:
        sys.exit(f"expected one graph per binary, found {len(graphs)}")
    g = graphs[0].get("info", graphs[0])
    return g["graphName"], [tensor_spec(t) for t in g["graphInputs"]], [tensor_spec(t) for t in g["graphOutputs"]]


def onnx_type(dtype: str) -> int:
    from onnx import TensorProto as T
    # Java has no uint16 tensor type: uint16 graphs are declared int16 (same bytes on the NPU;
    # the app's Codec does the unsigned conversion). See Codec.javaType in Npu.kt.
    return {"float32": T.FLOAT, "float16": T.FLOAT16, "int32": T.INT32, "uint32": T.UINT32,
            "uint16": T.INT16, "int16": T.INT16, "uint8": T.UINT8, "int8": T.INT8, "bool": T.BOOL}[dtype]


def write_wrapper(path: Path, bin_name: str, graph_name: str, inputs: list, outputs: list, sdk: str):
    import onnx
    from onnx import helper
    node = helper.make_node(
        "EPContext", [i["name"] for i in inputs], [o["name"] for o in outputs], name=graph_name,
        domain="com.microsoft", embed_mode=0, ep_cache_context=bin_name, main_context=1,
        source="QNNExecutionProvider", partition_name=graph_name, ep_sdk_version=sdk)
    vi = lambda s: helper.make_tensor_value_info(s["name"], onnx_type(s["dtype"]), s["shape"])
    g = helper.make_graph([node], graph_name, [vi(i) for i in inputs], [vi(o) for o in outputs])
    m = helper.make_model(g, opset_imports=[helper.make_opsetid("", 17), helper.make_opsetid("com.microsoft", 1)],
                          producer_name="vidzy-make_pack")
    m.ir_version = 10
    onnx.save(m, str(path))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--bins", type=Path, required=True)
    ap.add_argument("--assets", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--qairt", type=Path)
    ap.add_argument("--json", type=Path, help="folder of qnn-context-binary-utility outputs instead of --qairt")
    ap.add_argument("--qairt-version", default="2.49")
    ap.add_argument("--version", default="1")
    ap.add_argument("--suffix", default="_v79", help="binary file name suffix after the graph name")
    a = ap.parse_args()
    if a.qairt is None and a.json is None:
        sys.exit("need --qairt (to run qnn-context-binary-utility) or --json")

    a.out.mkdir(parents=True, exist_ok=True)
    work = a.out / ".work"
    work.mkdir(exist_ok=True)
    manifest = {"id": "neodragon", "title": "Neodragon", "version": a.version, "chip": "sm8750",
                "qairt": a.qairt_version, "license": "BSD-3-Clause-Clear (Qualcomm AI Research; port by AbrahamPaulJ)",
                "files": [], "graphs": {}}
    files = []

    for name in GRAPHS:
        src = a.bins / f"{name}{a.suffix}.bin"
        if not src.exists():
            sys.exit(f"missing binary: {src}")
        graph_name, inputs, outputs = graph_specs(utility_json(src, a.qairt, a.json, work))
        bin_name, onnx_name = f"{name}.bin", f"{name}.onnx"
        dst = a.out / bin_name
        if not dst.exists() or dst.stat().st_size != src.stat().st_size:
            shutil.copyfile(src, dst)
        write_wrapper(a.out / onnx_name, bin_name, graph_name, inputs, outputs, f"v{a.qairt_version}")
        manifest["graphs"][name] = {"onnx": onnx_name, "bin": bin_name, "inputs": inputs, "outputs": outputs}
        files += [onnx_name, bin_name]
        print(f"{name:14s} {graph_name:24s} in {len(inputs):2d} out {len(outputs):2d}  "
              f"{dst.stat().st_size / 2**20:8.1f} MB")

    for asset in ASSETS:
        src = a.assets / asset
        if not src.exists():
            sys.exit(f"missing app asset: {src}")
        shutil.copyfile(src, a.out / asset)
        files.append(asset)

    for f in files:
        p = a.out / f
        manifest["files"].append({"name": f, "size": p.stat().st_size, "sha256": sha256(p)})
    (a.out / "manifest.json").write_text(json.dumps(manifest, indent=1, ensure_ascii=False))
    shutil.rmtree(work, ignore_errors=True)
    total = sum(f["size"] for f in manifest["files"])
    print(f"\npack ready: {a.out}  ({len(files)} files, {total / 2**30:.2f} GB)")


if __name__ == "__main__":
    main()
