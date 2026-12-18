"""Базовый кадр 550×920 для видео-персонажа из первого кадра ролика Hailuo/Kling (пурпурный фон).
Тот же ключ, что в vidu_key.py; фигура по высоте 898 px, низ на y=910, по центру — как у Джина.
  python3 make_vbase.py idle.mp4 coach/guru-v-base.webp
"""
import sys, subprocess, numpy as np
from PIL import Image
src, out = sys.argv[1], sys.argv[2]
raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', src, '-frames:v', '1', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-'], capture_output=True).stdout
w, h = map(int, subprocess.run(['ffprobe', '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=width,height', '-of', 'csv=p=0', src], capture_output=True, text=True).stdout.strip().split(','))
f = np.frombuffer(raw, np.uint8).reshape(h, w, 3).astype(np.float32); r, g, b = f[..., 0], f[..., 1], f[..., 2]
corners = np.concatenate([f[10:70, 10:70].reshape(-1, 3), f[10:70, -70:-10].reshape(-1, 3)])
br, bg_, bb = np.median(corners, 0)
dbg = min(br, bb) - bg_ - abs(br - bb)
d = np.minimum(r, b) - g - np.abs(r - b)
a = np.clip((0.75 * dbg - d) / (0.2 * dbg), 0, 1)
sp = np.clip(np.minimum(r, b) - g - 40, 0, None) * (1 - a) * 0.6
rgba = np.dstack([np.stack([r - sp, g, b - sp], -1).clip(0, 255), a * 255]).astype(np.uint8)
ys, xs = np.where(a > .5); y0, y1, x0, x1 = ys.min(), ys.max(), xs.min(), xs.max()
s = 898 / (y1 - y0)
im = Image.fromarray(rgba, 'RGBA').crop((x0, y0, x1 + 1, y1 + 1))
im = im.resize((round(im.width * s), round(im.height * s)), Image.LANCZOS)
canvas = Image.new('RGBA', (550, 920), (0, 0, 0, 0))
canvas.alpha_composite(im, (275 - im.width // 2, 910 - im.height))
canvas.save(out, lossless=False, quality=92)
print(out, 'figure', im.size)
