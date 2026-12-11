#!/usr/bin/env python3
"""Generate all Confluo logo and app icon assets from the canonical SVG definition."""

import subprocess
import tempfile
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent

TOP_PATH = "M 92 122.5 C 252 122.5, 288 256, 418 256 L 372 256 C 232 256, 236 168.5, 92 168.5 Z"
BOT_PATH = "M 92 389.5 C 252 389.5, 288 256, 418 256 L 372 256 C 232 256, 236 343.5, 92 343.5 Z"

DEFS = """  <defs>
    <linearGradient id="bg" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="#332B69"/>
      <stop offset="52%" stop-color="#22274A"/>
      <stop offset="100%" stop-color="#173847"/>
    </linearGradient>
    <radialGradient id="glow" cx="55%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#FFFFFF" stop-opacity="0.08"/>
      <stop offset="100%" stop-color="#FFFFFF" stop-opacity="0"/>
    </radialGradient>
  </defs>"""


def make_svg(shape: str, symbol_scale: float = 1.0, include_bg: bool = True) -> str:
    """Build an SVG variant: shape in {'rounded', 'circle', 'square', 'none'}."""
    bg_elems = ""
    if include_bg:
        if shape == "rounded":
            bg_elems = (
                '  <rect x="0" y="0" width="512" height="512" rx="104" fill="url(#bg)"/>\n'
                '  <rect x="0" y="0" width="512" height="512" rx="104" fill="url(#glow)"/>\n'
                '  <rect x="2" y="2" width="508" height="508" rx="102" fill="none" '
                'stroke="#FFFFFF" stroke-opacity="0.10" stroke-width="4"/>\n'
            )
        elif shape == "circle":
            bg_elems = (
                '  <circle cx="256" cy="256" r="256" fill="url(#bg)"/>\n'
                '  <circle cx="256" cy="256" r="256" fill="url(#glow)"/>\n'
                '  <circle cx="256" cy="256" r="254" fill="none" '
                'stroke="#FFFFFF" stroke-opacity="0.10" stroke-width="4"/>\n'
            )
        elif shape == "square":
            bg_elems = (
                '  <rect x="0" y="0" width="512" height="512" fill="url(#bg)"/>\n'
                '  <rect x="0" y="0" width="512" height="512" fill="url(#glow)"/>\n'
            )

    if abs(symbol_scale - 1.0) > 1e-6:
        tx = 256 * (1 - symbol_scale)
        ty = 256 * (1 - symbol_scale)
        sym = (
            f'  <g transform="translate({tx:.2f} {ty:.2f}) scale({symbol_scale:.4f})">\n'
            f'    <path d="{TOP_PATH}" fill="#826EFF"/>\n'
            f'    <path d="{BOT_PATH}" fill="#67ECC4"/>\n'
            f'  </g>\n'
        )
    else:
        sym = (
            f'  <path d="{TOP_PATH}" fill="#826EFF"/>\n'
            f'  <path d="{BOT_PATH}" fill="#67ECC4"/>\n'
        )

    defs = DEFS + "\n" if include_bg else ""
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" width="512" height="512">\n'
        f"{defs}{bg_elems}{sym}"
        "</svg>\n"
    )


def render(svg_text: str, size: int, out_path: Path, opaque_rgb: bool = False) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", suffix=".svg", delete=False) as tf:
        tf.write(svg_text)
        svg_path = Path(tf.name)
    try:
        subprocess.run(
            ["rsvg-convert", "-w", str(size), "-h", str(size), str(svg_path), "-o", str(out_path)],
            check=True,
        )
    finally:
        svg_path.unlink(missing_ok=True)

    if opaque_rgb:
        img = Image.open(out_path).convert("RGB")
        img.save(out_path, format="PNG", optimize=True)


def main() -> None:
    rounded_svg = make_svg("rounded", symbol_scale=1.0, include_bg=True)
    circle_svg = make_svg("circle", symbol_scale=0.92, include_bg=True)
    apple_svg = make_svg("square", symbol_scale=0.86, include_bg=True)
    android_fg_svg = make_svg("none", symbol_scale=0.74, include_bg=False)

    # 1. Master SVG
    (ROOT / "assets/confluo_logo.svg").write_text(rounded_svg)

    # 2. In-app & desktop 512x512 rounded logos
    for rel in [
        "app/src/main/res/drawable/confluo_logo.png",
        "apple/ConfluoApp/Shared/Assets.xcassets/ConfluoLogo.imageset/confluo_logo.png",
        "linux/assets/confluo_logo.png",
        "windows/src/Confluo.Windows/Assets/confluo_logo.png",
    ]:
        render(rounded_svg, 512, ROOT / rel)

    # 3. Android adaptive icon foreground (432x432 transparent RGBA)
    render(android_fg_svg, 432, ROOT / "app/src/main/res/drawable-nodpi/ic_launcher_foreground.png")

    # 4. Android legacy mipmap icons (rounded square + round)
    mipmaps = {
        "mdpi": 48,
        "hdpi": 72,
        "xhdpi": 96,
        "xxhdpi": 144,
        "xxxhdpi": 192,
    }
    for density, size in mipmaps.items():
        base = ROOT / f"app/src/main/res/mipmap-{density}"
        render(rounded_svg, size, base / "ic_launcher.png")
        render(circle_svg, size, base / "ic_launcher_round.png")

    # 5. Apple AppIcon (opaque RGB, full-bleed square)
    apple_dir = ROOT / "apple/ConfluoApp/Shared/Assets.xcassets/AppIcon.appiconset"
    apple_icons = {
        "icon_ios_1024.png": 1024,
        "icon_mac_1024.png": 1024,
        "icon_mac_512.png": 512,
        "icon_mac_512_1x.png": 512,
        "icon_mac_256.png": 256,
        "icon_mac_256_1x.png": 256,
        "icon_mac_128.png": 128,
        "icon_mac_64.png": 64,
        "icon_mac_32.png": 32,
        "icon_mac_32_1x.png": 32,
        "icon_mac_16.png": 16,
    }
    for filename, size in apple_icons.items():
        render(apple_svg, size, apple_dir / filename, opaque_rgb=True)

    print("All icons generated successfully.")


if __name__ == "__main__":
    main()
