#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AI Pitch 学習データ生成: VOICEVOX 歌唱教師（波音リツ sing スタイル）の
ピッチカーブ (FrameAudioQuery.f0) を教師データとして取得する。

権利関係（2026-12-24 確認）:
  - 波音リツ利用規約 (https://www.canon-voice.com/terms):
    商用可・加工/再配布可・機械学習の禁止条項なし。
    ただし VOICEVOX 使用時は「VOICEVOX」クレジットが必要。
  - VOICEVOX 公式 Q&A: 音声の中間表現 (FrameAudioQuery) を
    VOICEVOX 以外の音声合成に利用する場合はクレジット記載が必要。
  そのため SynDroid の README / アプリ内クレジットに
  「VOICEVOX:波音リツ」を明記する。生成した f0 データ自体は
  リポジトリに含めず、学習済み重みのみを同梱する。

使い方（VOICEVOX エンジン起動中のマシンで）:
  python3 gen_aipitch_data.py --out /tmp/aipitch_data.jsonl.gz --phrases 4000
"""
import argparse
import concurrent.futures
import gzip
import json
import random
import urllib.request

KANA = list("あいうえおかきくけこさしすせそたちつてとなにぬねの"
            "はひふへほまみむめもやゆよらりるれろわをん")
SCALES = [
    [0, 2, 4, 5, 7, 9, 11],        # major
    [0, 2, 3, 5, 7, 8, 10],        # natural minor
    [0, 2, 4, 7, 9],               # major pentatonic
    [0, 3, 5, 7, 10],              # minor pentatonic
    [0, 2, 3, 5, 7, 9, 10],        # dorian
]
FRAME_RATE = 93.75  # VOICEVOX frame rate (24000/256)


def make_phrase(rng):
    bpm = rng.choice([72, 84, 96, 108, 120, 132, 144, 160, 176])
    scale = rng.choice(SCALES)
    base = rng.randint(55, 65)
    pos = rng.randint(0, len(scale) - 1)
    n_notes = rng.randint(8, 24)
    notes = []
    for i in range(n_notes):
        step = rng.choice([-4, -3, -2, -2, -1, -1, -1, 0, 0,
                           1, 1, 1, 2, 2, 3, 4, 7, -7])
        pos = max(0, min(len(scale) * 2 - 1, pos + step))
        midi = base + scale[pos % len(scale)] + 12 * (pos // len(scale))
        midi = max(53, min(76, midi))
        if i == n_notes - 1 and rng.random() < 0.7:
            beats = rng.choice([2, 3, 4])
        else:
            beats = rng.choice([0.25, 0.5, 0.5, 0.5, 0.75, 1, 1, 1,
                                1.5, 2, 2, 3])
        gap = 0.0
        if i > 0 and rng.random() < 0.18:
            gap = rng.choice([0.25, 0.5, 0.5, 1, 1.5, 2])
        notes.append({"midi": midi, "beats": beats,
                      "lyric": rng.choice(KANA), "gap": gap})
    return bpm, notes


def fetch(args):
    idx, seed, endpoint, speaker = args
    rng = random.Random(seed)
    bpm, notes = make_phrase(rng)
    score_notes = [{"key": None, "frame_length": 20, "lyric": ""}]
    for n in notes:
        if n["gap"] > 0:
            score_notes.append({
                "key": None,
                "frame_length": max(4, int(n["gap"] * 60 / bpm * FRAME_RATE)),
                "lyric": ""})
        score_notes.append({
            "key": n["midi"],
            "frame_length": max(6, int(n["beats"] * 60 / bpm * FRAME_RATE)),
            "lyric": n["lyric"]})
    score_notes.append({"key": None, "frame_length": 20, "lyric": ""})
    req = urllib.request.Request(
        "%s/sing_frame_audio_query?speaker=%d" % (endpoint, speaker),
        data=json.dumps({"notes": score_notes}).encode(),
        headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        d = json.load(r)
    return {"bpm": bpm, "notes": notes,
            "frame_lengths": [n["frame_length"] for n in score_notes],
            "f0": [round(x, 2) for x in d["f0"]]}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="/tmp/aipitch_data.jsonl.gz")
    ap.add_argument("--phrases", type=int, default=4000)
    ap.add_argument("--endpoint", default="http://127.0.0.1:50021")
    ap.add_argument("--speaker", type=int, default=6000)  # 波音リツ sing
    ap.add_argument("--seed", type=int, default=20261224)
    ap.add_argument("--workers", type=int, default=6)
    a = ap.parse_args()
    jobs = [(i, a.seed + i, a.endpoint, a.speaker)
            for i in range(a.phrases)]
    done = 0
    with gzip.open(a.out, "wt", encoding="utf-8") as f:
        with concurrent.futures.ThreadPoolExecutor(a.workers) as ex:
            for rec in ex.map(fetch, jobs):
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
                done += 1
                if done % 500 == 0:
                    print(done, flush=True)
    print("wrote", done, "phrases to", a.out)


if __name__ == "__main__":
    main()
