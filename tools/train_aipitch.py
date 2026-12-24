#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AiPitch（SynDroid v2.4.0「AI Pitch」）の小型MLP学習スクリプト。

正直な前提（重要）:
  実在の歌唱データは使っていない。学習データが無いため、音楽的な
  ルール（しゃくり／オーバーシュート／フォール／リフト／ポルタメント的入り／
  次ノートへの寄せ／ビブラートの付き方）をパラメトリックに定義し、
  ランダムなノート文脈に対してそのルールで「教師カーブ」を生成して、
  小型MLPに回帰学習させたものである。つまり本モデルは
  「ルールベース表現の蒸留（distillation）＋文脈による滑らかな補間」であり、
  人間の歌唱から学んだものではない。ルールに無い表現は出てこないし、
  教師ルールの癖・限界をそのまま引き継ぐ。利点は、文脈
  （音の長さ・前後音程・休符・フレーズ位置・テンポ・音高・強さ）に対して
  連続的に変化するカーブを、数十KB以下の重みで高速に推論できること。

モデル構成:
  入力17次元（プリセットone-hot 4 + 正規化した文脈特徴13）
    -> 隠れ層32 (tanh) -> 隠れ層32 (tanh) -> 出力15次元（線形）
  出力: ベンド9点のcents/300 + ビブラート6パラメータ
        (on確率, depth/80, log周期の正規化, start/100, fadeIn/50, fadeOut/50)
  学習: numpyのみで実装したAdam、ミニバッチ、固定シードで再現可能。

使い方:
  python3 train_aipitch.py            # 学習して AiPitch.java を再生成
  python3 train_aipitch.py --out /tmp/AiPitch.java
"""
import argparse
import os
import sys

import numpy as np

SEED = 20261224
N_TRAIN = 40000
N_VAL = 6000
EPOCHS = 140
BATCH = 256
LR = 0.004
HIDDEN = 32

RATIOS = np.array([0.0, 0.08, 0.18, 0.30, 0.45, 0.60, 0.75, 0.88, 1.0])
N_BEND = len(RATIOS)

# プリセット別パラメータ（教師ルールの核）
# scoop: しゃくりの深さ(cents, 正の値で下から入る), scoopTau: 回復の速さ(ratio)
# over: オーバーシュート量, overMu/overSigma: その位置と幅
# drift: ノート全体の緩やかな傾き(cents), fall: 終端フォール量, lift: 終端リフト量
# wave: うねり量（かわいい用）, entry: 前ノートからのポルタメント的入りの係数
# antic: 次ノートへ寄せる係数
# vibDepth/vibPeriod/vibStart/vibFadeIn/vibFadeOut: ビブラート基準値
# vibMinSec: ビブラートが付き始めるノート長(秒)
PRESETS = [
    # 0 切ない
    dict(scoop=150, scoopTau=0.16, over=18, overMu=0.42, overSigma=0.20,
         drift=-25, fall=190, lift=0, wave=0, entry=0.38, antic=0.10,
         vibDepth=46, vibPeriod=195, vibStart=32, vibFadeIn=18, vibFadeOut=14,
         vibMinSec=0.42),
    # 1 元気
    dict(scoop=65, scoopTau=0.07, over=55, overMu=0.22, overSigma=0.14,
         drift=15, fall=70, lift=45, wave=0, entry=0.20, antic=0.14,
         vibDepth=30, vibPeriod=150, vibStart=22, vibFadeIn=10, vibFadeOut=8,
         vibMinSec=0.50),
    # 2 かわいい
    dict(scoop=95, scoopTau=0.10, over=35, overMu=0.30, overSigma=0.16,
         drift=10, fall=35, lift=80, wave=22, entry=0.26, antic=0.12,
         vibDepth=24, vibPeriod=128, vibStart=16, vibFadeIn=8, vibFadeOut=8,
         vibMinSec=0.45),
    # 3 ロボット（ほぼ直線・ビブラート無し寄り）
    dict(scoop=4, scoopTau=0.05, over=2, overMu=0.30, overSigma=0.15,
         drift=0, fall=6, lift=0, wave=0, entry=0.0, antic=0.0,
         vibDepth=0, vibPeriod=175, vibStart=25, vibFadeIn=10, vibFadeOut=10,
         vibMinSec=99.0),
]


def clamp(v, lo, hi):
    return np.minimum(hi, np.maximum(lo, v))


def smoothstep(a, b, x):
    t = clamp((x - a) / (b - a), 0.0, 1.0)
    return t * t * (3 - 2 * t)


def sample_contexts(rng, n):
    """ランダムなノート文脈を生成する。"""
    preset = rng.integers(0, 4, n)
    # strength: 0..1.5（0.6..1.1 あたりを厚く）
    strength = clamp(rng.normal(0.9, 0.35, n), 0.0, 1.5)
    bpm = clamp(rng.normal(128, 32, n), 55, 210)
    len_choices = np.array([0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0, 4.0])
    len_w = np.array([0.16, 0.24, 0.12, 0.22, 0.10, 0.09, 0.04, 0.03])
    len_beats = rng.choice(len_choices, n, p=len_w)
    # たまに連続値も混ぜる
    cont = rng.random(n) < 0.25
    len_beats = np.where(cont, clamp(np.exp(rng.normal(-0.3, 0.8, n)), 0.125, 6.0), len_beats)
    midi = np.round(clamp(rng.normal(66, 7, n), 45, 86)).astype(int)

    def interval():
        v = np.round(rng.normal(0, 3.6, n))
        v = np.where(rng.random(n) < 0.22, 0, v)
        return clamp(v, -14, 14).astype(int)

    def gap():
        g = np.where(rng.random(n) < 0.68, 0.0, rng.exponential(0.7, n))
        return clamp(g, 0, 4)

    phrase_pos = rng.random(n)
    phrase_pos = np.where(rng.random(n) < 0.12, 0.0, phrase_pos)
    phrase_pos = np.where(rng.random(n) < 0.12, 1.0, phrase_pos)
    return dict(preset=preset, strength=strength, bpm=bpm, len_beats=len_beats,
                midi=midi, int_prev=interval(), int_next=interval(),
                gap_prev=gap(), gap_next=gap(), phrase_pos=phrase_pos)


def features(ctx):
    """文脈 -> 入力特徴17次元。AiPitch.java 側の features() と必ず一致させること。"""
    n = len(ctx["preset"])
    note_sec = ctx["len_beats"] * 60.0 / ctx["bpm"]
    x = np.zeros((n, 17))
    x[np.arange(n), ctx["preset"]] = 1.0                      # one-hot 0..3
    x[:, 4] = ctx["strength"] / 1.5
    x[:, 5] = clamp(np.log2(ctx["len_beats"]), -3, 2.6) / 2.0
    x[:, 6] = clamp(note_sec, 0, 3) / 1.5 - 0.5
    x[:, 7] = (ctx["bpm"] - 128) / 60.0
    x[:, 8] = (ctx["midi"] - 66) / 14.0
    x[:, 9] = clamp(ctx["int_prev"], -12, 12) / 12.0
    x[:, 10] = clamp(ctx["int_next"], -12, 12) / 12.0
    x[:, 11] = clamp(np.abs(ctx["int_prev"]), 0, 12) / 12.0
    x[:, 12] = clamp(ctx["gap_prev"], 0, 2) / 2.0
    x[:, 13] = clamp(ctx["gap_next"], 0, 2) / 2.0
    x[:, 14] = ctx["phrase_pos"]
    x[:, 15] = 1.0 if False else (ctx["phrase_pos"] < 0.05).astype(float)
    x[:, 16] = (ctx["phrase_pos"] > 0.95).astype(float)
    return x


def teacher(ctx, rng):
    """ルールベース教師カーブ。戻り値: (bend cents [n,9], vibrato [n,6] 生値)
    vibrato列: on確率, depthCents, periodMs, startPct, fadeInPct, fadeOutPct
    パラメータにジッタを入れるので、MLPはその平均的な傾向を学ぶ。"""
    n = len(ctx["preset"])
    note_sec = ctx["len_beats"] * 60.0 / ctx["bpm"]
    bend = np.zeros((n, N_BEND))
    vib = np.zeros((n, 6))
    r = RATIOS[None, :]

    for p in range(4):
        m = ctx["preset"] == p
        if not m.any():
            continue
        prm = PRESETS[p]
        k = int(m.sum())
        # ジッタ（対数正規、ロボットはほぼ無し）
        jit = (lambda s=0.28: np.exp(rng.normal(0, s, k))) if p != 3 else (lambda s=0.28: np.ones(k))
        strength = ctx["strength"][m]
        sec = note_sec[m]
        pos = ctx["phrase_pos"][m]
        gap_p, gap_n = ctx["gap_prev"][m], ctx["gap_next"][m]
        int_p, int_n = ctx["int_prev"][m].astype(float), ctx["int_next"][m].astype(float)
        midi = ctx["midi"][m].astype(float)

        is_start = (pos < 0.05) | (gap_p > 0.75)
        is_end = (pos > 0.9) | (gap_n > 0.75)
        long_f = clamp(sec / 1.2, 0.25, 1.3)          # 長いほど表現が育つ
        short_f = clamp(sec / 0.45, 0.35, 1.0)        # 短いほど控えめ
        high_f = 1.0 - 0.25 * clamp((midi - 74) / 14.0, 0, 1)  # 高音は少し控えめ

        scoop = prm["scoop"] * jit() * short_f * high_f
        scoop = scoop * np.where(is_start, 1.35, 0.8)  # フレーズ頭はしゃくり強め
        # 前ノートが近いときはポルタメント的入りがしゃくりを置き換える
        entry_cents = clamp(-int_p * 100.0, -320, 320) * prm["entry"] \
            * np.exp(-gap_p * 2.2) * jit(0.2)
        scoop = scoop * (1.0 - 0.55 * clamp(np.abs(entry_cents) / 160.0, 0, 1))

        over = prm["over"] * jit() * short_f
        fall = prm["fall"] * jit() * long_f * np.where(is_end, 1.0, 0.30)
        lift = prm["lift"] * jit() * np.where(is_end, 0.45, 1.0) * short_f
        antic = clamp(int_n * 100.0, -320, 320) * prm["antic"] \
            * np.exp(-gap_n * 2.2) * jit(0.2)
        wave = prm["wave"] * jit()

        curve = (
            -scoop[:, None] * np.exp(-r / prm["scoopTau"])
            + entry_cents[:, None] * np.exp(-r / 0.09)
            + over[:, None] * np.exp(-((r - prm["overMu"]) ** 2) / (2 * prm["overSigma"] ** 2))
            + prm["drift"] * r
            - fall[:, None] * smoothstep(0.62, 1.0, r)
            + lift[:, None] * smoothstep(0.55, 1.0, r)
            + antic[:, None] * smoothstep(0.78, 1.0, r)
            + wave[:, None] * np.sin(2 * np.pi * 1.5 * r) * r * (1 - r) * 4
        )
        curve = curve * strength[:, None]
        curve += rng.normal(0, 3.0, curve.shape)  # 観測ノイズ程度
        bend[m] = clamp(curve, -500, 500)

        # ビブラート: 短いノートでは付かず、長い・フレーズ末で付きやすい
        on_prob = 1.0 / (1.0 + np.exp(-clamp((sec - prm["vibMinSec"]) / 0.07, -30, 30)))
        on_prob = on_prob * np.where(is_end, 1.0, 0.75)
        if p == 3:
            on_prob = np.zeros(k)
        depth = prm["vibDepth"] * jit(0.22) * clamp(sec / 0.9, 0.3, 1.15) \
            * high_f * strength * np.where(is_end, 1.15, 0.9)
        period = prm["vibPeriod"] * np.exp(rng.normal(0, 0.08, k)) \
            * (1.0 + 0.10 * clamp((128 - ctx["bpm"][m]) / 60.0, -1, 1))
        start = clamp(prm["vibStart"] * jit(0.2) - 8 * clamp(sec - 0.6, 0, 1.5), 4, 70)
        fade_in = clamp(prm["vibFadeIn"] * jit(0.25), 2, 45)
        fade_out = clamp(prm["vibFadeOut"] * jit(0.25), 2, 45)
        vib[m] = np.stack([on_prob, depth, period, start, fade_in, fade_out], axis=1)
    return bend, vib


def encode_targets(bend, vib):
    y = np.zeros((len(bend), N_BEND + 6))
    y[:, :N_BEND] = bend / 300.0
    y[:, N_BEND + 0] = vib[:, 0]                       # on確率
    y[:, N_BEND + 1] = vib[:, 1] / 80.0                # depth
    y[:, N_BEND + 2] = (np.log(vib[:, 2]) - np.log(175.0)) / 0.45  # period
    y[:, N_BEND + 3] = vib[:, 3] / 100.0               # start
    y[:, N_BEND + 4] = vib[:, 4] / 50.0                # fadeIn
    y[:, N_BEND + 5] = vib[:, 5] / 50.0                # fadeOut
    return y


class MLP:
    def __init__(self, rng, d_in=17, h=HIDDEN, d_out=N_BEND + 6):
        self.W1 = rng.normal(0, np.sqrt(1.0 / d_in), (d_in, h)); self.b1 = np.zeros(h)
        self.W2 = rng.normal(0, np.sqrt(1.0 / h), (h, h)); self.b2 = np.zeros(h)
        self.W3 = rng.normal(0, np.sqrt(1.0 / h), (h, d_out)); self.b3 = np.zeros(d_out)

    def params(self):
        return [self.W1, self.b1, self.W2, self.b2, self.W3, self.b3]

    def forward(self, x):
        h1 = np.tanh(x @ self.W1 + self.b1)
        h2 = np.tanh(h1 @ self.W2 + self.b2)
        return h2 @ self.W3 + self.b3, (x, h1, h2)

    def backward(self, cache, dy):
        x, h1, h2 = cache
        dW3 = h2.T @ dy; db3 = dy.sum(0)
        dh2 = (dy @ self.W3.T) * (1 - h2 ** 2)
        dW2 = h1.T @ dh2; db2 = dh2.sum(0)
        dh1 = (dh2 @ self.W2.T) * (1 - h1 ** 2)
        dW1 = x.T @ dh1; db1 = dh1.sum(0)
        return [dW1, db1, dW2, db2, dW3, db3]


def train():
    rng = np.random.default_rng(SEED)
    ctx_tr = sample_contexts(rng, N_TRAIN)
    bend_tr, vib_tr = teacher(ctx_tr, rng)
    x_tr, y_tr = features(ctx_tr), encode_targets(bend_tr, vib_tr)
    ctx_va = sample_contexts(rng, N_VAL)
    bend_va, vib_va = teacher(ctx_va, rng)
    x_va = features(ctx_va)

    # 出力ごとの損失重み（ベンド優先、on確率も重視）
    w = np.ones(N_BEND + 6)
    w[N_BEND + 0] = 1.5
    w[N_BEND + 1] = 1.0

    net = MLP(rng)
    params = net.params()
    m_adam = [np.zeros_like(p) for p in params]
    v_adam = [np.zeros_like(p) for p in params]
    step = 0
    for epoch in range(EPOCHS):
        lr = LR * (0.5 ** (epoch // 45))
        perm = rng.permutation(N_TRAIN)
        for i in range(0, N_TRAIN, BATCH):
            idx = perm[i:i + BATCH]
            xb, yb = x_tr[idx], y_tr[idx]
            pred, cache = net.forward(xb)
            dy = 2.0 * (pred - yb) * w / len(idx)
            grads = net.backward(cache, dy)
            step += 1
            for j, p in enumerate(params):
                g = grads[j] + 1e-5 * p  # 軽いweight decay
                m_adam[j] = 0.9 * m_adam[j] + 0.1 * g
                v_adam[j] = 0.999 * v_adam[j] + 0.001 * g * g
                mh = m_adam[j] / (1 - 0.9 ** step)
                vh = v_adam[j] / (1 - 0.999 ** step)
                p -= lr * mh / (np.sqrt(vh) + 1e-8)
        if epoch % 35 == 0 or epoch == EPOCHS - 1:
            pred_va, _ = net.forward(x_va)
            mae = np.abs(pred_va[:, :N_BEND] * 300.0 - bend_va).mean()
            print(f"epoch {epoch:3d}  val bend MAE = {mae:.2f} cents")

    pred_va, _ = net.forward(x_va)
    mae_cents = float(np.abs(pred_va[:, :N_BEND] * 300.0 - bend_va).mean())
    # ジッタ込み教師に対するMAEなので、平均カーブへの誤差はこれより小さい
    depth_mae = float(np.abs(pred_va[:, N_BEND + 1] * 80.0 - vib_va[:, 1]).mean())
    on_acc = float(((pred_va[:, N_BEND] > 0.5) == (vib_va[:, 0] > 0.5)).mean())
    print(f"FINAL val: bend MAE={mae_cents:.2f} cents, vib depth MAE={depth_mae:.2f} cents, "
          f"vib on/off acc={on_acc:.3f}")
    return net, mae_cents, depth_mae, on_acc


def fmt_array(name, arr):
    flat = arr.ravel()
    vals = ", ".join(f"{v:.5f}f" for v in flat)
    # 行長を抑える
    chunks, line = [], ""
    for tok in vals.split(", "):
        if len(line) + len(tok) + 2 > 110:
            chunks.append(line); line = tok
        else:
            line = tok if not line else line + ", " + tok
    if line:
        chunks.append(line)
    body = ",\n            ".join(chunks)
    return f"    private static final float[] {name} = {{\n            {body}}};\n"


JAVA_TEMPLATE = r'''package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.List;

/**
 * AI Pitch: ノート文脈からピッチベンド制御点とビブラートを推定する小型MLP。
 *
 * 正直な前提（重要）:
 *   実在の歌唱データで学習したモデルではない。学習データが無いため、
 *   音楽的ルール（しゃくり／オーバーシュート／フォール／リフト／
 *   ポルタメント的入り／次ノートへの寄せ／ビブラートの付き方）で
 *   ランダムなノート文脈に対する「教師カーブ」を生成し、それを小型MLPに
 *   回帰学習させたもの。実体は「ルールベース表現の蒸留＋文脈による
 *   滑らかな補間」であり、人間の歌唱から学んだわけではない。
 *   教師ルールに無い表現は出ず、その癖と限界をそのまま引き継ぐ。
 *   教師生成と学習の詳細・再生成方法は tools/train_aipitch.py を参照。
 *
 * モデル構成: 入力17次元（プリセットone-hot 4 + 文脈特徴13）
 *   -> 隠れ層32 (tanh) -> 隠れ層32 (tanh) -> 出力15次元
 *   （ベンド9点のcents + ビブラート6パラメータ）。重みは下に埋め込み。
 * 学習: 教師サンプル @@N_TRAIN@@ 件、Adam、固定シード @@SEED@@。
 * 検証（教師ジッタ込みの別サンプル @@N_VAL@@ 件に対するMAE）:
 *   ベンド @@MAE@@ cents / ビブラート深さ @@DEPTH_MAE@@ cents /
 *   ビブラートon-off一致率 @@ON_ACC@@。
 *   ※教師にはランダムなジッタが入っているため、このMAEには
 *     「平均カーブからのばらつき」も含まれる。
 *
 * 後処理（安全側のクランプのみ。表現そのものはMLP出力）:
 *   centsを±500以内、ビブラート各値を実用範囲へクランプし、
 *   0.30秒未満の短いノートではビブラートを切り、ロボットは
 *   ベンド±30cents以内・ビブラート無しに制限する。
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

    private static final int IN = 17, HIDDEN = 32, OUT = 15;

@@WEIGHTS@@
    public static class Result {
        public final List<PitchCurve.BendPoint> bend;
        public final PitchCurve.Vibrato vibrato;
        public Result(List<PitchCurve.BendPoint> bend, PitchCurve.Vibrato vibrato) {
            this.bend = bend;
            this.vibrato = vibrato;
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * ノート1つ分のピッチ表現を推定する。
     *
     * @param preset        0=切ない 1=元気 2=かわいい 3=ロボット（範囲外はクランプ）
     * @param strength      表現の強さ。0で直線、1が標準、1.5程度まで
     * @param bpm           テンポ
     * @param lenBeats      ノート長（拍）
     * @param midi          ノートのMIDI番号
     * @param intervalPrev  前ノートとの半音差（現-前）。前が無い／休符明けは0
     * @param intervalNext  次ノートとの半音差（次-現）。次が無い／休符前は0
     * @param gapPrevBeats  前ノートとの間隔（拍）。隣接なら0
     * @param gapNextBeats  次ノートとの間隔（拍）。隣接なら0
     * @param phrasePos     フレーズ内位置 0..1（0=頭、1=末尾）
     */
    public static Result predict(int preset, double strength, double bpm,
            double lenBeats, int midi, int intervalPrev, int intervalNext,
            double gapPrevBeats, double gapNextBeats, double phrasePos) {
        preset = (int) clamp(preset, 0, 3);
        strength = clamp(strength, 0, 1.5);
        bpm = clamp(bpm, 40, 260);
        lenBeats = clamp(lenBeats, 0.05, 16);
        phrasePos = clamp(phrasePos, 0, 1);
        double noteSec = lenBeats * 60.0 / bpm;

        List<PitchCurve.BendPoint> bend = new ArrayList<PitchCurve.BendPoint>();
        PitchCurve.Vibrato vib = new PitchCurve.Vibrato();
        if (strength <= 0.02) {
            for (double r : BEND_RATIOS) bend.add(new PitchCurve.BendPoint(r, 0));
            vib.on = false;
            return new Result(bend, vib);
        }

        double[] x = features(preset, strength, bpm, lenBeats, midi,
                intervalPrev, intervalNext, gapPrevBeats, gapNextBeats, phrasePos);
        double[] y = forward(x);

        double bendCap = preset == PRESET_ROBOT ? 30 : 500;
        for (int i = 0; i < BEND_RATIOS.length; i++) {
            double cents = clamp(y[i] * 300.0, -bendCap, bendCap);
            bend.add(new PitchCurve.BendPoint(BEND_RATIOS[i], cents));
        }

        double onProb = y[9];
        vib.depthCents = clamp(y[10] * 80.0, 0, 90);
        vib.periodMs = clamp(175.0 * Math.exp(y[11] * 0.45), 90, 320);
        vib.startPct = clamp(y[12] * 100.0, 0, 80);
        vib.fadeInPct = clamp(y[13] * 50.0, 0, 60);
        vib.fadeOutPct = clamp(y[14] * 50.0, 0, 60);
        // 短いノートではビブラートを弱める／切る
        if (noteSec < 0.5) {
            vib.depthCents *= clamp((noteSec - 0.30) / 0.20, 0, 1);
        }
        vib.on = onProb > 0.5 && vib.depthCents > 8
                && noteSec >= 0.30 && preset != PRESET_ROBOT;
        // OFFでも予測depthは残す（UIで手動ONしたとき使えるように）
        return new Result(bend, vib);
    }

    /** 入力特徴17次元。tools/train_aipitch.py の features() と一致させること。 */
    private static double[] features(int preset, double strength, double bpm,
            double lenBeats, int midi, int intervalPrev, int intervalNext,
            double gapPrevBeats, double gapNextBeats, double phrasePos) {
        double noteSec = lenBeats * 60.0 / bpm;
        double[] x = new double[IN];
        x[preset] = 1.0;
        x[4] = strength / 1.5;
        x[5] = clamp(Math.log(lenBeats) / Math.log(2), -3, 2.6) / 2.0;
        x[6] = clamp(noteSec, 0, 3) / 1.5 - 0.5;
        x[7] = (bpm - 128) / 60.0;
        x[8] = (midi - 66) / 14.0;
        x[9] = clamp(intervalPrev, -12, 12) / 12.0;
        x[10] = clamp(intervalNext, -12, 12) / 12.0;
        x[11] = clamp(Math.abs(intervalPrev), 0, 12) / 12.0;
        x[12] = clamp(gapPrevBeats, 0, 2) / 2.0;
        x[13] = clamp(gapNextBeats, 0, 2) / 2.0;
        x[14] = phrasePos;
        x[15] = phrasePos < 0.05 ? 1.0 : 0.0;
        x[16] = phrasePos > 0.95 ? 1.0 : 0.0;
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
    default_out = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                               "..", "src", "jp", "kurowa", "syndroid", "AiPitch.java")
    ap.add_argument("--out", default=os.path.normpath(default_out))
    args = ap.parse_args()

    net, mae, depth_mae, on_acc = train()
    weights = "".join([
        fmt_array("W1", net.W1), fmt_array("B1", net.b1),
        fmt_array("W2", net.W2), fmt_array("B2", net.b2),
        fmt_array("W3", net.W3), fmt_array("B3", net.b3),
    ])
    java = (JAVA_TEMPLATE.replace("@@WEIGHTS@@", weights)
            .replace("@@N_TRAIN@@", str(N_TRAIN)).replace("@@N_VAL@@", str(N_VAL))
            .replace("@@SEED@@", str(SEED)).replace("@@MAE@@", f"{mae:.1f}")
            .replace("@@DEPTH_MAE@@", f"{depth_mae:.1f}")
            .replace("@@ON_ACC@@", f"{on_acc:.1%}"))
    with open(args.out, "w", encoding="utf-8") as f:
        f.write(java)
    n_params = sum(p.size for p in net.params())
    print(f"wrote {args.out} ({len(java.encode('utf-8'))} bytes, {n_params} params)")


if __name__ == "__main__":
    main()
