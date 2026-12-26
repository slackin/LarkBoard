#!/usr/bin/env python3
"""Builds app/src/main/assets/words_pt.txt or words_es.txt, the Portuguese or Spanish word list, in the format of words_en.txt.

Sources, given as arguments:
  1. pt_BR_wordlist.combined.gz or es_wordlist.combined.gz from Android's open-source keyboard (AOSP LatinIME, dictionaries/), Apache License 2.0,
     Copyright The Android Open Source Project
  2. Portuguese or Spanish sentences from Tatoeba (CC BY 2.0 FR), unpacked:
     https://downloads.tatoeba.org/exports/per_language/por/por_sentences.tsv.bz2 (spa/spa_sentences.tsv.bz2)
The first says which words there are, but its frequencies are those of articles ("você" is rare, "é" nearly absent), so a
word counts as common as either source says. tools/words_extra_XX.txt adds texting words, as words_extra.txt does;
a line starting with "!" lists words to treat as offensive.

Usage: tools/make_wordlist_other.py pt|es wordlist.combined.gz sentences.tsv
"""
import gzip, math, os, re, sys
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
CODE = sys.argv.pop(1)
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", f"words_{CODE}.txt")
MIN_FREQ, MIN_ABBREVIATION = 60, 100
STEP = 0.1398

best = {}
for line in gzip.open(sys.argv[1], "rt", encoding="utf-8"):
    m = re.match(r" word=([^,]*),f=(\d+),flags=([^,]*)", line)
    if not m or not re.fullmatch(r"[A-Za-zÀ-ÖØ-öø-ÿ]+", m[1]): continue
    freq = int(m[2])
    if "abbreviation" in m[3] and freq < MIN_ABBREVIATION: continue
    best[m[1]] = [freq, "!" if "possibly_offensive=true" in line else ""]

small, total = Counter(), 0
for line in open(sys.argv[2], encoding="utf-8"):
    for w in re.findall(r"[^\W\d_]+", line.rstrip("\n").split("\t")[2]):
        total += 1
        if w.islower(): small[w] += 1
top = best["de"][0] - math.log(small["de"] / total) / STEP
for w, n in small.items():
    if n >= 5 and w in best: best[w][0] = max(best[w][0], min(255, round(top + math.log(n / total) / STEP)))
for line in open(os.path.join(HERE, f"words_extra_{CODE}.txt"), encoding="utf-8"):
    if line.startswith("!"):
        for w in line[1:].split():
            if w in best: best[w][1] = "!"
    elif line.strip() and not line.startswith("#"):
        freq, *extra = line.split()
        for w in extra: best[w] = [max(int(freq), best.get(w, [0])[0]), best.get(w, [0, ""])[1]]
words = sorted((-n, w, flag) for w, (n, flag) in best.items() if n >= MIN_FREQ)
with open(OUT, "w", encoding="utf-8") as f:
    f.writelines(f"{w}\t{-n}{flag}\n" for n, w, flag in words)
print(len(words), "words,", os.path.getsize(OUT) // 1024, "KB")
