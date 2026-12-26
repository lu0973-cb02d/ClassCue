"""Trains the model that recognizes the start of a roll call from its wording (RollCallModel.java).

    python tools/roll-call-model/train.py            # train, report, write the model; about a minute
    python tools/roll-call-model/train.py --check    # only report

Needs Python 3.10+ and numpy. The result is the same on every run.

The sentences are app/src/test/resources/cue-corpus/*.tsv: a label, a tab and the sentence. "rollcall" is
what the model looks for, everything else is not. lessons.tsv has whole lessons without any roll call. The two
files in HELD_OUT are never read here: BlindCorpusTest measures the finished model with them, so do not
use them to decide anything.

The model is a logistic regression over parts of a sentence: runs of one to three characters, and two characters
with one or two others between them. The threshold is chosen on sentences whose authors the model has not
seen, because those of its own authors look too easy. It has to be strict: a lesson has about a thousand
sentences, so one false alarm in a thousand is one in every lesson.
"""
import argparse
import math
import re
import sys
import unicodedata
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
CORPUS = ROOT / "app/src/test/resources/cue-corpus"
MODEL = ROOT / "app/src/main/resources/com/classcue/kexing/engine/roll-call-model.tsv"
"""A few sentences with the scores computed here, for RollCallModelTest: Java must get the same."""
SCORES = ROOT / "app/src/test/resources/roll-call-model-scores.tsv"
HOMOPHONES = Path(__file__).with_name("homophones.tsv")
HELD_OUT = {"blind-f.tsv", "blind-lessons.tsv"}
"""Short phrases collected for the rules, like 标签到 and 审核名单. They teach, but say nothing about real speech."""
PHRASES = "training/phrases"
LESSONS = "lessons/"
"""Accepted share of false alarms: in whole lessons, and in sentences written to be mistaken for a roll call."""
FALSE_ALARMS, FALSE_ALARMS_LOOK_ALIKES = 0.0003, 0.003
"""A few characters prove little, so a short sentence needs a higher score."""
SHORT_EXTRA = 1.5
"""The weights are the average of this many trainings in different order, which evens out chance."""
TRAININGS = 3
"""The authors are divided into this many groups, each scored by a model trained on the others."""
GROUPS = 7
# The same as in RollCallModel.java.
LONGEST_RUN, WIDEST_PAIR, PIECE, STEP, SHORT = 3, 3, 30, 10, 8


def normalize(text):
    """Like CueClassifier.normalize."""
    return re.sub(r"[\s，。！、；：,.!;:]", "", unicodedata.normalize("NFKC", text).lower())


def load():
    """[(author, is_roll_call, text)]; a comment line "# author ..." starts the sentences of another author."""
    rows, seen = [], set()
    for file in sorted(CORPUS.glob("*.tsv")):
        if file.name in HELD_OUT:
            continue
        author = file.stem
        for line in file.read_text(encoding="utf-8").splitlines():
            if line.startswith("# author "):
                author = f"{file.stem}/{line.split()[2]}"
            if not line.strip() or line.startswith("#"):
                continue
            label, text = line.split("\t")[:2]
            text = normalize(text)
            if text not in seen:
                seen.add(text)
                rows.append((author, label == "rollcall", text))
    return rows


def parts(piece):
    runs = {piece[i:i + n] for n in range(1, LONGEST_RUN + 1) for i in range(len(piece) - n + 1)}
    pairs = {f"{piece[i]}…{piece[i + n]}" for n in range(2, WIDEST_PAIR + 1) for i in range(len(piece) - n)}
    return sorted(runs | pairs)


def pieces(text):
    marked = f"^{text}$"
    yield marked[:PIECE]
    start = STEP
    while start + PIECE - STEP < len(marked):
        yield marked[start:start + PIECE]
        start += STEP


def misheard(rows, seed, share=0.25):
    """The same sentences with a quarter of the characters replaced by others that sound the same, as a small
    speech model does; it teaches the weights to rely on more than one character."""
    sounds = [line.split("\t")[1] for line in HOMOPHONES.read_text(encoding="utf-8").splitlines() if not line.startswith("#")]
    same = {character: group for group in sounds for character in group}
    random = np.random.default_rng(seed)

    def swap(character):
        group = same.get(character)
        return group[random.integers(len(group))] if group and random.random() < share else character

    return [(author, label, "".join(map(swap, text))) for author, label, text in rows]


def fit(rows, epochs=14, rate=0.5, decay=2e-6, positive_weight=2.0, least=6, seed=1):
    """Logistic regression, one sentence at a time with Adagrad; the weights of the last epochs are averaged."""
    rows = rows + misheard(rows, seed)
    labels = np.array([is_roll_call for _, is_roll_call, _ in rows], float)
    found = [parts(f"^{text}$") for _, _, text in rows]
    count = {}
    for sentence in found:
        for part in sentence:
            count[part] = count.get(part, 0) + 1
    # A part that hardly ever occurs says more about its sentence than about roll calls.
    index = {part: i for i, part in enumerate(sorted(part for part, n in count.items() if n >= least))}
    known = [np.array([index[part] for part in sentence if part in index], np.int64) for sentence in found]
    scale = [1 / math.sqrt(len(sentence) + 1) for sentence in found]
    weights, seen = np.zeros(len(index)), np.full(len(index), 1e-3)
    bias, bias_seen = 0.0, 1e-3
    mean, mean_bias, averaged = np.zeros(len(index)), 0.0, 0
    shuffle = np.random.default_rng(seed)
    for epoch in range(epochs):
        for i in shuffle.permutation(len(rows)):
            at, a = known[i], scale[i]
            p = 1 / (1 + math.exp(-max(-30, min(30, weights[at].sum() * a + bias))))
            error = (p - labels[i]) * (positive_weight if labels[i] else 1.0)
            step = error * a + decay * weights[at]
            seen[at] += step * step
            weights[at] -= rate * step / np.sqrt(seen[at])
            bias_seen += error * error
            bias -= rate * error / math.sqrt(bias_seen)
        if epoch >= epochs // 2:
            mean, mean_bias, averaged = mean + weights, mean_bias + bias, averaged + 1
    return dict(zip(index, mean / averaged)), mean_bias / averaged


def train(rows):
    models = [fit(rows, seed=seed) for seed in range(1, TRAININGS + 1)]
    weights = {}
    for found, _ in models:
        for part, weight in found.items():
            weights[part] = weights.get(part, 0.0) + weight / TRAININGS
    return shorten((weights, sum(bias for _, bias in models) / TRAININGS))


def score(model, text):
    weights, bias = model
    best = -math.inf
    for piece in pieces(text):
        found = parts(piece)
        best = max(best, sum(weights.get(part, 0.0) for part in found) / math.sqrt(len(found) + 1) + bias)
    return best


def shorten(model):
    """Without the small weights the model is a fifth of the size and recognizes as much."""
    weights, bias = model
    return {part: round(w, 1) for part, w in weights.items() if abs(w) >= 2}, round(bias, 3)


def unseen_scores(authors, rows):
    """Scores of the sentences of [authors] from a model that has not seen them, less for short ones."""
    model = train([row for row in rows if row[0] not in authors])
    return [(row, score(model, row[2]) - (SHORT_EXTRA if len(row[2]) <= SHORT else 0)) for row in rows if row[0] in authors]


def highest_but(values, share):
    return sorted(values)[math.ceil(len(values) * (1 - share)) - 1]


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    options = argparse.ArgumentParser()
    options.add_argument("--check", action="store_true", help="only report, do not write the model")
    options.add_argument("--jobs", type=int, default=6)
    options = options.parse_args()
    rows = load()
    authors = sorted({author for author, _, _ in rows} - {PHRASES})
    with ProcessPoolExecutor(options.jobs) as pool:
        groups = pool.map(unseen_scores, [authors[i::GROUPS] for i in range(GROUPS)], [rows] * GROUPS)
        scored = [item for group in groups for item in group]
    lessons = [value for (author, _, _), value in scored if author.startswith(LESSONS)]
    look_alikes = [value for (author, is_roll_call, _), value in scored if not is_roll_call and not author.startswith(LESSONS)]
    threshold = round(max(highest_but(lessons, FALSE_ALARMS), highest_but(look_alikes, FALSE_ALARMS_LOOK_ALIKES)) + 0.005, 2)
    print(f"{len(rows)} 句，{len(authors)} 组作者；门槛 {threshold}，{SHORT} 字以内 {threshold + SHORT_EXTRA:.2f}")
    print("每组作者都用没见过他们的模型来测：")
    for author in authors:
        calls = [value for (who, is_roll_call, _), value in scored if who == author and is_roll_call]
        others = [value for (who, is_roll_call, _), value in scored if who == author and not is_roll_call]
        print(f"  {author:<14} 认出 {sum(v >= threshold for v in calls):3d}/{len(calls):<3d}  误报 {sum(v >= threshold for v in others)}/{len(others)}")
    calls = [value for (_, is_roll_call, _), value in scored if is_roll_call]
    print(f"  合计 认出 {sum(v >= threshold for v in calls) / len(calls):.1%}，"
          f"整节课误报 {sum(v >= threshold for v in lessons)}/{len(lessons)}，易混句误报 {sum(v >= threshold for v in look_alikes)}/{len(look_alikes)}")
    for (author, is_roll_call, text), value in sorted(scored, key=lambda item: -item[1]):
        if not is_roll_call and value >= threshold:
            print(f"    误报 {value:.2f} {author} {text}")
    if options.check:
        return
    weights, bias = train(rows)
    lines = ["# How much each part of a sentence sounds like the start of a roll call; read by RollCallModel.",
             "# Written by tools/roll-call-model/train.py. Do not edit: change the sentences and train again.",
             f"bias\t{bias}", f"threshold\t{threshold}", f"threshold-short\t{threshold + SHORT_EXTRA:.2f}"]
    lines += [f"{part}\t{weight}" for part, weight in sorted(weights.items(), key=lambda item: (-item[1], item[0]))]
    MODEL.parent.mkdir(parents=True, exist_ok=True)
    MODEL.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"已写入 {MODEL.relative_to(ROOT)}：{len(weights)} 个字词，{MODEL.stat().st_size // 1024} KB")
    samples = [text for _, _, text in rows[::len(rows) // 40]]
    samples += ["", "点", "".join(samples[:3]), "".join(samples[3:9])]
    SCORES.write_text("".join(f"{score((weights, bias), text):.4f}\t{text}\n" for text in samples), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
