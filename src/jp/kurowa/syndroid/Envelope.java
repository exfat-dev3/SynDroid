package jp.kurowa.syndroid;

import java.util.*;

/**
 * ノートエンベロープと連続音クロスフェードのミキシング（純Java）。
 *
 * 連続音接続の考え方（UTAU標準に寄せる）:
 * - 先行発声（preutterance）ぶん前倒しで発声し、母音の頭が拍位置に来る。
 * - オーバーラップ区間（拍位置の手前 overlap ms）では、前ノートを
 *   cos カーブで下げ、次ノートを sin カーブで上げる等パワー
 *   クロスフェード（sin^2+cos^2=1）を行い、接続部で音量が
 *   落ち込んだり膨らんだりしないようにする。
 * - オーバーラップ区間より前の子音部は、前の母音に重なりすぎないよう
 *   小さめのゲインで立ち上げる（子音の二重化・音量の山を防ぐ）。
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

    /** 等パワークロスフェード: 入ってくる側（sin） */
    public static double crossfadeInGain(double t01) {
        return Math.sin(clamp(t01, 0, 1) * Math.PI / 2);
    }
    /** 等パワークロスフェード: 出ていく側（cos） */
    public static double crossfadeOutGain(double t01) {
        return Math.cos(clamp(t01, 0, 1) * Math.PI / 2);
    }

    /** レンダリング済み1ノート分。startSample は先行発声ぶん前倒しした開始位置。 */
    public static class Clip {
        public double[] samples;
        public int startSample;   // クリップ先頭の絶対サンプル位置
        public int beatSample;    // 拍位置（母音の頭）の絶対サンプル位置
        public double overlapMs;  // このノートのオーバーラップ
        public Env env = new Env();
        public boolean adjacentPrev;  // 前ノートと隣接（クロスフェードする）
        public boolean adjacentNext;  // 次ノートと隣接
        public double nextOverlapMs;  // 次ノートのオーバーラップ
        public int endSample() { return startSample + samples.length; }
    }

    /**
     * 全クリップをミックスする。隣接ノート間はオーバーラップ区間で
     * 等パワークロスフェードし、それ以外はエンベロープのみ適用。
     */
    public static double[] mix(List<Clip> clips, int totalSamples, int sr) {
        double[] mix = new double[Math.max(1, totalSamples)];
        for (Clip c : clips) {
            if (c.samples == null || c.samples.length == 0) continue;
            double lenMs = c.samples.length * 1000.0 / sr;
            // 入ってくる側のクロスフェード窓（拍位置の手前 overlap ms）
            // オーバーラップ0の音源でも接続がぶつ切りにならないよう最低10ms
            int inWin = (int)Math.round(
                Math.max(c.adjacentPrev ? 10 : 0, c.overlapMs) / 1000.0 * sr);
            int inWinStart = c.beatSample - inWin;
            // 出ていく側の窓（次ノートの拍位置の手前 nextOverlap ms）
            int outWin = (int)Math.round(
                Math.max(c.adjacentNext ? 10 : 0, c.nextOverlapMs) / 1000.0 * sr);
            int nextBeat = c.endSample(); // 隣接時はクリップ終端=次ノートの拍位置
            int outWinStart = nextBeat - outWin;
            for (int i = 0; i < c.samples.length; i++) {
                int pos = c.startSample + i;
                if (pos < 0 || pos >= mix.length) continue;
                double tMs = i * 1000.0 / sr;
                double gain = gainAt(c.env, tMs, lenMs, !c.adjacentNext);
                if (c.adjacentPrev && inWin > 0) {
                    if (pos < inWinStart) {
                        // 子音部（窓より前）: 前の母音に重なりすぎないよう
                        // 0 → 0.6 へ立ち上げる（抑えすぎると子音の頭が
                        // 前ノートに埋もれてタイミングが遅れて聞こえる）
                        int headLen = Math.max(1, inWinStart - c.startSample);
                        double t = (double)(pos - c.startSample) / headLen;
                        gain *= 0.6 * smooth(t);
                    } else if (pos < c.beatSample) {
                        double t = (double)(pos - inWinStart) / inWin;
                        double s = crossfadeInGain(t);
                        // 子音部の立ち上がり（0.6）から滑らかにつなぐ
                        double head = 0.6 * (1 - t);
                        gain *= Math.sqrt(s * s + head * head);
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
