"""Rebuild Android branding from the unmodified user PNGs; requires Pillow 13.0.0."""
from collections import Counter, deque
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")


def save(image, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, optimize=True)


def prepare(app):
    source = Image.open(Path(__file__).parent / "source" / f"{app}.png").convert("RGBA")
    assert source.size == (1254, 1254), "Source-space symbol bounds require the supplied originals"
    w, h = source.size
    pixels = source.load()
    # Only edge-connected near-white pixels are exterior. Internal whites survive.
    exterior = set()
    queue = deque([(0, 0)])
    while queue:
        x, y = queue.popleft()
        if (x, y) in exterior or not (0 <= x < w and 0 <= y < h):
            continue
        r, g, b, _ = pixels[x, y]
        if min(r, g, b) < 220:
            continue
        exterior.add((x, y))
        queue.extend(((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)))
    for x, y in exterior:
        pixels[x, y] = (0, 0, 0, 0)
    # Decontaminate the white matte only at the outside edge of the coloured tile.
    for x, y in exterior:
        for nx, ny in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
            if 0 <= nx < w and 0 <= ny < h and (nx, ny) not in exterior:
                r, g, b, a = pixels[nx, ny]
                if a and min(r, g, b) > 100:
                    pixels[nx, ny] = (0, 0, 0, 0)
    tile = source.crop(source.getbbox())
    bg = Counter(tile.get_flattened_data()).most_common(1)[0][0]
    # Source-space bounds isolate the supplied symbol from the rounded tile edge.
    bounds = (230, 160, 1075, 1070) if app == "customer" else (210, 200, 1035, 995)
    foreground = source.crop(bounds)
    fp = foreground.load()
    for y in range(foreground.height):
        for x in range(foreground.width):
            r, g, b, a = fp[x, y]
            background = (r > 180 and g > 110 and b < 110) if app == "customer" else (r < 150 and g < 85 and b < 160)
            if background:
                fp[x, y] = (0, 0, 0, 0)
    foreground = foreground.crop(foreground.getbbox())
    # All nontransparent pixels must fit inside Android's 66 dp safe circle.
    cx, cy = foreground.width / 2, foreground.height / 2
    radius = max(((x + .5 - cx) ** 2 + (y + .5 - cy) ** 2) ** .5
                 for y in range(foreground.height) for x in range(foreground.width)
                 if foreground.getpixel((x, y))[3])
    scale = 31 / radius
    res = ROOT / f"{app}-android/app/src/main/res"
    for density, factor in (("mdpi", 1), ("hdpi", 1.5), ("xhdpi", 2), ("xxhdpi", 3), ("xxxhdpi", 4)):
        size = round(108 * factor)
        layer = Image.new("RGBA", (size, size))
        symbol = foreground.resize((round(foreground.width * scale * factor), round(foreground.height * scale * factor)), Image.Resampling.LANCZOS)
        layer.alpha_composite(symbol, ((size - symbol.width) // 2, (size - symbol.height) // 2))
        assert all((x + .5 - size / 2) ** 2 + (y + .5 - size / 2) ** 2 < (33 * factor) ** 2
                   for y in range(size) for x in range(size) if layer.getpixel((x, y))[3] > 16)
        save(layer, res / f"drawable-{density}/ic_launcher_foreground.png")
        mono = Image.new("RGBA", layer.size, "white")
        mono.putalpha(layer.getchannel("A"))
        save(mono, res / f"drawable-{density}/ic_launcher_monochrome.png")
        splash = Image.new("RGBA", (round(288 * factor),) * 2)
        logo = tile.copy()
        logo.thumbnail((round(150 * factor), round(150 * factor)), Image.Resampling.LANCZOS)
        splash.alpha_composite(logo, ((splash.width - logo.width) // 2, (splash.height - logo.height) // 2))
        assert all((x + .5 - splash.width / 2) ** 2 + (y + .5 - splash.height / 2) ** 2 < (96 * factor) ** 2
                   for y in range(splash.height) for x in range(splash.width) if splash.getpixel((x, y))[3] > 16)
        save(splash, res / f"drawable-{density}/splash_logo.png")
    color = "#%02X%02X%02X" % bg[:3]
    write(res / "values/branding.xml", f'''<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="launcher_background">{color}</color>
</resources>
''')
    # API 26 is the minimum; adaptive icons also cover the oldest supported version.
    for name in ("ic_launcher", "ic_launcher_round"):
        write(res / "mipmap-anydpi" / f"{name}.xml", f'''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
''')
    print(f"{app}: background {color}, tile {tile.size}, foreground {foreground.size}; safe zones PASS")


if __name__ == "__main__":
    for app in ("customer", "driver"):
        prepare(app)
