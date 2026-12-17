package jp.kurowa.syndroid;

/**
 * 録音波形から oto.ini の原音設定を自動推定する純Javaロジック（テスト対象）。
 * フレームRMSとゼロ交差率から、発声開始・子音部・母音安定部・発声終了を推定する。
 */
public class OtoEstimator {
    public static class Result {
        public double leftMs;        // 左ブランク
        public double consonantMs;   // 子音部（固定範囲）
        public double rightMs;       // 右ブランク（負値 = 左からの長さ）
        public double preutteranceMs;// 先行発声
        public double overlapMs;     // オーバーラップ
        public double onsetMs;       // 推定発声開始
        public double vowelMs;       // 推定母音開始
        public double endMs;         // 推定発声終了
    }

    /**
     * @param samples モノラル波形（-1..1）
     * @param sr サンプルレート
     */
    public static Result estimate(double[] samples, int sr) {
        Result r = new Result();
        double durMs = samples.length * 1000.0 / sr;
        if (samples.length == 0) {
            r.rightMs = -10;
            return r;
        }
        int frame = Math.max(1, sr / 200);       // 5ms
        int frames = Math.max(1, samples.length / frame);
        double[] rms = new double[frames];
        double[] zcr = new double[frames];
        double peak = 0;
        for (int f = 0; f < frames; f++) {
            double sum = 0; int cross = 0;
            int start = f * frame;
            int end = Math.min(samples.length, start + frame);
            for (int i = start; i < end; i++) {
                sum += samples[i] * samples[i];
                if (i > start && (samples[i] >= 0) != (samples[i - 1] >= 0)) cross++;
            }
            rms[f] = Math.sqrt(sum / Math.max(1, end - start));
            zcr[f] = (double) cross / Math.max(1, end - start);
            peak = Math.max(peak, rms[f]);
        }
        double frameMs = frame * 1000.0 / sr;
        if (peak < 1e-4) {   // ほぼ無音
            r.leftMs = 0; r.consonantMs = 50; r.rightMs = -durMs;
            r.preutteranceMs = 50; r.overlapMs = 25;
            r.endMs = durMs;
            return r;
        }
        double thresh = Math.max(peak * 0.08, 0.004);
        int onsetF = 0;
        while (onsetF < frames && rms[onsetF] < thresh) onsetF++;
        int endF = frames - 1;
        while (endF > onsetF && rms[endF] < thresh) endF--;
        double onsetMs = onsetF * frameMs;
        double endMs = Math.min(durMs, (endF + 1) * frameMs);

        // 母音開始: 発声開始以降で、音量が十分大きくゼロ交差率が低い
        // （有声音らしい）フレームが続く最初の位置。
        // 子音ノイズはゼロ交差率が高く、母音は低いことで区別する。
        int vowelF = -1;
        for (int f = onsetF; f < frames; f++) {
            if (rms[f] < peak * 0.35 || zcr[f] > 0.18) continue;
            boolean sustained = true;
            for (int k = 1; k <= 3 && f + k < frames; k++) {
                if (rms[f + k] < peak * 0.25 || zcr[f + k] > 0.25) {
                    sustained = false; break;
                }
            }
            if (sustained) { vowelF = f; break; }
        }
        double vowelMs;
        if (vowelF >= 0) {
            vowelMs = vowelF * frameMs;
        } else {
            // 見つからなければ最大音量フレームを母音開始とみなす
            int peakF = onsetF;
            for (int f = onsetF; f < frames; f++)
                if (rms[f] > rms[peakF]) peakF = f;
            vowelMs = peakF * frameMs;
        }
        // 母音のみの録音（子音なし）では発声開始≒母音開始になる
        vowelMs = Math.max(onsetMs, Math.min(vowelMs, endMs));

        double leftMs = Math.max(0, onsetMs - 10);
        double preMs = Math.max(10, vowelMs - leftMs);
        r.onsetMs = onsetMs;
        r.vowelMs = vowelMs;
        r.endMs = endMs;
        r.leftMs = round(leftMs);
        r.consonantMs = round(Math.max(20, preMs + 20));
        r.rightMs = -round(Math.max(50, endMs - leftMs));
        r.preutteranceMs = round(preMs);
        r.overlapMs = round(Math.max(5, preMs * 0.5));
        return r;
    }

    static double round(double v) { return Math.round(v); }

    /** oto.ini の1行を作る */
    public static String otoLine(String fileName, String alias, Result r) {
        return fileName + "=" + alias + ","
            + fmt(r.leftMs) + "," + fmt(r.consonantMs) + "," + fmt(r.rightMs)
            + "," + fmt(r.preutteranceMs) + "," + fmt(r.overlapMs);
    }
    static String fmt(double v) {
        return String.valueOf(Math.round(v));
    }
}
