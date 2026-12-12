"""岔气图标按格点手摆：CPA 原稿（raw/v1/winded_mouth.png）缩下来气团糊成一片，形状照 orch 的方向手摆，颜色取自原稿。

用法：winded_pixel.py，写 ready/v1/winded.png（18×18）。左半口鼻侧影张嘴，右半三团大小不一、断开的气。"""
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent
COLORS = {"O": (63, 26, 12), "S": (250, 216, 180), "s": (214, 168, 132), "M": (110, 32, 30), "r": (196, 92, 88),
          "B": (187, 200, 219), "b": (75, 103, 126), "W": (238, 243, 250)}
GRID = (
    "..................",
    "..................",
    "..........bbb.....",
    ".O.......bWBBb....",
    ".SO......bBBBb....",
    ".SSO.....bBBBb....",
    ".SSSO.....bbb.....",
    ".SSSSO............",
    ".SSSSSO.bbb.bb....",
    ".SSSssO.bWBbBBb...",
    ".SSSSO.bBBBBBBb...",
    ".SSOMM.bBBBBBBb.bb",
    ".SSOrr.bBBBBBBb.Wb",
    ".SSOMM..bBBBBb..bb",
    ".SSSSSO..bbbb.....",
    ".SSSSSO...........",
    ".OOOOO............",
    "..................",
)


def build():
    # 逐格上色，透明格留空；行宽不对直接报错。
    icon = Image.new("RGBA", (len(GRID[0]), len(GRID)))
    for y, row in enumerate(GRID):
        for x, cell in enumerate(row):
            if cell != ".":
                icon.putpixel((x, y), COLORS[cell] + (255,))
    return icon


if __name__ == "__main__":
    assert all(len(row) == 18 for row in GRID), [len(row) for row in GRID]
    build().save(ROOT / "ready" / "v1" / "winded.png")
