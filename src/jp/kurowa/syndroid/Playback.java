package jp.kurowa.syndroid;

/**
 * 再生速度とメトロノーム（Android依存なし、テスト対象）。
 * 再生速度はピッチを変えずテンポ（BPM換算）だけを変える。
 */
public class Playback {
    public static final double[] SPEEDS = {0.5, 0.75, 1.0, 1.25, 1.5};

    /** 選択肢に最も近い速度へ正規化する（不正値は1.0） */
    public static double normalizeSpeed(double speed) {
        if (Double.isNaN(speed) || speed <= 0) return 1.0;
        double best = 1.0, bestDiff = Double.MAX_VALUE;
        for (double s : SPEEDS) {
            double d = Math.abs(s - speed);
            if (d < bestDiff) { bestDiff = d; best = s; }
        }
        return best;
    }

    public static String speedLabel(double speed) {
        double s = normalizeSpeed(speed);
        if (s == Math.floor(s)) return (long) s + ".0x";
        return s + "x";
    }

    /**
     * ストリーミング再生用AudioTrackのバッファサイズ（バイト）。
     * minBufferSize は必ず実際のチャンネル構成（ステレオ）で取得した
     * 値を渡すこと。モノラル用の最小値をステレオに使うと環境によって
     * 最小値を下回り、AudioTrackが未初期化のまま無音になる。
     * 余裕を持って最小値の2倍・最低64KBを確保する。
     */
    public static int streamBufferBytes(int minBufferSize) {
        if (minBufferSize <= 0) return 65536;
        return Math.max(minBufferSize * 2, 65536);
    }

    // 表現レーン（DYN/VEL）の値変換
    public static final double DYN_MAX = 150, VEL_MAX = 200;
    public static double laneValueFromY(double y, double height, double max) {
        if (height <= 0) return 0;
        double ratio = 1 - y / height;
        return Math.max(0, Math.min(max, ratio * max));
    }
    public static double laneYFromValue(double value, double height, double max) {
        if (max <= 0) return height;
        double ratio = Math.max(0, Math.min(1, value / max));
        return height * (1 - ratio);
    }

    /**
     * メトロノームのクリックをミックスへ加算する（再生専用、WAV書き出しには使わない）。
     * 小節頭は高音（2000Hz）、それ以外の拍は低音（1200Hz）。
     * bpm は再生速度適用後の実効BPM。
     */
    public static void addMetronomeClicks(double[] mix, int sampleRate,
            double bpm, int beatsPerBar, double totalBeat) {
        if (mix == null || bpm <= 0 || totalBeat <= 0) return;
        int bar = beatsPerBar > 0 ? beatsPerBar : 4;
        double spb = 60.0 / bpm;
        int clickLen = (int) (0.03 * sampleRate);
        for (long beat = 0; beat < Math.ceil(totalBeat); beat++) {
            int start = (int) Math.round(beat * spb * sampleRate);
            if (start >= mix.length) break;
            double freq = beat % bar == 0 ? 2000 : 1200;
            double amp = beat % bar == 0 ? 0.4 : 0.28;
            for (int i = 0; i < clickLen && start + i < mix.length; i++) {
                double t = (double) i / sampleRate;
                double env = Math.exp(-t / 0.008)
                    * (1 - Math.exp(-t / 0.0005));
                mix[start + i] += Math.sin(2 * Math.PI * freq * t) * amp * env;
            }
        }
    }
}
