"""Mesure un segmenteur par clic contre les annotations de référence.

Usage : python bench/eval_click.py <classique|sam> [--overlay out/x.png]

La référence est approximative : 435 boîtes dont 90 ont un contour réel.
Le clic simulé est le point le plus intérieur du contour quand il existe,
sinon le centre de la boîte. Les mesures sont l'IoU de boîte (toutes les
prises) et l'IoU de masque (les 90 prises avec contour).
"""
import argparse
import json
import sys
import time
from pathlib import Path

import cv2
import numpy as np

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))


def box_iou(a, b):
    ix = max(0, min(a[0] + a[2], b[0] + b[2]) - max(a[0], b[0]))
    iy = max(0, min(a[1] + a[3], b[1] + b[3]) - max(a[1], b[1]))
    i = ix * iy
    return i / (a[2] * a[3] + b[2] * b[3] - i) if i else 0.0


def gt_mask(ann, shape):
    m = np.zeros(shape, np.uint8)
    pts = np.array(ann["segmentation"][0], np.int32).reshape(-1, 2)
    cv2.fillPoly(m, [pts], 1)
    return m.astype(bool)


def click_point(ann, shape):
    x, y, w, h = ann["bbox"]
    if "segmentation" not in ann:
        return x + w // 2, y + h // 2
    m = gt_mask(ann, shape).astype(np.uint8)
    d = cv2.distanceTransform(m, cv2.DIST_L2, 3)
    cy, cx = np.unravel_index(d.argmax(), d.shape)
    return int(cx), int(cy)


def load_segmenter(name, img):
    if name == "classique":
        from pwall import click_segment as cs
        t = time.perf_counter()
        prep = cs.prepare(img)
        return (lambda x, y: cs.segment(prep, x, y)), time.perf_counter() - t
    if name == "sam":
        from bench import sam_segment
        return sam_segment.load(img)
    if name == "hybride":
        from bench import sam_segment
        from pwall import click_segment as cs
        import os
        small = int(os.environ.get("HYB_SMALL", 1500))
        prep = cs.prepare(img)
        sam, t_prep = sam_segment.load(img)

        def hybrid(x, y):
            c = cs.segment(prep, x, y)
            ca = int(c.sum())
            if 0 < ca < small:
                s = sam(x, y)
                if s.sum() < 3 * small:
                    return c
                return s
            return sam(x, y)
        return hybrid, t_prep
    raise SystemExit(f"segmenteur inconnu : {name}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("segmenter")
    ap.add_argument("--image", default=str(ROOT / "data/wall.jpg"))
    ap.add_argument("--gt", default=str(ROOT / "data/fable_boxes.json"))
    ap.add_argument("--overlay")
    a = ap.parse_args()

    img = cv2.imread(a.image)
    anns = json.load(open(a.gt))["annotations"]
    seg, t_prep = load_segmenter(a.segmenter, img)

    rows, lat = [], []
    over = img.copy()
    for ann in anns:
        x, y = click_point(ann, img.shape[:2])
        t = time.perf_counter()
        m = seg(x, y)
        lat.append(time.perf_counter() - t)
        ys, xs = np.where(m)
        if len(xs):
            box = [int(xs.min()), int(ys.min()), int(xs.max() - xs.min() + 1), int(ys.max() - ys.min() + 1)]
            biou = box_iou(ann["bbox"], box)
        else:
            biou = 0.0
        miou = None
        if "segmentation" in ann:
            g = gt_mask(ann, img.shape[:2])
            miou = float((g & m).sum() / max(1, (g | m).sum()))
        rows.append((ann["color"], ann["bbox"][2] * ann["bbox"][3], biou, miou))
        if a.overlay:
            col = (0, 220, 0) if biou >= 0.5 else (0, 0, 255)
            cs_, _ = cv2.findContours(m.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
            cv2.drawContours(over, cs_, -1, col, 2)
            cv2.circle(over, (x, y), 3, (255, 255, 255), -1)

    def rate(sel, thr, k=2):
        v = [r[k] for r in rows if sel(r) and r[k] is not None]
        return f"{sum(x >= thr for x in v):>3}/{len(v):<3} = {sum(x >= thr for x in v) / max(1, len(v)):.0%}"

    print(f"segmenteur : {a.segmenter}")
    print(f"préparation : {t_prep:.2f} s ; par clic : médiane {1000 * np.median(lat):.0f} ms, p95 {1000 * np.percentile(lat, 95):.0f} ms")
    print(f"IoU de boîte >= 0,5 : {rate(lambda r: True, .5)}")
    print(f"IoU de boîte >= 0,7 : {rate(lambda r: True, .7)}")
    print(f"IoU de masque >= 0,8 (prises avec contour) : {rate(lambda r: True, .8, 3)}")
    print(f"IoU de masque médian : {np.median([r[3] for r in rows if r[3] is not None]):.2f}")
    print("par couleur (IoU de boîte >= 0,5) :")
    for c in sorted({r[0] for r in rows}):
        print(f"  {c:<8} {rate(lambda r, c=c: r[0] == c, .5)}")
    print("par taille (IoU de boîte >= 0,5) :")
    for nm, lo, hi in (("petites (<600 px²)", 0, 600), ("moyennes", 600, 8000), ("grosses (>8000 px²)", 8000, 10 ** 9)):
        print(f"  {nm:<20} {rate(lambda r, lo=lo, hi=hi: lo <= r[1] < hi, .5)}")
    if a.overlay:
        Path(a.overlay).parent.mkdir(parents=True, exist_ok=True)
        cv2.imwrite(a.overlay, over)


if __name__ == "__main__":
    main()
