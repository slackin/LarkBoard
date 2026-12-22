#!/usr/bin/env python3
"""Builds app/src/main/assets/words_en.txt, the word list swipe typing chooses from.

Source: Android's open-source keyboard (AOSP LatinIME), dictionaries/en_US_wordlist.combined.gz,
Apache License 2.0, Copyright The Android Open Source Project:
https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/dictionaries/

Output: one word a line, "word<TAB>frequency", most frequent first; the frequency is the source's
0-255 log scale (each step is a factor of 1.15). A trailing "!" marks words the source flags as
possibly offensive: they are offered, but not put first when something else fits.

Usage: tools/make_wordlist.py [en_US_wordlist.combined.gz]   (downloads it when no file is given)
"""
import base64, gzip, os, re, sys, urllib.request

URL = ("https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/"
       "dictionaries/en_US_wordlist.combined.gz?format=TEXT")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "words_en.txt")
EXTRA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "words_extra.txt")
MIN_FREQ = 50              # rarer words mostly get in the way of common ones
MIN_POSSESSIVE = 95        # "Alice's": only common ones; contractions are far above this
MIN_ABBREVIATION = 100

raw = open(sys.argv[1], "rb").read() if len(sys.argv) > 1 else base64.b64decode(urllib.request.urlopen(URL, timeout=120).read())
words = []
for line in gzip.decompress(raw).decode("utf-8").splitlines():
    m = re.match(r" word=([^,]*),f=(\d+),flags=([^,]*)(?:,originalFreq=(\d+))?", line)
    if not m or not re.fullmatch(r"[A-Za-zÀ-ÖØ-öø-ÿ']+", m[1]):
        continue
    word, freq = m[1], int(m[2])
    # The source hides some real words ("York", "Tim", "app") from its autocorrect by lowering them.
    freq = max(freq, int(m[4] or 0) - 20) if m[1].isascii() and "nonword" not in m[3] else freq
    if freq < MIN_FREQ or (word.lower().endswith("'s") and freq < MIN_POSSESSIVE) or ("abbreviation" in m[3] and freq < MIN_ABBREVIATION):
        continue
    words.append((-freq, word, "!" if "possibly_offensive=true" in line else ""))
best = {w: (n, flag) for n, w, flag in words}
for line in open(EXTRA, encoding="utf-8"):
    if line.strip() and not line.startswith("#"):
        freq, *extra = line.split()
        for w in extra:
            best[w] = (min(-int(freq), best.get(w, (0, ""))[0]), best.get(w, (0, ""))[1])
words = sorted((n, w, flag) for w, (n, flag) in best.items())
with open(OUT, "w", encoding="utf-8") as f:
    f.writelines(f"{w}\t{-n}{flag}\n" for n, w, flag in words)
print(len(words), "words,", os.path.getsize(OUT) // 1024, "KB")
