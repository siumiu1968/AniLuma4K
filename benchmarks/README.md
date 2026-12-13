# M5 Max playback measurements

These are recorded measurements from the integrated player that supplied AniLuma4K’s rendering code. They compare two implementations of the same **Quality + 100% HDR** workload. The earlier version used separate convolution stages and retained more intermediate textures. The optimized version groups compatible stages, reuses storage and avoids an extra SDR presentation while HDR is visible.

## Results

| Output | Implementation | Video frames | Dropped | Process mJ/frame ↓ | Frames/J ↑ | GPU ms/frame ↓ | Tracked textures (MiB) ↓ |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 3840 × 2160 | Previous | 1,157 | 0 | 21.119 | 47.35 | 6.741 | 743.8 |
| 3840 × 2160 | Optimized | 1,156 | 0 | 15.952 | 62.69 | 6.022 | 427.4 |
| 3472 × 1954 | Previous | 1,346 | 0 | 25.438 | 39.31 | 6.600 | 795.6 |
| 3472 × 1954 | Optimized | 1,346 | 0 | 17.621 | 56.75 | 6.001 | 479.2 |

At UHD, estimated Chrome process energy per video frame fell **24.5%**. The reciprocal measure, video frames per estimated joule, rose **32.4%**. GPU time per frame fell **10.7%** and the estimated footprint of tracked live textures fell **42.5%**. At 3472 × 1954 the corresponding energy reduction was **30.7%**, or **44.4%** more frames per estimated joule. Compare implementations within a single output size. Extra resize work and changes in system load can make a smaller target more expensive.

## What was measured

- Apple M5 Max, macOS 27.3, Chrome 159.0.8154.58, device pixel ratio 2. Local H.264 FFmpeg `testsrc2` video, 1920 × 1080 at 24000/1001 fps. A synthetic source isolates playback from network variability. It does not represent every anime sequence.
- Each run reloaded the player, sought to 5 seconds and enabled Quality and 100% HDR. The test allowed about three seconds of startup before measuring. Each variant ran four times per size, roughly 12 seconds per window at UHD and 14 seconds at 3472 × 1954. With A as the previous version and B as optimized, the orders were `ABBA BAAB` and `BAAB ABBA` respectively.
- The frame counts are deltas of `getVideoPlaybackQuality().totalVideoFrames`. Dropped frames use the corresponding `droppedVideoFrames` counter. These counters describe the media element. They cannot prove that every enhanced frame was presented.
- Process energy sums the macOS `proc_pid_rusage` counter `ri_energy_nj` deltas for the isolated Chrome test processes. GPU time uses the Chrome GPU process’s `AGXDeviceUserClient` accumulated GPU time. Other applications, unattributed hardware costs, the display and power supply are outside these estimates. **No battery-life or wall-power measurement was taken.**
- Live texture bytes are estimated from tracked WebGPU texture dimensions and formats at the end of each run. This excludes the decoder, other allocations and driver overhead. Compute pipeline creation calls fell from 38 to 21 for this workload. These counts refer to pipeline setup. Each frame has its own dispatches.

## Recalculate the table

Run `npm run benchmark` from the repository root, or `node benchmarks/report.mjs` in the downloadable archive. The script reads [the 16 recorded windows](m5-max.json). It does not sample your machine or require a video. No private player build, media, device identifiers or process IDs are needed.

```text
mJ/frame = sum(processEnergyNanojoules) / (1,000,000 × sum(frames))
frames/J = 1,000 / (mJ/frame)
GPU ms/frame = sum(gpuTimeNs) / (1,000,000 × sum(frames))
change (%) = 100 × (optimized / previous − 1)
```

Frame-based rates use pooled counts. Texture figures use the mean of the four end-of-run byte estimates. Only the optimized renderer is distributed. Reproducing the original A/B run requires the previous player as well.

## Output and stability checks

The pre-release comparison covered 35 test frames across seven input/output size pairs. The compared GPU values matched. Twelve HDR lookup-table comparisons also matched across 1,724,976 values. A separate three-minute run kept Quality and HDR active across 180 samples, with no recorded device loss or errors. The dropped-frame counter was three at the first sample and three at the end. Cold starts and mode changes can still cause a brief wait.

The standalone browser build was separately exercised on the M5 Max with local BT.709 H.264 video at a 3840 × 2160 target. Headless Chrome used the default SDR profile and a forced HDR10 color profile to exercise both display paths. This verifies code paths and GPU execution. It cannot verify a physical panel’s brightness or color accuracy. NVIDIA, AMD, Intel and mobile devices have no published measurements here yet.
