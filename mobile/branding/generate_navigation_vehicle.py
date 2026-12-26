"""Scale the approved top render of the navigation sedan into both apps; requires Pillow 13.0.0."""
from pathlib import Path

from PIL import Image

MOBILE = Path(__file__).resolve().parents[1]
SOURCE = Path(__file__).parent / "source" / "navigation-vehicle" / "taxido_navigation_sedan_00deg.png"
# Length of the car on the map in dp. The driver looks at a phone in a holder, so it is larger there.
LENGTH_DP = {"customer": 44, "driver": 52}
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def main():
    render = Image.open(SOURCE).convert("RGBA")
    left, top, right, bottom = render.getbbox()
    # The model stands on the centre of the render; an equal crop on both sides keeps it at anchor 0.5, 0.5.
    half_width = max(256 - left, right - 256) + 2
    half_height = max(256 - top, bottom - 256) + 2
    car = render.crop((256 - half_width, 256 - half_height, 256 + half_width, 256 + half_height))
    for app, length in LENGTH_DP.items():
        for density, factor in DENSITIES.items():
            scale = length * factor / (bottom - top)
            size = (round(car.width * scale), round(car.height * scale))
            target = MOBILE / f"{app}-android/app/src/main/res/drawable-{density}/navigation_vehicle.webp"
            target.parent.mkdir(parents=True, exist_ok=True)
            # Pillow resizes RGBA with premultiplied alpha, so the transparent edge gets no dark fringe.
            car.resize(size, Image.Resampling.LANCZOS).save(target, lossless=True, method=6)


if __name__ == "__main__":
    main()
