# Indexed Japanese navigation voices

The desktop generator and Android service share the Fish engine, instruction parsers, wording rules, prepared identity, PCM format and bank reader. Run everything on a PC until you have a reviewed pack. This branch does not require phone access, a Maps modification or a running predictor.

## Build and generate

Use JDK 17, the project's Android SDK and the checked-in wrapper. Work from the repository root. Store voice material, text, archives, checks and traces outside version control. The following PowerShell example uses the ignored `.work` directory.

1. For a production voice, extract `manifest.json` from an existing v1 prepared ZIP for the intended voice on the target installation. The CLI accepts either the whole manifest or its `identity` object. Use standard Fish with the default decoder and transformer, Japanese, 100% speed and pitch. The identity includes the local profile ID, the audio hash, transcript, exact settings string, model revision, backend, synthesis configuration, sample rate, language, speed, pitch, temperature and top-p. Importing the same profile on another installation can change its ID.
2. Extract `conditioning.bin` from the matching AniTTS voice profile export. If absent, use the exact mono PCM16 reference WAV whose file hash appears in the identity. The desktop encoder accepts 8–192 kHz input up to 30 seconds. It uses AniTTS resampling, normalization and reference tokens. A transcoded MP3 has a different hash. For compressed references, use exported tokens.
3. Put exact, complete instructions in a UTF-8 file, one per line. Keep particles, spaces, full-width characters and punctuation. Blank lines and a leading UTF-8 BOM are ignored. `tools/navigation_corpus.py` can prepare input from an authorized local request export. No request logs are required.

```powershell
./tools/fetch-int8.ps1
./gradlew.bat :benchmark:installDist
$lib = 'benchmark/build/install/benchmark/lib/*'
$main = 'dev.animetts.benchmark.VoiceBankKt'
$job = @(
  '--identity', '.work/manifest.json', '--reference', '.work/conditioning.bin',
  '--model', '.work/model', '--input', '.work/route.txt',
  '--work', '.work/renders', '--output', '.work/route.anv',
  '--variants', '4', '--takes', '2', '--workers', '1', '--threads', '4'
)
java -Xmx2100m -cp $lib $main @job --waves .work/listen --metrics .work/timing.json
```

This first command is for benchmarking. Use the staged workflow below for a review gate before publication. The example writes an indexed library, a private `route.anv.jsonl` review list and optional WAVs named by render key. The generator verifies the pinned model manifest before rendering. For an older consumer, add `--legacy .work/originals.zip` to project the original text and first take of each instruction into the existing v1 writer. Its 600-phrase and 192 MiB limits still apply. Use separate output paths.

### CUDA and concurrency

Build with `./gradlew.bat -PvoiceCuda=true :benchmark:installDist` to select the matching ONNX Runtime GPU artifact instead of the CPU desktop artifact. The Android dependency is unchanged. For the tested Windows x64 runtime, put the CUDA 12 runtime, cuBLAS, cuFFT and cuDNN 9 binaries and their dependencies on the process PATH. Verify available VRAM. Keep one worker on a small GPU.

```powershell
$job += @('--cuda', 'dac_decoder', '--device', '0')
java -Xmx2100m -cp $lib $main @job --metrics .work/gpu.json --profile-dac .work/trace
```

`--cuda` accepts a comma-separated subset of `dac_decoder,slow_prefill,slow_decode,fast_prefill,fast_decode`. Other sessions use CPU. CUDA uses cuDNN heuristic convolution selection to avoid exhaustive searches across varying sequence lengths. Missing CUDA provider initialization fails the job. ORT can place individual unsupported nodes on CPU. Inspect the optional ORT DAC trace for `CUDAExecutionProvider` node events. Profiling adds overhead, so disable it for throughput runs. A fully resumed run opens no inference sessions. Use a fresh work directory to force a new measurement.

Each worker owns one FishEngine and prepares the reference prefix once. Increasing `--workers` runs independent sentences in parallel and multiplies model and VRAM use. `--threads` controls intra-op CPU threads per worker. The queue holds task metadata. PCM is bounded to 30 seconds per worker. Desktop synthesis decodes the final acoustic sequence once per segment. Android keeps its streaming schedule.

### Recovery, deduplication and review

- Re-run the same job after a stop. A valid cached recording requires the correct key, length, checksum and signal checks. A partial write or missing receipt is regenerated. Keep one process per work directory.
- `--variants` includes the original and accepts 1–4. `--takes` accepts 1–16 per wording. The generator deduplicates identical rendered sentences across source instructions and gives each take a stable seed. Keys include the full identity, reference file digest, graph selection, rendering version, sentence and take. Reordering or shrinking a list preserves reuse. Different providers can yield different waveforms.
- The signal gate checks duration, clipping, RMS, DC, active samples and edge silence before and after peak normalization. A rejected or repeated waveform gets up to two further seeds. Persistent failures prevent a new bank from replacing the last good one. For manual regeneration, remove the rejected key's PCM and receipt from the two-character cache subdirectory after stopping the generator. Identical settings and seeds can reproduce a bad pronunciation.
- For a speech-recognition gate, generate with `--stage-only true --waves .work/listen` first. This leaves any existing bank unchanged. The optional offline checker uses the same SenseVoice INT8 Japanese model, Sherpa ONNX and NumPy as the existing audio assessment tool. Bank checks read PCM directly and require no FFmpeg subprocess.

```powershell
java -Xmx2100m -cp $lib $main @job --stage-only true --waves .work/listen
python tools/assess_audio.py --asr .work/sensevoice --bank .work/route.anv.jsonl --results .work/listen --checks .work/checks.jsonl
java -Xmx2100m -cp $lib $main @job --checks .work/checks.jsonl
```

The checker writes a new file, verifies each WAV against its PCM digest and returns nonzero on any text mismatch. It preserves decimals, units and direction order during comparison. The packing gate requires one passing row per unique job with matching key, digest and requested sentence. A missing, duplicate, stale or failed row prevents publication. Inspect all recordings with a Japanese speaker before driving. Neither a waveform nor an ASR match establishes safe pronunciation, naturalness or speaker identity.

## Wording and lookup

The existing NavigationDialogue and NavigationText grammars recognize whole requests. The variation layer preserves the literal prefix and changes a bounded terminal form. It can say `あと３０m先、右に曲がってね。` for `あと３０m先、右折します。`. An instruction containing two turns retains their order and any signal qualifier. Confirmed arrivals can add a brief acknowledgement. Unsupported input receives only verbatim takes.

The default mode favors gentle reminders. Advance cues favor inclusive phrasing. Urgent cues favor short recordings and exclude the encouraging style when a shorter register is available. The selector orders candidates by least recently heard wording, least recently used recording, urgency, style and take number. History holds 128 deliveries. Failed reads, cancelled lookups and speculative requests leave it unchanged.

On Android use **Navigation → Import prepared audio (.zip or .anv)**. Select Kaoruko spoken dialogue with the matching Fish voice. The existing UID-based navigation caller check still applies. A bank is a complete replacement for that profile. Its bytes count against prepared storage along with the exact cache and prepared clips. The default budget is 64 MiB and the UI supports up to 512 MiB. Keep large master libraries on the PC. Generate a smaller route file with the same work directory to reuse matching recordings. Clearing prepared audio or deleting a voice removes its bank. The v1 export path remains a separate exact-phrase cache.

The worker starts from the actual original request whenever a Kaoruko bank is present. It requires the complete identity and an exact source match. It checks the entire chosen PCM before emitting the first chunk. On a miss, corruption or incompatible settings, the existing original-text path handles the request. Without a bank, v1 dialogue behavior remains available.

## Predictive integration contract

The published repositories inspected for this branch did not contain the Phase 10 predictor. The following is the tested adapter contract for a future integration. The live TTS path works independently.

1. Open a validated bank with `NavigationLibrary.open(file, expected)`. Create one `PredictiveNavigation(bank, clockMs)` per active bank using a monotonic millisecond clock. Discard the adapter when the bank or voice identity changes.
2. Call `begin(generation)` on route start and reroute. Generations increase strictly. Previous reservations are invalidated.
3. Call `anticipate(generation, ordinal, exactSource, deadlineMs, context)` for up to 32 cues. Use a distinct increasing ordinal for each announcement, including advance and immediate guidance on the same step. Context is optional. This probes the index without choosing audio. Repeating the same reservation is idempotent.
4. Only when navigation confirms the actual cue, call `confirm(generation, ordinal, actual, identity)` off the UI thread. The adapter checks the route, deadline, order, exact wording and identity. Successful results carry a take and verified PCM. A stale, repeated, changed, damaged or expired request returns null. Use the original guidance fallback. The adapter never starts playback. The caller retains responsibility for cancellation after the return and audio focus.

## ANV2 file layout

All integers use Java DataOutput big-endian representation. Text fields marked UTF use `writeUTF` modified UTF-8 with a 16-bit byte length. Audio is little-endian mono PCM16 at 44,100 Hz.

| Region | Contents |
| --- | --- |
| Header | ASCII ANV2, int32 index length, 32 raw SHA-256 bytes of the index |
| Index prefix | int32 UTF-8 JSON byte length, v1 identity JSON, int32 source count |
| Per source | Exact source UTF, int32 number of recordings, followed by its recording rows |
| Per recording | Style name UTF, full spoken sentence UTF, int32 take starting at 1, int32 PCM bytes, 32 raw PCM SHA-256 bytes |
| Payloads | Each unique PCM once, in first-digest order. Repeated digests must represent the same text and take |

The reader bounds the index to 16 MiB and 100,000 rows, derives offsets in 64 bits, validates the wording allowlist, detects duplicate/conflicting takes and requires an exact file length. Import fully verifies the staged file before atomic replacement. Warm reads use an exact-text map and a single seek. Checksums detect corruption. Only import trusted packs, since the format does not authenticate the publisher.

## Verification

Run the following from the repository root. The scale command uses synthetic signals and removes its own temporary directory. It measures the index, disk path and restart handling independently of Fish.

```powershell
$env:FISH_MODEL_DIR = (Resolve-Path .work/model).Path
./gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest :benchmark:test :app:assembleDebug
python -m unittest discover -s tools -p test_assess_audio.py
java -Xmx2100m -cp $lib dev.animetts.benchmark.VoiceScaleKt .work/scale 10000 4
```

See [desktop measurements](voice-library-benchmarks.md) for the actual test conditions, storage and timings.
