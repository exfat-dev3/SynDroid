package jp.kurowa.syndroid;

import java.util.*;

/**
 * ノートエンベロープと連続音クロスフェードのミキシング（純Java）。
 *
 * 連続音接続の考え方（UTAU標準）:
 * - 先行発声（preutterance）ぶん前倒しで発声し、母音の頭が拍位置に来る。
 * - オーバーラップは offset（クリップ先頭）からの位置で、
 *   オーバーラップ点〜先行発声点（拍位置）がクロスフェード区間。
 *   前ノートを線形に下げ、次ノートを線形に上げる（UTAUの既定
 *   エンベロープ寄り。等パワーだと同じ母音が両方大きく鳴って
 *   二重に聞こえるため線形にする）。
 * - オーバーラップ点より前は無音にする。連続音サンプルの頭部は
 *   前の母音そのものなので、ここを鳴らすと前ノートの母音と
 *   重なって二重に聞こえる。
 */
public class Envelope {

    /** ノート単位エンベロープ。デフォルトは従来動作（短いフェードのみ）と同等。 */
    public static class Env {
        public double attackMs = 5;      // 立ち上がり
        public double decayMs = 0;       // サステインレベルまでの減衰
        public double sustainPct = 100;  // サステインレベル（%）
        public double releaseMs = 5;     // 終端フェード

        public Env copy() {
            Env e = new Env();
            e.attackMs = attackMs; e.decayMs = decayMs;
            e.sustainPct = sustainPct; e.releaseMs = releaseMs;
            return e;
        }
        public boolean isDefault() {
            return attackMs == 5 && decayMs == 0
                && sustainPct == 100 && releaseMs == 5;
        }
        public void clampAll() {
            attackMs = clamp(attackMs, 0, 2000);
            decayMs = clamp(decayMs, 0, 5000);
            sustainPct = clamp(sustainPct, 0, 100);
            releaseMs = clamp(releaseMs, 0, 5000);
        }
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
    /** 滑らかな立ち上がり/立ち下がり用 smoothstep */
    static double smooth(double t) {
        t = clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    /**
     * エンベロープゲイン。tMs はクリップ先頭（先行発声の開始）からの時間、
     * lenMs はクリップ全体の長さ。applyRelease=false のとき終端フェードを
     * 掛けない（隣接ノートとのクロスフェードが代わりになる場合）。
     */
    public static double gainAt(Env env, double tMs, double lenMs,
            boolean applyRelease) {
        if (env == null) env = new Env();
        double sustain = clamp(env.sustainPct, 0, 100) / 100.0;
        double g;
        if (env.attackMs > 0 && tMs < env.attackMs) {
            g = smooth(tMs / env.attackMs);
        } else if (env.decayMs > 0 && tMs < env.attackMs + env.decayMs) {
            double t = (tMs - env.attackMs) / env.decayMs;
            g = 1.0 + (sustain - 1.0) * smooth(t);
        } else {
            g = sustain;
        }
        if (applyRelease && env.releaseMs > 0) {
            double remain = lenMs - tMs;
            if (remain < env.releaseMs)
                g *= smooth(Math.max(0, remain) / env.releaseMs);
        }
        return g;
    }

    /** 線形クロスフェード: 入ってくる側 */
    public static double crossfadeInGain(double t01) {
        return clamp(t01, 0, 1);
    }
    /** 線形クロスフェード: 出ていく側 */
    public static double crossfadeOutGain(double t01) {
        return 1 - clamp(t01, 0, 1);
    }

    /** レンダリング済み1ノート分。startSample は先行発声ぶん前倒しした開始位置。 */
    public static class Clip {
        public double[] samples;
        public int startSample;   // クリップ先頭の絶対サンプル位置
        public int beatSample;    // 拍位置（母音の頭）の絶対サンプル位置
        public double overlapMs;  // このノートのオーバーラップ（offsetからの位置）
        public Env env = new Env();
        public boolean adjacentPrev;  // 前ノートと隣接（クロスフェードする）
        public boolean adjacentNext;  // 次ノートと隣接
        public double nextOverlapMs;  // 次ノートのオーバーラップ
        public double nextPreMs = -1; // 次ノートの先行発声（未設定なら旧方式）
        public double prevLenMs = -1; // 前ノートの長さ（窓の上限、未設定なら無制限）
        public int endSample() { return startSample + samples.length; }
    }

    /**
     * 全クリップをミックスする。隣接ノート間はオーバーラップ点〜
     * 先行発声点（拍位置）で線形クロスフェードし、それ以外は
     * エンベロープのみ適用。
     */
    public static double[] mix(List<Clip> clips, int totalSamples, int sr) {
        double[] mix = new double[Math.max(1, totalSamples)];
        for (Clip c : clips) {
            if (c.samples == null || c.samples.length == 0) continue;
            double lenMs = c.samples.length * 1000.0 / sr;
            int preSamples = c.beatSample - c.startSample;
            // 入ってくる側のクロスフェード窓: オーバーラップ点
            // （クリップ先頭 + overlap ms）から拍位置まで。
            // 窓が短すぎる音源でもぶつ切りにならないよう最低10ms。
            int inWin = 0, inWinStart = c.beatSample;
            if (c.adjacentPrev && preSamples > 0) {
                inWinStart = c.startSample
                    + (int)Math.round(Math.max(0, c.overlapMs) / 1000.0 * sr);
                inWin = c.beatSample - inWinStart;
                int minWin = Math.min(preSamples, (int)Math.round(0.010 * sr));
                if (inWin < minWin) { inWin = minWin; inWinStart = c.beatSample - inWin; }
                // 前ノートより長い窓は前ノートの頭まで食い込むので上限を付ける
                if (c.prevLenMs > 0) {
                    int cap = (int)Math.round(c.prevLenMs / 1000.0 * sr);
                    if (inWin > cap) { inWin = Math.max(minWin, cap); inWinStart = c.beatSample - inWin; }
                }
            }
            // 出ていく側の窓: 次ノートのオーバーラップ点から
            // 次ノートの拍位置（= このクリップ終端）まで
            int outWin = 0;
            if (c.adjacentNext) {
                double outMs = c.nextPreMs > 0
                    ? c.nextPreMs - Math.max(0, c.nextOverlapMs)
                    : c.nextOverlapMs; // nextPreMs未設定時の旧方式
                outWin = (int)Math.round(Math.max(10, outMs) / 1000.0 * sr);
                // 自ノート本体より長い窓は付けない
                int ownLen = c.endSample() - c.beatSample;
                if (ownLen > 0 && outWin > ownLen) outWin = ownLen;
            }
            int nextBeat = c.endSample(); // 隣接時はクリップ終端=次ノートの拍位置
            int outWinStart = nextBeat - outWin;
            for (int i = 0; i < c.samples.length; i++) {
                int pos = c.startSample + i;
                if (pos < 0 || pos >= mix.length) continue;
                double tMs = i * 1000.0 / sr;
                double gain = gainAt(c.env, tMs, lenMs, !c.adjacentNext);
                if (c.adjacentPrev && preSamples > 0) {
                    if (pos < inWinStart) {
                        // オーバーラップ点より前は無音（連続音の頭部は
                        // 前の母音そのもの。鳴らすと二重に聞こえる）
                        continue;
                    } else if (pos < c.beatSample) {
                        double t = (double)(pos - inWinStart) / inWin;
                        gain *= crossfadeInGain(t);
                    }
                }
                if (c.adjacentNext && outWin > 0 && pos >= outWinStart) {
                    double t = (double)(pos - outWinStart) / outWin;
                    gain *= crossfadeOutGain(t);
                }
                mix[pos] += c.samples[i] * gain;
            }
        }
        return mix;
    }
}
