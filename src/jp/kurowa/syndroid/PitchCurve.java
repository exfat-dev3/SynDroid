package jp.kurowa.syndroid;

import java.util.*;

/**
 * ノート単位のピッチベンド＋ビブラートを F0 カーブへ合成する純Javaロジック。
 * Android依存なし（デスクトップテスト対象）。
 */
public class PitchCurve {

    /** ベンド制御点。ratio はノート長に対する位置 0..1、cents は中心からのずれ。 */
    public static class BendPoint {
        public double ratio, cents;
        public BendPoint(double ratio, double cents) { this.ratio = ratio; this.cents = cents; }
    }

    /** ビブラート設定。デフォルトOFF。 */
    public static class Vibrato {
        public boolean on = false;
        public double depthCents = 35;   // 深さ
        public double periodMs = 175;    // 周期
        public double startPct = 25;     // 開始位置（ノート長に対する%）
        public double fadeInPct = 10;    // フェードイン（ノート長に対する%）
        public double fadeOutPct = 10;   // フェードアウト（ノート長に対する%）

        public void applyPreset() {
            on = true; depthCents = 35; periodMs = 175;
            startPct = 25; fadeInPct = 10; fadeOutPct = 10;
        }
        public Vibrato copy() {
            Vibrato v = new Vibrato();
            v.on = on; v.depthCents = depthCents; v.periodMs = periodMs;
            v.startPct = startPct; v.fadeInPct = fadeInPct; v.fadeOutPct = fadeOutPct;
            return v;
        }
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** ベンド制御点（ratio昇順前提）から ratio 位置の cents を線形補間。点が無ければ0。 */
    public static double bendCentsAt(List<BendPoint> points, double ratio) {
        if (points == null || points.isEmpty()) return 0;
        ratio = clamp(ratio, 0, 1);
        BendPoint first = points.get(0), last = points.get(points.size() - 1);
        if (ratio <= first.ratio) return first.cents;
        if (ratio >= last.ratio) return last.cents;
        for (int i = 1; i < points.size(); i++) {
            BendPoint a = points.get(i - 1), b = points.get(i);
            if (ratio <= b.ratio) {
                double span = b.ratio - a.ratio;
                if (span <= 0) return b.cents;
                double t = (ratio - a.ratio) / span;
                return a.cents + (b.cents - a.cents) * t;
            }
        }
        return last.cents;
    }

    /** ratio 位置のビブラート cents（正弦波、開始位置・フェード付き）。 */
    public static double vibratoCentsAt(Vibrato v, double ratio, double noteSec) {
        if (v == null || !v.on || v.depthCents == 0 || noteSec <= 0) return 0;
        double start = clamp(v.startPct, 0, 100) / 100.0;
        if (ratio < start) return 0;
        double env = 1;
        double fadeIn = clamp(v.fadeInPct, 0, 100) / 100.0;
        if (fadeIn > 0) env = Math.min(env, (ratio - start) / fadeIn);
        double fadeOut = clamp(v.fadeOutPct, 0, 100) / 100.0;
        if (fadeOut > 0) env = Math.min(env, (1 - ratio) / fadeOut);
        env = clamp(env, 0, 1);
        double periodSec = Math.max(0.02, v.periodMs / 1000.0);
        double t = (ratio - start) * noteSec;
        return v.depthCents * env * Math.sin(2 * Math.PI * t / periodSec);
    }

    /** ベンド＋ビブラート合成 cents。 */
    public static double centsAt(List<BendPoint> points, Vibrato v, double ratio, double noteSec) {
        return bendCentsAt(points, ratio) + vibratoCentsAt(v, ratio, noteSec);
    }

    /**
     * ポルタメント cents。前ノート音程との差 fromCents（前-現）から
     * 遷移時間 portMs の間に滑らかに（smoothstep）0 へ寄せる。
     * secSinceStart はノート本体開始からの秒（負なら遷移前＝fromCents のまま）。
     */
    public static double portamentoCentsAt(double fromCents, double secSinceStart,
            double portMs) {
        if (portMs <= 0 || fromCents == 0) return 0;
        double t = clamp(secSinceStart / (portMs / 1000.0), 0, 1);
        double smooth = t * t * (3 - 2 * t);
        return fromCents * (1 - smooth);
    }

    /** ベンド＋ビブラート＋ポルタメント合成 cents（可視化・レンダリング共通）。 */
    public static double centsAt(List<BendPoint> points, Vibrato v, double ratio,
            double noteSec, double fromCents, double portMs) {
        return centsAt(points, v, ratio, noteSec)
            + portamentoCentsAt(fromCents, ratio * noteSec, portMs);
    }

    /** 実効MIDI音程（小数）。prevMidi が NaN ならポルタメントなし。 */
    public static double effectiveMidi(int midi, List<BendPoint> points, Vibrato v,
            double ratio, double noteSec, double prevMidi, double portMs) {
        double fromCents = Double.isNaN(prevMidi) ? 0 : (prevMidi - midi) * 100.0;
        return midi + centsAt(points, v, ratio, noteSec, fromCents, portMs) / 100.0;
    }

    /**
     * エンジンへ渡す F0 カーブを作る。
     * sec はレンダリング開始からの秒（先行発声 preSec を含む）。
     * ratio はノート本体（preSec 以降）に対する位置。
     */
    public static FaveEngine.F0Curve curve(final double baseFreq,
            final List<BendPoint> points, final Vibrato vib,
            final double noteSec, final double preSec) {
        return curve(baseFreq, points, vib, noteSec, preSec, 0, 0);
    }

    /** ポルタメント付きカーブ。prevFreq<=0 または portMs<=0 でポルタメントなし。 */
    public static FaveEngine.F0Curve curve(final double baseFreq,
            final List<BendPoint> points, final Vibrato vib,
            final double noteSec, final double preSec,
            final double prevFreq, final double portMs) {
        // レンダリング中に編集されても壊れないようコピー
        final List<BendPoint> pts = new ArrayList<BendPoint>();
        if (points != null) for (BendPoint p : points) pts.add(new BendPoint(p.ratio, p.cents));
        Collections.sort(pts, new Comparator<BendPoint>() {
            public int compare(BendPoint a, BendPoint b) { return Double.compare(a.ratio, b.ratio); }
        });
        final Vibrato v = vib != null ? vib.copy() : new Vibrato();
        return new FaveEngine.F0Curve() {
            public double at(double sec) {
                double ratio = noteSec > 0 ? clamp((sec - preSec) / noteSec, 0, 1) : 0;
                double fromCents = prevFreq > 0 && baseFreq > 0
                    ? 1200.0 * Math.log(prevFreq / baseFreq) / Math.log(2) : 0;
                double cents = centsAt(pts, v, ratio, noteSec)
                    + portamentoCentsAt(fromCents, sec - preSec, portMs);
                return baseFreq * Math.pow(2, cents / 1200.0);
            }
        };
    }
}
