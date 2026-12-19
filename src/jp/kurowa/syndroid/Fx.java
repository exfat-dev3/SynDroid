package jp.kurowa.syndroid;

import java.util.List;
import java.util.Random;

/**
 * 簡易エフェクト（Android依存なし、テスト対象）。
 * モノラルミックスからステレオ（L/R）へ変換する後段処理。
 * 再生とWAV書き出しの両方に適用される（メトロノーム/カウントインは再生のみ）。
 */
public class Fx {
    public static class Settings {
        public double fadeInSec = 0, fadeOutSec = 0;   // 27
        public boolean normalize = false;              // 28
        public double reverb = 0;    // 29: 0..1
        public double echo = 0;      // 30: 0..1
        public double chorus = 0;    // 31: 0..1
        public double eqLow = 1, eqHigh = 1; // 32: ゲイン
        public double pan = 0;       // 33: -1(左)..1(右)
        public double master = 1;    // 34: 0..1.5
        public boolean breath = false; // 36: 息継ぎマーカー
        /**
         * 保存済み設定の異常値ガード。NaN・範囲外・マスター/EQの0
         * （無音になる）はデフォルトへ戻す。読み込み時に必ず通す。
         */
        public void sanitize() {
            if (Double.isNaN(fadeInSec) || fadeInSec < 0) fadeInSec = 0;
            if (Double.isNaN(fadeOutSec) || fadeOutSec < 0) fadeOutSec = 0;
            reverb = clamp01(reverb); echo = clamp01(echo);
            chorus = clamp01(chorus);
            if (Double.isNaN(eqLow) || eqLow <= 0) eqLow = 1;
            if (Double.isNaN(eqHigh) || eqHigh <= 0) eqHigh = 1;
            if (Double.isNaN(pan)) pan = 0;
            pan = Math.max(-1, Math.min(1, pan));
            if (Double.isNaN(master) || master <= 0) master = 1;
            if (master > 1.5) master = 1.5;
        }
        static double clamp01(double v) {
            if (Double.isNaN(v)) return 0;
            return Math.max(0, Math.min(1, v));
        }
        public boolean anyStereo() {
            return reverb > 0 || echo > 0 || chorus > 0 || pan != 0;
        }
    }

    /** モノラル→ステレオ変換。戻り値は {L, R} */
    public static double[][] process(double[] mono, int sampleRate,
            Settings s) {
        double[] in = mono.clone();
        applyEq(in, sampleRate, s.eqLow, s.eqHigh);
        double[] left = in.clone();
        double[] right = in.clone();
        if (s.chorus > 0) {
            left = chorus(in, sampleRate, s.chorus, 0.0);
            right = chorus(in, sampleRate, s.chorus, Math.PI);
        }
        if (s.echo > 0) {
            echo(left, sampleRate, s.echo);
            echo(right, sampleRate, s.echo);
        }
        if (s.reverb > 0) {
            reverb(left, sampleRate, s.reverb, 1.0);
            reverb(right, sampleRate, s.reverb, 1.07);
        }
        double panL = Math.cos((s.pan + 1) * Math.PI / 4);
        double panR = Math.sin((s.pan + 1) * Math.PI / 4);
        double norm = Math.sqrt(2);
        for (int i = 0; i < left.length; i++) {
            left[i] *= panL * norm * s.master;
            right[i] *= panR * norm * s.master;
        }
        applyFade(left, sampleRate, s.fadeInSec, s.fadeOutSec);
        applyFade(right, sampleRate, s.fadeInSec, s.fadeOutSec);
        if (s.normalize) normalize(left, right);
        // 最終クリップ防止（ピークが1を超えたら全体を下げる）
        double peak = 0;
        for (int i = 0; i < left.length; i++)
            peak = Math.max(peak, Math.max(Math.abs(left[i]), Math.abs(right[i])));
        if (peak > 0.98) {
            double g = 0.98 / peak;
            for (int i = 0; i < left.length; i++) { left[i] *= g; right[i] *= g; }
        }
        return new double[][]{left, right};
    }

    static void applyEq(double[] x, int sr, double lowGain, double highGain) {
        if (lowGain == 1 && highGain == 1) return;
        // 1次ローパスで低域を分離し、低域/高域に別ゲイン
        double alpha = 1 - Math.exp(-2 * Math.PI * 300 / sr);
        double lp = 0;
        for (int i = 0; i < x.length; i++) {
            lp += alpha * (x[i] - lp);
            double high = x[i] - lp;
            x[i] = lp * lowGain + high * highGain;
        }
    }

    static double[] chorus(double[] in, int sr, double amount, double phase) {
        double[] out = new double[in.length];
        double baseDelay = 0.012 * sr;       // 12ms
        double depth = 0.004 * sr * amount;  // ±4ms
        for (int i = 0; i < in.length; i++) {
            double t = (double) i / sr;
            double delay = baseDelay + depth * Math.sin(2 * Math.PI * 0.8 * t + phase);
            int idx = i - (int) delay;
            double wet = idx >= 0 ? in[idx] : 0;
            out[i] = in[i] * (1 - 0.35 * amount) + wet * 0.35 * amount;
        }
        return out;
    }

    static void echo(double[] x, int sr, double amount) {
        int delay = (int) (0.28 * sr);
        double fb = 0.35 * amount;
        for (int i = delay; i < x.length; i++)
            x[i] += x[i - delay] * fb;
    }

    static void reverb(double[] x, int sr, double amount, double scale) {
        // Schroeder風: 4本コムフィルタ + 2本オールパス
        int[] combs = {1557, 1617, 1491, 1422};
        double[] wet = new double[x.length];
        for (int c : combs) {
            int d = (int) (c * scale * sr / 44100.0);
            if (d < 1) d = 1;
            double[] buf = new double[d];
            int pos = 0;
            double lp = 0;
            for (int i = 0; i < x.length; i++) {
                double y = buf[pos];
                lp = lp * 0.7 + y * 0.3;
                buf[pos] = x[i] + lp * 0.78;
                wet[i] += y * 0.25;
                pos = (pos + 1) % d;
            }
        }
        int[] allpass = {225, 556};
        for (int a : allpass) {
            int d = (int) (a * scale * sr / 44100.0);
            if (d < 1) d = 1;
            double[] buf = new double[d];
            int pos = 0;
            for (int i = 0; i < wet.length; i++) {
                double buffered = buf[pos];
                double y = -wet[i] + buffered;
                buf[pos] = wet[i] + buffered * 0.5;
                wet[i] = y;
                pos = (pos + 1) % d;
            }
        }
        double mixAmt = 0.45 * amount;
        for (int i = 0; i < x.length; i++)
            x[i] = x[i] * (1 - mixAmt) + wet[i] * mixAmt;
    }

    static void applyFade(double[] x, int sr, double fadeInSec,
            double fadeOutSec) {
        int fi = (int) (fadeInSec * sr);
        for (int i = 0; i < fi && i < x.length; i++)
            x[i] *= (double) i / fi;
        int fo = (int) (fadeOutSec * sr);
        for (int i = 0; i < fo && i < x.length; i++)
            x[x.length - 1 - i] *= (double) i / fo;
    }

    static void normalize(double[] left, double[] right) {
        double peak = 0;
        for (int i = 0; i < left.length; i++)
            peak = Math.max(peak, Math.max(Math.abs(left[i]), Math.abs(right[i])));
        if (peak <= 0) return;
        double g = 0.89 / peak;
        for (int i = 0; i < left.length; i++) { left[i] *= g; right[i] *= g; }
    }

    /**
     * 36. 息継ぎマーカー: 1拍以上の休符の終わり（次のノート直前）に
     * 短い息ノイズを入れる。notes は開始拍順、bpm は実効BPM。
     */
    public static int addBreathMarkers(double[] mix, int sampleRate,
            List<Sdp.NoteData> notes, double bpm) {
        if (mix == null || bpm <= 0) return 0;
        double spb = 60.0 / bpm;
        Random rnd = new Random(42);
        int count = 0;
        double prevEnd = 0;
        boolean first = true;
        for (Sdp.NoteData n : notes) {
            double gap = n.beat - prevEnd;
            if (!first && gap >= 1.0) {
                double breathStartBeat = n.beat - 0.35;
                int start = (int) Math.round(breathStartBeat * spb * sampleRate);
                int len = (int) (0.3 * spb * sampleRate);
                double sm = 0;
                for (int i = 0; i < len; i++) {
                    int idx = start + i;
                    if (idx < 0 || idx >= mix.length) continue;
                    double t = (double) i / len;
                    double env = Math.sin(Math.PI * t);
                    sm = sm * 0.75 + (rnd.nextDouble() * 2 - 1) * 0.25;
                    mix[idx] += sm * 0.12 * env;
                }
                count++;
            }
            prevEnd = Math.max(prevEnd, n.beat + n.len);
            first = false;
        }
        return count;
    }
}
