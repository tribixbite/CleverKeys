"""Host-side timing: IndicSwipe-v2 Hindi encoder+decoder (FP32 as published, and an FP16
conversion) against the shipped CleverKeys CTC encoder. Python onnxruntime on the dev phone,
random inputs, fixed step counts. Relative numbers only; the box is not quiet.

usage: bench.py <pylib> <hindi.zip> <cleverkeys_encoder.onnx> <outdir>
"""
import sys, os, time, zipfile, statistics, subprocess

pylib, hindi_zip, ck_path, outdir = sys.argv[1:5]
sys.path.append(pylib)  # appended, so nothing there can shadow an installed module
import numpy as np
import onnx
import onnxruntime as ort
from onnxconverter_common import float16

os.makedirs(outdir, exist_ok=True)
z = zipfile.ZipFile(hindi_zip)
models = {}
for name in ("encoder.onnx", "decoder.onnx"):
    raw = z.read(name)
    models[("fp32", name)] = raw
    try:
        m16 = float16.convert_float_to_float16(onnx.load_from_string(raw), keep_io_types=True)
        # torch exports Cast(to=FLOAT) nodes inside attention; the converter leaves their
        # target type alone, which no longer type-checks. Retarget every such Cast except the
        # ones the converter itself added at the graph boundary (keep_io_types).
        io_names = {v.name for v in m16.graph.input} | {v.name for v in m16.graph.output}
        for node in m16.graph.node:
            if node.op_type == "Cast" and not (set(node.input) | set(node.output)) & io_names:
                for a in node.attribute:
                    if a.name == "to" and a.i == onnx.TensorProto.FLOAT:
                        a.i = onnx.TensorProto.FLOAT16
        models[("fp16", name)] = m16.SerializeToString()
    except Exception as e:  # report, do not hide
        print("FP16 conversion failed for", name, repr(e)[:300])
for k, v in models.items():
    print("model", k, len(v), "bytes")


def session(raw, threads, xnn=False):
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    so.inter_op_num_threads = 1
    so.log_severity_level = 3
    providers = (["XnnpackExecutionProvider"] if xnn else []) + ["CPUExecutionProvider"]
    return ort.InferenceSession(raw, so, providers=providers)


rng = np.random.default_rng(0)
traj = rng.standard_normal((1, 150, 6)).astype(np.float32) * 0.1
keys = rng.integers(4, 30, (1, 150)).astype(np.int64)
src_mask = np.zeros((1, 150), dtype=bool)


def indic_run(enc, dec, steps):
    """What SwipeDecoder.decodeDetailed does at beamWidth 1: one encoder run, then one full
    20-token decoder run per generated character (no cache)."""
    t0 = time.perf_counter()
    mem = enc.run(None, {"trajectory_features": traj, "nearest_keys": keys, "src_mask": src_mask})[0]
    t1 = time.perf_counter()
    toks = np.zeros((1, 20), dtype=np.int64)
    toks[0, 0] = 2
    tmask = np.ones((1, 20), dtype=bool)
    for s in range(steps):
        tmask[0, : s + 1] = False
        logits = dec.run(None, {"memory": mem, "target_tokens": toks, "src_mask": src_mask, "target_mask": tmask})[0]
        toks[0, s + 1] = 4 + int(np.argmax(logits[0, s, 4:]))
    t2 = time.perf_counter()
    return (t1 - t0) * 1e3, (t2 - t1) * 1e3


ck_raw = open(ck_path, "rb").read()
ck_model = onnx.load_from_string(ck_raw)
init = {i.name for i in ck_model.graph.initializer}
ck_feed = {}
for i in ck_model.graph.input:
    if i.name in init:
        continue
    shape = [d.dim_value or 1 for d in i.type.tensor_type.shape.dim]
    et = i.type.tensor_type.elem_type
    dtype = {1: np.float32, 7: np.int64, 9: bool, 10: np.float16}[et]
    arr = rng.random(shape).astype(np.float32).astype(dtype) if dtype is not bool else np.ones(shape, dtype=bool)
    ck_feed[i.name] = arr
    print("cleverkeys input", i.name, shape, dtype.__name__)

N = 25
configs = []
for prec in ("fp32", "fp16"):
    if (prec, "encoder.onnx") not in models or (prec, "decoder.onnx") not in models:
        continue
    for th in (4, 1):
        configs.append((f"indicswipe {prec} cpu t{th}", prec, th))

sessions = {}
for label, prec, th in configs:
    try:
        sessions[label] = (session(models[(prec, "encoder.onnx")], th), session(models[(prec, "decoder.onnx")], th))
    except Exception as e:
        print("session failed", label, repr(e)[:300])
ck_sessions = {}
for label, th, xnn in (("cleverkeys encoder cpu t1", 1, False), ("cleverkeys encoder cpu t4", 4, False), ("cleverkeys encoder xnnpack t2", 2, True)):
    try:
        ck_sessions[label] = session(ck_raw, th, xnn)
    except Exception as e:
        print("session failed", label, repr(e)[:300])

STEPS = 7  # a six-letter word plus the end token
res = {k: [] for k in list(sessions) + list(ck_sessions)}
# warm-up, then interleave every configuration inside each round so load drift hits all alike
for rnd in range(N + 3):
    for label, (enc, dec) in sessions.items():
        e, d = indic_run(enc, dec, STEPS)
        if rnd >= 3:
            res[label].append((e, d))
    for label, s in ck_sessions.items():
        t0 = time.perf_counter()
        s.run(None, ck_feed)
        if rnd >= 3:
            res[label].append(((time.perf_counter() - t0) * 1e3, 0.0))

print("uptime:", subprocess.run(["uptime"], capture_output=True, text=True).stdout.strip())
print(f"rounds {N}, decoder steps per swipe {STEPS}; ms: encoder median | decoder-loop median | total median | total p90")
for label, rows in res.items():
    if not rows:
        continue
    enc = statistics.median(r[0] for r in rows)
    dec = statistics.median(r[1] for r in rows)
    tot = sorted(r[0] + r[1] for r in rows)
    print(f"{label:32s} {enc:8.2f} | {dec:8.2f} | {statistics.median(tot):8.2f} | {tot[int(len(tot) * 0.9)]:8.2f}")
