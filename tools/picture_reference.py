#!/usr/bin/env python3
"""Independent reference for common/src/app/ytlite/ui/PictureMetrics.kt (numpy + PIL), used to make the constants in
android/src/test/kotlin/app/ytlite/ui/PictureMetricsTest.kt: the same synthetic pictures (an integer generator both languages can run),
PIL's LANCZOS resize, and numpy versions of Sobel detail, SSIM (8x8 windows, step 4) and PSNR written separately from the Kotlin ones.
Run: python3 tools/picture_reference.py   (prints the Kotlin constants)."""
import math
import numpy as np
from PIL import Image


def synth(w, h, seed):
    s = seed & 0xFFFFFFFF
    out = np.zeros((h, w), dtype=np.int64)
    for y in range(h):
        for x in range(w):
            s = (s * 1103515245 + 12345) & 0xFFFFFFFF
            noise = ((s >> 16) & 0x7FFF) % 15 - 7
            base = 128.0 + 55 * math.sin(x * 0.045 + y * 0.021) + 35 * math.sin(y * 0.093 - x * 0.017)
            edge = 30 if ((x // 41) + (y // 23)) % 2 == 0 else 0
            v = math.floor(base + edge + noise + 0.5)
            out[y, x] = min(255, max(0, v))
    return out.astype(np.uint8)


def box3(a):
    p = np.pad(a.astype(np.int64), 1, mode='edge')
    h, w = a.shape
    acc = np.zeros((h, w), dtype=np.int64)
    for dy in range(3):
        for dx in range(3):
            acc += p[dy:dy + h, dx:dx + w]
    return ((acc + 4) // 9).astype(np.uint8)   # round half up, like the Kotlin helper


def detail(a):
    a = a.astype(np.int64)
    gx = (a[:-2, 2:] + 2 * a[1:-1, 2:] + a[2:, 2:]) - (a[:-2, :-2] + 2 * a[1:-1, :-2] + a[2:, :-2])
    gy = (a[2:, :-2] + 2 * a[2:, 1:-1] + a[2:, 2:]) - (a[:-2, :-2] + 2 * a[:-2, 1:-1] + a[:-2, 2:])
    return float(np.sqrt(gx * gx + gy * gy).mean() / 8.0)


def fine(a):
    """mean |4-neighbour Laplacian| over the inside of the picture (PictureMetrics.fine)"""
    a = a.astype(np.int64)
    lap = a[:-2, 1:-1] + a[2:, 1:-1] + a[1:-1, :-2] + a[1:-1, 2:] - 4 * a[1:-1, 1:-1]
    return float(np.abs(lap).mean())


def ssim(a, b, win=8, step=4):
    a = a.astype(np.float64); b = b.astype(np.float64)
    c1 = (0.01 * 255) ** 2; c2 = (0.03 * 255) ** 2
    h, w = a.shape
    vals = []
    for y in range(0, h - win + 1, step):
        for x in range(0, w - win + 1, step):
            pa = a[y:y + win, x:x + win]; pb = b[y:y + win, x:x + win]
            ma, mb = pa.mean(), pb.mean()
            va, vb = pa.var(), pb.var()
            cov = ((pa - ma) * (pb - mb)).mean()
            vals.append(((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2)))
    return float(np.mean(vals))


def psnr(a, b):
    d = a.astype(np.float64) - b.astype(np.float64)
    mse = (d * d).mean()
    return 99.0 if mse == 0 else min(99.0, 10 * math.log10(255.0 * 255.0 / mse))


def lit(a):
    return ", ".join(str(int(v)) for v in a.flatten())


if __name__ == '__main__':
    big = synth(400, 300, 1)
    soft = box3(big)
    other = synth(400, 300, 99)
    print("// synth(400,300,1) detail          =", repr(detail(big)))
    print("// box3(synth(400,300,1)) detail    =", repr(detail(soft)))
    print("// sharpness soft/big               =", repr(detail(soft) / detail(big)))
    print("// fine(synth(400,300,1))            =", repr(fine(big)))
    print("// fine(box3(synth(400,300,1)))      =", repr(fine(soft)))
    print("// fineness soft/big                  =", repr(fine(soft) / fine(big)))
    print("// ssim(big, soft)                  =", repr(ssim(big, soft)))
    print("// psnr(big, soft)                  =", repr(psnr(big, soft)))
    print("// ssim(big, big)                   =", repr(ssim(big, big)))
    print("// ssim(big, other seed)            =", repr(ssim(big, other)))
    print("// psnr(big, other seed)            =", repr(psnr(big, other)))
    small = synth(48, 36, 7)
    down = np.asarray(Image.fromarray(small, 'L').resize((20, 15), Image.LANCZOS))
    print("val DOWN_SRC_SEED = 7  // 48 x 36 -> 20 x 15")
    print("val DOWN = intArrayOf(" + lit(down) + ")")
    tiny = synth(20, 15, 3)
    up = np.asarray(Image.fromarray(tiny, 'L').resize((32, 24), Image.LANCZOS))
    print("val UP_SRC_SEED = 3  // 20 x 15 -> 32 x 24")
    print("val UP = intArrayOf(" + lit(up) + ")")
    # a larger reduction: 160 x 90 -> 40 x 22
    wide = synth(160, 90, 11)
    d4 = np.asarray(Image.fromarray(wide, 'L').resize((40, 22), Image.LANCZOS))
    print("val DOWN4_SRC_SEED = 11  // 160 x 90 -> 40 x 22")
    print("val DOWN4 = intArrayOf(" + lit(d4) + ")")
