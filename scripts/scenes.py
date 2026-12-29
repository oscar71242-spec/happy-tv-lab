"""產生原創測試圖：有主體、細節與明暗，用來確認裁切、清晰度與文字對比。不使用任何真實照片。"""
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont


def mix(a, b, t):
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b))


def dog(d, x, y, s, coat, chest):
    """坐著的簡單卡通狗；(x, y) 是腳底中央，s 是身高。"""
    def oval(cx, cy, rx, ry, fill):
        d.ellipse((x + (cx - rx) * s, y - (cy + ry) * s, x + (cx + rx) * s, y - (cy - ry) * s), fill=fill)
    oval(.02, .27, .24, .30, coat)
    oval(-.02, .30, .13, .22, chest)
    for side in (-1, 1):
        oval(side * .13, .05, .08, .06, chest)
        d.polygon([(x + side * .07 * s, y - .88 * s), (x + side * .22 * s, y - 1.04 * s), (x + side * .24 * s, y - .78 * s)], fill=coat)
    oval(0, .74, .23, .20, coat)
    oval(0, .66, .13, .11, chest)
    for side in (-1, 1):
        oval(side * .09, .79, .028, .034, (20, 16, 14))
        oval(side * .083, .80, .009, .011, (255, 255, 255))
    oval(0, .70, .04, .028, (20, 16, 14))
    d.arc((x - .06 * s, y - .69 * s, x + .06 * s, y - .60 * s), 10, 170, fill=(20, 16, 14), width=max(2, int(.012 * s)))


def scene(w, h, bright=False):
    random.seed(7)
    image = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(image)
    top, low = ((236, 244, 255), (255, 255, 250)) if bright else ((92, 74, 72), (250, 190, 104))
    for y in range(h):
        d.line((0, y, w, y), fill=mix(top, low, min(1, y / (h * .6))))
    u = min(w, h)
    d.ellipse((w * .2 - u * .06, h * .42 - u * .06, w * .2 + u * .06, h * .42 + u * .06), fill=(255, 240, 200))
    d.polygon([(0, h * .56), (w * .4, h * .48), (w, h * .58), (w, h), (0, h)], fill=(86, 112, 62) if bright else (58, 78, 44))
    d.polygon([(0, h * .68), (w, h * .64), (w, h), (0, h)], fill=(120, 160, 80) if bright else (44, 64, 34))
    tx = w * .76
    d.rectangle((tx - u * .03, h * .38, tx + u * .03, h * .72), fill=(84, 58, 38))
    for _ in range(420):
        a, b = random.gauss(0, .13), random.gauss(0, .09)
        r = u * .02
        d.ellipse((tx + a * u - r, h * .32 + b * u - r, tx + a * u + r, h * .32 + b * u + r),
                  fill=random.choice([(52, 88, 42), (70, 112, 52), (38, 66, 32)]))
    for _ in range(26):
        a, b = random.gauss(0, .12), random.gauss(0, .08)
        r = u * .013
        d.ellipse((tx + a * u - r, h * .32 + b * u - r, tx + a * u + r, h * .32 + b * u + r), fill=(242, 146, 48))
    for _ in range(1600):
        gx, gy = random.uniform(0, w), random.uniform(h * .7, h)
        d.line((gx, gy, gx + random.uniform(-.006, .006) * u, gy - u * .02), fill=random.choice([(104, 140, 66), (70, 98, 46)]), width=max(1, u // 700))
    dog(d, w * .45, h * .80, u * .40, (206, 128, 62), (248, 232, 208))
    dog(d, w * .60, h * .80, u * .40, (92, 102, 120), (240, 242, 246))
    # 細線與小字：用來看縮放後的清晰度
    font = ImageFont.load_default(size=int(u * .022))
    d.rectangle((w * .45, h * .20, w * .45 + u * .24, h * .20 + u * .10), fill=(250, 250, 245))
    for i in range(12):
        d.line((w * .45 + u * (.012 + i * .008), h * .20 + u * .012, w * .45 + u * (.012 + i * .008), h * .20 + u * .05),
               fill=(20, 20, 20), width=max(1, u // 540))
    d.text((w * .45 + u * .012, h * .20 + u * .06), f"TEST {w}x{h}", font=font, fill=(20, 20, 20))
    # 最外圍與各四分之一的記號：看得出裁掉多少
    for i in range(5):
        for j in range(5):
            cx, cy, r = w * i / 4, h * j / 4, u * .012
            d.ellipse((cx - r, cy - r, cx + r, cy + r), outline=(255, 0, 90), width=max(2, u // 400))
    return image


def make(folder: Path):
    folder.mkdir(exist_ok=True)
    exif = Image.Exif()
    exif[0x010E] = "SECRET-LOCATION"
    gps = exif.get_ifd(0x8825)
    gps[1], gps[2], gps[3], gps[4] = "N", (25.0, 2.0, 1.0), "E", (121.0, 30.0, 1.0)
    scene(4032, 3024).save(folder / "scene43.jpg", quality=92, exif=exif)
    scene(1920, 1080).save(folder / "scene169.jpg", quality=92)
    scene(3024, 4032).save(folder / "portrait.jpg", quality=92)
    scene(4032, 3024, bright=True).save(folder / "bright43.jpg", quality=92)
