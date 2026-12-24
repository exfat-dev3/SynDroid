#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AiPitch 学習スクリプト（SynDroid v2.4.1）。

教師データ: VOICEVOX 歌唱教師（波音リツ sing スタイル, speaker=6000）が
生成するピッチカーブ (FrameAudioQuery.f0)。tools/gen_aipitch_data.py で
ランダム生成したフレーズ（音階・長さ・休符・歌詞を多様化）に対して取得。
  - 波音リツ利用規約: 商用可・加工/再配布可・機械学習の禁止条項なし。
    VOICEVOX 使用時は「VOICEVOX」クレジットが必要。
  - VOICEVOX 公式 Q&A: 中間表現 (FrameAudioQuery) を VOICEVOX 以外の
    音声合成に利用する場合はクレジット記載が必要。
  -> README / アプリ内クレジットに「VOICEVOX:波音リツ」を明記。
  f0 データ自体はリポジトリに含めず、学習済み重みのみ同梱する。

正直な限界:
  教師は「実歌唱そのもの」ではなく、実歌唱で学習された VOICEVOX
  歌唱教師モデルの出力（蒸留）。表現は控えめで、ビブラートも弱い。
  プリセット（切ない/元気/かわいい/ロボット）と強さは、モデル出力への
  後段スケーリングで実現する（AiPitch.java 側、教師の振り分けではない）。

モデル: 前後2ノートの文脈ウィンドウ特徴32次元 -> MLP 64x64 (tanh)
  -> 出力15（ベンド9点 cents/300 + ビブラート6パラメータ）。
学習: numpy のみ、Adam、固定シード。検証はフレーズ単位で分離。

使い方:
  python3 tools/gen_aipitch_data.py --out /tmp/aipitch_data.jsonl.gz
  python3 tools/train_aipitch.py --data /tmp/aipitch_data.jsonl.gz
"""
import argparse
import gzip
import json
import math
import os

import numpy as np

SEED = 20261224
FRAME_RATE = 93.75
RATIOS = np.array([0.0, 0.08, 0.18, 0.30, 0.45, 0.60, 0.75, 0.88, 1.0])
HIDDEN = 64
EPOCHS = 90
BATCH = 512
LR = 0.003

VOWEL = {}
for i, row in enumerate(["あかさたなはまやらわがざだばぱゃ",
                         "いきしちにひみりぎじぢびぴ",
                         "うくすつぬふむゆるぐずづぶぷゅ",
                         "えけせてねへめれげぜでべぺ",
                         "おこそとのほもよろをごぞどぼぽょ"]):
    for ch in row:
        VOWEL[ch] = i
VOWEL["ん"] = 5


def vowel_of(lyric):
    for ch in reversed(lyric or ""):
        if ch in VOWEL:
            return VOWEL[ch]
    return 6


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def features(notes, i, bpm):
    """AiPitch.java の features() と一致させること。32次元。"""
    n = notes[i]
    note_sec = n["beats"] * 60.0 / bpm
    # フレーズ位置: gap>=1拍で区切る
    start = i
    while start > 0 and notes[start]["gap"] < 1.0:
        start -= 1
    end = i
    while end + 1 < len(notes) and notes[end + 1]["gap"] < 1.0:
        end += 1
    phrase_pos = 0.0 if end == start else (i - start) / (end - start)
    gap_next = notes[i + 1]["gap"] if i + 1 < len(notes) else 4.0
    x = [0.0] * 32
    x[0] = clamp(math.log2(max(n["beats"], 0.05)), -3, 2.6) / 2.0
    x[1] = clamp(note_sec, 0, 3) / 1.5 - 0.5
    x[2] = (n["midi"] - 66) / 14.0
    x[3] = (bpm - 128) / 60.0
    x[4] = phrase_pos
    x[5] = 1.0 if i == start else 0.0
    x[6] = 1.0 if i == end else 0.0
    x[7] = clamp(n["gap"] if i > 0 else 4.0, 0, 2) / 2.0
    x[8] = clamp(gap_next, 0, 2) / 2.0
    x[9 + vowel_of(n["lyric"])] = 1.0
    for k, off in enumerate([-2, -1, 1, 2]):
        j = i + off
        base = 16 + k * 4
        if 0 <= j < len(notes):
            m = notes[j]
            x[base] = 1.0
            x[base + 1] = clamp(m["midi"] - n["midi"], -16, 16) / 12.0
            x[base + 2] = clamp(math.log2(max(m["beats"], 0.05)), -3, 2.6) / 2.0
            gap = notes[max(i, j)]["gap"]
            x[base + 3] = clamp(gap, 0, 2) / 2.0
    return x


def smooth(a, win):
    if win <= 1 or len(a) < 3:
        return a.copy()
    k = np.ones(win) / win
    return np.convolve(np.pad(a, win // 2, mode="edge"), k, mode="valid")[:len(a)]


def extract_targets(rec):
    """1フレーズ -> ノートごとの教師ベクトル15次元リスト。"""
    bpm = rec["bpm"]
    notes = rec["notes"]
    f0 = np.array(rec["f0"], dtype=np.float64)
    # score_notes の並び: 休符20, [gap休符], ノート..., 休符20
    spans = []
    idx = rec["frame_lengths"][0]
    p = 1
    for n in notes:
        if n["gap"] > 0:
            idx += rec["frame_lengths"][p]
            p += 1
        fl = rec["frame_lengths"][p]
        p += 1
        spans.append((idx, idx + fl))
        idx += fl
    out = []
    for n, (s, e) in zip(notes, spans):
        seg = f0[s:e]
        if len(seg) < 4:
            out.append(None)
            continue
        ft = 440.0 * 2 ** ((n["midi"] - 69) / 12.0)
        cents = 1200.0 * np.log2(np.maximum(seg, 20.0) / ft)
        cents = np.clip(cents, -800, 800)
        bend_curve = smooth(cents, 9)
        bend = np.interp(RATIOS * (len(seg) - 1),
                         np.arange(len(seg)), bend_curve)
        bend = np.clip(bend, -500, 500)
        # ビブラート: 残差から推定
        # 遷移（しゃくり/フォール）の傾きを除いた揺れ成分だけを見る
        resid = smooth(cents, 5) - smooth(cents, 31)
        note_sec = n["beats"] * 60.0 / bpm
        lo = int(len(seg) * 0.35)
        hi = max(lo + 1, int(len(seg) * 0.80))
        region = resid[lo:hi]
        depth = float(np.clip(
            (np.percentile(region, 90) - np.percentile(region, 10)) / 2.0,
            0, 60)) if len(region) else 0.0
        on = 1.0 if depth > 6 and note_sec > 0.35 else 0.0
        # 周期: 残差のゼロ交差
        period_ms = 175.0
        if len(region) > 20:
            r = region - np.mean(region)
            crossings = int(np.sum(r[:-1] * r[1:] < 0))
            if crossings >= 4:
                period_ms = clamp(2.0 * (len(region) / FRAME_RATE)
                                  / crossings * 1000.0, 90, 320)
        # 開始位置: 残差RMSが立ち上がる位置
        start_pct = 25.0
        if on:
            win = max(4, len(seg) // 10)
            for t in range(0, max(1, len(seg) - win), max(1, win // 2)):
                rms = np.sqrt(np.mean(resid[t:t + win] ** 2))
                if rms > max(3.0, depth * 0.35):
                    start_pct = clamp(t / len(seg) * 100.0, 0, 80)
                    break
        y = list(bend / 300.0) + [
            on, depth / 80.0,
            math.log(period_ms / 175.0) / 0.45,
            start_pct / 100.0, 0.2, 0.2]
        out.append(y)
    return out


def load_dataset(path):
    X, Y, groups = [], [], []
    n_phrases = 0
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            rec = json.loads(line)
            targets = extract_targets(rec)
            for i, y in enumerate(targets):
                if y is None:
                    continue
                X.append(features(rec["notes"], i, rec["bpm"]))
                Y.append(y)
                groups.append(n_phrases)
            n_phrases += 1
    return (np.array(X, dtype=np.float64), np.array(Y, dtype=np.float64),
            np.array(groups), n_phrases)


def train(X, Y, Xv, Yv, seed=SEED):
    rng = np.random.default_rng(seed)
    din, dout = X.shape[1], Y.shape[1]
    def init(a, b):
        return rng.normal(0, math.sqrt(2.0 / a), size=(a, b))
    W1, b1 = init(din, HIDDEN), np.zeros(HIDDEN)
    W2, b2 = init(HIDDEN, HIDDEN), np.zeros(HIDDEN)
    W3, b3 = init(HIDDEN, dout) * 0.5, np.zeros(dout)
    params = [W1, b1, W2, b2, W3, b3]
    m = [np.zeros_like(p) for p in params]
    v = [np.zeros_like(p) for p in params]
    w_out = np.array([1.0] * 9 + [0.5, 0.5, 0.2, 0.2, 0.05, 0.05])
    t = 0
    for epoch in range(EPOCHS):
        perm = rng.permutation(len(X))
        for s in range(0, len(X), BATCH):
            idx = perm[s:s + BATCH]
            xb, yb = X[idx], Y[idx]
            h1 = np.tanh(xb @ W1 + b1)
            h2 = np.tanh(h1 @ W2 + b2)
            y = h2 @ W3 + b3
            dy = (y - yb) * w_out * (2.0 / len(idx))
            gW3 = h2.T @ dy
            gb3 = dy.sum(0)
            dh2 = (dy @ W3.T) * (1 - h2 ** 2)
            gW2 = h1.T @ dh2
            gb2 = dh2.sum(0)
            dh1 = (dh2 @ W2.T) * (1 - h1 ** 2)
            gW1 = xb.T @ dh1
            gb1 = dh1.sum(0)
            grads = [gW1, gb1, gW2, gb2, gW3, gb3]
            t += 1
            lr = LR * (0.5 ** (epoch // 30))
            for i in range(len(params)):
                m[i] = 0.9 * m[i] + 0.1 * grads[i]
                v[i] = 0.999 * v[i] + 0.001 * grads[i] ** 2
                mh = m[i] / (1 - 0.9 ** t)
                vh = v[i] / (1 - 0.999 ** t)
                params[i] -= lr * mh / (np.sqrt(vh) + 1e-8)
            W1, b1, W2, b2, W3, b3 = params
        if epoch % 15 == 0 or epoch == EPOCHS - 1:
            pred = forward(params, Xv)
            mae_bend = np.mean(np.abs(pred[:, :9] - Yv[:, :9])) * 300
            print("epoch", epoch, "val bend MAE(cents) %.1f" % mae_bend)
    return params


def forward(params, X):
    W1, b1, W2, b2, W3, b3 = params
    return np.tanh(np.tanh(X @ W1 + b1) @ W2 + b2) @ W3 + b3


def fmt_array(name, a):
    flat = a.flatten()
    lines = []
    for i in range(0, len(flat), 10):
        lines.append("            " + ", ".join(
            "%.5ff" % v for v in flat[i:i + 10]) +
            ("," if i + 10 < len(flat) else ""))
    return ("    private static final float[] %s = {\n%s};\n"
            % (name, "\n".join(lines)))


JAVA_TEMPLATE = r'''package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.List;

/**
 * AI Pitch: ノート文脈（前後2ノート）からピッチベンド制御点と
 * ビブラートを推定する小型MLP（オフライン、純Java推論）。
 *
 * 教師データ（v2.4.1 で差し替え）:
 *   VOICEVOX 歌唱教師（波音リツ sing スタイル）が生成する
 *   ピッチカーブ (FrameAudioQuery.f0)。ランダム生成した
 *   __NPHRASES__ フレーズ / __NNOTES__ ノート分を教師として学習した。
 *   生成・学習スクリプトは tools/gen_aipitch_data.py /
 *   tools/train_aipitch.py。
 *   権利: 波音リツ利用規約は商用・加工・再配布可で機械学習の
 *   禁止条項がなく、VOICEVOX 公式 Q&A により中間表現の利用には
 *   クレジット記載が必要なため、README とアプリ内クレジットに
 *   「VOICEVOX:波音リツ」を明記している。f0 データ自体は同梱せず、
 *   学習済み重みのみを埋め込んでいる。
 *
 * 正直な限界:
 *   教師は実歌唱そのものではなく、実歌唱で学習された歌唱教師
 *   モデルの出力（蒸留）。表現は控えめでビブラートも弱い。
 *   プリセット（切ない/元気/かわいい/ロボット）と強さは
 *   モデル出力への後段スケーリングで実現しており、
 *   教師側で歌い分けたものではない。
 *
 * モデル構成: 入力32次元（自ノート16 + 前後2ノート各4）
 *   -> 隠れ層64 (tanh) -> 隠れ層64 (tanh) -> 出力15次元
 *   （ベンド9点のcents + ビブラート6パラメータ）。
 * 検証（フレーズ単位で分離した未学習フレーズに対するMAE）:
 *   ベンド __MAE_BEND__ cents / ビブラート深さ __MAE_DEPTH__ cents /
 *   ビブラートon-off一致率 __ACC_ON__%。
 *
 * Android依存なし（デスクトップテスト可能）。
 */
public class AiPitch {

    public static final int PRESET_SETSUNAI = 0;
    public static final int PRESET_GENKI = 1;
    public static final int PRESET_KAWAII = 2;
    public static final int PRESET_ROBOT = 3;

    public static final String[] PRESET_NAMES_JA = {"切ない", "元気", "かわいい", "ロボット"};
    public static final String[] PRESET_NAMES_EN = {"Setsunai", "Genki", "Kawaii", "Robot"};

    /** ベンド制御点の ratio（固定9点）。 */
    public static final double[] BEND_RATIOS =
            {0.0, 0.08, 0.18, 0.30, 0.45, 0.60, 0.75, 0.88, 1.0};

    private static final int IN = 32, HIDDEN = 64, OUT = 15;

__WEIGHTS__
    public static class Result {
        public final List<PitchCurve.BendPoint> bend;
        public final PitchCurve.Vibrato vibrato;
        public Result(List<PitchCurve.BendPoint> bend, PitchCurve.Vibrato vibrato) {
            this.bend = bend;
            this.vibrato = vibrato;
        }
    }

    /** ノート1つ分の文脈。gapPrevBeats は前ノートとの間隔（拍）。 */
    public static class Ctx {
        public double lenBeats;
        public int midi;
        public String lyric = "あ";
        public double gapPrevBeats;
        public Ctx(double lenBeats, int midi, String lyric,
                double gapPrevBeats) {
            this.lenBeats = lenBeats;
            this.midi = midi;
            if (lyric != null) this.lyric = lyric;
            this.gapPrevBeats = gapPrevBeats;
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** 歌詞の母音クラス 0=あ 1=い 2=う 3=え 4=お 5=ん 6=その他。 */
    public static int vowelOf(String lyric) {
        if (lyric == null) return 6;
        String[] rows = {
            "あかさたなはまやらわがざだばぱゃ",
            "いきしちにひみりぎじぢびぴ",
            "うくすつぬふむゆるぐずづぶぷゅ",
            "えけせてねへめれげぜでべぺ",
            "おこそとのほもよろをごぞどぼぽょ"};
        for (int i = lyric.length() - 1; i >= 0; i--) {
            char c = lyric.charAt(i);
            if (c == 'ん') return 5;
            for (int r = 0; r < rows.length; r++)
                if (rows[r].indexOf(c) >= 0) return r;
        }
        return 6;
    }

    /**
     * ノート列全体に対してピッチ表現を推定する（前後2ノートを文脈に使う）。
     * プリセットと強さはモデル出力への後段スケーリング。
     */
    public static List<Result> predictPhrase(int preset, double strength,
            double bpm, List<Ctx> notes) {
        preset = (int) clamp(preset, 0, 3);
        strength = clamp(strength, 0, 1.5);
        bpm = clamp(bpm, 40, 260);
        double bendScale, depthScale, periodScale;
        switch (preset) {
            case PRESET_GENKI:
                bendScale = 0.9; depthScale = 0.8; periodScale = 0.92;
                break;
            case PRESET_KAWAII:
                bendScale = 1.0; depthScale = 1.0; periodScale = 0.85;
                break;
            case PRESET_ROBOT:
                bendScale = 0.05; depthScale = 0.0; periodScale = 1.0;
                break;
            default: // 切ない
                bendScale = 1.25; depthScale = 1.4; periodScale = 1.08;
                break;
        }
        List<Result> out = new ArrayList<Result>();
        for (int i = 0; i < notes.size(); i++) {
            Ctx n = notes.get(i);
            double noteSec = clamp(n.lenBeats, 0.05, 16) * 60.0 / bpm;
            List<PitchCurve.BendPoint> bend =
                    new ArrayList<PitchCurve.BendPoint>();
            PitchCurve.Vibrato vib = new PitchCurve.Vibrato();
            if (strength <= 0.02) {
                for (double r : BEND_RATIOS)
                    bend.add(new PitchCurve.BendPoint(r, 0));
                vib.on = false;
                out.add(new Result(bend, vib));
                continue;
            }
            double[] y = forward(features(notes, i, bpm));
            double bendCap = preset == PRESET_ROBOT ? 30 : 600;
            for (int k = 0; k < BEND_RATIOS.length; k++) {
                double cents = clamp(y[k] * 300.0 * bendScale * strength,
                        -bendCap, bendCap);
                bend.add(new PitchCurve.BendPoint(BEND_RATIOS[k], cents));
            }
            vib.depthCents = clamp(y[10] * 80.0 * depthScale * strength,
                    0, 90);
            vib.periodMs = clamp(175.0 * Math.exp(y[11] * 0.45)
                    * periodScale, 90, 320);
            vib.startPct = clamp(y[12] * 100.0, 0, 80);
            vib.fadeInPct = clamp(y[13] * 50.0, 0, 60);
            vib.fadeOutPct = clamp(y[14] * 50.0, 0, 60);
            if (noteSec < 0.5) {
                vib.depthCents *= clamp((noteSec - 0.30) / 0.20, 0, 1);
            }
            vib.on = y[9] > 0.5 && vib.depthCents > 5
                    && noteSec >= 0.30 && preset != PRESET_ROBOT;
            out.add(new Result(bend, vib));
        }
        return out;
    }

    /**
     * 単一ノート用の互換API（文脈は前後ノートの音程差・間隔のみ）。
     * 内部では3ノートの疑似フレーズとして predictPhrase を呼ぶ。
     */
    public static Result predict(int preset, double strength, double bpm,
            double lenBeats, int midi, int intervalPrev, int intervalNext,
            double gapPrevBeats, double gapNextBeats, double phrasePos) {
        List<Ctx> notes = new ArrayList<Ctx>();
        notes.add(new Ctx(lenBeats, midi - intervalPrev, "あ", 4));
        notes.add(new Ctx(lenBeats, midi, "あ", gapPrevBeats));
        notes.add(new Ctx(lenBeats, midi + intervalNext, "あ",
                gapNextBeats));
        return predictPhrase(preset, strength, bpm, notes).get(1);
    }

    /** 入力特徴32次元。tools/train_aipitch.py の features() と一致。 */
    private static double[] features(List<Ctx> notes, int i, double bpm) {
        Ctx n = notes.get(i);
        double len = clamp(n.lenBeats, 0.05, 16);
        double noteSec = len * 60.0 / bpm;
        int start = i;
        while (start > 0 && notes.get(start).gapPrevBeats < 1.0) start--;
        int end = i;
        while (end + 1 < notes.size()
                && notes.get(end + 1).gapPrevBeats < 1.0) end++;
        double phrasePos = end == start ? 0.0
                : (double) (i - start) / (end - start);
        double gapNext = i + 1 < notes.size()
                ? notes.get(i + 1).gapPrevBeats : 4.0;
        double[] x = new double[IN];
        x[0] = clamp(Math.log(len) / Math.log(2), -3, 2.6) / 2.0;
        x[1] = clamp(noteSec, 0, 3) / 1.5 - 0.5;
        x[2] = (n.midi - 66) / 14.0;
        x[3] = (bpm - 128) / 60.0;
        x[4] = phrasePos;
        x[5] = i == start ? 1.0 : 0.0;
        x[6] = i == end ? 1.0 : 0.0;
        x[7] = clamp(i > 0 ? n.gapPrevBeats : 4.0, 0, 2) / 2.0;
        x[8] = clamp(gapNext, 0, 2) / 2.0;
        x[9 + vowelOf(n.lyric)] = 1.0;
        int[] offs = {-2, -1, 1, 2};
        for (int k = 0; k < offs.length; k++) {
            int j = i + offs[k];
            int base = 16 + k * 4;
            if (j >= 0 && j < notes.size()) {
                Ctx m = notes.get(j);
                x[base] = 1.0;
                x[base + 1] = clamp(m.midi - n.midi, -16, 16) / 12.0;
                x[base + 2] = clamp(Math.log(clamp(m.lenBeats, 0.05, 16))
                        / Math.log(2), -3, 2.6) / 2.0;
                double gap = notes.get(Math.max(i, j)).gapPrevBeats;
                x[base + 3] = clamp(gap, 0, 2) / 2.0;
            }
        }
        return x;
    }

    private static double[] forward(double[] x) {
        double[] h1 = new double[HIDDEN];
        for (int j = 0; j < HIDDEN; j++) {
            double s = B1[j];
            for (int i = 0; i < IN; i++) s += x[i] * W1[i * HIDDEN + j];
            h1[j] = Math.tanh(s);
        }
        double[] h2 = new double[HIDDEN];
        for (int j = 0; j < HIDDEN; j++) {
            double s = B2[j];
            for (int i = 0; i < HIDDEN; i++) s += h1[i] * W2[i * HIDDEN + j];
            h2[j] = Math.tanh(s);
        }
        double[] y = new double[OUT];
        for (int j = 0; j < OUT; j++) {
            double s = B3[j];
            for (int i = 0; i < HIDDEN; i++) s += h2[i] * W3[i * OUT + j];
            y[j] = s;
        }
        return y;
    }
}
'''


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="/tmp/aipitch_data.jsonl.gz")
    ap.add_argument("--out", default=None)
    a = ap.parse_args()
    X, Y, groups, n_phrases = load_dataset(a.data)
    print("phrases", n_phrases, "notes", len(X))
    print("bend cents mean abs %.1f  depth mean %.1f  vib on rate %.3f"
          % (np.mean(np.abs(Y[:, :9])) * 300,
             np.mean(Y[:, 10]) * 80, np.mean(Y[:, 9])))
    rng = np.random.default_rng(SEED)
    perm = rng.permutation(n_phrases)
    val_groups = set(perm[:max(1, n_phrases // 10)].tolist())
    is_val = np.array([g in val_groups for g in groups])
    params = train(X[~is_val], Y[~is_val], X[is_val], Y[is_val])
    pred = forward(params, X[is_val])
    mae_bend = float(np.mean(np.abs(pred[:, :9] - Y[is_val][:, :9])) * 300)
    mae_depth = float(np.mean(np.abs(pred[:, 10] - Y[is_val][:, 10])) * 80)
    acc_on = float(np.mean((pred[:, 9] > 0.5) == (Y[is_val][:, 9] > 0.5))
                   * 100)
    print("VAL bend MAE %.1f cents, depth MAE %.1f, on acc %.1f%%"
          % (mae_bend, mae_depth, acc_on))
    W1, b1, W2, b2, W3, b3 = params
    weights = (fmt_array("W1", W1) + fmt_array("B1", b1)
               + fmt_array("W2", W2) + fmt_array("B2", b2)
               + fmt_array("W3", W3) + fmt_array("B3", b3))
    java = (JAVA_TEMPLATE
            .replace("__WEIGHTS__", weights)
            .replace("__NPHRASES__", str(n_phrases))
            .replace("__NNOTES__", str(len(X)))
            .replace("__MAE_BEND__", "%.1f" % mae_bend)
            .replace("__MAE_DEPTH__", "%.1f" % mae_depth)
            .replace("__ACC_ON__", "%.1f" % acc_on))
    out = a.out or os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                "..", "src", "jp", "kurowa", "syndroid",
                                "AiPitch.java")
    with open(out, "w", encoding="utf-8") as f:
        f.write(java)
    print("wrote", out, len(java), "bytes, params",
          sum(p.size for p in params))


if __name__ == "__main__":
    main()
