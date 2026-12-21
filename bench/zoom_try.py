"""Essai du zoom : ré-encoder une fenêtre autour du clic, puis décoder dedans.

Usage : python bench/zoom_try.py <x0> <y0> <x1> <y1> [fenêtre_px]
Compare, pour les prises de référence de la zone, le masque sur photo entière
et le masque sur fenêtre zoomée. Écrit out/zoom_avant.png et out/zoom_apres.png.
"""
import json
import sys
from pathlib import Path

import cv2
import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from bench import sam_segment
from bench.eval_click import box_iou, click_point


def zoom_segment(img, x, y, win):
    h, w = img.shape[:2]
    x0 = int(np.clip(x - win // 2, 0, max(0, w - win)))
    y0 = int(np.clip(y - win // 2, 0, max(0, h - win)))
    crop = img[y0:y0 + win, x0:x0 + win]
    seg, t = sam_segment.load(crop)
    out = np.zeros((h, w), bool)
    out[y0:y0 + win, x0:x0 + win] = seg(x - x0, y - y0)
    return out, t


def mask_box(m):
    ys, xs = np.where(m)
    if not len(xs):
        return [0, 0, 0, 0]
    return [int(xs.min()), int(ys.min()), int(xs.max() - xs.min() + 1), int(ys.max() - ys.min() + 1)]


def main():
    x0, y0, x1, y1 = map(int, sys.argv[1:5])
    win = int(sys.argv[5]) if len(sys.argv) > 5 else 384
    img = cv2.imread(str(ROOT / "data/wall.jpg"))
    anns = json.load(open(ROOT / "data/fable_boxes.json"))["annotations"]
    full, _ = sam_segment.load(img)
    before, after = img.copy(), img.copy()
    for a in anns:
        x, y = click_point(a, img.shape[:2])
        if not (x0 <= x < x1 and y0 <= y < y1):
            continue
        m1 = full(x, y)
        m2, t = zoom_segment(img, x, y, win)
        i1, i2 = box_iou(a["bbox"], mask_box(m1)), box_iou(a["bbox"], mask_box(m2))
        print(f"id {a['id']:>3} {a['color']:<7} clic ({x},{y})  entière {i1:.2f}  zoom {i2:.2f}  encodage {t:.2f} s")
        for canvas, m, i in ((before, m1, i1), (after, m2, i2)):
            cs, _ = cv2.findContours(m.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
            cv2.drawContours(canvas, cs, -1, (0, 220, 0) if i >= .5 else (0, 0, 255), 2)
            cv2.circle(canvas, (x, y), 3, (255, 255, 255), -1)
    for name, canvas in (("avant", before), ("apres", after)):
        c = cv2.resize(canvas[y0:y1, x0:x1], None, fx=3, fy=3, interpolation=cv2.INTER_CUBIC)
        cv2.imwrite(str(ROOT / f"out/zoom_{name}.png"), c)


if __name__ == "__main__":
    main()
