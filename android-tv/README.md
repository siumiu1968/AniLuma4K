# AniLuma4K on Android TV

[繁體中文](README.zh-Hant.md) · [Measurements](benchmarks/) · [Mac helper and LAN trials](assist/)

This standalone player tests 4K video on a TV with a 1080p interface. It uses local clips and a muted stereo track for timing. A 3840 × 2160 video layer confirms the resolution sent to the display engine. Pixel-level panel output, speaker latency and power consumption require separate measurements.

## Playback paths

| Input | Processing | Output |
| --- | --- | --- |
| 1080p SDR on Android TV | ARM decode, 2× learned luma reconstruction, hardware MJPEG decoder and tunneled video | 4K SDR |
| 1080p SDR on Google TV Streamer | Hardware AVC decode, horizontal and vertical OpenGL ES passes, 4K SurfaceView | 4K SDR |
| HEVC Main10, BT.2020 PQ or HLG | Hardware decoder with tunneled playback | Original HDR signal |
| SDR converted to HDR | Adaptive color model, lookup table and 10-bit PQ output | Separate rendering and HEVC experiments |

[Route.java](Route.java) selects a path using stream metadata and device capabilities. The SDR paths accept clear, 8-bit, limited-range BT.709 AVC at 1920 × 1080 and 24 or 24000/1001 fps. Both preserve the source cadence. The TV path requires hardware 4K MJPEG decoding and tunneled playback. On a 4K output without that decoder, `gles=1` opts in to the Streamer path. [PlaybackBudget.java](PlaybackBudget.java) reduces the workload on persistent deadline pressure or elevated temperature. Keep the original player available for unsupported formats, protected content or overload. The lab ends the test when ordinary playback is required.

## Run on a test TV

Use a Mac with Xcode command line tools, JDK 17, Android SDK 36, Build Tools 36.0.0, NDK r27d, ADB, CMake, Ninja, Python 3 with NumPy, Node.js and FFmpeg with x264 and x265. Set `ANDROID_SDK_ROOT`, `ANDROID_NDK_HOME` and `ANDROID_SERIAL`. Run the commands from this directory. The local debug key and generated clips stay in the working copy.

```sh
bash policy-test.sh
bash setup.sh
adb -s "$ANDROID_SERIAL" install -r -t lab.apk

# Native HDR and 1080p SDR sources
python3 hdr-source.py
bash clips-external.sh
bash endurance-input.sh
bash retime.sh
bash install-media.sh hdrfilm.mp4 hdrfilm.m4a sr709.mp4 episodeclock.m4a

bash measure.sh pqtest smart 120 clip=5 tunnel=1 peek=0 start=2 aac=1 lead=610 interval=120
bash measure.sh srtest smart 120 clip=4 gpu=1 aan=1 external=1 depth=3 workers=2 direct=1 av=1 threads=2 gain=0 q=90 sw=1 split=4 qa=0 model=9 hybrid=1 tunnel=1 peek=0 start=2 aac=1 async=1 pre=32 lead=400 packet=2048 compact=1 interval=36 align=1
python3 report-v2.py pqtest srtest
```

For Google TV Streamer, use the same source preparation and native HDR command above. Replace the MJPEG command with the following tests, one at a time.

```sh
bash window-test.sh local24 120 gles=1 aac=1 strict=1
bash fractional.sh
bash install-media.sh film2398.mp4 film2398.m4a
bash window-test.sh localfilm 120 clip=9 gles=1 aac=1 strict=1
python3 report-v2.py local24 localfilm
python3 tests/check-window.py local24=29 localfilm=29
```

The Streamer default (mode 29) uses the spare alpha channel for brightness and shares information across adjacent output pixels. The filter is fitted to still and moving line art. With sustained load it can switch to the fixed two-pass filter (12) and then to the lighter single-resolution filter (11). The validation above rejects a run if any downgrade occurs.

Use a fresh name for each run. The number after `smart` is the duration in seconds. The 61-minute runs use 3660. Playback occupies the foreground. The lab stops when paused or when Android reports severe heat. Uninstall only the test package with `adb -s "$ANDROID_SERIAL" uninstall org.aulama.lab.hdrprobe`.

## Reproduce individual checks

### Google TV Streamer

Use a native HDR10 clip and a generated HLG control to check that the decoder preserves the transfer function. The PQ buffer check below runs separately. It compares 10-bit output values with the color model and does not test real-time playback.

```sh
bash measure.sh localpq smart 3660 clip=5 tunnel=1 peek=0 start=2 aac=1 lead=610 interval=120 align=1
bash measure.sh localhlg smart 24 hdr=2 tunnel=1 peek=0 start=2
python3 tests/check-hdr.py localpq=HDR10 localhlg=HLG
bash window-test.sh pqread 12 av=0 path=11 opaque=1 hdr=1 window=0 pace=0 checkpq=1
python3 report-v2.py localpq localhlg pqread
```

Run the three pans with different names. Capture and timing are separate so readback does not affect measured playback. [The coefficient fit](tests/ink-fit.py) needs only NumPy.

```sh
python3 tests/ink-fit.py
bash ink-check.sh lines 0 12 23 29
INK_DIRECTION=y bash ink-check.sh linesy 0 12 23 29
INK_DIRECTION=xy bash ink-check.sh linesxy 0 12 23 29
bash refs.sh
bash sample-window.sh scenecheck 0 12 23 29
python3 tests/check-quality.py 29 tests/scenecheck-quality.json tests/lines-ink.json tests/linesy-ink.json tests/linesxy-ink.json
```

### Screen-off tests

The lab includes a private queue for Android 13 and later. It holds a timed partial wake lock, requires an idle device in standby and opens no activity or audio output. The optional [LAN test](assist/) needs network state and Internet permissions. It checks local addressing and pins a temporary certificate. Neither test proves physical panel output.

### Other measurements

- **TV picture quality**. Run `bash refs.sh`, `bash fixtures.sh upload` and `bash fixtures.sh` after preparing the SDR clips. The test compares 12 detailed frames. Set `TEST_STILL` to your own 4096 × 2160 image before setup to try a line-art pan. The original still is excluded.
- **Color**. Run `bash verify-agcm.sh device`, then `bash bench.sh colorcheck frames=120 cube=17 twotap=0 encode=0 save=1` and `python3 tests/video-check.py colorcheck`. This compares the TV output buffer with a floating-point reference. Enabling `encode=1` also measures the cost of HEVC encoding.
- **Audio**. Optional `align=1` tracks relative clock drift in 48 kHz stereo PCM16. It retains the starting offset, inserts or removes at most one stereo sample per second, and smooths each change over 512 frames. A clock discontinuity disables the correction. The report keeps the original timestamps.
- **Mac-assisted playback**. On Apple Silicon, run `bash assist/compile.sh` and `bash assist/trial.sh relaytest 45 22` using the same ADB connection. This experiment sends video and audio over a temporary pipe without a listening service.

## Sources and licensing

The Streamer filters use analytic edges and phase consistency on simulated pans. The TV’s lightweight model learns from synthetic contours and the [Anime4K x2 S shader](https://github.com/bloc97/Anime4K/blob/master/glsl/Upscale/Anime4K_Upscale_CNN_x2_S.glsl). [distill.py](distill.py) trains the small models. The HDR implementation uses the [shared AGCM weights](../NOTICE.md). The build checks hashes for the model, FFmpeg, libjpeg-turbo and Kvazaar. See [third-party licenses](assets/notices/).

The optional test inputs come from Blender Foundation and Blender Studio ([Spring](https://studio.blender.org/films/spring/) and [Big Buck Bunny](https://studio.blender.org/films/big-buck-bunny/)) and [Apple's HDR example](https://developer.apple.com/streaming/examples/advanced-stream-dv-atmos.html). The scripts prepare the clips locally. Video files are excluded from this repository.
