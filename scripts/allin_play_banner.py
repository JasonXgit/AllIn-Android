# Ohana Messenger (AllIn): draws play-store/images/featureGraphic.png on Windows (Segoe fonts). Usage: python scripts/allin_play_banner.py play-store/images/featureGraphic.png
import sys
from PIL import Image, ImageDraw, ImageFont
out = sys.argv[1]
W, H = 1024, 500
TEAL = (14, 118, 110)
img = Image.new("RGB", (W, H), TEAL)
d = ImageDraw.Draw(img)
# soft lighter circle top-right for depth
glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
gd = ImageDraw.Draw(glow)
gd.ellipse((640, -260, 1240, 340), fill=(255, 255, 255, 18))
gd.ellipse((-200, 300, 300, 800), fill=(255, 255, 255, 12))
img.paste(glow, (0, 0), glow)
d = ImageDraw.Draw(img)
F = "C:/Windows/Fonts/"
bold = ImageFont.truetype(F + "segoeuib.ttf", 104)
sub = ImageFont.truetype(F + "segoeui.ttf", 34)
chipf = ImageFont.truetype(F + "seguisb.ttf", 24)
emo = ImageFont.truetype(F + "seguiemj.ttf", 26)
# logo bubble
x0, y0 = 96, 92
d.rounded_rectangle((x0, y0, x0 + 176, y0 + 130), 26, fill="white")
d.polygon([(x0 + 48, y0 + 128), (x0 + 48, y0 + 162), (x0 + 84, y0 + 128)], fill="white")
af = ImageFont.truetype(F + "segoeuib.ttf", 100)
d.text((x0 + 88, y0 + 62), "A", font=af, fill=TEAL, anchor="mm")
# title + tagline
TITLE = "Ohana Messenger"
size = 104
while d.textlength(TITLE, font=bold) > W - 322 - 40:
    size -= 2
    bold = ImageFont.truetype(F + "segoeuib.ttf", size)
d.text((322, 82 + (104 - size) // 2), TITLE, font=bold, fill="white")
d.text((326, 210), "Your chats, texts and family in one app", font=sub, fill=(204, 242, 236))
# chips
chips = [("🔒", "Private chats"), ("📱", "Google Voice"), ("🏈", "Fantasy"), ("🏷️", "Deals"), ("📍", "Family")]
y = 330
widths = []
for e, t in chips:
    widths.append(34 + 8 + d.textlength(t, font=chipf) + 36)
gap = 14
total = sum(widths) + gap * (len(chips) - 1)
x = (W - total) / 2
for (e, t), w in zip(chips, widths):
    d.rounded_rectangle((x, y, x + w, y + 58), 29, fill=(255, 255, 255))
    d.text((x + 18, y + 29), e, font=emo, embedded_color=True, anchor="lm")
    d.text((x + 18 + 34 + 8, y + 29), t, font=chipf, fill=TEAL, anchor="lm")
    x += w + gap
img.save(out)
