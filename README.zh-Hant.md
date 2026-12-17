# AniLuma4K

**在瀏覽器即時提升動畫解像度，並按畫面調整 HDR。** [English](README.md) · [下載示範播放器](https://github.com/siumiu1968/AniLuma4K/releases/latest) · [M5 Max 測試方法及數據](benchmarks/README.md) · [Android TV 實驗](android-tv/README.zh-Hant.md)

AniLuma4K 將 [Anime4K](https://github.com/bloc97/Anime4K) 的影像修復及升頻，與 [HDRTVNet++](https://github.com/xiaom233/HDRTVNet-plus) 的自適應色彩模型結合。影片在本機透過 WebGPU 和背景工作程序處理。升頻和 SDR 轉 HDR 可以一起使用，也可以獨立開關。

我們針對動畫的線條和平塗色塊調整處理流程。HDR 保留原片中間調的亮度關係，讓高光有更多表現空間。色彩查找表會逐步過渡，減少畫面顏色突然跳動。名字中的 **Ani** 來自 Anime，**Luma** 代表亮度訊號，**4K** 是升頻的目標上限。

## Apple Silicon 的能耗表現

在 Apple M5 Max 上，同樣使用 **3840 × 2160、畫質模式和 100% HDR**，優化後每焦耳估算能量可處理的影片幀數增加 **32.4%**。兩個版本使用相同片源、濾鏡級別及輸出尺寸。

| 指標 | 舊版播放器 | 優化後 | 變化 |
| --- | ---: | ---: | ---: |
| Chrome 程序每幀估算能耗 | 21.12 mJ | 15.95 mJ | −24.5% |
| 每幀 GPU 時間 | 6.74 ms | 6.02 ms | −10.7% |
| 追蹤到的使用中紋理空間 | 743.8 MiB | 427.4 MiB | −42.5% |
| 量度期間的跌幀數 | 0 / 1,157 | 0 / 1,156 | — |

測試使用整合版播放器、macOS 27.3、Chrome 159.0.8154.58，以及本機 1080p、23.976 fps 的 H.264 合成測試影片。數據不包括首次啟動。程序能耗估算無法直接推算整部電腦的耗電量或電池續航。[查看全部 16 組測試、比較方法及限制。](benchmarks/README.md)

Apple GPU 路徑會合併可共用輸入的卷積運算，一次寫入四個子像素，並在最後一次讀取後重用臨時紋理。升頻和 HDR 共用 GPU 裝置及中間影像。當 HDR 畫面已接管輸出，播放器便可省去一次全尺寸 SDR 繪製。渲染跟隨影片解碼節奏，暫停時不會持續重畫同一幀。

## Android TV 的 4K 播放實測

從 Android 的顯示紀錄可見，兩部裝置的操作介面都維持在 1080p，獨立影片層則以 **3840 × 2160** 運作。我們用[獨立測試播放器](android-tv/README.zh-Hant.md)播放同一段 1080p SDR 影片，兩部裝置各自在本機升頻至 4K，以 **24 fps 連續播放 61 分鐘**。扣除開首兩秒後，[兩次測試](android-tv/benchmarks/README.md#sustained-playback)都沒有錄得過長的幀間隔，音訊緩衝區亦未曾耗盡。

| 裝置 | 如何輸出 4K 影片 | 預熱後量得的幀數 |
| --- | --- | ---: |
| [Android TV](android-tv/benchmarks/playback.json) | 用輕量模型重建亮度細節，將畫面長闊各放大至兩倍，再經電視的 MJPEG 硬件解碼器送到影片層。 | 87,774 |
| [Google TV Streamer](android-tv/benchmarks/streamer.json) | 用硬件解碼 AVC，再以 OpenGL ES 分兩次沿水平和垂直方向升頻（模式 12）。 | 87,794 |

**電視上的畫面細節**　我們抽取 12 幀動畫，對照原始 4K 畫面。輕量模型的[亮度結構相似度（SSIM）為 0.9588](android-tv/benchmarks/quality.json)，高於雙線性放大（0.9484），低於 Lanczos（0.9627）。分數越接近 1，代表越接近原畫。

**移動中的細線**　Streamer 的模式 12 令輪廓更銳利，但鏡頭平移時線條更容易閃爍。調整濾鏡處理高對比邊緣的方式後，我們從 12 幀 4K 動畫各截取一個區域，[比較結果](android-tv/benchmarks/README.md#accuracy-on-4k-animation)顯示模式 29 的邊緣誤差（RMSE）比雙線性放大低 **15.3%**。另用線條測試圖作水平、垂直和斜向平移，三個方向的閃爍都沒有增加，部分邊緣仍有光暈。模式 29 維持 24 fps 達 26 分 37 秒，之後因顯示器休眠而中斷。

**HDR**　電視以 23.98 fps 連續播放原生 4K HDR10 影片 61 分鐘。Streamer 在本機將 SDR 轉成 HDR 時未能維持 24 fps。改由 [Mac 轉換並透過區域網絡傳送](android-tv/assist/)後，Streamer 在關屏狀態下用 61 分鐘接收及解碼全部 87,840 幀。這次測試只核對解碼端收到的畫面，HDMI 輸出和面板亮度仍待驗證。

**Mac App 預覽版**　[配對 Mac 和 Android TV](android-tv/assist/) 後，可在家中網絡將支援的 1080p SDR 影片轉成 4K HDR。首次在 Mac 輸入電視顯示的配對碼。之後只要兩邊登入同一個 Aulama ID，電視就會自動連接已配對的 Mac。

## 用本機影片試播

1. 在 [Releases](https://github.com/siumiu1968/AniLuma4K/releases/latest) 下載 [**AniLuma4K-v0.1.0-browser.zip**](https://github.com/siumiu1968/AniLuma4K/releases/download/v0.1.0/AniLuma4K-v0.1.0-browser.zip) 並解壓縮。
2. 在解壓後的資料夾執行 `node scripts/serve.mjs`，也可使用 `python3 -m http.server 4173 --bind 127.0.0.1`。
3. 打開[本機示範頁面](http://127.0.0.1:4173/demo/)，按 **Open video** 選擇一段 SDR 影片。先試 **Quality**，如果螢幕支援 HDR，再逐步增加 HDR 強度。

示範頁面只在裝置內讀取影片，不會上傳檔案、傳送分析數據或從外部下載模型。請經 localhost 或 HTTPS 開啟，以便使用 WebGPU 和模組工作程序。直接打開 HTML 檔案可能會被瀏覽器限制。

如要從原始碼建置，請使用 Node.js 22 或以上版本及 npm。

```sh
git clone https://github.com/siumiu1968/AniLuma4K.git
cd AniLuma4K
npm ci
npm start
```

`npm test` 執行單元測試。`npm run build` 產生 `dist/`。`npm run benchmark` 用已記錄的數據重新計算表格。

## 加入自己的播放器

把建置或下載所得的整個 `dist/` 資料夾複製到網站，保留 JavaScript 分拆檔案、工作程序、權重及授權聲明。直接引用瀏覽器模組，讓程式能按相對路徑找到工作程序及模型。

```html
<div id="stage"><video id="movie" src="./clip.mp4" playsinline></video></div>
<button id="toggle" type="button">播放 / 暫停</button>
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

  // 移除播放器時呼叫 enhancer.destroy()。
</script>
```

原本的影片元素繼續負責解碼、播放、聲音和跳轉進度。請為影片設置獨立的定位容器。AniLuma4K 會加入不攔截滑鼠或觸控的畫布，首幀增強畫面準備好前繼續顯示原片。自訂控制列及字幕應放在畫布上方或容器外。進入全螢幕時請選用整個容器。系統原生影片全螢幕或子母畫面可能只顯示原片。

## 參數

| `createEnhancer(video, options)` | 預設值 | 用途 |
| --- | --- | --- |
| `mode` | `'quality'` | 要求的最高濾鏡級別。`'off'` 保持原片尺寸，可單獨使用 HDR。 |
| `hdrStrength` | `0` | 0 至 100 的數值。0 停止 HDR 處理，100 套用完整轉換。百分比代表混合強度，與螢幕的實際亮度單位 nits 無關。 |
| `getStreamRange` | 未設定 | 可選函式，按串流資料回傳 `'SDR'`、`'PQ'`、`'HLG'` 或 `undefined`。已知是原生 HDR 時請傳入對應格式。 |
| `onChange` | 未設定 | 實際顯示狀態改變時收到 `{ mode, hdr }`。 |
| `onError` | 未設定 | 收到 `(error, feature)`，其中 `feature` 是 `'upscale'` 或 `'hdr'`。可檢查 `error.code` 了解原因。 |

| 模式 | 升頻目標上限 | 像素比例上限 | 處理方式 |
| --- | --- | ---: | --- |
| `off` 原片 | 原始尺寸 | — | 顯示原片或只做 HDR 轉換 |
| `fast` 快速 | 1920 × 1080 | 1 | 限制高光，再選用修復或兩倍升頻 |
| `balanced` 平衡 | 2560 × 1440 | 1.5 | 先修復，有需要時再做兩倍升頻 |
| `quality` 畫質 | 3840 × 2160 | 2 | Anime4K ModeA，在相容的 Apple GPU 上使用專用優化 |

程式會參考播放器可見範圍和裝置像素比例，按原片比例計算目標尺寸，每邊最多放大兩倍。1080p 片源在足夠大的播放範圍內可達 UHD，720p 片源最高為 1440p。升頻上限不會令較高解像度的片源縮小。當 GPU 長時間負荷過高，程式可以暫時改用較輕量的濾鏡，同時保留目標尺寸。效能持續回穩後會再嘗試較高級別。

用 `enhancer.setMode('balanced')` 和 `enhancer.setHdrStrength(80)` 即時調整設定。`enhancer.status` 會回報目前的模式和 HDR 狀態。更換螢幕或串流格式後可呼叫 `enhancer.retry()`。替換控制器前請執行 `enhancer.destroy()`。每個影片元素同時只使用一個控制器。另見 [TypeScript 型別](src/index.d.ts)及[完整示範](demo/demo.js)。

## HDR 及裝置相容性

- 背景工作程序會用闊度為 128 像素的畫面樣本執行 AGCM。正常播放時最多每 1.8 秒更新一次，產生 33 × 33 × 33 的色彩查找表。每次混合 40% 新資料及 60% 歷史資料，跳轉進度後會重設。影片本身會按輸出尺寸繪製。
- HDR 需要瀏覽器識別到兼容螢幕、WebCodecs `VideoFrame`、模組工作程序，以及通過驗證的 `rgba16float` WebGPU 延伸動態範圍畫布。程式會選用 Display P3 或 sRGB。[WebGPU 延伸動態範圍畫布](https://developer.chrome.com/blog/new-in-webgpu-129) 的最終效果亦取決於瀏覽器及螢幕的色調映射。
- 模型會估算 SDR 影片的高光，無法還原原片已截斷的細節，也不能重現製作室的 HDR 母帶。遇到 PQ、HLG 或無法識別的色彩資料會跳過轉換。原生 HDR 串流應提供 `getStreamRange`，並在動態範圍改變時呼叫 `retry()`。
- `getCapabilities()` 只回報初步的 `{ upscale, hdr }` 支援情況。實際使用需要可用的 WebGPU 裝置和影片幀回呼。程式會檢查 `shader-f16`，也支援標準精度。無法使用 WebGPU 時仍可播放原片。跨網域影片需要 CORS 讀取權限，受保護的影片也可能限制像素處理。
- **已在 Apple M5 Max 測試。** 獨立版另以無介面 Chrome 的 SDR 和 HDR10 測試設定驗證。第一次編譯 GPU 程式時可能短暫停頓。Windows 上的 NVIDIA、AMD 和 Intel 顯示卡如支援所需功能，可使用通用 WebGPU 路徑。這些裝置的實際效能和實體 HDR 顯示效果仍待驗證。

後續會擴大測試至更多 Apple M 系列裝置、Windows 顯示卡和手機瀏覽器，重點檢查長時間播放、能耗及 HDR 顯示效果。

## 鳴謝

感謝 [bloc97 和 Anime4K 貢獻者](https://github.com/bloc97/Anime4K)、[Anime4K-WebGPU 團隊](https://github.com/Anime4KWebBoost/Anime4K-WebGPU)及 [HDRTVNet++ 作者](https://github.com/xiaom233/HDRTVNet-plus)。AniLuma4K 採用其 [SDR 轉 HDR 研究](https://arxiv.org/abs/2309.04084)中的自適應全域色彩映射模型及預訓練權重。

[MIT 授權](LICENSE) · [上游授權、模型來源及校驗碼](NOTICE.md)
