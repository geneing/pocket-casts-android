# AGENTS.md

This file provides guidance to AI coding assistants (Claude Code, Cursor, Windsurf, etc.) when working with code in this repository.

## Building and running on this machine

This checkout is developed on a **Windows** host, building against a phone over USB. Gradle runs on
Windows — `.\gradlew.bat` from PowerShell, never a system `gradle` and never inside WSL; WSL is only
for the POSIX scripts under `dev/`.

```powershell
# Gradle needs the Windows SDK path before it configures anything: the project has no
# local.properties, so an unset ANDROID_HOME fails configuration.
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"

# Build :app:assembleDebugProd, install it with `adb install -r`, then fetch the 586 MiB speech
# bundle once and push it. Both halves of that are skipped when they are already in place.
.\dev\adaware\next\parakeet\install-app.ps1

# Code changed, model already on the phone.
.\dev\adaware\next\parakeet\install-app.ps1 -SkipModels

# Model changed or phone wiped, APK already installed.
.\dev\adaware\next\parakeet\install-model.ps1

# Several phones attached: name the target.
.\dev\adaware\next\parakeet\install-app.ps1 -Serial <serial>
```

`JAVA_HOME` is Android Studio's bundled JDK; the `java = "17"` toolchain is provisioned by Gradle, so
no JDK needs installing by hand. Add `--console=plain` when the output is read by a script (or by an
agent), and `-q` when only failures matter.

### Device builds are always `debugProd`

It points at the production servers, so the installed app sees the real library and account; the
staging `debug` build does not. Both carry the `.debug` application id, so they replace each other —
and because the data belongs to that id, **switching between `debug` and `debugProd` wipes the app**
(sign-in, library, and the pushed speech model). Stay on `debugProd` unless a staging server is the
thing being tested.

Never uninstall to get a clean state: `adb install -r` keeps the data, models and account, and a
reinstall of the same variant is what the install script does.

### Building without installing

```powershell
.\gradlew.bat :app:assembleDebugProd   # app\build\outputs\apk\debugProd\app-debugProd.apk
.\gradlew.bat :app:assembleDebug       # staging servers, same .debug application id
.\gradlew.bat :app:assemblePrototype   # minified pre-release
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:installDebugProd    # install what was just built
```

Installing by hand is the same half of the install script:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\debugProd\app-debugProd.apk
```

### Testing

```powershell
# Unit tests: a whole module, or one package/class with --tests
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :modules:features:search:testDebugUnitTest
.\gradlew.bat :modules:services:repositories:testDebugUnitTest `
  --tests "au.com.shiftyjelly.pocketcasts.repositories.ads.*"
```

Instrumentation tests run on the attached phone. The Gradle tasks work
(`:app:connectedDebugProdAndroidTest`, or `:modules:features:search:connectedDebugAndroidTest`), but
running them by hand installs the test APK with `-r` and leaves the app's data — account, library,
pushed model — alone:

```powershell
.\gradlew.bat :app:assembleDebugProdAndroidTest
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\androidTest\debugProd\app-debugProd-androidTest.apk
& $adb shell am instrument -w `
  -e class au.com.shiftyjelly.pocketcasts.models.db.AppDatabaseMigrationTest `
  au.com.shiftyjelly.pocketcasts.testapp/androidx.test.runner.AndroidJUnitRunner
```

Drop `-e class` to run every test in the APK. The test application id is
`au.com.shiftyjelly.pocketcasts.test<module>` (`…testapp` for `:app`), and the runner is
`androidx.test.runner.AndroidJUnitRunner`.

### Code Quality

```powershell
# Check code formatting (must pass before merge)
.\gradlew.bat spotlessCheck

# Auto-format code
.\gradlew.bat spotlessApply

# Install git hooks to run spotless on pre-commit
.\gradlew.bat installGitHooks

# Run lint on all application modules
.\gradlew.bat aggregatedLintRelease

# Run dependency analysis
.\gradlew.bat buildHealth
```

Kotlin warnings are errors, so a build that "just warns" is a failing build.

### Build Variants
- **debug**: Development with `.debug` suffix, uses staging servers (*.pocketcasts.net)
- **debugProd**: Development build pointing to production servers (*.pocketcasts.com)
- **prototype**: Minified pre-release build with ProGuard/R8
- **release**: Production release build with minification and shrinking

### When the build lies

- **`[Dagger/MissingBinding]` for a DAO that obviously exists** — the Hilt aggregate task is stale.
  `.\gradlew.bat :app:hiltAggregateDepsDebugProd --rerun-tasks` fixes it; it is not a DI bug.
- **`:app:tasks` fails on Compose Preview** ("Android resources are excluded from unit tests") —
  that is the task listing, not the build. Use `:app:assembleDebugProd` to check the build itself.
- **A code change has no effect on the device** — check the APK timestamp
  (`app\build\outputs\apk\debugProd\app-debugProd.apk`) and reinstall with `-r`; Gradle's
  configuration cache and up-to-date checks are quick to blame and rarely wrong.

## Architecture Overview

### Multi-Module Structure

**Application Modules** (3):
- `app/` - Main mobile Android application
- `automotive/` - Android Automotive OS variant
- `wear/` - Wear OS variant

**Feature Modules** (`modules/features/`):
Self-contained features with UI, ViewModels, and feature-specific logic. Features depend on services but never on other features.

**Service Modules** (`modules/services/`):
Shared infrastructure and business logic. Core services include:
- `model` - Database entities and Room DAOs (122 database migrations!)
- `repositories` - Data layer abstracting servers and model (Repository pattern)
- `servers` - Network API clients (Retrofit + OkHttp)
- `compose` - Shared Compose components
- `ui` - Shared UI theming and components
- `analytics` - Analytics tracking
- `localization` - Strings and translations

**Dependency Flow**:
```
Applications (app, automotive, wear)
    ↓
Features (account, search, player, etc.)
    ↓
Services (repositories, ui, compose, analytics, etc.)
    ↓
Core Services (model, servers)
```

### Architecture Pattern: MVVM

- **ViewModels**: Annotated with `@HiltViewModel`, use `StateFlow` for state management
- **UI State Pattern**: Sealed interfaces/classes for representing UI states (e.g., `Idle`, `Loading`, `Success`, `Error`)
- **Unidirectional Data Flow**: ViewModels expose immutable state via `StateFlow`, accept actions via functions
- **Dependency Injection**: Hilt (Dagger 2) throughout the codebase
- **Reactive Programming**: Dual strategy with RxJava2 (legacy) and Coroutines/Flow (modern)

### Technology Stack

**UI**:
- **Jetpack Compose** (primary for new features) with Material (Material2)
  > Note: The codebase currently uses Material (Material2) for Compose components. Migration to Material3 is in progress. **For all new Compose UI, use Material3 components unless you are working in a module that has not yet migrated.** If unsure, check the module's dependencies or consult the team. Existing code may still use Material2 until migration is complete.
- **XML Views** (legacy)
- View Binding enabled for XML layouts

**Dependency Injection**: Hilt

**Database**: Room with extensive migration history

**Networking**: Retrofit + OkHttp + Moshi

**Media**: Media3 (ExoPlayer) + Cast Framework for Chromecast

**Image Loading**: Coil

**Async**: Coroutines + WorkManager

**Testing**:
- JUnit, Mockito, Turbine (for Flow testing)
- Compose UI Test, UIAutomator, MockWebServer

## Development Guidelines

### Git Workflow

**Develop feature work on a branch off `main`. The only reason to branch off a release branch is to cherry-pick an already-merged commit into that release.**

Branching feature *development* off a release branch causes confusion later: when
the release branch is merged back into `main`, it is unclear which commits belong
to the release and which belong to the unrelated feature work. To avoid this:

- **Create every feature branch from `main`**, even if the
  change is also needed in an in-flight release. Never develop a feature on a
  branch based on `release/*`.
- If a change must also land in a release branch (e.g. a fix needed for an
  upcoming release):
  1. Develop and merge it on a branch off `main` first.
  2. Create a new branch off the release branch, cherry-pick the relevant commit(s)
     from the origin branch onto it, then open a PR into the release branch.
- Keep cherry-picks limited to the specific commits the release needs, so the release branch never accumulates
  feature work that does not belong in it.
- Cherry-picking may surface merge conflicts. Resolve them carefully, then verify the result before opening the PR:
  - The apps build on all platforms (`app`, `automotive`, `wear`).
  - All quality gates pass (`./gradlew spotlessCheck`, lint).
  - Unit and integration tests succeed.

### Technology Preferences

**Use Jetpack Compose for new UI**:
- All new screens/views must be written in Compose
- Migrating existing XML views to Compose is encouraged when updating them
- Use Material3 components from `modules/services/compose` and `modules/services/ui`

**Prefer Coroutines over RxJava**:
- New code should use Coroutines and Flow
- Convert RxJava code to Coroutines when you have a good opportunity
- Use `StateFlow` for state management in ViewModels

**Write in Kotlin**:
- All new features must be written in Kotlin
- Convert Java code to Kotlin at the first opportunity

### Code Style

- Line length: **120 characters**
- Must pass `spotlessCheck` before merge (auto-format with `spotlessApply`)
- Use **TODO** for temporary notes, never use **FIXME** (not allowed in repository)
- ktlint enforces Kotlin style with custom rules for Compose
- All warnings treated as errors in Kotlin compilation

### String Resources

- Add English strings only to `modules/services/localization`
- Translations are managed through GlotPress and pulled automatically
- Mark non-translatable strings with `translatable="false"`

### Image Resources

- Add images to `modules/services/images` only

**Prefer vector graphics (.svg) over rasterized formats when possible**:
- Scalable to any screen density without quality loss
- Smaller file size for simple graphics
- Use for icons, logos, and simple illustrations

**Prefer WebP format over PNG**:
- New images should be `.webp` format for better compression and smaller APK size
- PNG acceptable only for:
  - App icons and launcher icons (when required by Android)
  - Images requiring transparency that are very small
  - Third-party assets that cannot be modified

### Testing

- Write unit tests for ViewModels, managers, and business logic
- Use `MainCoroutineRule` for testing coroutines
- Use Turbine for testing Flows
- Shared test utilities available in `modules/services/sharedtest`
- Test files in `src/test/` for unit tests, `src/androidTest/` for instrumentation tests

### Feature Flags

The codebase uses a `FeatureFlag` system for A/B testing and gradual rollout. Check for feature flags before implementing changes to flagged features.

### Module Dependencies

- Features can depend on services, never on other features
- Service modules can depend on other services (e.g., `compose` → `ui`, `repositories` → `model`)
- Most feature modules depend on: `model`, `repositories`, `ui`, `compose`, `analytics`, `localization`
- `repositories` is the central data access layer
- Dependency analysis plugin enforces these rules (`./gradlew buildHealth`)

## Project-Specific Notes

### Database Migrations

The Room database has 122 migration versions. When modifying entities:
- Always provide a migration path
- Export schema is enabled (`modules/services/model/schemas/`)
- Test migrations thoroughly

### Build Variants and Server URLs

- `debug` uses staging servers (*.pocketcasts.net)
- `debugProd`, `prototype`, and `release` use production servers (*.pocketcasts.com)
- Server URLs are configured via `buildConfigField` in build.gradle.kts

### Analytics

Use `AnalyticsTracker` service for event tracking. Analytics are integrated with Automattic Tracks.

### On-device speech to text (ad skipping)

Ad detection reads only a transcript the app produced on the device with NVIDIA Parakeet TDT 0.6B
v3 Redux, run through the LiteRT runtime. A transcript the show or our servers publish is never used
for detection or navigation: its cue times do not match the audio and it is missing ad reads.

- Engine: LiteRT, `com.google.ai.edge.litert:litert:2.3.2` with `litert-gpu` and
  `litert-npu-runtime-google-tensor`. MediaPipe (`tasks-audio`) is gone: its audio transcriber loads
  the `.litertlm` bundle on the CPU only, so it can never reach the phone's NPU.
- Model: Redux (`litert-community/parakeet-redux`, the ternary-encoder conversion of
  `moondream/parakeet-redux`) as four required files in `noBackupFilesDir/parakeet-model`, never
  bundled in the APK.
  - `parakeet_redux_mel_10s.tflite`, 1 608 068 bytes: the log-mel front end for 10 s of audio. It is
    in the graph, not in Kotlin, and is the only implementation that matches the weights.
  - `parakeet_redux_decoder_i8.tflite`, 17 866 768 bytes: the TDT prediction (`predict`) and joint
    (`joint`) networks, on the CPU on every backend.
  - `parakeet_redux_encoder_10s_i4.tflite`, exactly 345 895 584 bytes (~330 MiB): the 4-bit encoder
    every pass runs on the CPU.
  - `tokenizer.json`, 1 159 960 bytes: a `.tflite` graph stops at token ids, so the 8 192-piece BPE
    table has to sit beside it.
  All four are downloaded on demand (unmetered only) into `noBackupFilesDir/parakeet-model`, and a
  file of any other size counts as absent, so a truncated copy falls back to the download instead of
  failing inside the interpreter.
- Accelerators: kept as plumbing, not installed. `parakeet_redux_encoder_10s_f16.tflite`
  (1 194 680 560 bytes) is the float16 encoder the GPU and NPU can take, and is only asked for by a
  pass pinned to `ParakeetBackend.GPU` or `NPU`; push it with `install-model.ps1 -WithF16`. Only the
  encoder moves: the mel graph is a few milliseconds and the decoder is 60-100 single-token runs per
  window, where per-run dispatch costs more than the work.
- Licence: the model is NVIDIA's (via moondream) under CC-BY-4.0 (LiteRT is Apache-2.0). CC-BY-4.0
  requires visible attribution to NVIDIA wherever the app is distributed, and the licences screen is
  built from the Gradle dependency graph, so it will never list the model — the note a release
  checklist has to find is in `dev/adaware/next/parakeet/README.md`.
- Backends: `ParakeetBackend` picks the encoder's accelerator and the default is **CPU**, on every
  device: the 4-bit encoder is the export's own CPU form and the only one a normal install carries.
  `GPU` and `NPU` are only run when a test pins them, and only after the float16 encoder has been
  pushed. `ParakeetEpisodeTranscriber.backend` is the knob; the whole table and how to reproduce it
  are in `dev/adaware/next/parakeet/README.md`.
- The APK is built with `packaging.jniLibs.useLegacyPackaging = true`, because the Google Tensor
  dispatch library is looked up by name in `nativeLibraryDir`; with the default (`extractNativeLibs
  = false`) the environment logs "NPU accelerator could not be loaded and registered" and every NPU
  pass falls back to the CPU.
- On a device, a private build gets the files with `dev/adaware/next/parakeet/install-app.ps1`
  (builds `:app:assembleDebugProd`, `adb install -r`, then pushes with `install-model.ps1`;
  `-SkipBuild`/`-SkipModels` skip either half, and a push is skipped when the device copy is already
  the right size). There is no cache directory: LiteRT compiles nothing for these graphs.
- Language: Parakeet covers 25 European languages (bg, hr, cs, da, nl, el, en, et, fi, fr, de, hu,
  it, lv, lt, mt, pl, pt, ro, sk, sl, es, sv, ru, uk), chosen from `Podcast.podcastLanguage` by
  primary subtag (`es-us` -> `es`) and defaulting to English when the podcast declares nothing. Any
  other language makes the engine unavailable for that episode, which leaves it without on-device
  detection instead of falling back to a published transcript.
- Chunks: Parakeet is not a streaming model. One window is 10 s, so a pass slices the episode into
  10 s windows that step 8 s (`ParakeetWindowBuffer`); the 2 s overlap is what lets `ParakeetWords`
  settle a word spoken across a boundary. The mel graph's `frame_mask` says how many encoder frames
  are real, so a short final window is decoded for exactly what it holds.
- Timestamps: the TDT decoder reports the encoder frame each token starts on (80 ms: a 10 ms mel hop
  subsampled 8x), so words carry their own start and end and cues are sentence-level, built by
  `ParakeetCues` and stored as WebVTT through `LocalTranscriptStore`. Nothing else may supply times:
  no DTW, no energy regions, no constant offset. When cue positions look wrong, read
  `segment_ms_median`, `encode_ms` and `decode_ms` in the pass log before changing anything.
- Recognition always runs for a queued episode. Scheduling drops the published transcript rows so
  the transcript tab and tap-to-seek can only read the recognized text. `AdAnalysisQueue.schedule`
  runs from every path that can start an episode: download completion, playback start (which is how
  a streamed episode gets queued), episode details, any Up Next mutation, the Up Next sweep (one
  minute after each launch, then every six hours), and `resumeInterruptedWork` at launch. The sweep
  exists because an episode can enter Up Next from another device or a backup restore without passing
  through `UpNextQueueImpl`.
- The pipeline is two durable queues (`episode_asr_queue`, `ad_detection_queue`) drained by one
  worker each, so several playlist episodes add rows instead of starting several passes. Each pass
  resumes from the last stored cue: cues are written after every completed window, and the
  detection queue records the end of the last scored cue. Failures and metered-network deferrals
  stay in the row with a retry time, so a process death or a dropped connection does not restart the
  episode.
- A transcript belongs to the engine and model identity that produced it. A different LiteRT
  version, a different graph or a changed cue rule invalidates the stored transcript and the ad
  analysis built from it, so a model swap is followed by a full re-transcription of the library. That
  is intended: old cues need not agree with the new engine's words.
- A transcript belongs to the **audio** it was recognised from as well. The stream and the download
  of one episode can carry different ad stitches (the same URL served an ad-free 36:10 copy to a bare
  `OkHttpClient` and a 42:32 copy with a pre-roll to the download, which shifted every cue). A pass
  never streams an episode whose download is queued or running: `resolveSource` returns no source and
  parks the row with `AdAnalysisQueue.deferUntilAudio`, and the download worker's existing
  `schedule` call releases it through `wakeWaitingForAudio` the moment the file exists, so nothing
  waits on a timeout or polls. A download parked on a constraint is streamed, because it may never
  run. `LocalTranscriptStore` records the audio signature beside the transcript (`.audio` sidecar at
  pass start, in `.complete` at the end), and `AdAnalysisQueue.schedule` recognises the episode again
  when the recorded audio differs from the current file — including a pre-provenance transcript whose
  file was written after its queue row and which stops short of the episode. The stream fetch itself
  uses `@Downloads Call.Factory`, so it looks like the download request and is stitched the same way.
- The queue is durable and serialised, but the work that drains it is one unique chain, so a
  *retrying* head blocks whatever is appended behind it. Work-level backoff is therefore LINEAR at 1
  minute, and the real retry schedule is the row's `next_attempt_at`. Never put exponential backoff
  on `TranscriptAsrWorker`: at 15 minutes it parked four ready episodes behind one deferral for two
  hours, which is why an added episode looked like it was never queued. A pass that throws before it
  can record its own failure marks the row failed (`crashed: …`) so one bad episode cannot starve the
  ones behind it. `resumeInterruptedWork` re-enqueues both workers at launch and drops a chain
  inherited from a previous process, because a force-stop cancels the requests while the rows stay.
- `TranscriptAsrWorker` logs `Recognition queue: pending=N due=M` on every run; `due=0` means the
  retry is the row's own retry time, not a stuck worker.
- Recognition is still minutes of CPU on a long episode, so `TranscriptAsrWorker` promotes itself to
  a `dataSync` foreground service with a quiet notification. An ordinary WorkManager job is stopped
  by the system after a few minutes and loses the pass in flight — a `JobCancellationException` in
  `AdAnalysisWorker` means exactly that, not a recognition error, and the pass resumes from its last
  stored cue.
- Logging: `ParakeetStats` writes the trace under the `ParakeetStt` tag. Progress lines carry
  `chars=`, `at=`, `elapsed=`, `audio=`, `rtf=` and `segments=`; the pass line is
  `pass: model_load_ms=… audio_ms=… wall_ms=… rtf=… segments=… cues=… segment_ms_median=…
  backend=… windows=… mel_ms=… encode_ms=… decode_ms=… model_rtf=…`. `rtf` is audio time over wall
  time, so above 1 is faster than real time; `model_rtf` counts only the graph, so the CPU-only mel
  front end cannot flatter an accelerator. The logged numbers, not an expectation, are the
  measurement; `app/src/androidTest/.../ParakeetBackendBenchmarkTest.kt` runs all three backends over
  one clip and logs each.
- Where: `modules/services/repositories/.../repositories/ads/text/parakeet/` for the engine (the
  LiteRT part is in its `litert/` subpackage) and `dev/adaware/next/parakeet/` for the model scripts
  (`download-model.ps1`, `install-model.ps1`, `install-app.ps1`) plus the log/RTF field reference in
  its `README.md`.

### Remote speech to text (the alternative engine)

The same pipeline can recognise the episode in the cloud instead: `nvidia/nemotron-3.5-asr-streaming-multilingual-0.6b`
through OpenRouter's speech-to-text endpoint. `SelectingEpisodeTranscriber` picks the engine per pass
from `Feature.REMOTE_TRANSCRIPTION` (`remote_transcription`, off by default, dev toggle). Everything
downstream — the queue, the WebVTT store, ad detection, the transcript tab — is unchanged.

- The endpoint takes **inline audio only**. `source_url` is refused for this model ("The selected
  model does not support audio from a URL"), `format: "pcm"` is refused as malformed, and
  `stream: true` is accepted and ignored — there is no streaming variant and no chunk size to look
  for, only a **50 MiB request body** limit (`413`). `verbose_json` does return `words[]` and
  `segments[]` with times, so cues need no estimation. Prices come back in `usage.cost`
  (about $0.0000033/s, ~25× real time). The measurements are in `dev/adaware/remote-asr/README.md`
  and the probe that produced them is `dev/adaware/remote-asr/openrouter_stt.py`.
- The splitter set follows what the library publishes: an audit of 119 feeds found 115 on `audio/mpeg`,
  one on `audio/x-m4a` and one mixed, and three shows with a WAV episode in their current window — no
  Ogg/Vorbis, WebM, ADTS AAC or FLAC anywhere. The MP3 copy and the MP4 remux carry the library; the WAV
  episode is a real case that still re-encodes; the rest of the fallback set is insurance.
- A compressed episode file under 24 MiB is uploaded **as it is** (~32 MiB of base64, clear of the
  50 MiB body limit and of a phone's heap; about 25 min at 128 kbit/s). Bigger files are **cut, not
  re-encoded** (`AudioSplitter`): an MP3 is a chain of frames with no container, so `Mp3Frames` indexes
  the four-byte headers and copies whole frames, and an MP4/M4A is remuxed sample-for-sample through
  `MediaExtractor` + `MediaMuxer`. That is a byte copy of the episode in 10 minute chunks — 238 MB
  indexed in 120 ms on the dev machine, against the minutes a decode + AAC encode spends. On the phone
  a 70 minute mp3 (66.9 MB) copied its 7 chunks in 148 ms and the whole pass took 160 s, all of it the
  network; the same audio as m4a cost 37 s of muxing (5.5 s per chunk, the muxer writing 10 MB each
  time). Only a WAV
  over the limit, an unknown extension, a resumed pass, or a codec the muxer cannot write (Vorbis in
  ogg, WebM) is decoded with `AudioFeed` and re-encoded to 32 kbit/s mono AAC (`AacChunks`, MediaCodec
  + MediaMuxer — Android ships no MP3 encoder). A WAV that fits whole is uploaded as it is, and no WAV
  is ever chunked raw: it is eight times the bytes for the same words. With its input queues batched the
  fallback encoder runs at ~9x realtime (11 s of WAV encoded in 1.25 s), so a full-length WAV episode is
  minutes of CPU, not hours.
- A chunk's cues are clamped twice, and both clamps are load-bearing (`RemoteCues.toCues` takes
  `audioMs` and `notBeforeMs`): to the audio that chunk actually carried, because the model places its
  last words past the end of what it was given (4.5 s past a 606 s chunk was measured), and to the end
  of the previous chunk's cues, because a sentence starting just inside a window may already be covered
  by the previous chunk's last one. Without both, two cues overlap — which the VTT, the transcript tab
  and the ad analysis all assume cannot happen. A window that carries less than it asked for (the byte
  cap, the end of the file) advances the cursor to where it really ended, never to the requested end.
- A compressed file can only be cut between frames, so a chunk does not begin exactly where it was
  asked to: 26 ms per MP3 frame, 21 ms per AAC frame. `ChunkAudio.originMs` is the frame's **real**
  position, read from the file, and every cue of that chunk is placed by it. Recomputing it from the
  requested position would put each chunk's cues up to a frame late, once per chunk.
- Do not add FFmpeg (ffmpeg-kit is retired and archived; its continuation FFmpegKitNext is source-only,
  so the app would build and ship its own 15-30 MB of native libraries per ABI, plus 16 KB page builds
  and LGPL paperwork) or Media3 Transformer (MP4 output only; its fast trim is an experimental MP4
  edit list whose start position it never reports) for this: the platform's own extractor and muxer
  copy the samples, and Media3 Transformer is not a dependency here.
- Chunks overlap by 3 s on each side and `RemoteCues` keeps only the cues that *start* inside a
  chunk's own window. A hard cut was measured to lose ~2.5 s of speech at the seam.
- Cue times are the model's own word times, run through `ParakeetCues` so the cue shape stays the one
  the classifier prompt and the gap logic were tuned on. Both engines stamp `version`, and
  `OnDeviceTranscriptGenerator` treats a version from either as locally produced
  (`isRecognisedByThisApp`); a version it does not know is a published transcript and is reset.
- The price of a remote pass is accumulated in a `.cost` sidecar and written as one final cue,
  `Remote transcription cost: $0.0042`, by `LocalTranscriptStore.appendCostSummary`. The on-device
  engine records none. `TranscriptResult.Success.costUsd` carries it from the engine.
- Temporary audio lives only in `cacheDir/remote-asr-audio` and only `RemoteAudioCache` names it: a
  chunk is deleted the moment its bytes are in memory (before the upload), a pass deletes its
  episode's files before it starts and again when it ends, and `TranscriptRetentionWorker` sweeps
  anything older than an hour at launch and once a day. A process killed mid-pass therefore leaves at
  most one file per episode, and the next pass or the daily sweep removes it; never write these files
  under `filesDir` and never leave a chunk to be cleaned up by cache eviction.
- Failures are classified, not flattened: `RemoteSttClient` files every refusal as `ModelUnavailable`,
  `OutOfFunds`, `Network` or `Api` (with the HTTP status), reading the provider's message first because
  a retired model has answered 404 "No endpoints found" and an empty account a 402, a 402-like message
  inside a 200, or a bare 400. `RemoteAsrHealth` raises its alert on the first failure for the two
  kinds no retry can fix, and after two in a row for the other two; one success resets the count.
  Nothing is ever suspended: failures are handled per episode (next point), so the next episode is
  always offered to the API again. The alert lives in `POCKETCASTS_REMOTE_ASR` prefs, so a background
  failure is still shown on the next launch and survives a restart; "Retry remote" in the bar clears
  the count and the alert, and "Dismiss" only hides the bar — neither gates the engine. A legacy
  persisted `suspended` flag from older builds is deleted on startup.
- Every episode gets its own remote attempts. `OnDeviceTranscriptGenerator` counts them on the
  episode's queue row (`attempts`, incremented by `markFailure` only — deferrals for audio or a
  metered network use `AsrQueueDao.defer` and do not count): below
  `MAX_REMOTE_ATTEMPTS_PER_EPISODE` (3) a failed remote pass is an ordinary retry with the usual
  15-minute delay and the worker moves on to the next episode; at the limit the episode alone
  falls back to Parakeet in the same worker run — the generator resets its analysis first, writes
  a `.remote-exhausted` sidecar, then re-enters the pass with `allowRemoteFallback = false`, which
  recognises through `SelectingEpisodeTranscriber.transcribeOnDevice` and stamps
  `onDeviceVersion`, so the fallback transcript is a Parakeet transcript. The sidecar is what
  makes the fallback durable: the reset zeroes the row's attempts, so without it the next worker
  run would offer the episode to the API again and discard the device cues. Later runs read the
  sidecar and stay on the device, resuming the Parakeet pass; deleting the transcript (an
  audio-change reset) deletes the sidecar too, so new audio earns a fresh remote budget. The
  engine that wrote stored cues is recorded in an `.engine`
  sidecar beside `.audio`; a pass by a different engine resets the analysis instead of resuming over
  another engine's cues, which is the same rule a dev-toggle flip needs.
- The bar is `RemoteAsrProblemBar` in `MainActivity`'s bottom container (the slot above the bottom
  navigation that also carries the playback problem), fed by `MainActivityViewModel.remoteAsrAlert`.
  It names the kind of failure — a retired model, an empty account, an unreachable network and a
  refused request read differently — and carries `Retry remote` and `Dismiss`. It is in-app only: a
  background failure is waiting there on the next launch.
- `RemoteSttClient` logs under `RemoteAsr`: one `chunk N: format=… split=yes|no prepare=…ms
  request=…ms upload=…B span=… cues=… cost=…` line per request and `pass: model=… audio_ms=…
  wall_ms=… copy=…ms encode=…ms requests=…ms requests=… upload=…B cues=… cost=…` at the end, with the
  copy (or re-encode) and the network reported separately. `split=yes` means no decoder ran for that
  chunk; if it never appears on an mp3 or m4a episode, read the `Could not copy` warning above it — the
  pass fell back to `AacChunks`. Read those before changing chunking or compression.
