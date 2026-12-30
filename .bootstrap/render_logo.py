from PIL import Image, ImageDraw, ImageFont
import os

SS = 2
OUT_DIR = 'docs'


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def gradient_image(size, c1=(124, 108, 255), c2=(79, 70, 229)):
    img = Image.new('RGB', (size, size))
    px = img.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * max(1, size - 1))
            px[x, y] = lerp(c1, c2, t)
    return img.convert('RGBA')


def rounded_mask(size, radius):
    mask = Image.new('L', (size, size), 0)
    d = ImageDraw.Draw(mask)
    d.rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    return mask


def draw_icon(base, ox, oy, size):
    """Draw the icon shapes inside the box (ox, oy, size) on base, supersampled."""
    sc = size * SS
    grad = gradient_image(sc)
    grad.putalpha(rounded_mask(sc, int(round(sc * 26 / 108))))
    base.alpha_composite(grad, (int(ox * SS), int(oy * SS)))

    d = ImageDraw.Draw(base)
    k = sc / 108.0

    def P(x, y):
        return (int(round((ox * SS) + x * k)), int(round((oy * SS) + y * k)))

    # white bubble body and tail
    d.rounded_rectangle((P(26, 34), P(82, 74)), radius=12 * k, fill=(255, 255, 255, 255))
    d.polygon([P(36, 86), P(40, 74), P(52, 74)], fill=(255, 255, 255, 255))
    # conversation dots
    for cx in (44, 54, 64):
        r = 4 * k
        x, y = P(cx, 54)
        d.ellipse((x - r, y - r, x + r, y + r), fill=(91, 91, 214, 255))
    # spark
    d.polygon([P(77, 21), P(79, 25), P(84, 27), P(79, 29), P(77, 33),
               P(75, 29), P(70, 27), P(75, 25)], fill=(255, 209, 102, 255))


def make_icon(out_path, size=512):
    img = Image.new('RGBA', (size * SS, size * SS), (0, 0, 0, 0))
    draw_icon(img, 0, 0, size)
    img = img.resize((size, size), Image.LANCZOS)
    img.save(out_path)


def make_lockup(out_path='docs/logo.png'):
    W, H = 720, 240
    img = Image.new('RGBA', (W * SS, H * SS), (0, 0, 0, 0))
    draw_icon(img, 28, 30, 180)
    d = ImageDraw.Draw(img)
    font_brand = ImageFont.truetype(r'C:\Windows\Fonts\msyhbd.ttc', 92 * SS)
    font_sub = ImageFont.truetype(r'C:\Windows\Fonts\msyh.ttc', 26 * SS)
    d.text((250 * SS, 132 * SS), '轻语', font=font_brand, fill=(23, 26, 43, 255), anchor='ls')
    d.text((254 * SS, 178 * SS), '本地 AI 输入法', font=font_sub, fill=(107, 114, 128, 255), anchor='ls')
    img = img.resize((W, H), Image.LANCZOS)
    img.save(out_path)


if __name__ == '__main__':
    os.makedirs(OUT_DIR, exist_ok=True)
    make_icon(os.path.join(OUT_DIR, 'icon.png'))
    make_lockup(os.path.join(OUT_DIR, 'logo.png'))
    print('generated', os.path.join(OUT_DIR, 'icon.png'), os.path.join(OUT_DIR, 'logo.png'))
