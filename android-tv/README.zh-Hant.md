# AniLuma4K 電視版實驗

[English](README.md) · [實測數據](benchmarks/)

這個獨立播放器用來測試電視能否同時顯示 1080p 操作介面和 4K 影片。測試片存放在本機，立體聲音軌以靜音播放，提供同步時鐘。3840 × 2160 影片層代表送入顯示引擎的解像度。面板逐像素輸出、喇叭延遲和耗電量仍需另外量度。

## 播放方式

| 片源 | 處理方式 | 輸出 |
| --- | --- | --- |
| Android TV 播放 1080p SDR | ARM 解碼，以 OpenGL ES 重建亮度，再經 MJPEG 硬件解碼送到影片層 | 4K SDR |
| Google TV Streamer 播放 1080p SDR | 硬件解碼 AVC，以 OpenGL ES 水平和垂直兩次重建畫面，送到 4K SurfaceView | 4K SDR |
| HEVC Main10，BT.2020 PQ 或 HLG | 硬件解碼，透過通道播放 | 保留片源 HDR 訊號 |
| SDR 轉 HDR | 自適應色彩模型、查找表與 10 位元 PQ 輸出 | 分別測量渲染和 HEVC 編碼 |

[Route.java](Route.java) 會按片源格式和裝置能力選擇播放方式。兩種 SDR 模式均適用於無加密的 8 位元 BT.709 有限範圍 AVC 片源，解像度為 1920 × 1080，保留 24 或 24000/1001 fps 的原片幀率。電視的 MJPEG 模式需要 4K MJPEG 硬件解碼和通道播放。沒有這種解碼器的 4K 裝置可用 `gles=1` 啟用 Streamer 模式。持續未能及時完成繪製或溫度上升時，[PlaybackBudget.java](PlaybackBudget.java) 會降低運算量。遇到不支援的格式、受保護內容或持續超負荷時，實驗會結束，應用程式應保留原有播放方式。

Streamer 預設使用模式 29。第一遍重建時把亮度存入中間影像的透明度通道，第二遍可直接取用。相鄰像素共用取樣，減少讀取次數。持續超時會先改用固定雙向濾鏡（12），再降至較輕量的模式（11）。[實測數據](benchmarks/) 包括 4K 參考畫面比較、三個方向的移動線條測試和實際顯示時間。

## 在測試機執行

使用已安裝 Xcode 命令列工具、JDK 17、Android SDK 36、Build Tools 36.0.0、NDK r27d、ADB、CMake、Ninja、Python 3、NumPy、Node.js 和 FFmpeg（含 x264、x265）的 Mac。設定 `ANDROID_SDK_ROOT`、`ANDROID_NDK_HOME` 和 `ANDROID_SERIAL`，再於本目錄執行 [重建及播放指令](README.md#run-on-a-test-tv)。測試簽署金鑰和影片只會在本機產生。

每次測試要使用新名稱。`smart` 後的數字是秒數，61 分鐘測試填 3660。測試會佔用前景，切換應用程式或系統報告嚴重過熱時就會停止。執行 `adb -s "$ANDROID_SERIAL" uninstall org.aulama.lab.hdrprobe` 可移除測試程式及其私人測試片。

## 解讀結果

- **畫質**　用 12 格細節豐富的 4K 參考畫面比較亮度誤差。Streamer 另以每格移動一個像素的線稿量度清晰度、光暈及閃爍。讀回像素與播放計時分開測試。另可在重建前將 `TEST_STILL` 指向自己的 4096 × 2160 圖片，重做線稿平移測試。
- **色彩**　原生 HDR10 和 HLG 測試會核對解碼器傳遞的色彩資料。SDR 轉 HDR 另以 10 位元緩衝區讀值和浮點參考值比較，並獨立量度播放速度。`encode=1` 會一併測量 HEVC 編碼成本。
- **同步**　可用 `align=1` 追蹤 48 kHz 立體聲 PCM16 時鐘的相對偏移。保留起始差值，每秒最多增減一個立體聲樣本，每次以 512 個取樣點平滑過渡。遇到時鐘突變便停止校正。報告會保留原始時間戳。
- **[Mac 協作](assist/)**　支援本機 Metal 運算及 HEVC Main10 硬件編碼。區域網絡測試透過 ADB 交換臨時信任資料，聲畫經獨立 TLS 連線傳送。另設 ADB 管道測試畫面輸出。

[各項測試指令](README.md#reproduce-individual-checks) · [模型、測試素材來源及授權](README.md#sources-and-licensing)
