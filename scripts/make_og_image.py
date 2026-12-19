# -*- coding: utf-8 -*-
"""Генерирует OG-превью сайта web/public/og-image.png (1200x630)."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "web" / "public" / "og-image.png"
W, H = 1200, 630

img = Image.new("RGB", (W, H), (10, 38, 38))
draw = ImageDraw.Draw(img)

# Градиентный фон (тёмно-бирюзовый -> глубокий синий)
for y in range(H):
    t = y / (H - 1)
    r = int(7 + (12 - 7) * t)
    g = int(60 + (35 - 60) * t)
    b = int(58 + (80 - 58) * t)
    draw.line([(0, y), (W, y)], fill=(r, g, b))

# Декоративные круги
draw.ellipse((820, -160, 1420, 440), fill=(17, 94, 89))
draw.ellipse((960, 300, 1380, 720), fill=(15, 76, 92))
draw.ellipse((-180, 430, 320, 930), fill=(13, 72, 68))

font_bold = r"C:\Windows\Fonts\segoeuib.ttf"
font_regular = r"C:\Windows\Fonts\segoeui.ttf"


def load_font(path, size):
    try:
        return ImageFont.truetype(path, size)
    except Exception:
        return ImageFont.load_default()


f_title = load_font(font_bold, 78)
f_sub = load_font(font_regular, 36)
f_badge = load_font(font_bold, 26)
f_small = load_font(font_regular, 28)

draw.text((72, 96), "ОНЛАЙН ЧЕЛЛЕНДЖИ", font=f_title, fill=(255, 255, 255))
draw.text((76, 206), "Бесплатные челленджи и соревнования", font=f_sub, fill=(207, 250, 240))
draw.text((76, 256), "Шаги · Сон · Бег · Спорт · Привычки", font=f_small, fill=(183, 232, 224))

# Бейджи
badges = ["Веб и Android", "Рейтинг и награды", "Медали", "Бесплатно"]
x = 76
y = 356
for text in badges:
    bbox = draw.textbbox((0, 0), text, font=f_badge)
    tw = bbox[2] - bbox[0]
    bw, bh = tw + 44, 62
    draw.rounded_rectangle((x, y, x + bw, y + bh), radius=31, fill=(233, 253, 248))
    draw.text((x + 22, y + 14), text, font=f_badge, fill=(12, 86, 80))
    x += bw + 16

draw.text((76, 500), "romanlyavin.github.io/online-challenges", font=f_small, fill=(195, 236, 229))
draw.text((76, 544), "Ежедневные цели · подтверждения · графики · Health Connect", font=load_font(font_regular, 25), fill=(170, 220, 214))

OUT.parent.mkdir(parents=True, exist_ok=True)
img.save(OUT, format="PNG", optimize=True)
print(f"saved {OUT} ({OUT.stat().st_size} bytes)")
