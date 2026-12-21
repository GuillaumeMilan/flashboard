"""Segmenteur par clic fondé sur MobileSAM (ONNX, CPU).

L'encodeur tourne une fois par photo ; le décodeur tourne à chaque clic.
Variables d'environnement : SAM_DIR (dossier du modèle), SAM_SUFFIX
(par exemple "_quantized"), SAM_THREADS, SAM_PICK ("score", un indice 0-2, ou "fin<d>" :
masque fin sauf si le masque moyen a un score supérieur de plus de d).
"""
import os
import time
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort

ROOT = Path(__file__).resolve().parent.parent
MEAN = np.array([0.485, 0.456, 0.406], np.float32)
STD = np.array([0.229, 0.224, 0.225], np.float32)
SIDE = 1024


def load(bgr):
    d = Path(os.environ.get("SAM_DIR", ROOT / "models/mobilesam-onnx")) / "onnx"
    suffix = os.environ.get("SAM_SUFFIX", "")
    pick = os.environ.get("SAM_PICK", "fin0.06")
    opts = ort.SessionOptions()
    if os.environ.get("SAM_THREADS"):
        opts.intra_op_num_threads = int(os.environ["SAM_THREADS"])
    cpu = ["CPUExecutionProvider"]
    enc = ort.InferenceSession(str(d / f"vision_encoder{suffix}.onnx"), opts, providers=cpu)
    dec = ort.InferenceSession(str(d / f"prompt_encoder_mask_decoder{suffix}.onnx"), opts, providers=cpu)

    h, w = bgr.shape[:2]
    scale = SIDE / max(h, w)
    nh, nw = round(h * scale), round(w * scale)
    rgb = cv2.cvtColor(cv2.resize(bgr, (nw, nh), interpolation=cv2.INTER_LINEAR), cv2.COLOR_BGR2RGB)
    x = (rgb.astype(np.float32) / 255 - MEAN) / STD
    padded = np.zeros((SIDE, SIDE, 3), np.float32)
    padded[:nh, :nw] = x

    t = time.perf_counter()
    emb, pos = enc.run(None, {"pixel_values": padded.transpose(2, 0, 1)[None]})
    t_prep = time.perf_counter() - t

    def segment(px, py, extra=()):
        pts = [(px, py, 1), *extra]
        points = np.array([[[[qx * scale, qy * scale] for qx, qy, _ in pts]]], np.float32)
        labels = np.array([[[lab for _, _, lab in pts]]], np.int64)
        scores, masks = dec.run(None, {
            "image_embeddings": emb, "image_positional_embeddings": pos,
            "input_points": points, "input_labels": labels,
        })
        sc = scores[0, 0]
        if pick == "score":
            i = int(sc.argmax())
        elif pick.startswith("fin"):
            i = 1 if sc[1] - sc[0] > float(pick[3:]) else 0
        else:
            i = int(pick)
        low = masks[0, 0, i]
        up = cv2.resize(low, (SIDE, SIDE), interpolation=cv2.INTER_LINEAR)[:nh, :nw]
        return cv2.resize(up, (w, h), interpolation=cv2.INTER_LINEAR) > 0

    return segment, t_prep
