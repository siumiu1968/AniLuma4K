"""Check the browser weights against the pinned HDRTVNet++ AGCM checkpoint."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import sys
from zipfile import ZipFile

if len(sys.argv) != 2:
    raise SystemExit("Usage: python3 scripts/verify-agcm.py /path/to/AGCM.pth")

original = Path(sys.argv[1]).read_bytes()
if sha256(original).hexdigest() != "cd60200bbced1856c17f8a96b13ce56cb578dfe08a682ab2676a09be98066c82":
    raise SystemExit("Checkpoint differs from the pinned file in NOTICE.md")

# The source groups scale tensors before shift tensors. The browser pairs
# scale and shift by layer. Only read the raw storages, never the pickle.
order = [*range(20), 20, 21, 26, 27, 22, 23, 28, 29, 24, 25, 30, 31, *range(32, 38)]
with ZipFile(BytesIO(original)) as archive:
    packed = b"AGCM01\0\0" + b"".join(archive.read(f"archive/data/{i}") for i in order)

local = Path(__file__).resolve().parents[1] / "src" / "aiHdrAgcm.bin"
if packed != local.read_bytes():
    raise SystemExit("The browser weights do not match the checkpoint")
print(f"Verified {len(order)} tensors, {(len(packed) - 8) // 4} float32 values")
print(f"SHA-256 {sha256(packed).hexdigest()}")
