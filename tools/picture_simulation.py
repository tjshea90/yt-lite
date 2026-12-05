#!/usr/bin/env python3
"""What the picture comparison (1.14.0) should show, simulated on ordinary photographs (nothing is read from a tablet).
For each photo: a 16:9 "1080p master" at half size (960x540: the photos are small, the ratios are what matter), the streams 1080p / 720p / 480p made from it by Lanczos,
the screen's scaling of a stream to the shown size done the way the GPU's bilinear sampling does (2 x 2 taps, no mip maps), and the reference = Lanczos of the master to
the shown size. Prints the edge ratio, SSIM and PSNR of each stream at the video page (600 px wide) and at full screen (1024 px wide), like the report's table.
Run: python3 tools/picture_simulation.py photo1.jpg photo2.jpg ...   (needs numpy and PIL; the measures are those of tools/picture_reference.py)"""
import sys
import numpy as np
from PIL import Image
import picture_reference as R


def luma(path):
    a = np.asarray(Image.open(path).convert('RGB')).astype(np.float64)
    return np.floor(0.2126 * a[..., 0] + 0.7152 * a[..., 1] + 0.0722 * a[..., 2] + 0.5)


def lanczos(a, w, h):
    return np.asarray(Image.fromarray(a.astype(np.uint8), 'L').resize((w, h), Image.LANCZOS)).astype(np.float64)


def bilinear(a, w, h):
    """one 2 x 2 bilinear sample per output pixel centre, as a GPU texture unit does"""
    sh, sw = a.shape
    xs = (np.arange(w) + 0.5) * sw / w - 0.5
    ys = (np.arange(h) + 0.5) * sh / h - 0.5
    x0 = np.floor(xs).astype(int); y0 = np.floor(ys).astype(int)
    fx = (xs - x0)[None, :]; fy = (ys - y0)[:, None]
    x0c = np.clip(x0, 0, sw - 1); x1c = np.clip(x0 + 1, 0, sw - 1); y0c = np.clip(y0, 0, sh - 1); y1c = np.clip(y0 + 1, 0, sh - 1)
    A = a[y0c][:, x0c]; B = a[y0c][:, x1c]; C = a[y1c][:, x0c]; D = a[y1c][:, x1c]
    return np.floor(A * (1 - fx) * (1 - fy) + B * fx * (1 - fy) + C * (1 - fx) * fy + D * fx * fy + 0.5)


def main(files):
    streams = {'1080p': 960, '720p': 640, '480p': 427}      # half of 1920 / 1280 / 854
    places = {'video page (600)': 300, 'full screen (1024)': 512}   # half of 600 / 1024
    rows = {}
    for f in files:
        m = luma(f)
        h, w = m.shape
        ch = int(w * 9 / 16)
        m = lanczos(m[(h - ch) // 2:(h - ch) // 2 + ch, :], 960, 540)
        for pl, dw in places.items():
            dh = int(round(dw * 9 / 16))
            ref = lanczos(m, dw, dh).astype(np.uint8)
            for sn, sw in streams.items():
                s = m if sw == 960 else lanczos(m, sw, int(round(sw * 9 / 16)))
                shown = bilinear(s, dw, dh).astype(np.uint8)
                rows.setdefault((pl, sn), []).append((R.detail(shown) / R.detail(ref), R.ssim(shown, ref), R.psnr(shown, ref), R.detail(ref)))
    for (pl, sn), v in rows.items():
        a = np.array(v)
        print(f"{pl:20s} {sn:6s} edge {np.median(a[:, 0]) * 100:5.1f} %  likeness {np.median(a[:, 1]):.3f}  PSNR {np.median(a[:, 2]):5.1f} dB  detail of the reference {np.median(a[:, 3]):.1f}  (n={len(v)}, edge {a[:, 0].min() * 100:.0f} to {a[:, 0].max() * 100:.0f} %)")


if __name__ == '__main__':
    sys.path.insert(0, __file__.rsplit('/', 1)[0] if '/' in __file__ else '.')
    main(sys.argv[1:])
