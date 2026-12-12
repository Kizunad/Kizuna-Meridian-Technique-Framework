"""眩晕金星、岔气散气两种状态粒子的 8×8 逐帧贴图，格点手摆。

用法：python3 status_particles_pixel.py <输出目录>（写 textures/particle/ 下的 png 和预览大图）。
金星四帧：小十字亮起 → 五角放开 → 收成斜十字 → 只剩一点；散气三帧：一缕弯气 → 卷开 → 散成两点。
"""
import sys
from pathlib import Path

from PIL import Image

SIZE = 8
# 「.」是透明底，不许进调色板；「o」是暗边。
PREVIEW_SCALE = 16
GOLD = {"#": (255, 214, 90, 255), "+": (255, 245, 190, 255), "o": (214, 150, 40, 200)}
BREATH = {"#": (226, 236, 244, 230), "+": (255, 255, 255, 255), "o": (170, 188, 206, 150)}

DAZE_FRAMES = [
    ["........",
     "........",
     "...#....",
     "..o#o...",
     ".##+##..",
     "..o#o...",
     "...#....",
     "........"],
    ["........",
     "...#....",
     "..o#o...",
     "###+###.",
     ".o#+#o..",
     "..###...",
     ".##o##..",
     ".o...o.."],
    ["........",
     ".o...o..",
     ".##.##..",
     "..o+o...",
     "..#+#...",
     ".##.##..",
     ".o...o..",
     "........"],
    ["........",
     "........",
     "........",
     "...o....",
     "..o+o...",
     "...o....",
     "........",
     "........"],
]

BREATH_FRAMES = [
    ["........",
     "........",
     "...##o..",
     "..#oo+..",
     "..#o....",
     "...##o..",
     "........",
     "........"],
    ["........",
     "..###o..",
     ".#o..#o.",
     ".#.+.#..",
     "..#o.#..",
     "...o#o..",
     "..##o...",
     "........"],
    ["........",
     ".#o.....",
     ".o......",
     "....+o..",
     "....o...",
     "......#.",
     "..#o..o.",
     "..o....."],
]


def draw(rows, palette):
    """一帧格点图按调色板画成 RGBA。"""
    image = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    for y, row in enumerate(rows):
        for x, cell in enumerate(row):
            if cell in palette:
                image.putpixel((x, y), palette[cell])
    return image


def write(out, name, frames, palette):
    """逐帧写 name_0.png…，再拼一张放大的预览条。"""
    textures = out / "textures" / "particle"
    textures.mkdir(parents=True, exist_ok=True)
    strip = Image.new("RGBA", (SIZE * len(frames), SIZE), (40, 40, 48, 255))
    for index, rows in enumerate(frames):
        frame = draw(rows, palette)
        frame.save(textures / f"{name}_{index}.png")
        strip.alpha_composite(frame, (SIZE * index, 0))
    preview = strip.resize((strip.width * PREVIEW_SCALE, SIZE * PREVIEW_SCALE), Image.NEAREST)
    preview.save(out / f"preview-{name}.png")


def main():
    out = Path(sys.argv[1])
    write(out, "daze_stars", DAZE_FRAMES, GOLD)
    write(out, "winded_breath", BREATH_FRAMES, BREATH)


if __name__ == "__main__":
    main()
