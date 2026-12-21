"""Contour d'une prise à partir d'un toucher, sans modèle appris.

Principe : la prise est la région de couleur proche de celle du point touché.
On fait grandir cette région pour une série de tolérances croissantes et on
garde la tolérance la plus stable : celle juste avant que la région ne déborde
sur le mur ou sur une prise voisine (l'aire fait alors un saut).
"""
from dataclasses import dataclass

import cv2
import numpy as np

TOLERANCES = np.arange(5, 61, 2.5, dtype=np.float32)


@dataclass
class Prepared:
    lab: np.ndarray
    wall: np.ndarray


@dataclass
class Params:
    window: int = 520
    l_weight: float = 0.45
    jump: float = 1.35
    max_area_frac: float = 0.45
    min_area: int = 30
    close: int = 5
    wall_margin: float = 9.0


def prepare(bgr: np.ndarray) -> Prepared:
    smooth = cv2.bilateralFilter(bgr, 7, 35, 5)
    lab = cv2.cvtColor(smooth, cv2.COLOR_BGR2LAB).astype(np.float32)
    wall = np.median(lab.reshape(-1, 3)[::17], axis=0)
    return Prepared(lab, wall)


def _grow(dist: np.ndarray, seed: tuple[int, int], tol: float) -> np.ndarray:
    binary = (dist < tol).astype(np.uint8)
    if not binary[seed[1], seed[0]]:
        return np.zeros_like(binary)
    mask = np.zeros((binary.shape[0] + 2, binary.shape[1] + 2), np.uint8)
    cv2.floodFill(binary, mask, seed, 2, flags=4 | cv2.FLOODFILL_MASK_ONLY | (1 << 8))
    return mask[1:-1, 1:-1]


def segment(prep: Prepared, x: int, y: int, p: Params = Params()) -> np.ndarray:
    """Masque booléen, de la taille de l'image, de la prise touchée en (x, y)."""
    h, w = prep.lab.shape[:2]
    half = p.window // 2
    x0, y0 = max(0, x - half), max(0, y - half)
    x1, y1 = min(w, x + half), min(h, y + half)
    roi = prep.lab[y0:y1, x0:x1]
    sx, sy = x - x0, y - y0

    patch = roi[max(0, sy - 2):sy + 3, max(0, sx - 2):sx + 3].reshape(-1, 3)
    seed = np.median(patch, axis=0)
    diff = roi - seed
    diff[..., 0] *= p.l_weight
    dist = np.sqrt((diff ** 2).sum(axis=2))

    wall_diff = (seed - prep.wall) * np.array([p.l_weight, 1, 1], np.float32)
    wall_gap = float(np.sqrt((wall_diff ** 2).sum()))
    tol_cap = max(TOLERANCES[0], wall_gap - p.wall_margin) if wall_gap > 2 * p.wall_margin else TOLERANCES[-1]

    max_area = p.max_area_frac * roi.shape[0] * roi.shape[1]
    best, prev_area = None, 0
    for tol in TOLERANCES:
        if tol > tol_cap and best is not None:
            break
        m = _grow(dist, (sx, sy), float(tol))
        area = int(m.sum())
        touches = m[0].any() or m[-1].any() or m[:, 0].any() or m[:, -1].any()
        if area > max_area or (touches and area > 0.15 * max_area):
            break
        if best is not None and prev_area >= p.min_area and area > p.jump * prev_area + 150:
            break
        if area > 0:
            best, prev_area = m, area

    out = np.zeros((h, w), bool)
    if best is None:
        return out
    k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (p.close, p.close))
    best = cv2.morphologyEx(best, cv2.MORPH_CLOSE, k)
    contours, _ = cv2.findContours(best, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    filled = np.zeros_like(best)
    cv2.drawContours(filled, contours, -1, 1, -1)
    out[y0:y1, x0:x1] = filled.astype(bool)
    return out


def polygon(mask: np.ndarray, lo: int = 8, hi: int = 24) -> list[list[int]]:
    """Contour extérieur du masque, simplifié en un polygone de lo à hi points."""
    contours, _ = cv2.findContours(mask.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    if not contours:
        return []
    c = max(contours, key=cv2.contourArea)
    eps_lo, eps_hi = 0.0, 0.1 * cv2.arcLength(c, True)
    poly = c
    for _ in range(20):
        eps = (eps_lo + eps_hi) / 2
        poly = cv2.approxPolyDP(c, eps, True)
        if len(poly) > hi:
            eps_lo = eps
        elif len(poly) < lo:
            eps_hi = eps
        else:
            break
    return [[int(px), int(py)] for px, py in poly.reshape(-1, 2)]
