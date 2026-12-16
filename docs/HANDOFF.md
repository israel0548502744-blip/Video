# Handoff

## Milestones

| build | what | verified |
|---|---|---|
| apk-1 | app, Neodragon engine, benchmark, reports, NPU canary | CI build + 16 tests + screenshots; not on a phone |
| apk-2 | heat guard (battery 42/40 °C, headroom 0.95, resume <39 °C/0.85), resume after kill, memory watcher (60 MB), OOM handling, NPU check in a separate process, stoppable benchmark, Hebrew release notes | CI build + 23 tests + screenshots; not on a phone |


State as of the first local commit. Nothing has run on a phone yet.

## What was verified

- `./gradlew assembleDebug` builds (APK ~135 MB: ORT + QNN runtime for Hexagon V79 only. 88 MB of that is
  libQnnHtpPrepare.so, which compiles graphs on the device and is probably not needed for precompiled
  context binaries; removing it is a test to do on the phone, not before).
- `./gradlew testDebugUnitTest`: 8 unit tests (quantization codec uint16/uint8/fp16/int32, secret
  redaction, benchmark CSV, run record JSON) and 8 Robolectric screenshots of every screen.
- The NPU canary (`assets/canary`, built by `convert/make_canary.py`, compiled with QAIRT 2.51 for
  htp_arch 79 / soc_model 69) ran in the x86 HTP simulator with SNR 58.4 dB against fp32 CPU. The
  app's threshold is 30 dB.

## What was NOT verified

- Anything on a device. The first thing to do on the S25: Benchmark tab, "בדיקת NPU", 3 runs. It
  proves ORT 1.29 + QNN 2.51 + the EPContext wrapper path work on the phone, and gives load and
  execute times.
- The Neodragon engine end to end: no pack exists yet (see below).
- `convert/make_pack.py` was tested only with synthetic qnn-context-binary-utility JSON; the
  wrapper it writes mirrors the attributes of the one ORT generated for the canary
  (EPContext, embed_mode 0, source QNNExecutionProvider, ep_sdk_version), but was never loaded
  by ORT on a phone.
- uint16 tensors are passed as INT16 OnnxJavaType (Java has no uint16); the wrapper declares them
  INT16 too. If QNN EP rejects the type mismatch against the binary's UFIXED_16, the fix is in
  `Codec.javaType` + `make_pack.onnx_type` (try UINT16 if the Java API offers it).

## The pack

Neodragon graphs come from the community port AbrahamPaulJ/neodragon-demo (Clear BSD), which runs
on an S25 Ultra (49 frames in ~24-27 s). Its compiled binaries (`<graph>_v79.bin`, QAIRT 2.49,
~7.9 GB) are on Hugging Face at `AbrahamPJ/neodragon-npu-s25u`, which is a **private** repo:
access must be requested from the author. The host-side assets (pipeline_config.json, *.ndw,
tokenizer files) are produced by their `work/export/export_app_assets.py` and
`export_video_structure.py` from the Neodragon weights; they are not committed in their repo.

To build: a Linux x86 machine with QAIRT 2.49+ installed, then

    python3 convert/make_pack.py --bins <bins> --assets <assets> --qairt <qairt-root> --out pack/neodragon-sm8750

Host the folder (any static HTTPS server) and paste its URL in the Models tab, or copy it to the
phone and use "ייבוא מהטלפון".

A context binary needs a runtime at least as new as its compiler: 2.49 binaries on the app's
2.51 runtime is fine. Any recompile must pin onnxruntime==1.29.0 (IR 13; newer ORT writes IR 14,
which the phone's ORT rejects).

## Memory

QNN file-mapped weights are Windows-only, so every context binary is read into RAM. `GraphCache`
keeps graphs loaded while there is room (MIN_FREE_MB 1300 before a load, KEEP_FREE_MB 1600 to
keep a released graph) and closes the least recently used. The first-frame graphs (SSD-1B) are
always closed before the MMDiT. Peak memory per stage is in every run report.

## Licensing

- Neodragon weights: research license (Qualcomm). Private builds only, no store release.
- Ported code: Clear BSD, attribution in docs/THIRD_PARTY.md.
- "Vidzy" is a placeholder name.

## Build environment notes

- Maven Central rate-limits (HTTP 429) the cloud containers: settings.gradle.kts and the
  Robolectric config use Google's Maven Central mirror first.
- The Android SDK needs dl.google.com; huggingface.co is not reachable from the build container.
