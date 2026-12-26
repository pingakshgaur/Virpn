"""Generate crisp multi-resolution Virpn icons (ICO, PWA/Web, Mobile assets, Android Adaptive/Mipmap)
from the master logo (`packaging/virpn-logo-master.png`).
"""

from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
PKG_DIR = Path(__file__).resolve().parent
MASTER_PATH = PKG_DIR / "virpn-logo-master.png"
ICO_PATH = PKG_DIR / "virpn.ico"
PUBLIC_DIR = ROOT / "frontend" / "public"
MOBILE_ASSETS_DIR = ROOT / "mobile" / "app" / "src" / "main" / "assets"
ANDROID_RES_DIR = ROOT / "mobile" / "app" / "src" / "main" / "res"

BG_RGB = (16, 16, 19)
BG_RGBA = (16, 16, 19, 255)


def _rounded_mask(size: int, radius: int) -> Image.Image:
    # Render at 4x for silky anti-aliased corners
    scale = 4
    big = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(big)
    draw.rounded_rectangle(
        (0, 0, size * scale - 1, size * scale - 1),
        radius=radius * scale,
        fill=255,
    )
    return big.resize((size, size), Image.Resampling.LANCZOS)


def _circle_mask(size: int) -> Image.Image:
    scale = 4
    big = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(big)
    draw.ellipse((0, 0, size * scale - 1, size * scale - 1), fill=255)
    return big.resize((size, size), Image.Resampling.LANCZOS)


def _load_master() -> Image.Image:
    if not MASTER_PATH.is_file():
        raise FileNotFoundError(f"Master logo not found at {MASTER_PATH}")
    return Image.open(MASTER_PATH).convert("RGBA")


def render_rounded_icon(master: Image.Image, size: int, *, inset_ratio: float = 0.03) -> Image.Image:
    """Render a rounded-square icon suitable for Windows .ico, Desktop, PWA, and legacy mipmaps."""
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pad = max(0, round(size * inset_ratio))
    inner = size - pad * 2
    resized = master.resize((inner, inner), Image.Resampling.LANCZOS)
    mask = _rounded_mask(inner, radius=max(2, round(inner * 0.22)))
    canvas.paste(resized, (pad, pad), mask)
    return canvas


def render_round_icon(master: Image.Image, size: int, *, inset_ratio: float = 0.03) -> Image.Image:
    """Render a circular launcher icon (`ic_launcher_round.png`) with safe inner breathing room."""
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    pad = max(0, round(size * inset_ratio))
    inner = size - pad * 2
    # Slightly zoom out content inside the circle so outer dots never touch the circular rim
    disc = Image.new("RGBA", (inner, inner), BG_RGBA)
    glyph_sz = round(inner * 0.90)
    glyph = master.resize((glyph_sz, glyph_sz), Image.Resampling.LANCZOS)
    off = (inner - glyph_sz) // 2
    disc.paste(glyph, (off, off))
    canvas.paste(disc, (pad, pad), _circle_mask(inner))
    return canvas


def render_adaptive_foreground(master: Image.Image, size: int = 432) -> Image.Image:
    """Render Android Adaptive Icon foreground (`108dp` @ xxxhdpi = `432px`).

    Android masks adaptive icons to a centered `66dp` (`61%`) circle/squircle safe zone.
    Because `master` already has ~16% safe margin around the glyph, placing it at `72%`
    of the `432px` canvas puts the entire dotted V + 2 white onion layers + red matrix
    pyramid cleanly inside the `66dp` safe zone on every Android 10-15 launcher shape.
    """
    canvas = Image.new("RGBA", (size, size), BG_RGBA)
    target = round(size * 0.72)
    resized = master.resize((target, target), Image.Resampling.LANCZOS)
    off = (size - target) // 2
    canvas.paste(resized, (off, off))
    return canvas


def main() -> None:
    master = _load_master()

    # 1. Windows multi-resolution .ico (Virpn.exe, Desktop shortcut, Start Menu, Inno Setup)
    base_ico = render_rounded_icon(master, 256, inset_ratio=0.02)
    base_ico.save(
        ICO_PATH,
        format="ICO",
        sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )
    print(f"Generated {ICO_PATH} ({ICO_PATH.stat().st_size} bytes)")

    # 2. Frontend Web PWA + favicon
    if PUBLIC_DIR.is_dir():
        base_ico.save(
            PUBLIC_DIR / "favicon.ico",
            format="ICO",
            sizes=[(16, 16), (32, 32), (48, 48)],
        )
        for sz in (192, 512):
            out = PUBLIC_DIR / f"icon-{sz}.png"
            render_rounded_icon(master, sz, inset_ratio=0.0).save(out, format="PNG")
            print(f"Generated {out} ({out.stat().st_size} bytes)")

    # 3. Mobile in-app header logo badge
    if MOBILE_ASSETS_DIR.is_dir():
        mobile_logo = MOBILE_ASSETS_DIR / "logo.png"
        render_rounded_icon(master, 128, inset_ratio=0.0).save(mobile_logo, format="PNG")
        print(f"Generated {mobile_logo} ({mobile_logo.stat().st_size} bytes)")

    # 4. Android mipmap launcher icons + Adaptive Icon foreground
    if ANDROID_RES_DIR.is_dir():
        densities = {
            "mipmap-mdpi": 48,
            "mipmap-hdpi": 72,
            "mipmap-xhdpi": 96,
            "mipmap-xxhdpi": 144,
            "mipmap-xxxhdpi": 192,
        }
        for folder, sz in densities.items():
            d = ANDROID_RES_DIR / folder
            d.mkdir(parents=True, exist_ok=True)
            render_rounded_icon(master, sz, inset_ratio=0.03).save(d / "ic_launcher.png", format="PNG")
            render_round_icon(master, sz, inset_ratio=0.03).save(d / "ic_launcher_round.png", format="PNG")

        nodpi = ANDROID_RES_DIR / "drawable-nodpi"
        nodpi.mkdir(parents=True, exist_ok=True)
        fg_path = nodpi / "ic_launcher_foreground.png"
        render_adaptive_foreground(master, 432).save(fg_path, format="PNG")
        print(f"Generated Android mipmaps + adaptive foreground ({fg_path})")


if __name__ == "__main__":
    main()
