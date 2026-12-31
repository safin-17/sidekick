from __future__ import annotations

from pathlib import Path

import numpy as np
from PIL import Image, ImageEnhance

REPO_ROOT = Path(__file__).resolve().parents[2]
SOURCE_PNG = REPO_ROOT / "shared" / "assets" / "sidekick-icon-1024.png"
PC_ICO = REPO_ROOT / "pc-app" / "assets" / "sidekick.ico"
PC_FAVICON = REPO_ROOT / "pc-app" / "frontend" / "public" / "icon.png"
PREVIEW_256 = REPO_ROOT / "pc-app" / "assets" / "preview_256.png"
PREVIEW_32 = REPO_ROOT / "pc-app" / "assets" / "preview_32.png"
ANDROID_RES = REPO_ROOT / "android-app" / "app" / "src" / "main" / "res"

ICON_SIZES = [256, 128, 64, 48, 32, 24, 16]

ANDROID_MIPMAPS = {
    "mipmap-mdpi": (48, 108),
    "mipmap-hdpi": (72, 162),
    "mipmap-xhdpi": (96, 216),
    "mipmap-xxhdpi": (144, 324),
    "mipmap-xxxhdpi": (192, 432),
}


def extract_transparent_emblem(source: Image.Image) -> Image.Image:
    """Remove dark backdrop and return a dead-centered glowing emblem (RGBA) anchored on the inner cyan orb."""
    arr = np.array(source.convert("RGBA"), dtype=np.float32)
    h, w, _ = arr.shape
    rgb = arr[:, :, :3]

    # Sample the dark outer border to estimate exact background color.
    border_pixels = np.concatenate(
        [
            rgb[0:20, :, :].reshape(-1, 3),
            rgb[h - 20 : h, :, :].reshape(-1, 3),
            rgb[:, 0:20, :].reshape(-1, 3),
            rgb[:, w - 20 : w, :].reshape(-1, 3),
        ],
        axis=0,
    )
    bg_color = np.median(border_pixels, axis=0)

    # Locate the exact visual center of the bright cyan-mint middle bars inside the central 40% box.
    y_lo, y_hi = int(h * 0.30), int(h * 0.70)
    x_lo, x_hi = int(w * 0.30), int(w * 0.70)
    center_rgb = rgb[y_lo:y_hi, x_lo:x_hi, :]
    bright_bars = (center_rgb[:, :, 1] > 180) & (center_rgb[:, :, 2] > 175)
    by, bx = np.where(bright_bars)
    if by.size > 0:
        orb_cx = int(round(x_lo + float(bx.mean())))
        orb_cy = int(round(y_lo + float(by.mean())))
    else:
        orb_cx, orb_cy = w // 2, h // 2

    # Distance from dark background + luminance cue so cyan-mint orb & glass rings pop cleanly.
    diff = np.maximum(rgb - bg_color[None, None, :], 0.0)
    max_diff = np.max(diff, axis=2)
    luma_diff = 0.299 * diff[:, :, 0] + 0.587 * diff[:, :, 1] + 0.114 * diff[:, :, 2]
    signal = np.maximum(max_diff, luma_diff * 1.15)

    # Tight radial mask centered on (orb_cx, orb_cy) to strip faint outer shadow/corners.
    yy, xx = np.mgrid[0:h, 0:w]
    r_norm = np.sqrt(((xx - orb_cx) / (w * 0.5)) ** 2 + ((yy - orb_cy) / (h * 0.5)) ** 2)
    radial = np.clip((0.70 - r_norm) / 0.10, 0.0, 1.0)

    alpha_raw = np.clip((signal - 22.0) / 52.0, 0.0, 1.0)
    alpha_raw = np.power(alpha_raw, 0.85) * radial

    safe_a = np.maximum(alpha_raw[:, :, None], 0.12)
    fg_rgb = np.clip((rgb - bg_color[None, None, :] * (1.0 - alpha_raw[:, :, None])) / safe_a, 0.0, 255.0)

    out_arr = np.zeros_like(arr, dtype=np.uint8)
    out_arr[:, :, :3] = fg_rgb.astype(np.uint8)
    out_arr[:, :, 3] = (alpha_raw * 255.0).astype(np.uint8)

    emblem = Image.fromarray(out_arr, mode="RGBA")

    # Symmetric square canvas anchored EXACTLY on the inner cyan orb (orb_cx, orb_cy).
    alpha_mask = out_arr[:, :, 3] > 24
    ys, xs = np.where(alpha_mask)
    if ys.size == 0 or xs.size == 0:
        return emblem
    x0, x1 = int(xs.min()), int(xs.max())
    y0, y1 = int(ys.min()), int(ys.max())
    max_radius = max(orb_cx - x0, x1 - orb_cx, orb_cy - y0, y1 - orb_cy)
    pad = int(max_radius * 0.06)
    half = max_radius + pad

    canvas = Image.new("RGBA", (half * 2, half * 2), (0, 0, 0, 0))
    canvas.paste(emblem, (half - orb_cx, half - orb_cy))

    rgb_img = canvas.convert("RGB")
    alpha_ch = canvas.split()[3]
    rgb_img = ImageEnhance.Color(rgb_img).enhance(1.16)
    rgb_img = ImageEnhance.Contrast(rgb_img).enhance(1.10)
    boosted = rgb_img.convert("RGBA")
    boosted.putalpha(alpha_ch)
    return boosted


def render_sized(emblem: Image.Image, size: int, fill_ratio: float = 0.94) -> Image.Image:
    inner = max(1, int(round(size * fill_ratio)))
    resized = emblem.resize((inner, inner), Image.Resampling.LANCZOS)
    if size <= 48:
        resized = ImageEnhance.Sharpness(resized).enhance(1.25)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    offset = (size - inner) // 2
    canvas.paste(resized, (offset, offset), resized)
    return canvas


def main() -> None:
    if not SOURCE_PNG.exists():
        raise FileNotFoundError(f"Master icon not found: {SOURCE_PNG}")

    PC_ICO.parent.mkdir(parents=True, exist_ok=True)
    PC_FAVICON.parent.mkdir(parents=True, exist_ok=True)

    master = Image.open(SOURCE_PNG).convert("RGBA")
    emblem = extract_transparent_emblem(master)

    frames = [render_sized(emblem, s, fill_ratio=0.96) for s in ICON_SIZES]
    frames[0].save(
        PC_ICO,
        format="ICO",
        sizes=[(s, s) for s in ICON_SIZES],
        bitmap_format="bmp",
        append_images=frames[1:],
    )

    frames[0].save(PREVIEW_256, format="PNG")
    render_sized(emblem, 32, fill_ratio=0.96).save(PREVIEW_32, format="PNG")
    render_sized(emblem, 192, fill_ratio=0.94).save(PC_FAVICON, format="PNG")

    for folder, (legacy_size, fg_size) in ANDROID_MIPMAPS.items():
        mip_dir = ANDROID_RES / folder
        if not mip_dir.exists():
            continue
        # Adaptive icon foreground: dead-centered ~66% safe zone so One UI squircle/circle masks never clip.
        render_sized(emblem, fg_size, fill_ratio=0.66).save(mip_dir / "ic_launcher_foreground.png", format="PNG")
        legacy = render_sized(emblem, legacy_size, fill_ratio=0.92)
        legacy.save(mip_dir / "ic_launcher.png", format="PNG")
        legacy.save(mip_dir / "ic_launcher_round.png", format="PNG")

    print(f"Wrote dead-centered BMP/DIB ICO ({len(ICON_SIZES)} frames): {PC_ICO}")
    print(f"Wrote previews: {PREVIEW_256}, {PREVIEW_32}")
    print(f"Wrote favicon: {PC_FAVICON}")
    print(f"Updated dead-centered Android mipmaps in: {ANDROID_RES}")


if __name__ == "__main__":
    main()
