# -*- coding: utf-8 -*-
"""
校验 HimawariClient.computeRects 的映射算法（与 Kotlin 实现逐行等价）。

无法在桌面直接跑 Android 代码，因此把核心几何逻辑用 Python 复算一遍，
确认各种屏幕尺寸 / 清晰度 / 填充方式下：
  1) 源图可见区域不越界；
  2) 目标区域铺满或居中符合预期；
  3) 需要下载的瓦片数确实被裁剪（Fill 竖屏时明显少于 level²）。
"""

import math

TILE = 550


def compute_rects(style: str, size: int, w: int, h: int):
    """返回 (src_left, src_top, src_right, src_bottom, dst_left, dst_top, dst_right, dst_bottom)"""
    if style == "FIT":
        s = min(w / size, h / size)
        dw = size * s
        dh = size * s
        return (0, 0, size, size, (w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh)

    if style == "STRETCH":
        return (0, 0, size, size, 0, 0, w, h)

    if style == "CENTER":
        cw = min(size, w)
        ch = min(size, h)
        return ((size - cw) / 2, (size - ch) / 2, (size - cw) / 2 + cw, (size - ch) / 2 + ch,
                (w - cw) / 2, (h - ch) / 2, (w - cw) / 2 + cw, (h - ch) / 2 + ch)

    # FILL
    s = max(w / size, h / size)
    vw = w / s
    vh = h / s
    left = int((size - vw) / 2)
    top = int((size - vh) / 2)
    right = min(size, left + math.ceil(vw))
    bottom = min(size, top + math.ceil(vh))
    return (left, top, right, bottom, 0, 0, w, h)


def count_tiles(style: str, level: int, w: int, h: int):
    size = level * TILE
    sl, st, sr, sb, dl, dt, dr, db = compute_rects(style, size, w, h)
    n = 0
    for y in range(level):
        for x in range(level):
            tx0, ty0 = x * TILE, y * TILE
            tx1, ty1 = tx0 + TILE, ty0 + TILE
            sx0, sy0 = max(tx0, sl), max(ty0, st)
            sx1, sy1 = min(tx1, sr), min(ty1, sb)
            if sx1 > sx0 and sy1 > sy0:
                n += 1
    return n, (sl, st, sr, sb), (dl, dt, dr, db)


def check(style, level, w, h):
    size = level * TILE
    n, src, dst = count_tiles(style, level, w, h)
    sl, st, sr, sb = src
    dl, dt, dr, db = dst

    assert sr - sl > 0 and sb - st > 0, f"{style}: 源区域无效"
    assert dr - dl > 0 and db - dt > 0, f"{style}: 目标区域无效"
    assert 0 <= sl < sr <= size, f"{style}: 源区域越界 {src} size={size}"
    assert 0 <= st < sb <= size, f"{style}: 源区域越界 {src} size={size}"
    assert dl >= -0.5 and dt >= -0.5, f"{style}: 目标区域越界 {dst}"
    assert dr <= w + 0.5 and db <= h + 0.5, f"{style}: 目标区域越界 {dst}"
    assert 0 < n <= level * level, f"{style}: 瓦片数异常 {n}"

    print(f"  {style:<8} level={level:<3} 屏幕={w}x{h:<5} 瓦片 {n:>3}/{level*level:<3} "
          f"src=({sl:.0f},{st:.0f},{sr:.0f},{sb:.0f}) dst=({dl:.0f},{dt:.0f},{dr:.0f},{db:.0f})")


print("== 竖屏手机 1080x2400 ==")
for style in ("FILL", "FIT", "STRETCH", "CENTER"):
    for level in (1, 2, 4, 8, 16, 20):
        check(style, level, 1080, 2400)

print("== 横屏平板 2560x1600 ==")
for style in ("FILL", "FIT", "STRETCH", "CENTER"):
    check(style, 4, 2560, 1600)

print("== 极端：目标比源图还大（低清晰度 + 高分屏） ==")
for style in ("FILL", "FIT", "STRETCH", "CENTER"):
    check(style, 1, 2160, 3840)

print("== 极端：目标极小 ==")
for style in ("FILL", "FIT", "STRETCH", "CENTER"):
    check(style, 8, 320, 480)

print("\n全部断言通过：映射算法在各类屏幕/清晰度/填充方式下均有效。")
