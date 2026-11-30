"""
Banners de bienvenida de la app en cada idioma (castellano, catalán, gallego y euskera).

Genera los 6 banners (1200x630) con el estilo de dashcams.es y los guarda en
app/src/main/res/drawable[-ca|-gl|-eu]-nodpi/promo_*.jpg (960x504), para que Android
elija solo el del idioma de la app.

Uso: python3 marca/generar_banners_idiomas.py
Necesita las capturas del blog y del canal en marca/capturas/ (blog.jpg y youtube.jpg).
"""
import os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

BASE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(BASE, '..', 'app', 'src', 'main', 'res')
FONT = os.path.join(APP, 'font') + '/'
W, H = 1200, 630
LEFT, BOTTOM_TEXT = 36, 546

bf = lambda s: ImageFont.truetype(FONT + 'barlow_condensed_bold.ttf', s)
bs = lambda s: ImageFont.truetype(FONT + 'barlow_condensed_semibold.ttf', s)
ps = lambda s: ImageFont.truetype(FONT + 'public_sans_semibold.ttf', s)
pr = lambda s: ImageFont.truetype(FONT + 'public_sans_regular.ttf', s)
escudo = Image.open(os.path.join(APP, 'drawable-nodpi', 'escudo.png')).convert('RGBA')
NAVY = (20, 22, 50)
AMARILLO, NARANJA = (253, 199, 40), (245, 140, 30)


# ---------- Piezas comunes ----------

def bg():
    im = Image.new('RGB', (W, H))
    px = im.load()
    TL, TR, BL, BR = (25, 27, 59), (46, 50, 122), (18, 19, 42), (19, 20, 43)
    for y in range(H):
        v = min(y / 580, 1)
        for x in range(W):
            u = x / W
            px[x, y] = tuple(int((TL[i] * (1 - u) + TR[i] * u) * (1 - v) + (BL[i] * (1 - u) + BR[i] * u) * v) for i in range(3))
    # línea discontinua amarilla de carretera abajo
    d = ImageDraw.Draw(im)
    for x in range(-40, W, 150):
        d.rectangle((x, 598, x + 92, 604), fill=(222, 178, 40))
    return im


def pill(d, text, x=LEFT, y=30):
    f = ps(22)
    w = d.textlength(text, font=f)
    d.rounded_rectangle((x, y, x + w + 64, y + 44), 22, fill=(37, 39, 82), outline=(70, 74, 130), width=2)
    d.ellipse((x + 20, y + 16, x + 32, y + 28), fill=(229, 57, 53))
    d.text((x + 44, y + 9), text, font=f, fill=(235, 235, 245))


def grad_text(im, xy, text, font):
    mask = Image.new('L', im.size, 0)
    ImageDraw.Draw(mask).text(xy, text, font=font, fill=255)
    bb = mask.getbbox()
    if not bb:
        return
    g = Image.new('RGB', im.size)
    gd = ImageDraw.Draw(g)
    for x in range(bb[0], bb[2] + 1):
        u = (x - bb[0]) / max(1, bb[2] - bb[0])
        gd.line((x, 0, x, H), fill=tuple(int(a * (1 - u) + b * u) for a, b in zip(AMARILLO, NARANJA)))
    im.paste(g, (0, 0), mask)


def parts(line):
    """'*' delante = trozo resaltado en amarillo."""
    return [(t[1:], True) if t.startswith('*') else (t, False) for t in line]


def title(im, lines, maxw, size=84, y=104):
    d = ImageDraw.Draw(im)
    while size > 50:
        f = bf(size)
        if all(sum(d.textlength(t, font=f) for t, _ in parts(l)) <= maxw for l in lines):
            break
        size -= 2
    f = bf(size)
    for line in lines:
        x = LEFT
        for t, hl in parts(line):
            (grad_text(im, (x, y), t, f) if hl else d.text((x, y), t, font=f, fill='white'))
            x += d.textlength(t, font=f)
        y += size + 8
    return y


def wrap(d, text, font, maxw):
    out, line = [], ''
    for w in text.split():
        test = (line + ' ' + w).strip()
        if line and d.textlength(test, font=font) > maxw:
            out.append(line)
            line = w
        else:
            line = test
    if line:
        out.append(line)
    return out


def sub(d, y, text, maxw):
    f = pr(26)
    for l in wrap(d, text, f, maxw)[:3]:
        d.text((LEFT, y), l, font=f, fill=(205, 208, 225))
        y += 36
    return y


def footer(im, segs):
    d = ImageDraw.Draw(im)
    e = escudo.resize((32, 38))
    im.paste(e, (LEFT, 548), e)
    f = bf(36)
    x = 78
    for t, hl in parts(segs):
        (grad_text(im, (x, BOTTOM_TEXT), t, f) if hl else d.text((x, BOTTOM_TEXT), t, font=f, fill='white'))
        x += d.textlength(t, font=f)
    return x


def card_layer(w, h, radius=22):
    layer = Image.new('RGBA', (w + 60, h + 60), (0, 0, 0, 0))
    sh = Image.new('L', layer.size, 0)
    ImageDraw.Draw(sh).rounded_rectangle((30, 40, 30 + w, 40 + h), radius, fill=140)
    layer.paste((6, 7, 20, 255), (0, 0), sh.filter(ImageFilter.GaussianBlur(14)))
    ImageDraw.Draw(layer).rounded_rectangle((30, 30, 30 + w, 30 + h), radius, fill='white')
    return layer


def place(im, layer, xy, angle):
    rot = layer.rotate(angle, resample=Image.BICUBIC, expand=True)
    im.paste(rot, xy, rot)


def check(d, cx, cy, s, color, width=4):
    d.line((cx - s, cy, cx - s / 3, cy + s * 0.7, cx + s, cy - s * 0.6), fill=color, width=width, joint='curve')


# ---------- Banners ----------

def recomendador(t):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'])
    y = title(im, t['title'], 600)
    sub(d, y + 18, t['sub'], 600)
    footer(im, ['*dashcams', '.es/recomendador'])
    # tarjeta del test
    w, h = 430, 340
    L = card_layer(w, h)
    c = ImageDraw.Draw(L)
    ox, oy = 30, 30
    c.text((ox + 30, oy + 26), t['q_step'], font=ps(18), fill=(110, 112, 150))
    c.rounded_rectangle((ox + 30, oy + 58, ox + w - 30, oy + 66), 4, fill=(228, 229, 238))
    c.rounded_rectangle((ox + 30, oy + 58, ox + 30 + (w - 60) * 0.42, oy + 66), 4, fill=(250, 180, 40))
    f = bf(34)
    q = t['q']
    while c.textlength(q, font=f) > w - 60 and f.size > 24:
        f = bf(f.size - 2)
    c.text((ox + 30, oy + 82), q, font=f, fill=NAVY)
    for i, opt in enumerate(t['opts']):
        y0 = oy + 140 + i * 64
        sel = i == 1
        c.rounded_rectangle((ox + 24, y0, ox + w - 24, y0 + 52), 12,
                            fill=(255, 245, 210) if sel else 'white',
                            outline=(245, 190, 60) if sel else (220, 221, 232), width=2)
        if sel:
            c.ellipse((ox + 42, y0 + 15, ox + 64, y0 + 37), fill=(245, 165, 40))
            check(c, ox + 53, y0 + 26, 6, NAVY, 3)
        else:
            c.ellipse((ox + 42, y0 + 15, ox + 64, y0 + 37), outline=(190, 192, 210), width=3)
        c.text((ox + 78, y0 + 11), opt, font=bs(26), fill=NAVY)
    place(im, L, (690, 40), 2.5)
    # resultado
    w2, h2 = 400, 84
    R = card_layer(w2, h2, 20)
    c = ImageDraw.Draw(R)
    c.ellipse((30 + 22, 30 + 17, 30 + 72, 30 + 67), fill=(40, 167, 69))
    check(c, 30 + 47, 30 + 42, 11, 'white', 5)
    fr = bf(30)
    rt = t['res']
    while c.textlength(rt, font=fr) > w2 - 110 and fr.size > 20:
        fr = bf(fr.size - 2)
    c.text((30 + 90, 30 + 12), rt, font=fr, fill=NAVY)
    c.text((30 + 90, 30 + 50), t['res2'], font=pr(17), fill=(110, 112, 150))
    place(im, R, (760, 380), -2)
    return im


def road_scene(w, h):
    s = Image.new('RGB', (w, h))
    d = ImageDraw.Draw(s)
    hz = int(h * 0.48)
    for y in range(hz):
        u = y / hz
        d.line((0, y, w, y), fill=(int(130 + 70 * u), int(185 + 40 * u), int(235 + 10 * u)))
    d.rectangle((0, hz, w, h), fill=(92, 132, 70))
    cx = w // 2
    d.polygon([(cx - 40, hz), (cx + 40, hz), (w - 30, h), (30, h)], fill=(58, 59, 66))
    d.polygon([(cx - 42, hz), (cx - 32, hz), (70, h), (40, h)], fill=(250, 205, 50))
    d.polygon([(cx + 32, hz), (cx + 42, hz), (w - 40, h), (w - 70, h)], fill=(250, 205, 50))
    for a, b, wd in [(0.52, 0.6, 4), (0.66, 0.78, 8), (0.86, 1.0, 14)]:
        d.polygon([(cx - wd, int(h * a)), (cx + wd, int(h * a)), (cx + wd * 1.4, int(h * b)), (cx - wd * 1.4, int(h * b))], fill='white')
    d.rounded_rectangle((w * 0.66, h * 0.52, w * 0.76, h * 0.6), 5, fill=(200, 30, 40))
    d.rounded_rectangle((w * 0.675, h * 0.535, w * 0.745, h * 0.565), 3, fill=(120, 170, 230))
    d.ellipse((20, 20, 34, 34), fill=(229, 57, 53))
    d.text((44, 16), 'REC', font=ps(18), fill='white')
    txt = '19/11/2026 14:24 · 4K'
    d.text((w - 20 - d.textlength(txt, font=ps(18)), 16), txt, font=ps(18), fill='white')
    for (x, y, dx, dy) in [(16, h - 16, 1, -1), (w - 16, h - 16, -1, -1)]:
        d.line((x, y, x + 24 * dx, y), fill='white', width=3)
        d.line((x, y, x, y + 24 * dy), fill='white', width=3)
    return s


def clips(t):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'])
    y = title(im, t['title'], 600)
    sub(d, y + 18, t['sub'], 600)
    footer(im, ['*dashcams', '.es/envia-tu-clip'])
    # fotograma de dashcam con marco blanco
    w, h = 470, 300
    L = Image.new('RGBA', (w + 60, h + 60), (0, 0, 0, 0))
    sh = Image.new('L', L.size, 0)
    ImageDraw.Draw(sh).rounded_rectangle((30, 40, 30 + w, 40 + h), 24, fill=140)
    L.paste((6, 7, 20, 255), (0, 0), sh.filter(ImageFilter.GaussianBlur(14)))
    ImageDraw.Draw(L).rounded_rectangle((30, 30, 30 + w, 30 + h), 24, fill=(240, 240, 245))
    sc = road_scene(w - 16, h - 16)
    m = Image.new('L', sc.size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, sc.width, sc.height), 18, fill=255)
    L.paste(sc, (38, 38), m)
    place(im, L, (680, 24), -2)
    # tarjeta de subida
    w2, h2 = 400, 120
    C = card_layer(w2, h2, 20)
    c = ImageDraw.Draw(C)
    ox, oy = 30, 30
    c.rounded_rectangle((ox + 22, oy + 20, ox + 66, oy + 64), 10, fill=(236, 237, 250))
    c.line((ox + 44, oy + 32, ox + 44, oy + 52), fill=NAVY, width=3)
    c.line((ox + 36, oy + 40, ox + 44, oy + 32, ox + 52, oy + 40), fill=NAVY, width=3)
    c.line((ox + 34, oy + 56, ox + 54, oy + 56), fill=NAVY, width=3)
    c.text((ox + 82, oy + 26), 'clip_dashcam.mp4', font=bs(28), fill=NAVY)
    c.rounded_rectangle((ox + 22, oy + 76, ox + w2 - 22, oy + 84), 4, fill=(250, 180, 40))
    check(c, ox + 30, oy + 99, 5, (40, 150, 70), 3)
    c.text((ox + 42, oy + 89), t['sent'], font=ps(17), fill=(40, 150, 70))
    place(im, C, (720, 380), 2)
    return im


def comparador(t):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'], y=36)
    y = title(im, t['title'], 720, size=92, y=110)
    y = sub(d, y + 14, t['sub'], 620)
    x = LEFT
    f = bs(22)
    for chip in t['chips']:
        cw = d.textlength(chip, font=f) + 28
        if x + cw > 760:
            break
        d.rounded_rectangle((x, y + 18, x + cw, y + 56), 8, fill='white')
        d.text((x + 14, y + 25), chip, font=f, fill=NAVY)
        x += cw + 12
    e = escudo.resize((260, 316))
    im.paste(e, (880, 70), e)
    f = bf(48)
    tw = d.textlength('dashcams.es', font=f)
    x0 = 1010 - tw / 2
    grad_text(im, (x0, 410), 'dashcams', f)
    d.text((x0 + d.textlength('dashcams', font=f), 410), '.es', font=f, fill='white')
    return im


def window(im, shot, box, url):
    x0, y0, x1, y1 = box
    w = x1 - x0
    bar = 34
    fit = bar + round(shot.height * w / shot.width)
    if fit < y1 - y0:
        y0 = y0 + ((y1 - y0) - fit) // 2
        y1 = y0 + fit
        box = (x0, y0, x1, y1)
    h = y1 - y0
    sh = Image.new('L', im.size, 0)
    ImageDraw.Draw(sh).rounded_rectangle((x0 + 10, y0 + 16, x1 + 10, y1 + 16), 18, fill=150)
    im.paste((8, 9, 22), (0, 0), sh.filter(ImageFilter.GaussianBlur(14)))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle(box, 16, fill=(235, 236, 242))
    for i, c in enumerate([(237, 95, 87), (245, 190, 79), (98, 197, 84)]):
        d.ellipse((x0 + 16 + i * 20, y0 + 12, x0 + 28 + i * 20, y0 + 24), fill=c)
    d.rounded_rectangle((x0 + 86, y0 + 8, x1 - 16, y0 + 27), 9, fill='white')
    d.text((x0 + 98, y0 + 9), url, font=pr(14), fill=(90, 92, 110))
    s = shot.copy()
    s.thumbnail((w, 10 ** 6))
    s = s.crop((0, 0, w, min(s.height, h - bar)))
    m = Image.new('L', (w, h - bar), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, -20, w, h - bar), 16, fill=255)
    canvas = Image.new('RGB', (w, h - bar), (20, 20, 30))
    canvas.paste(s, (0, 0))
    im.paste(canvas, (x0, y0 + bar), m)


def blog(t, shot):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'])
    y = title(im, t['title'], 520)
    sub(d, y + 18, t['sub'], 520)
    window(im, shot, (580, 60, 1170, 520), 'dashcams.es/blog')
    footer(im, ['*dashcams', '.es/blog'])
    return im


def youtube(t, shot):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'])
    y = title(im, t['title'], 500)
    sub(d, y + 18, t['sub'], 500)
    window(im, shot, (560, 70, 1170, 490), 'youtube.com/@DashcamsEsp')
    x = footer(im, ['*dashcams', '.es'])
    ImageDraw.Draw(im).text((x + 16, 553), '·  @DashcamsEsp', font=ps(24), fill=(205, 208, 225))
    return im


def tienda(t):
    im = bg()
    d = ImageDraw.Draw(im)
    pill(d, t['pill'])
    y = title(im, t['title'], 680, size=92, y=110)
    sub(d, y + 18, t['sub'], 560)
    s = [(780, 150), (880, 110), (920, 135), (980, 135), (1020, 110), (1120, 150), (1090, 230), (1050, 215), (1050, 470), (850, 470), (850, 215), (810, 230)]
    d.polygon(s, fill=(31, 33, 71))
    d.line(s + [s[0]], fill=(90, 95, 150), width=4)
    e = escudo.resize((110, 130))
    im.paste(e, (895, 240), e)
    footer(im, ['tienda.', '*dashcams', '.es'])
    return im


# ---------- Textos ----------

TEXTOS = {
    'es': {
        'recomendador': dict(pill='Recomendador gratuito', title=[['¿Qué dashcam ', '*me'], ['*compro', '?']],
                             sub='Responde 7 preguntas y te decimos cuál encaja con tu coche y tu presupuesto.',
                             q_step='PREGUNTA 2 DE 7', q='¿Cuánto quieres gastar?',
                             opts=['Hasta 60 €', 'De 60 a 120 €', 'De 120 a 250 €'],
                             res='Tus dashcams ideales', res2='Entre más de 60 modelos'),
        'clips': dict(pill='Envía tu clip', title=[['¿Lo has grabado'], ['con tu ', '*dashcam', '?']],
                      sub='Súbelo desde la web y puede salir en el canal de Dashcams España.',
                      sent='Vídeo enviado. ¡Gracias!'),
        'comparador': dict(pill='Comparador y recomendador', title=[['Encuentra la'], ['dashcam ', '*ideal para ti']],
                           sub='Más de 60 modelos, análisis con nota y guías del canal Dashcams España.',
                           chips=['Recomendador', 'Comparador', 'Análisis', 'Envía tu clip']),
        'blog': dict(pill='Blog de Dashcams España', title=[['Guías claras'], ['para conducir'], ['*mejor']],
                     sub='¿Es legal una dashcam? ¿Cómo instalarla? ¿Cuál comprar?'),
        'youtube': dict(pill='Canal de YouTube', title=[['Los mejores'], ['clips de ', '*España'], ['cada día']],
                        sub='132 mil suscriptores y más de 4.000 vídeos. Suscríbete a Dashcams España.'),
        'tienda': dict(pill='Tienda oficial', title=[['Que no se te'], ['mueva ', '*la cámara']],
                       sub='Soporte antivibraciones, cable largo y el merch del canal.'),
    },
    'ca': {
        'recomendador': dict(pill='Recomanador gratuït', title=[['Quina dashcam ', '*em'], ['*compro', '?']],
                             sub="Respon 7 preguntes i et direm quina encaixa amb el teu cotxe i el teu pressupost.",
                             q_step='PREGUNTA 2 DE 7', q='Quant vols gastar?',
                             opts=['Fins a 60 €', 'De 60 a 120 €', 'De 120 a 250 €'],
                             res='Les teves dashcams ideals', res2='Entre més de 60 models'),
        'clips': dict(pill='Envia el teu clip', title=[["Ho has gravat"], ['amb la teva ', '*dashcam', '?']],
                      sub="Puja'l des del web i pot sortir al canal de Dashcams España.",
                      sent='Vídeo enviat. Gràcies!'),
        'comparador': dict(pill='Comparador i recomanador', title=[['Troba la dashcam'], ['*ideal per a tu']],
                           sub='Més de 60 models, anàlisis amb nota i guies del canal Dashcams España.',
                           chips=['Recomanador', 'Comparador', 'Anàlisis', 'Envia el teu clip']),
        'blog': dict(pill='Blog de Dashcams España', title=[['Guies clares'], ['per conduir'], ['*millor']],
                     sub="És legal una dashcam? Com s'instal·la? Quina comprar?"),
        'youtube': dict(pill='Canal de YouTube', title=[['Els millors'], ["clips d'", '*Espanya'], ['cada dia']],
                        sub='132.000 subscriptors i més de 4.000 vídeos. Subscriu-te a Dashcams España.'),
        'tienda': dict(pill='Botiga oficial', title=[["Que no se't"], ['mogui ', '*la càmera']],
                       sub='Suport antivibracions, cable llarg i el marxandatge del canal.'),
    },
    'gl': {
        'recomendador': dict(pill='Recomendador gratuíto', title=[['Que dashcam ', '*me'], ['*merco', '?']],
                             sub='Responde 7 preguntas e dicímosche cal encaixa co teu coche e o teu orzamento.',
                             q_step='PREGUNTA 2 DE 7', q='Canto queres gastar?',
                             opts=['Ata 60 €', 'De 60 a 120 €', 'De 120 a 250 €'],
                             res='As túas dashcams ideais', res2='Entre máis de 60 modelos'),
        'clips': dict(pill='Envía o teu clip', title=[['Gravácheslo'], ['coa túa ', '*dashcam', '?']],
                      sub='Súbeo desde a web e pode saír na canle de Dashcams España.',
                      sent='Vídeo enviado. Grazas!'),
        'comparador': dict(pill='Comparador e recomendador', title=[['Atopa a dashcam'], ['*ideal para ti']],
                           sub='Máis de 60 modelos, análises con nota e guías da canle Dashcams España.',
                           chips=['Recomendador', 'Comparador', 'Análises', 'Envía o teu clip']),
        'blog': dict(pill='Blog de Dashcams España', title=[['Guías claras'], ['para conducir'], ['*mellor']],
                     sub='É legal unha dashcam? Como instalala? Cal mercar?'),
        'youtube': dict(pill='Canle de YouTube', title=[['Os mellores'], ['clips de ', '*España'], ['cada día']],
                        sub='132.000 subscritores e máis de 4.000 vídeos. Subscríbete a Dashcams España.'),
        'tienda': dict(pill='Tenda oficial', title=[['Que non se che'], ['mova ', '*a cámara']],
                       sub='Soporte antivibracións, cable longo e o merch da canle.'),
    },
    'eu': {
        'recomendador': dict(pill='Doako gomendatzailea', title=[['Zein dashcam'], ['*erosi', ' behar dut?']],
                             sub='Erantzun 7 galdera eta zure autoari eta aurrekontuari zein dagokion esango dizugu.',
                             q_step='2. GALDERA (7TIK)', q='Zenbat gastatu nahi duzu?',
                             opts=['60 € arte', '60 € - 120 €', '120 € - 250 €'],
                             res='Zuretzako dashcam egokiak', res2='60 eredu baino gehiagoren artean'),
        'clips': dict(pill='Bidali zure klipa', title=[['Zure ', '*dashcamarekin'], ['grabatu duzu?']],
                      sub='Igo webgunetik eta Dashcams España kanalean ager daiteke.',
                      sent='Bideoa bidalita. Eskerrik asko!'),
        'comparador': dict(pill='Konparatzailea eta gomendatzailea', title=[['Aurkitu zuretzako'], ['dashcam ', '*ezin hobea']],
                           sub='60 eredu baino gehiago, notadun analisiak eta Dashcams España kanalaren gidak.',
                           chips=['Gomendatzailea', 'Konparatzailea', 'Analisiak', 'Bidali klipa']),
        'blog': dict(pill='Dashcams Españaren bloga', title=[['Gida argiak'], ['*hobeto'], ['gidatzeko']],
                     sub='Legezkoa al da dashcam bat? Nola instalatu? Zein erosi?'),
        'youtube': dict(pill='YouTube kanala', title=[['Espainiako'], ['*klip onenak'], ['egunero']],
                        sub='132.000 harpidedun eta 4.000 bideo baino gehiago. Harpidetu Dashcams Españara.'),
        'tienda': dict(pill='Denda ofiziala', title=[['Kamera'], ['ez dadin ', '*mugitu']],
                       sub='Dardararen aurkako euskarria, kable luzea eta kanalaren merch-a.'),
    },
}


def capturas():
    blog_shot = Image.open(os.path.join(BASE, 'capturas', 'blog.jpg')).convert('RGB').crop((446, 0, 1112, 560))
    yt = Image.open(os.path.join(BASE, 'capturas', 'youtube.jpg')).convert('RGB')
    top, row = yt.crop((452, 30, 1254, 252)), yt.crop((452, 592, 1254, 748))
    yt_shot = Image.new('RGB', (802, top.height + row.height + 14), (15, 15, 15))
    yt_shot.paste(top, (0, 0))
    yt_shot.paste(row, (0, top.height + 14))
    return blog_shot, yt_shot


def main(preview=None):
    blog_shot, yt_shot = capturas()
    for lang, t in TEXTOS.items():
        out = os.path.join(APP, 'drawable-nodpi' if lang == 'es' else f'drawable-{lang}-nodpi')
        os.makedirs(out, exist_ok=True)
        ims = {
            'recomendador': recomendador(t['recomendador']),
            'clips': clips(t['clips']),
            'youtube': youtube(t['youtube'], yt_shot),
            'comparador': comparador(t['comparador']),
            'tienda': tienda(t['tienda']),
            'blog': blog(t['blog'], blog_shot),
        }
        for name, im in ims.items():
            im.resize((960, 504), Image.LANCZOS).save(os.path.join(out, f'promo_{name}.jpg'), quality=88)
        if preview:
            g = Image.new('RGB', (1200, 945))
            for i, name in enumerate(ims):
                g.paste(ims[name].resize((600, 315), Image.LANCZOS), ((i % 2) * 600, (i // 2) * 315))
            g.save(os.path.join(preview, f'banners_{lang}.jpg'), quality=85)


if __name__ == '__main__':
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else None)
