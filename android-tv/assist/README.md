# Mac-assisted 4K playback

**Mac App 預覽版**　Mac 和電視接到同一個家居網絡，並登入同一個 Aulama ID。在電視播放支援的影片，從「4K」選擇「Mac 4K HDR」，再在 Mac 輸入電視顯示的六位數字。之後只要開啟 Mac App，電視播放相容影片時便會自動連線。可在「4K」停止協作或解除配對。Mac App 支援廣東話、繁體中文和簡體中文。

**早期獨立測試**　Mac 連 Wi-Fi，Google TV Streamer 插網線，透過 ADB 交換臨時信任資料，聲畫經獨立 TLS 連線傳送。高畫質模式把 1080p SDR 轉成 4K PQ 串流，連續 61 分鐘傳送 87,840 幀同 171,562 個 AAC 音訊封包。盒子端嘅解碼佇列冇斷流，影片時間戳誤差次數為零。保留原片色彩嘅 23.976 同 24 fps 短測亦通過。呢啲區域網絡測試唔包括 HDMI 顯示、喇叭輸出或面板亮度。

## Mac app preview

Build with `bash macos/build.sh` from the repository root on Apple Silicon with macOS 15+, Xcode and the Metal tools installed. Open `android-tv/deps/AniLuma4K.app`. For Android TV 14+ with an active 4K HDR10 mode, build the [TV preview](https://github.com/siumiu1968/AulamaAnime_TV/tree/tv/streamer-sr) with `./gradlew -PmacPreview=true :app:assembleRelease`.

Sign in to the same Aulama ID on both devices. On the TV, play a compatible episode and choose **4K → Mac 4K HDR**. Enter the six digits on the Mac. Future playback can reconnect to that Mac automatically. Stop the session or remove the pairing in the TV’s 4K menu.

The preview takes unprotected 1080p AVC SDR at 23.976 or 24 fps, preserves presentation timestamps and returns 3840 × 2160 HEVC Main10 PQ. The TV keeps the audio, subtitles and source URL. Native HDR stays on the TV. If the connection fails, the player attempts to resume the original stream at the current position.

Both devices need internet access for account checks. [Bonjour](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) and [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd) locate the Mac. The TV pins the Mac’s TLS certificate. The Mac checks the TV’s signing key and a fresh account proof. Video travels over local TLS 1.3.

Run `python3 -B macos/tests/link.py android-tv/deps/AniLuma4K.app` with FFmpeg and OpenSSL for loopback checks using synthetic video and simulated accounts. The TV emulator tests inspect the HEVC stream before display. The 61-minute run below used the earlier standalone transport. Visible HDR and speaker sync in the preview remain unverified.

## Playback options

| Option | Best fit | Trade-off |
| --- | --- | --- |
| TV alone | Everyday playback and native HDR | Limited local shader budget. The Streamer missed 24 fps when converting SDR to HDR on screen. |
| TV remote and a small Mac menu bar helper | Higher quality from the sofa | Requires one installation and a reliable LAN. The Mac decodes, enhances and encodes the picture once. |
| Browser alone | Quick SDR setup on supported systems | Check each browser’s [encoder support](https://developer.mozilla.org/en-US/docs/Web/API/VideoEncoder/isConfigSupported_static). Our Chromium test encoded 4K HEVC Main, while the tested Main10 configurations were rejected. |
| HDMI from the Mac | Direct output without a second lossy encode | Requires a suitable display mode, cable and HDR signal chain. No HDMI comparison was measured. |

## What ran

- The [browser probe](../tests/browser-codec.mjs) checks the HEVC configuration record as well as declared support. In [these tests](../benchmarks/assist-web.json), macOS WKWebView accepted the Main10 configuration, emitted 8-bit HEVC for 8-bit input and rejected the tested 10-bit frame constructor. Longer HEVC probes timed out in the hidden web view. This does not establish how all browsers perform.
- The [local network trial](lan.py) uses one ephemeral, pinned TLS 1.3 connection. It sends framed HEVC and AAC directly. ADB establishes trust and collects diagnostics. The box consumes images in a private queue and checks packet ordering without starting speakers or a display. [Receiver measurements](../benchmarks/private-queue.json) cover decoded timing and packet counts. Missing HEVC fence timestamps limit these results to image delivery. A separate visible trial used a private ADB pipe and a tunneled decoder.
- The 61-minute high-quality PQ trial (`gsassistlong`) delivered 87,840 pictures at 24 fps, including eight source loop boundaries. No picture was more than one frame late. The largest gap was 79.25 ms. The Mac's GPU averaged 8.46 ms per frame. The stream averaged 5.33 Mbps and peaked at 20.05 Mbps in one-second sender intervals, including audio and framing. The source was a repeating 448-second clip. More complex content can require much more bandwidth.
- The high-quality Rec.709 tests used 24 fps for 48 seconds and 24000/1001 fps for 90 seconds. Both maintained the source clock and delivered all video pictures and audio packets. The busier source averaged 21.79 Mbps and reached 56.49 Mbps in one sender interval. Test throughput before choosing the bitrate. The decoder exposed [an HDR metadata key](https://developer.android.com/reference/android/media/MediaFormat#KEY_HDR_STATIC_INFO) even with SDR. In two matched 48-second trials at 24000/1001 fps, both streams delivered 1,151 frames. The 25-byte descriptor was zero-filled for SDR and contained 21 nonzero bytes for PQ. Check colour primaries and transfer characteristics alongside the payload.
- [Segment checks](../benchmarks/assist-hls.json) ran separately on the Mac. All 60 segments across two clocks started independently with PQ and HDR10 metadata. Each contained 24 pictures. The fractional test retimed the same video. The tests checked all audio and video timestamps. A [separate test](../benchmarks/assist-seek.json) used 42 SDR segments at 24000/1001 fps. FFmpeg decoded the first frame at or after each of six seek targets over loopback HTTPS on the Mac. These tests use prepared segments. Live seeking with Media3 on the TV remains untested.
- The quality model uses five convolution layers and 16 feature channels. It learns 2× luma residuals from synthetic contours, textures and translated pairs. The [training script](train.py) requires PyTorch only when retraining. It writes a new header under the local deps folder. The Metal build uses the included FP16 weights. The light mode uses the same hybrid filter as the TV. Native HDR passthrough and optional SDR-to-PQ conversion are separate paths.

## Picture quality

Same 12 crops of the 4K reference after downscaling to AVC 1080p. The TV values come from the rendered buffer. The Mac values include a hardware HEVC Main10 encode followed by software decode, before display. Rec.709 luma errors use 8-bit code units. Conversion and rounding differences remain.

| Path | PSNR (dB) | SSIM | Edge RMSE ↓ | Halo p95 ↓ |
| --- | ---: | ---: | ---: | ---: |
| [Bilinear](../benchmarks/streamer-scenes.json) | 32.34 | 0.93643 | 16.34 | 0.25 |
| Streamer mode 29 | 33.08 | 0.94662 | 13.84 | 2.99 |
| [Mac light, 40 Mbps target](../benchmarks/assist-sdr.json) | 33.16 | 0.94779 | 14.09 | 2.75 |
| [Mac quality, 40 Mbps target](../benchmarks/assist-quality-sdr.json) | 33.54 | 0.94909 | 12.90 | 1.00 |

Start at a 40 Mbps encoder target when the connection allows it. The sample averaged 27.65 Mbps. A 60 Mbps target averaged 40.96 Mbps and lowered edge RMSE to 12.76. On [three synthetic pans](../benchmarks/assist-ink.json), quality mode reduced registered edge shimmer by 14–23% relative to mode 29. These measurements do not predict every show. The [PQ](../benchmarks/assist-quality-compression.json) and [light PQ](../benchmarks/assist-compression.json) checks compare each 10-bit stream to its own output before encoding. They measure compression loss only.

## Reproduce

Use the [Android TV setup](../README.md) and prepare the SDR, fractional and 4K reference fixtures. Run from the android-tv folder on Apple Silicon with the Metal toolchain, FFmpeg, Python and NumPy. Offline checks need no receiver.

```sh
bash assist/compile.sh
python3 assist/encode_quality.py --sdr --quality
python3 assist/encode_quality.py --quality
python3 assist/ink_quality.py
python3 assist/segments.py
python3 assist/seek.py
```

For a private decoder check, use an authorized Android 13+ test device in standby, ADB over the same private IPv4 subnet, OpenSSL and a fresh run name. The lab APK requests Internet and network state access and a time-limited partial wake lock. The harness exits on an interactive display or elevated thermal status. It does not change display settings.

```sh
python3 assist/lan.py localtrial 24 40 quality
python3 assist/lan.py localsdr 48 40 sdr-quality 1000
python3 assist/lan.py localfilm 90 40 sdr-quality 1001
python3 assist/lan.py localpq 48 40 quality 1001
python3 tests/check-private.py --realtime localtrial localsdr localfilm localpq
bash silent.sh privatehdr 60 clip=5
python3 tests/check-private.py --realtime privatehdr
```
