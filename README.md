# AniLuma4K

**Real-time anime upscaling and adaptive HDR for browser video.** [繁體中文](README.zh-Hant.md) · [Download the player](https://github.com/siumiu1968/AniLuma4K/releases/latest) · [M5 Max measurements](benchmarks/README.md) · [Android TV experiments](android-tv/)

AniLuma4K combines [Anime4K](https://github.com/bloc97/Anime4K) restoration and upscaling with the adaptive color model from [HDRTVNet++](https://github.com/xiaom233/HDRTVNet-plus). It runs locally on a video element using WebGPU and a small background worker. You can use upscaling and SDR-to-HDR conversion together or switch either one off.

The player is tuned for anime. The filters work on drawn outlines and flat colors, while the HDR stage anchors midtones to the source and gives bright areas more headroom. A scene lookup table changes gradually to reduce visible color jumps. The name pairs **Ani**me with **Luma**, the brightness signal, and the **4K** output target.

## What changed on Apple Silicon

At 3840 × 2160 with **Quality and 100% HDR**, the optimized player processed **32.4% more video frames per estimated joule** on an Apple M5 Max. Both versions used the same source, filter tier and output size.

| Metric | Previous player | Optimized player | Change |
| --- | ---: | ---: | ---: |
| Estimated Chrome process energy per frame | 21.12 mJ | 15.95 mJ | −24.5% |
| GPU time per frame | 6.74 ms | 6.02 ms | −10.7% |
| Tracked live texture storage | 743.8 MiB | 427.4 MiB | −42.5% |
| Dropped frames during measured windows | 0 / 1,157 | 0 / 1,156 | — |

These are measurements of the integrated player on macOS 27.3 and Chrome 159.0.8154.58, using a local synthetic 1080p H.264 clip at 23.976 fps. They exclude startup. Process energy estimates do not measure battery life or total system power. [See all 16 runs, the comparison method and limitations.](benchmarks/README.md)

The Apple path combines compatible convolution operations, writes four subpixels together and reuses temporary textures after their last read. The upscaler and HDR renderer share a GPU device and an intermediate image. When HDR owns the output, the player can skip a second full-size SDR presentation. The frame loop follows decoded video frames, so a paused frame costs no continuous redraws.

## 4K playback on Android TV

On both devices, Android reported a 1080p interface and a separate **3840 × 2160 video layer**. Both devices ran our [standalone player](android-tv/) and upscaled the same 1080p SDR clip locally at **24 fps for 61 minutes**. After a two-second warm-up, we measured no long frame gaps or audio buffer underruns in [either run](android-tv/benchmarks/README.md#sustained-playback).

| Device | How we produced 4K video | Steady frames |
| --- | --- | ---: |
| [Android TV](android-tv/benchmarks/playback.json) | A small model reconstructed luma at 2× resolution. The TV’s hardware MJPEG decoder sent the frames to the video layer. | 87,774 |
| [Google TV Streamer](android-tv/benchmarks/streamer.json) | After hardware AVC decoding, mode 12 scaled the image in two OpenGL ES passes, one horizontal and one vertical. | 87,794 |

**Detail on the TV.** We compared 12 frames against the original 4K animation. The lightweight model scored [0.9588 in luma SSIM](android-tv/benchmarks/quality.json), above bilinear scaling (0.9484) and below Lanczos (0.9627). A score closer to 1 indicates a closer match.

**Fine lines in motion.** On the Streamer, mode 12 sharpened outlines but made them shimmer during pans. We adjusted the filter near high-contrast edges. Across [12 crops from a 4K animation](android-tv/benchmarks/README.md#accuracy-on-4k-animation), mode 29 reduced edge error (RMSE) by **15.3%** versus bilinear scaling. A separate test with a moving line pattern showed no increase in shimmer during horizontal, vertical or diagonal pans, though some halos remained. Mode 29 held 24 fps for 26 min 37 s before the display went to sleep.

**HDR.** The TV played native 4K HDR10 at 23.98 fps for 61 minutes. The Streamer fell below 24 fps when converting SDR to HDR locally. When [a Mac converted the clip and streamed it over the local network](android-tv/assist/), the Streamer decoded all 87,840 frames in 61 minutes with the screen off. That test measured frame delivery only. HDMI output and panel brightness remain unverified.

**Mac app preview.** [Pair a Mac with Android TV](android-tv/assist/) to convert compatible 1080p SDR video to 4K HDR over your home network. Enter the TV code on the Mac once. The TV reconnects to that Mac when both apps are signed in to the same Aulama ID.

## Try a local file

1. Download [**AniLuma4K-v0.1.0-browser.zip**](https://github.com/siumiu1968/AniLuma4K/releases/download/v0.1.0/AniLuma4K-v0.1.0-browser.zip) from [Releases](https://github.com/siumiu1968/AniLuma4K/releases/latest) and unzip it.
2. In the extracted folder, run `node scripts/serve.mjs`. You can also use `python3 -m http.server 4173 --bind 127.0.0.1`.
3. Open [the local demo](http://127.0.0.1:4173/demo/), select **Open video** and choose an SDR clip. Start with **Quality**, then increase **HDR** if your display supports it.

The demo loads your file through a local object URL. It has no upload service, analytics or remote model downloads. Use localhost or HTTPS so that WebGPU and the module worker can run. Opening the HTML file directly can block them.

To build from source, use Node.js 22 or newer and npm.

```sh
git clone https://github.com/siumiu1968/AniLuma4K.git
cd AniLuma4K
npm ci
npm start
```

`npm test` runs the unit tests. `npm run build` creates `dist/`. `npm run benchmark` recalculates the published table from the recorded data.

## Add it to a player

Copy the entire `dist/` directory from a build or release into your site. Keep the JavaScript chunks, module worker, binary weights and license notices together. Import the browser module directly so the worker and weights resolve relative to it.

```html
<div id="stage"><video id="movie" src="./clip.mp4" playsinline></video></div>
<button id="toggle" type="button">Play / pause</button>
<style>
  #stage { position: relative; aspect-ratio: 16 / 9; background: black; }
  #movie { display: block; width: 100%; height: 100%; object-fit: contain; }
</style>
<script type="module">
  import { createEnhancer, getCapabilities } from './dist/index.js';

  const video = document.querySelector('#movie');
  const caps = getCapabilities();
  const enhancer = createEnhancer(video, {
    mode: caps.upscale ? 'quality' : 'off',
    hdrStrength: caps.hdr ? 65 : 0,
    onChange: active => console.log(active.mode, active.hdr),
    onError: (err, feature) => console.warn(feature, err.code ?? err.message),
  });
  document.querySelector('#toggle').onclick = () =>
    video.paused ? video.play() : video.pause();

  // Call enhancer.destroy() when removing this player.
</script>
```

The video element keeps control of decoding, playback, sound and seeking. Use a positioned parent dedicated to the video. AniLuma4K adds non-interactive canvas layers and keeps the original video visible until an enhanced frame is ready. Put custom controls and captions above the canvases or outside the stage. For fullscreen, request it on the container. A native video-only fullscreen or picture-in-picture window can show the original stream.

## Parameters

| `createEnhancer(video, options)` | Default | Meaning |
| --- | --- | --- |
| `mode` | `'quality'` | Highest requested filter tier. Choose `'off'` for original size, including HDR-only playback. |
| `hdrStrength` | `0` | A number from 0 to 100. Zero stops HDR processing. At 100 the full adaptive transform is used. This percentage is a blend amount, independent of display brightness in nits. |
| `getStreamRange` | Unset | Optional function returning `'SDR'`, `'PQ'`, `'HLG'` or `undefined` from the player’s current stream metadata. Declare native HDR when known. |
| `onChange` | Unset | Receives `{ mode, hdr }` when the active presentation changes. |
| `onError` | Unset | Receives `(error, feature)`. The feature is `'upscale'` or `'hdr'`. Inspect `error.code` when available. |

| Mode | Scaling target ceiling | Pixel ratio cap | Filter strategy |
| --- | --- | ---: | --- |
| `off` | Native | — | Original video or HDR only |
| `fast` | 1920 × 1080 | 1 | Clamp highlights and choose one restoration or 2× pass |
| `balanced` | 2560 × 1440 | 1.5 | Restore first and add 2× upscaling when needed |
| `quality` | 3840 × 2160 | 2 | Anime4K ModeA, with an optimized Apple GPU path when available |

The target fits the video inside its displayed box, accounts for device pixel ratio and caps enlargement at 2× per axis. A 1080p source can reach UHD in a large enough player. A 720p source tops out at 1440p. The limits apply to enlargement and do not shrink higher-resolution inputs. Sustained overload can temporarily select a lighter filter while keeping the requested output dimensions. The scheduler tries a higher tier again after performance recovers.

Use `enhancer.setMode('balanced')` and `enhancer.setHdrStrength(80)` to change settings. Read `enhancer.status` for the active mode and HDR flag. Use `enhancer.retry()` after a display or stream change, and `enhancer.destroy()` before replacing the controller. One controller owns one video. See [TypeScript declarations](src/index.d.ts) and [the working example](demo/demo.js).

## HDR behavior and compatibility

- The worker runs the AGCM stage on a 128-pixel-wide sample, normally at most once every 1.8 seconds during playback. It builds a 33 × 33 × 33 color lookup table. The next table blends 40% new data with 60% history. Seeking clears that history. The video itself is shaded at presentation resolution.
- HDR needs an HDR-capable display reported by the browser, WebCodecs `VideoFrame`, a module worker and a validated `rgba16float` WebGPU canvas with extended tone mapping. The renderer picks Display P3 or sRGB for the output. The [WebGPU extended-range canvas](https://developer.chrome.com/blog/new-in-webgpu-129) remains subject to the browser and display’s tone mapping.
- The model estimates highlights from SDR. It cannot recover details clipped from the source or reproduce a studio HDR master. Conversion skips PQ, HLG and unrecognized color metadata. For native HDR renditions, pass `getStreamRange` and call `retry()` on a range change.
- `getCapabilities()` returns preliminary `{ upscale, hdr }` hints. A usable WebGPU adapter and video frame callbacks are required. The renderer checks optional `shader-f16` support and can use standard precision. Without WebGPU the original video remains available. A cross-origin video needs CORS permission for pixel access. Protected video can prevent processing.
- **Tested on Apple M5 Max.** The standalone build was also exercised in headless Chrome using SDR and HDR10 test profiles. Startup can briefly stutter during GPU compilation. Windows NVIDIA, AMD and Intel adapters can use the standard WebGPU path when supported. Device-specific performance and physical HDR output on those systems remain unverified.

Future testing will cover more Apple M-series devices, Windows GPUs and mobile browsers, with particular attention to sustained playback, energy use and HDR display behavior.

## Credits

Thank you to [bloc97 and Anime4K contributors](https://github.com/bloc97/Anime4K), the [Anime4K-WebGPU team](https://github.com/Anime4KWebBoost/Anime4K-WebGPU) and the authors of [HDRTVNet++](https://github.com/xiaom233/HDRTVNet-plus). AniLuma4K uses the pretrained Adaptive Global Color Mapping stage from their [SDR-to-HDR research](https://arxiv.org/abs/2309.04084).

[MIT license](LICENSE) · [Upstream notices, model origin and checksums](NOTICE.md)
