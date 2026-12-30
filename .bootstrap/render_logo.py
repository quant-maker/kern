from PIL import Image, ImageDraw, ImageFont
import os

SS = 2
OUT_DIR = 'docs'

BG1 = (12, 17, 24)
BG2 = (32, 42, 56)
WHITE = (244, 247, 251, 255)
LIME = (200, 255, 77, 255)

K_PATH = [(32, 29), (45, 29), (45, 51), (67, 29), (82, 29), (54, 55),
          (82, 82), (67, 82), (45, 62), (45, 82), (32, 82)]
NODE = [(73, 21), (81, 21), (81, 29), (73, 29)]


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def gradient_image(size, c1=BG1, c2=BG2):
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
    sc = size * SS
    grad = gradient_image(sc)
    grad.putalpha(rounded_mask(sc, int(round(sc * 26 / 108))))
    base.alpha_composite(grad, (int(ox * SS), int(oy * SS)))

    d = ImageDraw.Draw(base)
    k = sc / 108.0

    def P(x, y):
        return (int(round((ox * SS) + x * k)), int(round((oy * SS) + y * k)))

    d.polygon([P(x, y) for x, y in K_PATH], fill=WHITE)
    d.polygon([P(x, y) for x, y in NODE], fill=LIME)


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
    brand_font = r'C:\Windows\Fonts\bahnschrift.ttf'
    if not os.path.exists(brand_font):
        brand_font = r'C:\Windows\Fonts\segoeuib.ttf'
    font_brand = ImageFont.truetype(brand_font, 92 * SS)
    font_sub = ImageFont.truetype(brand_font, 26 * SS)
    d.text((250 * SS, 132 * SS), 'Kern', font=font_brand, fill=(23, 26, 43, 255), anchor='ls')
    d.text((254 * SS, 178 * SS), 'LOCAL AI', font=font_sub, fill=(107, 114, 128, 255), anchor='ls')
    img = img.resize((W, H), Image.LANCZOS)
    img.save(out_path)


if __name__ == '__main__':
    os.makedirs(OUT_DIR, exist_ok=True)
    make_icon(os.path.join(OUT_DIR, 'icon.png'))
    make_lockup(os.path.join(OUT_DIR, 'logo.png'))
    print('generated', os.path.join(OUT_DIR, 'icon.png'), os.path.join(OUT_DIR, 'logo.png'))
