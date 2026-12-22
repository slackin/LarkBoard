#!/usr/bin/env python3
"""Fits GlideDecoder.Weights to real swipes. Needs numpy.

GlideAccuracyTest with GLIDE_DUMP=file writes every candidate word's clues for each swipe, marking
the right one. This finds the (non-negative) weights that make the right word likeliest: a
conditional logit, P(word) ~ exp(-w.clues). Refit two or three times, since the candidates written
depend on the weights in use. Usage: tools/fit_glide.py dump.txt
"""
import sys
import numpy as np

NAMES = ["position", "shape", "letters", "turns", "start x", "end x", "length", "scribbles", "rarity",
         "position long", "shape long", "start y", "end y"]
OFFENSIVE = 3.0
rows = np.loadtxt(sys.argv[1], dtype=np.float32)
swipe, right, offensive, F = rows[:, 0].astype(int), rows[:, 1] == 1, rows[:, 2], rows[:, 3:].astype(np.float64)
_, group = np.unique(swipe, return_inverse=True)
n = group.max() + 1
w = np.ones(F.shape[1]); m = np.zeros_like(w); v = np.zeros_like(w)
for step in range(1, 3001):
    s = -(F @ w) - OFFENSIVE * offensive
    top = np.full(n, -np.inf); np.maximum.at(top, group, s)
    e = np.exp(s - top[group]); total = np.bincount(group, e, n); p = e / total[group]
    # A few recordings don't match their word at all; don't let them bend the fit (capped loss).
    pr = np.bincount(group, p * right, n); trust = pr / (pr + 0.01)
    g = (F * ((right - p) * trust[group])[:, None]).sum(0) / n + 1e-4 * w
    m = 0.9 * m + 0.1 * g; v = 0.999 * v + 0.001 * g * g
    w = np.maximum(w - 0.02 * (m / (1 - 0.9**step)) / (np.sqrt(v / (1 - 0.999**step)) + 1e-9), 0)
best = np.zeros(n); np.maximum.at(best, group, np.where(right, s, -np.inf) - top[group])
s = -(F @ w) - OFFENSIVE * offensive
top = np.full(n, -np.inf); np.maximum.at(top, group, s)
print(f"{n} swipes, right word first: {100 * np.mean(np.bincount(group, right & (s >= top[group]), n) > 0):.1f}%")
print("  ".join(f"{a} {b:.3f}" for a, b in zip(NAMES, w)))
print("floatArrayOf(" + ", ".join(f"{x:.3f}f" for x in w) + ")")
