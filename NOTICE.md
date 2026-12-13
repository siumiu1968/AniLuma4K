# AniLuma4K credits and licenses

AniLuma4K is an independent browser integration by Aulama contributors, distributed under the [MIT license](LICENSE). We thank the following projects for the algorithms, WebGPU implementation and trained weights. Their original notices travel with the distribution.

| Project | How AniLuma4K uses it | License |
| --- | --- | --- |
| [Anime4K](https://github.com/bloc97/Anime4K) by bloc97 and contributors | The restoration and upscaling algorithms behind the anime filters. | [MIT](licenses/Anime4K.txt) |
| [Anime4K-WebGPU](https://github.com/Anime4KWebBoost/Anime4K-WebGPU) by the Anime4KWebBoost team | [anime4k-webgpu 1.0.0](https://www.npmjs.com/package/anime4k-webgpu/v/1.0.0) provides ModeA, ClampHighlights, CNNM and CNNx2M. The browser bundle includes that dependency. | [MIT notice shipped in the package](licenses/Anime4K-WebGPU.txt) |
| [HDRTVNet++](https://github.com/xiaom233/HDRTVNet-plus) by Xiangyu Chen, Zheyuan Li and coauthors | JavaScript implementation of Adaptive Global Color Mapping (AGCM), with the pretrained AGCM weights redistributed in a browser-readable form. | [MIT](licenses/HDRTVNet-plus.txt) |

The HDR model is described in [Towards Efficient SDRTV-to-HDRTV by Learning from Image Formation](https://arxiv.org/abs/2309.04084). This project uses the AGCM stage only. The full HDRTVNet++ local enhancement and highlight reconstruction pipeline is outside the scope of this player.

Aulama’s code schedules frames, selects and combines GPU operations, reuses temporary textures, fits the presentation to the player, runs scene inference in a worker and maps its results to an extended-range canvas. The Apple path preserves the installed model weights. It groups compatible operations at runtime. No upstream endorsement is implied.

## Verifying the HDR weights

The [original AGCM.pth](https://github.com/xiaom233/HDRTVNet-plus/blob/c77ad33a2d186482ef1f4d23990cbf39d8dbd727/pretrained_models/AGCM.pth) is pinned to commit `c77ad33a2d186482ef1f4d23990cbf39d8dbd727`. The source distribution includes `src/aiHdrAgcm.bin`. It begins with `AGCM01` and two zero bytes, followed by 35,251 unmodified little-endian float32 values in the order given by `AI_HDR_WEIGHTS_LAYOUT` in [aiHdrModel.js](src/aiHdrModel.js). The model was neither retrained nor quantized.

| File | SHA-256 |
| --- | --- |
| `AGCM.pth` | `cd60200bbced1856c17f8a96b13ce56cb578dfe08a682ab2676a09be98066c82` |
| `aiHdrAgcm.bin` | `30d6a6f8cd8e0234627956255d5f983a8a83aa812dc46b7008537ee284e9f6df` |

To check the conversion from a source checkout, download the pinned checkpoint and run the following command. It verifies the input hash, reads the 38 tensor buffers without executing the PyTorch pickle and compares the repacked bytes with the included file.

```sh
python3 scripts/verify-agcm.py /path/to/AGCM.pth
```

When copying the compiled browser files, keep `dist/LICENSE` and `dist/THIRD-PARTY-NOTICES.txt` with the code and weights.
