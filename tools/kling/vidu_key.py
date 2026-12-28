"""Vidu mp4 (720x1278, purple bg drifting) -> RGBA PNG frames 550x920 aligned to <p>-v-base.webp.
python3 vidu_key.py in.mp4 base.webp out_dir [--fade N] [--wm x0,y0,x1,y1]"""
import sys, subprocess, json, os, shutil, argparse
import numpy as np
from PIL import Image
W, H = 550, 920
ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('base'); ap.add_argument('out')
ap.add_argument('--fade', type=int, default=8); ap.add_argument('--wm', default='600,1228,720,1278')
ap.add_argument('--xf')
ap.add_argument('--stab', action='store_true', help='держать лампу на месте: сдвигать кадр так, чтобы низ фигуры совпадал с кадром 0')
ap.add_argument('--edge', type=int, default=0, help='смягчить N px у краёв исходного кадра (если рука всё же касалась края)')
ap.add_argument('--pad', help='L,T,R: запас холста вокруг base (жесты шире силуэта); в HP_VID клипу pad:[L,T,R]')
ap.add_argument('--cut', default='', help='i0-i1:j0-j1[,...]: вырезать кадры между i и j, стык подбирается по наименьшей разнице')
ap.add_argument('--color', action='store_true', help='подогнать цвет/яркость каждого кадра к base (по области головы)')
ap.add_argument('--endfix', type=int, default=0, help='последние N кадров плавно сдвинуть, чтобы последний совпал с base')
ap.add_argument('--back', default='', help='i0-i1:j0-j1: после кадра i играть начало назад от кадра j')
ap.add_argument('--low0', type=int, default=0, help='ниже строки Y исходника брать картинку из кадра 0 (лишний дым у лампы)')
ap.add_argument('--rose', action='store_true', help='фон не пурпурный, а малиновый (Kling 4.0 Omni): вырезание заливкой от краёв, с тенью')
o = ap.parse_args()
pr = subprocess.run(['ffprobe','-v','error','-select_streams','v','-show_entries','stream=width,height','-of','json',o.src], capture_output=True, text=True)
s0 = json.loads(pr.stdout)['streams'][0]; w, h = s0['width'], s0['height']
raw = subprocess.run(['ffmpeg','-v','error','-i',o.src,'-f','rawvideo','-pix_fmt','rgb24','-'], capture_output=True).stdout
fr = np.frombuffer(raw, np.uint8).reshape(-1, h, w, 3)
if o.cut:
    keep = np.ones(len(fr), bool)
    for c in o.cut.split(','):
        (i0, i1), (j0, j1) = [tuple(map(int, q.split('-'))) for q in c.split(':')]
        sm = fr[:, ::4, ::4].astype(np.int16)
        e, i, j = min((float(np.abs(sm[i] - sm[j]).mean()), i, j) for i in range(i0, i1+1) for j in range(j0, j1+1))
        keep[i+1:j] = False; print('вырезаны кадры', i+1, '..', j-1, 'разница на стыке %.2f' % e)
    fr = fr[keep]
if o.low0:
    y0 = o.low0; t = np.clip((np.arange(h) - y0) / 24, 0, 1)[:, None, None]
    nf = np.empty_like(fr); f0_ = fr[0].astype(np.float32)
    for q in range(len(fr)):
        x = fr[q].astype(np.float32); sm_ = (x[..., 0] > 165) & (x[..., 2] > 190) & (x[..., 1] > 45) & (np.arange(h)[:, None] > y0 - 55)
        x[sm_] = f0_[5, 5]; nf[q] = (x * (1 - t) + f0_ * t).round().astype(np.uint8)
    fr = nf
if o.back:   # концовка = начало ролика задом наперёд (если персонаж не вернулся в исходную позу)
    (i0, i1), (j0, j1) = [tuple(map(int, q.split('-'))) for q in o.back.split(':')]
    sm = fr[:, ::4, ::4].astype(np.int16)
    e, i, j = min((float(np.abs(sm[i] - sm[j]).mean()), i, j) for i in range(i0, i1+1) for j in range(j0, j1+1))
    rv = [q for n_, q in enumerate(range(j, -1, -1)) if n_ % 5 != 4 or q < 4]
    fr = fr[list(range(i+1)) + rv]; print('back: до', i, 'затем', j, '..0; разница %.2f' % e, 'кадров', len(fr))
# Проверка: персонаж не должен касаться краёв кадра (иначе рука/кулак обрезаны).
_hits = []
for _i in range(len(fr)):
    _f = fr[_i].astype(np.int16)
    _fg = lambda a: int(((np.minimum(a[..., 0], a[..., 2]) - a[..., 1]) < 150).sum())
    if _fg(_f[:, :3]) + _fg(_f[:, -3:]) + _fg(_f[:3]) > 20: _hits.append(_i)
if _hits:
    print('ВНИМАНИЕ: персонаж выходит за край кадра в', len(_hits), 'кадрах (', _hits[0], '...', _hits[-1], ').',
          'Ролик лучше переделать со стартовым кадром *-base-wide.png.')
wx0, wy0, wx1, wy1 = map(int, o.wm.split(','))

def key(f):
    f = f.astype(np.float32); r, g, b = f[...,0], f[...,1], f[...,2]
    corners = np.concatenate([f[10:70,10:70].reshape(-1,3), f[10:70,-70:-10].reshape(-1,3)])
    br, bg_, bb = np.median(corners, 0)
    dbg = min(br, bb) - bg_ - abs(br - bb)
    d = np.minimum(r, b) - g - np.abs(r - b)
    a = np.clip((0.75*dbg - d) / (0.2*dbg), 0, 1)
    sp = np.clip(np.minimum(r, b) - g - 40, 0, None) * (1 - a) * 0.6   # despill edges
    r = r - sp; b = b - sp
    if o.color:   # остатки пурпура в узких просветах и по кромке (пиджак: min(r,b)-g около 45)
        m = np.minimum(r, b) - g; a = a * (1 - np.clip((m - 65) / 90, 0, 1)); ex = np.clip(m - 48, 0, None); r = r - ex; b = b - ex
    a[wy0:wy1, wx0:wx1] = 0
    if o.edge:
        rx = np.clip(np.minimum(np.arange(a.shape[1]), a.shape[1]-1-np.arange(a.shape[1])) / o.edge, 0, 1)
        ry = np.clip(np.arange(a.shape[0]) / o.edge, 0, 1)
        a = a * rx[None, :] * ry[:, None]
    rgb = np.stack([r, g, b], -1).clip(0, 255).astype(np.uint8)
    return np.dstack([rgb, (a*255).astype(np.uint8)])

def key_rose(f):
    import cv2
    f0 = cv2.GaussianBlur(f, (3, 3), 0).astype(np.float32)
    bgc = np.median(np.concatenate([f0[20:-20, 20:120].reshape(-1, 3), f0[20:-20, -120:-20].reshape(-1, 3)]), 0)
    k = (f0 @ bgc) / (bgc @ bgc)                       # яркость относительно фона (тень < 1)
    d = np.linalg.norm(f0 - k[..., None] * bgc, axis=-1) + 200 * np.clip(np.abs(k - 1) - 0.08, 0, None) * (np.arange(f.shape[0])[:, None] < f.shape[0] * 0.93)
    d += 200 * np.clip(0.42 - k, 0, None)              # чёрные туфли — не тень
    cand = (d < 17).astype(np.uint8)
    n_, lb, st, _ = cv2.connectedComponentsWithStats(cand, connectivity=4)
    good = np.zeros(n_, bool); edge = np.unique(np.concatenate([lb[0], lb[-1], lb[:, 0], lb[:, -1]])); good[edge] = True
    good |= st[:, 4] > 250; good[0] = False            # просветы между ногами и рукой
    bgm = good[lb].astype(np.uint8)
    a = 1 - cv2.GaussianBlur(cv2.dilate(bgm, np.ones((3, 3), np.uint8)).astype(np.float32), (3, 3), 0)
    r, g, b = [f0[..., q] for q in range(3)]; low = np.arange(f.shape[0])[:, None] > f.shape[0] * 0.42
    sh = (low & (r > b + 8) & (b > g + 6) & (r - g > 26)).astype(np.uint8)   # остатки тени/фона ниже пояса
    a = a * (1 - cv2.GaussianBlur(cv2.morphologyEx(sh, cv2.MORPH_OPEN, np.ones((2, 2), np.uint8)).astype(np.float32), (3, 3), 0))
    rgb = f.astype(np.float32); ed = (a > 0.02) & (a < 0.98)
    aa = np.clip(a, 0.25, 1)[..., None]
    rgb[ed] = ((rgb - (1 - aa) * bgc) / aa)[ed]
    return np.dstack([rgb.clip(0, 255).astype(np.uint8), (a * 255).astype(np.uint8)])
if o.rose: key = key_rose
base = np.array(Image.open(o.base).convert('RGBA')).astype(np.float32)
def place(rgba, s, sx0, sy0):
    return np.array(Image.fromarray(rgba, 'RGBA').transform((W, H), Image.AFFINE, (1/s, 0, sx0, 0, 1/s, sy0), resample=Image.BICUBIC)).astype(np.float32)

k0 = key(fr[0])
if o.xf:
    s, sx0, sy0 = map(float, o.xf.split(','))
else:
    # bbox init
    def bb(al):
        ys, xs = np.where(al > 128); return ys.min(), ys.max(), xs.min(), xs.max()
    by0, by1, bx0, bx1 = bb(base[...,3]); vy0, vy1, vx0, vx1 = bb(k0[...,3])
    s = (by1-by0)/(vy1-vy0); sx0 = vx0 - bx0/s; sy0 = vy0 - by0/s
    def err(p):
        return np.abs(place(k0, *p)[...,3] - base[...,3]).mean()
    best = (err((s,sx0,sy0)), (s,sx0,sy0))
    for step in [(0.004,2.0),(0.002,1.0),(0.001,0.5),(0.0005,0.25)]:
        improved = True
        while improved:
            improved = False
            cs = best[1]
            for ds in (-step[0],0,step[0]):
                for dx in (-step[1],0,step[1]):
                    for dy in (-step[1],0,step[1]):
                        p = (cs[0]+ds, cs[1]+dx, cs[2]+dy); e = err(p)
                        if e < best[0] - 1e-4: best = (e, p); improved = True
    s, sx0, sy0 = best[1]
    print('--xf %.4f,%.2f,%.2f  alpha err %.2f' % (s, sx0, sy0, best[0]))

if o.pad:   # холст шире base: тот же масштаб, сдвиг на L,T
    pl, pt, pr_ = map(int, o.pad.split(','))
    W, H = W + pl + pr_, H + pt
    sx0 -= pl / s; sy0 -= pt / s
    bp = np.zeros((H, W, 4), np.float32); bp[pt:, pl:pl + base.shape[1]] = base; base = bp
shutil.rmtree(o.out, ignore_errors=True); os.makedirs(o.out)
n = len(fr); out = []
def anchor(al):   # низ фигуры (лампа): нижняя строка и центр по x в полосе 60 px над ней
    ys, xs = np.where(al > 128); y1 = ys.max(); m = ys > y1 - 60
    return xs[m].mean(), y1
A0 = None
for i in range(n):
    k = key(fr[i])
    if o.stab:
        ax, ay = anchor(k[..., 3])
        if A0 is None: A0 = (ax, ay)
        dx, dy = int(round(A0[0] - ax)), int(round(A0[1] - ay))
        if dx or dy:
            k = np.roll(k, (dy, dx), (0, 1))
            if dy > 0: k[:dy] = 0
            if dy < 0: k[dy:] = 0
            if dx > 0: k[:, :dx] = 0
            if dx < 0: k[:, dx:] = 0
        if abs(dx) + abs(dy) > 3 and i % 10 == 0: print('stab', i, dx, dy)
    out.append(place(k, s, sx0, sy0))
if o.endfix:
    import cv2
    A = (base[..., 3] > 128).astype(np.float32)
    best = min((float(np.abs(np.roll((out[-1][..., 3] > 128).astype(np.float32), (dy, dx), (0, 1)) - A).mean()), dx, dy) for dx in range(-24, 25) for dy in range(-16, 17))
    print('endfix', best)
    for q in range(o.endfix):
        t = (q + 1) / o.endfix; t = t * t * (3 - 2 * t); i = n - o.endfix + q
        out[i] = cv2.warpAffine(out[i], np.float32([[1, 0, best[1] * t], [0, 1, best[2] * t]]), (W, H))
if o.color:
    pT = H - 920
    def hs(x):
        q = x[pT:pT+175]; m = q[..., 3] > 245; v = q[m][:, :3]
        lum = v.mean(1); sk = v[(lum > np.percentile(lum, 70))]; dk = v[(lum < np.percentile(lum, 40))]
        return np.stack([dk.mean(0), sk.mean(0)])
    T0 = hs(base); S = np.stack([hs(x) for x in out])
    from scipy.ndimage import median_filter, gaussian_filter1d
    S = gaussian_filter1d(median_filter(S, (3, 1, 1), mode='nearest'), 0.8, axis=0, mode='nearest')
    for i, x in enumerate(out):
        g = np.clip((T0[1] - T0[0]) / np.maximum(S[i, 1] - S[i, 0], 1), 0.7, 1.4)
        x[..., :3] = ((x[..., :3] - S[i, 0]) * g + T0[0]).clip(0, 255)
    print('цвет: середина ролика светлые', S[len(out)//2, 1].round(), '-> база', T0[1].round())
def blend(x, y, t):   # premultiplied blend x->y
    ax, ay = x[...,3:]/255, y[...,3:]/255
    a = ax*(1-t) + ay*t
    c = (x[...,:3]*ax*(1-t) + y[...,:3]*ay*t) / np.maximum(a, 1e-6)
    return np.dstack([c, a*255])
F = o.fade
print('first-base diff before', round(np.abs(out[0]-base).mean(),2), 'last-base', round(np.abs(out[-1]-base).mean(),2))
for i in range(F):                       # start: base -> clip
    out[i] = blend(base, out[i], (i+1)/(F+1)) if i < F else out[i]
for j in range(F):                       # end: clip -> base
    i = n-F+j; out[i] = blend(out[i], base, (j+1)/F)
out[0] = base.copy(); out[-1] = base.copy()
for i, x in enumerate(out):
    Image.fromarray(x.clip(0,255).astype(np.uint8), 'RGBA').save(f'{o.out}/{i:04d}.png')
print(n, 'frames written', W, 'x', H)
_a = np.stack([x[..., 3] for x in out]) > 40
_c = _a.any(0); _ys, _xs = np.where(_c)
print('запас холста L R T B:', _xs.min(), W - 1 - _xs.max(), _ys.min(), H - 1 - _ys.max(), '(0 = обрезано краем холста)')
