#!/usr/bin/env python3
"""Builds the Liven launcher, splash and widget images from the source artwork."""
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "assets-src" / "liven-generated.jpg"
RES = ROOT / "android" / "app" / "src" / "main" / "res"
BRAND_BG = (4, 23, 10, 255)


def rounded_mask(size: int, radius_ratio: float) -> Image.Image:
    scale = 4
    mask = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(mask)
    draw.rounded_rectangle(
        [0, 0, size * scale - 1, size * scale - 1],
        radius=int(size * scale * radius_ratio),
        fill=255,
    )
    return mask.resize((size, size), Image.LANCZOS)


def apply_mask(image: Image.Image, mask: Image.Image) -> Image.Image:
    out = Image.new("RGBA", image.size, (0, 0, 0, 0))
    out.paste(image, (0, 0), mask)
    return out


def main() -> None:
    source = Image.open(SRC).convert("RGBA")
    if source.width != source.height:
        side = min(source.size)
        left = (source.width - side) // 2
        top = (source.height - side) // 2
        source = source.crop((left, top, left + side, top + side))

    square = apply_mask(source, rounded_mask(source.width, 0.22))
    circle_mask = Image.new("L", source.size, 0)
    ImageDraw.Draw(circle_mask).ellipse(
        [0, 0, source.width - 1, source.height - 1], fill=255
    )
    round_icon = apply_mask(source, circle_mask)

    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    foreground_sizes = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

    for density, size in densities.items():
        folder = RES / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        square.resize((size, size), Image.LANCZOS).save(folder / "ic_launcher.png")
        round_icon.resize((size, size), Image.LANCZOS).save(folder / "ic_launcher_round.png")

        fg_size = foreground_sizes[density]
        foreground = Image.new("RGBA", (fg_size, fg_size), (0, 0, 0, 0))
        foreground.paste(
            source.resize((fg_size, fg_size), Image.LANCZOS),
            (0, 0),
            apply_mask(
                Image.new("RGBA", (fg_size, fg_size), (255, 255, 255, 255)),
                rounded_mask(fg_size, 0.16),
            ),
        )
        foreground.save(folder / "ic_launcher_foreground.png")

    # Splash screens: brand background with the logo centred on it.
    splash_sizes = {
        "drawable": (480, 320),
        "drawable-land-mdpi": (480, 320),
        "drawable-land-hdpi": (800, 480),
        "drawable-land-xhdpi": (1280, 720),
        "drawable-land-xxhdpi": (1600, 960),
        "drawable-land-xxxhdpi": (1920, 1280),
        "drawable-port-mdpi": (320, 480),
        "drawable-port-hdpi": (480, 800),
        "drawable-port-xhdpi": (720, 1280),
        "drawable-port-xxhdpi": (960, 1600),
        "drawable-port-xxxhdpi": (1280, 1920),
    }
    for folder_name, (width, height) in splash_sizes.items():
        canvas = Image.new("RGBA", (width, height), BRAND_BG)
        logo_size = int(min(width, height) * 0.36)
        logo = square.resize((logo_size, logo_size), Image.LANCZOS)
        canvas.alpha_composite(
            logo, ((width - logo_size) // 2, (height - logo_size) // 2)
        )
        canvas.convert("RGB").save(RES / folder_name / "splash.png")

    # Logo shown inside the floating widget bubble.
    widget = RES / "drawable-nodpi"
    widget.mkdir(parents=True, exist_ok=True)
    square.resize((256, 256), Image.LANCZOS).save(widget / "liven_logo.png")

    # Web app logo.
    public = ROOT / "public"
    public.mkdir(parents=True, exist_ok=True)
    square.resize((512, 512), Image.LANCZOS).save(public / "liven-logo.png")


if __name__ == "__main__":
    main()
