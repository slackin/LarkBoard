#!/usr/bin/env python3
"""Builds app/src/main/assets/next_en.bin: which words tend to follow which (see NextWords.kt).

Sources, given as arguments:
  1. English sentences from Tatoeba (CC BY 2.0 FR): https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2
     (unpacked)
  2. Dialogs from Google's Taskmaster-1 (CC BY 4.0): TM-1-2019/self-dialogs.json and woz-dialogs.json,
     https://github.com/google-research-datasets/Taskmaster
plus tools/phrases_extra.txt, our own list of texting phrases. Only counts of word pairs and triples are kept.
Words come from words_en.txt, so run make_wordlist.py first.

File, big-endian: "LNW1"; u16 words, then each as u8 length + UTF-8 (word n is id n, from 1; 0 is anything else,
word 1 the start of a sentence); u32 contexts, sorted by (word before last, last word), each:
u16 word before last (0: only the last word counts), u16 last word, u8 cost of a word not listed, u16 n,
n times u16 word, commonest first, then n times u8 cost. Costs are -ln(probability) x 10.

Usage: tools/make_nextwords.py eng_sentences.tsv self-dialogs.json woz-dialogs.json
       tools/make_nextwords.py --pt por_sentences.tsv    (next_pt.bin, from words_pt.txt and phrases_extra_pt.txt; --es, --fr and --sv likewise)
"""
import json, math, os, re, struct, sys
from collections import Counter, defaultdict

CODE = sys.argv.pop(1)[2:] if sys.argv[1:2] in (["--pt"], ["--es"], ["--fr"], ["--sv"]) else "en"
PHRASES = "phrases_extra.txt" if CODE == "en" else f"phrases_extra_{CODE}.txt"
HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")
PHRASE_WEIGHT = 60
MIN_PAIR, MIN_TRIPLE, MIN_PAIR_CONTEXT, MIN_TRIPLE_CONTEXT = 3, 4, 5, 25
MAX_NEXT, MAX_NEXT_TRIPLE = 400, 24
DISCOUNT = 0.75
START = "\\"
ASK = "¿"  # opens a question: what follows it is counted apart from what starts other sentences
KEEP_CAPITALS = set("i i'm i'll i've i'd monday tuesday wednesday thursday friday saturday sunday january february march april may june july "
                    "august september october november december christmas thanksgiving easter halloween god english internet tv ok mom dad".split())
if CODE == "pt": KEEP_CAPITALS = set("deus natal páscoa carnaval brasil português internet tv ok whatsapp".split())
if CODE == "es": KEEP_CAPITALS = set("dios navidad pascua español méxico internet tv ok whatsapp".split())
if CODE == "fr": KEEP_CAPITALS = set("dieu noël pâques québec montréal canada internet tv ok whatsapp".split())
if CODE == "sv": KEEP_CAPITALS = set("gud sverige stockholm internet tv ok whatsapp".split())
# French: "l'école" counts as "école", unless it's in the word list whole, as "c'est" is (NextWords.context does the same).
ELISION = re.compile(r"^(?:[cdjlmnst]|qu|jusqu|lorsqu|puisqu|quoiqu)'(?=\w)") if CODE == "fr" else None
# Spain's "you all", and a verb that is harmless there and vulgar in Latin America.
SKIP = re.compile(r"\b(?:vosotr[oa]s|vuestr[oa]s?|os|\w+(?:áis|éis)|sois|vais|cog(?:er|e|es|en|í|ió|ido|iendo|emos))\b", re.I) if CODE == "es" else None

display, freq = {}, {}
for line in open(os.path.join(ASSETS, f"words_{CODE}.txt"), encoding="utf-8"):
    w, f = line.rstrip("\n").split("\t")
    if not f.endswith("!") and (CODE != "en" or w.isascii()) and w.lower() not in display:
        display[w.lower()] = w; freq[w.lower()] = int(f)

display[ASK], freq[ASK] = ASK, 255

L = "A-Za-zÀ-ÖØ-öø-ÿœŒ"
TOKEN = re.compile(rf"[{L}]+(?:[{chr(39)}{'-' if ELISION else ''}][{L}]+)*|[.!?]+|[¿¡]+|[^\s{L}.!?¿¡]+")

def plain(w):
    """French: a word the list doesn't have whole counts as what's after its apostrophe, or else as its last part."""
    if ELISION and w not in display:
        w = ELISION.sub("", w)
        if w not in display: w = w.split("-")[-1]
    return w

def tokens(text):
    """Lowercase words; START after a sentence's end; None for names, numbers and other unknowns."""
    out, first = [START], True
    for t in TOKEN.findall(text.replace("’", "'")):
        if t[0] in ".!?":
            out.append(START); first = True
        elif t[0] in "¿¡":  # opens a sentence, even after a comma
            if t[-1] == ASK: out.append(ASK)
            elif out[-1] != START: out.append(START)
            first = True
        elif t[0].isalpha():
            low = t.lower()
            low = plain(low)
            # Names mid-sentence would only teach the sentences' favorite characters.
            known = low in display and (first or t[0].islower() or low in KEEP_CAPITALS)
            out.append(low if known else None); first = False
        elif t not in ('"', "“", "”", ",", "-", "–", "—", ";", ":"):
            out.append(None); first = False
    while out and out[-1] in (START, ASK): out.pop()
    return out

lines, seen, capital, small = [], set(), Counter(), Counter()
def add(text):
    if SKIP and SKIP.search(text): return
    for m in re.finditer(rf"(?<=[a-zà-öø-ÿ,] )[{L}]+", text):
        (capital if m[0][0].isupper() else small)[m[0].lower()] += 1
    lines.append(tokens(text))
for line in open(sys.argv[1], encoding="utf-8"):
    add(line.rstrip("\n").split("\t")[2])
for path in sys.argv[2:]:
    for dialog in json.load(open(path)):
        for turn in dialog["utterances"]: add(turn["text"])
names = {w for w, n in capital.items() if n > 2 * small[w] and w not in KEEP_CAPITALS}
print(len(lines), "lines;", len(names), "names left out")

pairs = Counter(); kept = []
for ts in lines:
    ts = tuple(None if t in names else t for t in ts)
    if ts in seen: continue # the same sentence about someone else
    seen.add(ts); kept.append(ts)
    pairs.update((a, b) for a, b in zip(ts, ts[1:]) if a and b and b not in (START, ASK))
phrases = [tuple(l.split()) for l in open(os.path.join(HERE, PHRASES), encoding="utf-8") if l.strip() and not l.startswith("#")]
phrases = [tuple(map(plain, p)) for p in phrases]
unknown = {w for p in phrases for w in p if w not in display}
if unknown: sys.exit(f"{PHRASES} has words that words_{CODE}.txt doesn't: {' '.join(sorted(unknown))}")
for p in phrases:
    for a, b in zip(p, p[1:]): pairs[a, b] += PHRASE_WEIGHT
context = Counter()
for (a, b), n in pairs.items(): context[a] += n
frequent = {p for p, n in pairs.items() if n >= MIN_TRIPLE_CONTEXT}
triples = Counter()
for ts in kept:
    triples.update(t for t in zip(ts, ts[1:], ts[2:]) if t[2] and t[2] not in (START, ASK) and t[:2] in frequent)
for p in phrases:
    for t in zip(p, p[1:], p[2:]): triples[t] += PHRASE_WEIGHT

total = sum(math.exp(f * 0.1398) for w, f in freq.items() if w != ASK)
uni = {w: math.exp(f * 0.1398) / total for w, f in freq.items()}
def cost(p): return max(0, min(255, round(-math.log(p) * 10)))

contexts = {}
after = defaultdict(list)
for (a, b), n in pairs.items(): after[a].append((n, b))
probability = {}
for a, nexts in after.items():
    N = context[a]
    if N < MIN_PAIR_CONTEXT: continue
    left = DISCOUNT * len(nexts) / N
    best = sorted((x for x in nexts if x[0] >= MIN_PAIR), reverse=True)[:MAX_NEXT]
    listed = [((n - DISCOUNT) / N + left * uni[b], b) for n, b in best]
    if not listed: continue
    left = max(1 - sum(p for p, _ in listed), left * 0.5)
    contexts["", a] = (left, listed)
    probability[a] = (left, {b: p for p, b in listed})
after3 = defaultdict(list)
for (a, b, c), n in triples.items(): after3[a, b].append((n, c))
for (a, b), nexts in after3.items():
    N = sum(n for n, _ in nexts)
    if N < MIN_TRIPLE_CONTEXT or b not in probability: continue
    low_left, low = probability[b]
    left = DISCOUNT * len(nexts) / N
    best = sorted((x for x in nexts if x[0] >= MIN_TRIPLE), reverse=True)[:MAX_NEXT_TRIPLE]
    listed = [((n - DISCOUNT) / N + left * low.get(c, low_left * uni[c]), c) for n, c in best]
    if not listed: continue
    contexts[a, b] = (max(1 - sum(p for p, _ in listed), left * 0.5), listed)

used = {w for k in contexts for w in k if w and w != START} | {b for _, l in contexts.values() for _, b in l}
order = [START] + sorted(used, key=lambda w: (-freq[w], w))
assert len(order) < 65535
ids = {w: i + 1 for i, w in enumerate(order)}; ids[""] = 0
out = bytearray(b"LNW1" + struct.pack(">H", len(order)))
for w in order:
    b = display.get(w, w).encode(); out += struct.pack("B", len(b)) + b
out += struct.pack(">I", len(contexts))
entries = 0
for key in sorted(contexts, key=lambda k: (ids[k[0]], ids[k[1]])):
    left, listed = contexts[key]
    listed.sort(key=lambda x: (-x[0], ids[x[1]]))
    out += struct.pack(">HHBH", ids[key[0]], ids[key[1]], cost(left), len(listed))
    out += b"".join(struct.pack(">H", ids[w]) for _, w in listed) + bytes(cost(p) for p, _ in listed)
    entries += len(listed)
path = os.path.join(ASSETS, f"next_{CODE}.bin")
open(path, "wb").write(out)
print(len(order), "words,", len(contexts), "contexts,", entries, "entries,", len(out) // 1024, "KB")
if CODE == "es":
    for c in [("", START), ("", ASK), ("", "yo"), ("muchas", "gracias"), ("buenos", "días"), ("a", "las"), ("te", "quiero"), ("", "muchas"), ("nos", "vemos")]:
        print(c, [w for _, w in contexts.get(c, (0, []))[1][:8]])
elif CODE == "pt":
    for c in [("", START), ("", "eu"), ("tudo", "bem"), (START, "eu"), ("a", "gente"), ("bom", "dia"), ("você", "pode")]:
        print(c, [w for _, w in contexts.get(c, (0, []))[1][:8]])
else:
  for c in [("", START), ("", "the"), ("on", "my"), (START, "i"), ("want", "to"), ("see", "you"), ("i'm", "on"), ("going", "to"), ("the", "store"), ("me", "know")]:
    print(c, [w for _, w in contexts.get(c, (0, []))[1][:8]])
