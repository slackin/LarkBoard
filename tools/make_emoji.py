#!/usr/bin/env python3
"""Builds app/src/main/assets/emoji.txt, the emoji the keyboard offers, in Unicode's own order.

Sources, given as arguments (Unicode License v3, https://www.unicode.org/license.txt):
  1. https://unicode.org/Public/emoji/16.0/emoji-test.txt
  2. CLDR's English names and keywords, annotations.json from cldr-json's cldr-annotations-full and
     cldr-annotations-derived-full (https://github.com/unicode-org/cldr-json)

With --pt, --es, --fr or --sv first and then CLDR's files for it (es-419 and es, fr-CA and fr) before the English ones: emoji_pt.txt
and so on, found by those words, without accents, as well as English ones.

Output: "#Group" lines, and one emoji a line: emoji<TAB>words to find it by<TAB>its skin tones, space-separated
(light to dark; empty for emoji without them).
"""
import json, os, re, sys, unicodedata

LANG = sys.argv.pop(1)[2:] if sys.argv[1:2] in (["--pt"], ["--es"], ["--fr"], ["--sv"]) else None
DULL = {"pt": "de da do com e a o", "es": "de del la el con y a en", "fr": "de du des la le les l d un une et a au avec en", "sv": "en ett och med av i pa som"}

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", f"emoji_{LANG}.txt" if LANG else "emoji.txt")
GROUPS = {"Smileys & Emotion": "Smileys", "People & Body": "People", "Animals & Nature": "Nature", "Food & Drink": "Food",
          "Travel & Places": "Travel", "Activities": "Activities", "Objects": "Objects", "Symbols": "Symbols", "Flags": "Flags"}
TONES = [chr(c) for c in range(0x1F3FB, 0x1F400)]
words = {}
for path in sys.argv[2:]:
    data = json.load(open(path, encoding="utf-8"))
    for e, a in next(iter(data.values()))["annotations"].items():
        words.setdefault(e.replace("️", ""), []).extend(a.get("tts", []) + a.get("default", []))

groups, group, seen = {}, None, {}
for line in open(sys.argv[1], encoding="utf-8"):
    if line.startswith("# group: "):
        group = GROUPS.get(line[9:].strip())
        if group: groups[group] = []
        continue
    m = re.match(r"([0-9A-F ]+?)\s*; fully-qualified\s*# \S+ E\S+ (.*)", line)
    if not m or not group: continue
    emoji = "".join(chr(int(c, 16)) for c in m[1].split())
    tones = {c for c in emoji if c in TONES}
    base = "".join(c for c in emoji if c not in TONES).replace("️", "")
    if not tones:
        seen[base] = [emoji, m[2], {}]
        groups[group].append(seen[base])
    elif len(tones) == 1 and base in seen:  # two people of different skin tones: left out, there are dozens
        seen[base][2].setdefault(TONES.index(tones.pop()), emoji)

count = 0
with open(OUT, "w", encoding="utf-8") as f:
    for name, emoji in groups.items():
        f.write(f"#{name}\n")
        for e, title, tones in emoji:
            found = " ".join(([] if LANG else [title]) + words.get(e.replace("️", ""), [])).lower()
            if LANG: found = "".join(c for c in unicodedata.normalize("NFD", found) if not unicodedata.combining(c)).replace("œ", "oe")
            keys = dict.fromkeys(re.findall(r"[a-z0-9]+", found.replace("’", "")))
            for dull in ("with", "of", "and", "the", *DULL.get(LANG, "").split()): keys.pop(dull, None)
            f.write(f"{e}\t{' '.join(keys)}\t{' '.join(tones[i] for i in range(5)) if len(tones) == 5 else ''}\n")
            count += 1
print(count, "emoji,", os.path.getsize(OUT) // 1024, "KB")
