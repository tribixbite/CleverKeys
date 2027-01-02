---
name: voice-input-engine
description: "Use for the CleverKeys on-device speech engine (Moonshine on ONNX Runtime) and the STT research harness: execution provider and arena settings, memory checks, keeping the harness faithful to the app."
---

# Voice Input Engine Skill

Use this skill for the on-device speech engine (Moonshine under ONNX Runtime) and the STT
research harness: ORT execution provider and arena settings, memory checks, and keeping the
Python harness faithful to the app. Feature spec: `docs/specs/voice-input.md`; research
`docs/research/2026-10-28-stt-engine-deep-dive.md`; IME-side routing of dictated text:
`../ime-key-routing/SKILL.md`.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## STT research harness vs the app (2026-11-05)

`scripts/research/stt/moonshine_stream_ort.py` must mirror the app's guards, or it measures failures the
app never has. Use `--tokens-per-s 6.5` (the app's per-pass decode cap; without it one loop cost
20 s) and `--max-segment 20` for long clips. Moonshine's frontend rejects chunks < 80 samples;
both sides pad them. ORT's CPU EP with the arena off ran the official decoder 2–2.5× slower;
compare latencies only within one series, with the EP and arena recorded.
The app now runs the arena ON; never XNNPACK for the voice engine: ORT 1.21's XNNPACK allocator
is ONE process-wide BFC arena (`GetStoredAllocator`), deaf to `setCPUArenaAllocator(false)` and
never freed, so closing the engine left 274–540 MB in the process. Check leaks with
`Debug.getNativeHeapAllocatedSize()` after close, not RSS (RSS swings ±50 MB with freed pages).

## Slow session creation on a large graph: ORT's buffer-reuse planner (2027-01-02)

A TinyASR encoder (nearly 10,000 nodes) took 5–14 s to load on a Pixel 8 Pro. ORT's verbose log
(on Android it goes to logcat, also under Termux Python: `logcat -d -s onnxruntime`) showed one gap
in `allocation_planner.cc`: `FindReusableTensor` walks a free list per node output, quadratic when
symbolic shapes never match. Python can switch it off (`SessionOptions.enable_mem_reuse = False`);
the Java API and the config keys cannot. PARALLEL execution mode with 2 inter-op threads skips it,
but then the calling thread busy-waits through every run (`StreamExecutionContext::WaitAll`): about
30 % more process CPU for the same wall time. `plan=reuse` hint of `stt/transducer/` compares the
two. Figures: spec `docs/specs/voice-input.md`, "ONNX Runtime settings".
