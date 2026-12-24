"""墨案图标：在书巢原稿（design/shuchao-icon-original.svg）的翻开书页上加层次。
全部平涂（墨水屏上渐变会抖成色带），等粗黑线勾勒。
用法：python3 design/mkicon.py design/moan-icon.svg app/src/main/res/drawable/ic_launcher_foreground.xml
"""
import re, sys

def tokens(d):
    return re.findall(r"[MLQZ]|-?\d+(?:\.\d+)?", d)

BG     = "#00B8FF"   # 底：亮蓝，和桌面上的微信读书 / 浏览器一致（用户 2026-12-24）。桌面会把颜色压深一档，上屏 ≈ #00A1FF
NEST   = "#A8DFFA"   # 后层「巢」：淡蓝
PAPER  = "#F4F1E8"   # 书页：纸色（原稿的颜色），不用纯白
FOLD   = "#E8E3D6"   # 书脊旁的折痕暗面
LINE   = "#000000"   # 黑线勾勒，和桌面的设置 / 微信读书 / 浏览器一致（用户 2026-12-24）；桌面上约 2px
LINE_W = 14
# 圆角外框自己画（自适应图标底层是白的，四角露白 = 和微信读书一样）。桌面可见区是 145.3–878.7，框线外沿留约 1px
TILE_A, TILE_B, TILE_R, TILE_W = 155, 869, 143, 16

def mirror(d):
    """把左半边的绝对坐标路径镜像到右半边（x → 1024 − x）。只认 M/L/Q/Z 和成对的数字。"""
    out, toks = [], tokens(d)
    i = 0
    while i < len(toks):
        t = toks[i]
        if t in "MLQZ":
            out.append(t); i += 1
        else:
            x, y = float(toks[i]), float(toks[i + 1])
            out.append(f"{1024 - x:g} {y:g}"); i += 2
    return " ".join(out)

NEST_L  = "M248 350 Q248 318 278 330 L470 404 Q500 416 512 448 L512 770 L292 690 Q248 674 248 628 Z"
PAGE_L  = "M318 292 Q292 268 292 308 L292 554 Q292 584 314 606 L512 784 L512 426 Z"
FOLD_L  = "M512 426 L512 784 L490 764 L490 446 Z"

A, B, R = TILE_A, TILE_B, TILE_R
TILE = (f"M{A + R} {A} L{B - R} {A} A{R} {R} 0 0 1 {B} {A + R} L{B} {B - R} A{R} {R} 0 0 1 {B - R} {B} "
        f"L{A + R} {B} A{R} {R} 0 0 1 {A} {B - R} L{A} {A + R} A{R} {R} 0 0 1 {A + R} {A} Z")

# (填充, 描边宽度, 路径)，从下往上画；填充 / 描边可为 None
paths = [(BG, TILE_W, TILE)]
for fill, width, d in [(NEST, LINE_W, NEST_L), (PAPER, None, PAGE_L), (FOLD, None, FOLD_L), (None, LINE_W, PAGE_L)]:
    paths += [(fill, width, d), (fill, width, mirror(d))]

svg = ['<svg width="1024" height="1024" viewBox="145.3 145.3 733.4 733.4" xmlns="http://www.w3.org/2000/svg">',
       '  <!-- 墨案 · 图标。design/mkicon.py 生成；全部平涂 + 黑线 -->']
for fill, width, d in paths:
    line = f' stroke="{LINE}" stroke-width="{width}" stroke-linejoin="round"' if width else ""
    svg.append(f'  <path d="{d}" fill="{fill or "none"}"{line}/>')
svg.append('</svg>')
open(sys.argv[1], "w").write("\n".join(svg) + "\n")

xml = ['<?xml version="1.0" encoding="utf-8"?>',
       '<!-- 墨案图标前景，design/mkicon.py 生成（同 design/moan-icon.svg）。圆角外框、底色、书都在这一层，底层是白的。',
       '     自适应图标的 72dp 可见区 = 733.4 单位，中心 (512,512) → (54,54) -->',
       '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
       '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">',
       '    <group android:scaleX="0.098182" android:scaleY="0.098182" android:translateX="3.731" android:translateY="3.731">']
for fill, width, d in paths:
    attrs = f' android:fillColor="{fill}"' if fill else ""
    if width:
        attrs += f' android:strokeColor="{LINE}" android:strokeWidth="{width}" android:strokeLineJoin="round"'
    xml.append(f'        <path{attrs} android:pathData="{d}" />')
xml += ['    </group>', '</vector>']
open(sys.argv[2], "w").write("\n".join(xml) + "\n")
print("bg", BG)
