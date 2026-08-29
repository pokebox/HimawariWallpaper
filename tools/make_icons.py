# -*- coding: utf-8 -*-
"""
生成传统 launcher 图标（PNG）到 app/src/main/res/mipmap-*。

自适应图标（API 26+）由 res/mipmap-anydpi-v26/ic_launcher.xml + 矢量前景提供；
本脚本生成的 PNG 用于 API 24/25 等不支持自适应图标的设备兜底。

用法：
    python tools/make_icons.py
"""

import os
from PIL import Image, ImageDraw

# 密度 -> 图标边长（dp 基准 48）
DENSITIES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

BG = (11, 27, 51, 255)        # #0B1B33
GLOBE = (79, 163, 255, 255)   # #4FA3FF
NIGHT = (18, 58, 99, 255)     # #123A63
RING = (191, 224, 255, 255)   # #BFE0FF

SS = 4  # 超采样倍数，保证缩小后边缘平滑


def draw_icon(size: int) -> Image.Image:
    """绘制一枚图标：深蓝底 + 地球 + 晨昏线 + 外圈高光。"""
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # 背景（圆角正方形）
    radius = int(s * 0.22)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=radius, fill=BG)

    cx = cy = s / 2.0
    r = s * 0.30           # 地球半径
    ring_r = s * 0.335     # 外圈半径

    # 外圈高光
    d.ellipse(
        [cx - ring_r, cy - ring_r, cx + ring_r, cy + ring_r],
        outline=RING,
        width=max(1, int(s * 0.018)),
    )

    # 地球本体
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=GLOBE)

    # 夜半球：用「左半圆 + 右凸椭圆」合成月牙
    mask = Image.new("L", (s, s), 0)
    md = ImageDraw.Draw(mask)
    md.ellipse([cx - r, cy - r, cx + r, cy + r], fill=255)
    # 挖掉右侧的椭圆部分，剩下左侧月牙
    md.ellipse([cx - r * 0.10, cy - r, cx + r * 1.10, cy + r], fill=0)

    night = Image.new("RGBA", (s, s), NIGHT)
    img = Image.composite(night, img, mask)

    return img.resize((size, size), Image.LANCZOS)


def main() -> None:
    # 本脚本位于 <project>/tools/，项目根目录是其上一级
    here = os.path.dirname(os.path.abspath(__file__))
    root = os.path.dirname(here)
    res = os.path.join(root, "app", "src", "main", "res")

    for folder, size in DENSITIES.items():
        out_dir = os.path.join(res, folder)
        os.makedirs(out_dir, exist_ok=True)
        icon = draw_icon(size)
        path = os.path.join(out_dir, "ic_launcher.png")
        icon.save(path, "PNG")
        print(f"  {folder}/ic_launcher.png  {size}x{size}")

    print("图标生成完成")


if __name__ == "__main__":
    main()
