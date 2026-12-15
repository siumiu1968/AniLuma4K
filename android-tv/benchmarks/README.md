# Android TV measurements

[Playback and build instructions](../README.md) · [繁體中文](../README.zh-Hant.md)

## Sustained playback

The devices play local clips with the interface at 1080p. The AVC clip combines fast foliage motion with animated scenes. Playback loops at 24 fps with a decoded, muted AAC clock. The Main10 test uses a 24000/1001 fps PQ clip. A computer controls the tests over ADB. All rendering in this table runs on the player itself.

| Device and signal | Run | Minutes | Measured fps | Steady frames | Long gaps | Audio underruns |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Android TV 2× SDR | srstable | 61.0 | 24.00 | 87,774 | 0 | 0 |
| Android TV HDR10 | hdrlong | 61.0 | 23.98 | 87,692 | 0 | 0 |
| Streamer 2× SDR, mode 12 | gsendurance | 61.0 | 24.00 | 87,794 | 0 | 0 |

Counts exclude the first two seconds. Gaps exceed 1.9 source periods. The Streamer GPU path reads EGL display timestamps, tracks source PTS and checks the 4K hardware layer. The tunneled paths use decoder frame callbacks and sideband layer observations. These checks stop at Android's output and cannot confirm the panel optically.

[TV results](playback.json) include the interrupted run with a 250 ms audio buffer. The final runs use 500 ms. The separate clock test measures drift relative to the initial offset, which includes the device's audio path. [Streamer results](streamer.json) include the rendered frame counts, quality changes, thermal status and separate SurfaceFlinger timing where available. CPU time covers the application process, excluding other processes, hardware decoding and the display controller. A render margin includes queued time. Measuring energy requires a power meter.



## Screen-off checks

The screen-on mode 29 run stopped after 1,597 seconds. Its last 38,277 steady samples averaged 24 fps without a long gap. The screen-on HDR10 run stopped after 354 seconds with 8,435 steady callbacks and no long gaps. Neither interrupted trial counts as a completed hour.

[Private queue measurements](private-queue.json) separate the GPU and decoder tests from HDMI. The Streamer delivered 87,752 HDR10 images in a 61-minute screen-off run at 23.98 fps. There were no timestamp mismatches or delays over one source period. The queue returned no HEVC fence times, so the measured times reflect image delivery. [Mac streaming and pairing](../assist/) explains what was measured over the network and what remains a proposal.

## Streamer picture quality

All rows use the same input files and 3840 × 2160 EGL readback before presentation. Capture and timing runs are separate. The first three columns compare 12 registered 768 × 432 crops from a 4K animation with the 1080p encode upscaled on the device. The next three use 24 aligned crops from an independently generated line chart moving by one UHD pixel per frame. Lower error, shimmer and halos are preferable.

| Mode | PSNR (dB) | SSIM | Subpixel RMSE | Edge RMSE | Edge shimmer | Halo p95 | Face gradient gain |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 32.34 | 0.93643 | 3.934 | 37.43 | 4.75 | 7.94 | 0.0% |
| 11 | 32.86 | 0.94693 | 3.737 | 33.64 | 6.68 | 18.96 | 16.4% |
| 12 | 33.09 | 0.94909 | 3.632 | 32.16 | 6.28 | 18.53 | 21.6% |
| 19 | 33.12 | 0.94746 | 3.620 | 29.65 | 4.86 | 14.67 | 20.4% |
| 20 | 33.10 | 0.94736 | 3.633 | 29.51 | 4.83 | 14.85 | 20.7% |
| 23 | 33.09 | 0.94690 | 3.637 | 30.10 | 4.65 | 13.28 | 18.1% |
| 26 | 33.10 | 0.94702 | 3.637 | 29.66 | 4.77 | 14.51 | 20.2% |
| 27 | 33.11 | 0.94733 | 3.627 | 29.36 | 4.92 | 15.00 | 21.8% |
| 29 | 33.08 | 0.94662 | 3.650 | 29.87 | 4.67 | 13.81 | 19.1% |
| 30 | 33.12 | 0.94697 | 3.632 | 29.81 | 4.64 | 13.13 | 17.6% |
| 31 | 33.12 | 0.94737 | 3.642 | 29.65 | 4.75 | 13.00 | 18.2% |
| 32 | 33.11 | 0.94748 | 3.638 | 29.91 | 4.62 | 13.76 | 18.1% |

Mode 0 is hardware bilinear scaling. Mode 11 filters before expansion. Mode 12 applies a fixed two-pass kernel. The later filters constrain corrections around contrast boundaries. Modes 18 and above carry luma in the intermediate texture's alpha channel. The motion-aware variants share samples between the two phases of each source pixel. The standalone research filters are distinct from the full Anime4K network. Mode 30 estimates local contrast from adjacent output pixels and attenuates small changes in flat areas.

- [4K reference comparisons](streamer-scenes.json) use 8 × 8 non-overlapping SSIM windows. The subpixel metric removes each 2 × 2 block's mean reconstruction error. The CPU reference filters run on the same encoded video.
- Modes 30–32 use offscreen reads. Both the bilinear and mode 29 controls reproduced the original window captures. No presentation rate is inferred from these comparisons.
- [Horizontal](streamer-ink.json), [vertical](streamer-ink-vertical.json) and [diagonal](streamer-ink-diagonal.json) pans measure local overshoot and the RMS of temporal deviations after registration. Recreate the input with [ink.py](../tests/ink.py).
- [Artwork measurements](streamer-edges.json) use three regions of a private still. Stronger gradients indicate sharper transitions and do not measure resolution or accuracy. The still is omitted. The other two tests can be repeated with the provided scripts.


### Accuracy on 4K animation

Mode 29 reduced the error on 157,393 reference edge pixels by 15.3% versus bilinear. SSIM increased in 8/12 crops. The largest decline in one crop was 0.00507. On a separate still, average gradients increased by 19.11% on the face, 20.19% on lettering and 20.59% on small figures.

The masks use the original 4K reference for every row. Edge pixels have a gradient above 22. Smooth regions have a local 7 × 7 range below 4. Flat pixels near edges have a gradient below 1 with a local range above 56. Lower RMSE and halo values are better. A gradient of 100% would match the reference.

| Mode | Edge RMSE | Edge gradient | Smooth RMSE | Flat areas near edges, RMSE | Halo p95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 0 | 16.335 | 52.3% | 3.652 | 5.802 | 0.248 |
| 11 | 14.693 | 67.2% | 3.749 | 6.630 | 5.906 |
| 12 | 14.017 | 70.8% | 3.694 | 6.478 | 5.891 |
| 23 | 13.856 | 68.9% | 3.703 | 5.695 | 2.775 |
| 29 | 13.837 | 70.0% | 3.703 | 5.749 | 2.987 |
| 30 | 13.857 | 68.5% | 3.711 | 5.470 | 1.627 |

### Panning and frame delivery

Mode 29 is the default for the Streamer experiment. The selection requires a lower edge error and no increase in edge shimmer in all three directions relative to mode 0. The sharper strokes still have some local overshoot. Each value below measures RMS fluctuation in 8-bit luma on aligned edges. Lower is better.

| Mode | Horizontal | Vertical | Diagonal |
| --- | ---: | ---: | ---: |
| 0 | 4.753 | 4.052 | 6.197 |
| 12 | 6.277 | 5.241 | 8.104 |
| 19 | 4.864 | 4.110 | 6.147 |
| 20 | 4.829 | 5.325 | 6.997 |
| 23 | 4.646 | 3.951 | 5.862 |
| 26 | 4.775 | 4.092 | 6.018 |
| 27 | 4.922 | 4.195 | 6.207 |
| 29 | 4.672 | 4.036 | 5.879 |
| 30 | 4.644 | 4.169 | 5.879 |
| 31 | 4.752 | 4.200 | 5.996 |
| 32 | 4.624 | 3.992 | 5.820 |

The controller reduces mode 29 to 12, then 11, and requests ordinary playback if needed. Heat or missed deadlines can skip intermediate levels. The first controller stepped down after four frames with less than 1.5 frame periods in hand, even during clock acquisition. The first mode 29 endurance trial (`gswarm29`) was stopped after this happened at frame 8 with 58 ms still available. A later run (gsqualitylong) stopped when HDMI requested sleep after 26 minutes and 37 seconds. Eight in-flight buffers lacked display timestamps and this run is excluded from the completed trials. The revised controller allows isolated slow frames and uses one period plus one eighth to detect pressure. When the GPU was overloaded (`gspressure`), mode 24 switched to 12 at frame 35 with 46 ms still available. With adaptation disabled, the same heavy filter (`gsbound24`) delivered 23.59 fps while its clock fell over 600 ms behind. Modes 22 and 25 also missed the target. Mode 28 used two samples per pass with phase-dependent coordinates. It missed the deadline despite fewer samples. See [timing and fallback logs](streamer.json).

The following trials use mode 23 with the same 43 seconds at 24 fps. Each full-screen pass can [clear old tile contents](https://docs.imgtec.com/starter-guides/powervr-architecture/html/topics/rules/do-perform-clear.html) before drawing. Swap-to-ready is measured from the swap call to the render fence. It includes queueing and excludes earlier work. Ready-to-display is scheduling headroom. Neither measures electrical power.

| Run | Clear | CPU ms per frame | Swap-to-ready p50 / p95 ms | Ready-to-display p05 / p50 ms |
| --- | --- | ---: | ---: | ---: |
| gsmeasure23 | no | 16.20 | 25 / 26 | 54 / 56 |
| gsbank23 | yes | 16.16 | 25 / 26 | 55 / 60 |
| gsnobank23 | no | 16.36 | 25 / 27 | 53 / 55 |
| gsbank23b | yes | 16.44 | 25 / 27 | 59 / 61 |

## HDR paths

Native HDR playback and SDR conversion are separate. The Streamer's [codec inventory](streamer-capabilities.json) and the `gsnative` decoder result show a 4K BT.2020 PQ path. In the converted HDR trials, the local 10-bit window went through CLIENT composition and missed the frame budget. SDR enhancement therefore keeps BT.709. The host-assisted trial confirms PQ metadata only with explicit color signaling. Neither the decoder nor compositor log verifies HDMI output or measured brightness.

[Color and encoding measurements](render.json) · [TV reconstruction](quality.json) · [Color accuracy](agcm-accuracy.json) · [PCM regression tests](pcm-validation.txt)
