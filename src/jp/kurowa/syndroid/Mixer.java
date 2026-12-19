package jp.kurowa.syndroid;

/**
 * 簡易ミキサー/マスタリング（Android依存なし、テスト対象）。
 * 伴奏ミックス・コンプレッサー/リミッター・ディエッサー・ステム。
 */
public class Mixer {
    public static class Settings {
        public double vocalVol = 1.0;
        public double accompVol = 0.8;
        public double guideVol = 0.8;
        public double metroVol = 1.0;
        public double accompOffsetSec = 0;   // 正で伴奏を遅らせる
        public boolean accompOn = true;
        public double compressor = 0;        // 0..1
        public double limiterCeiling = 0.98; // 0.5..1
        public boolean limiterOn = true;
        public double deesser = 0;           // 0..1
        public void sanitize() {
            vocalVol = clamp(vocalVol, 0, 1.5, 1);
            accompVol = clamp(accompVol, 0, 1.5, 0.8);
            guideVol = clamp(guideVol, 0, 1.5, 0.8);
            metroVol = clamp(metroVol, 0, 1.5, 1);
            if (Double.isNaN(accompOffsetSec)) accompOffsetSec = 0;
            accompOffsetSec = Math.max(-10, Math.min(10, accompOffsetSec));
            compressor = clamp(compressor, 0, 1, 0);
            deesser = clamp(deesser, 0, 1, 0);
            limiterCeiling = clamp(limiterCeiling, 0.5, 1.0, 0.98);
        }
        static double clamp(double v, double lo, double hi, double def) {
            if (Double.isNaN(v)) return def;
            return Math.max(lo, Math.min(hi, v));
        }
    }

    /** モノラル伴奏をステレオへミックス（offsetSec正で遅延、負で頭出し） */
    public static void mixAccompMono(double[] left, double[] right,
            double[] accomp, int sampleRate, double volume,
            double offsetSec) {
        if (accomp == null || volume == 0) return;
        int offset = (int) Math.round(offsetSec * sampleRate);
        for (int i = 0; i < accomp.length; i++) {
            int pos = i + offset;
            if (pos < 0) continue;
            if (pos >= left.length) break;
            double v = accomp[i] * volume;
            left[pos] += v;
            right[pos] += v;
        }
    }
    /** ステレオ伴奏をミックス */
    public static void mixAccompStereo(double[] left, double[] right,
            double[] accL, double[] accR, int sampleRate, double volume,
            double offsetSec) {
        if (accL == null || volume == 0) return;
        int offset = (int) Math.round(offsetSec * sampleRate);
        int len = Math.min(accL.length, accR != null ? accR.length : accL.length);
        for (int i = 0; i < len; i++) {
            int pos = i + offset;
            if (pos < 0) continue;
            if (pos >= left.length) break;
            left[pos] += accL[i] * volume;
            right[pos] += (accR != null ? accR[i] : accL[i]) * volume;
        }
    }
    /** 伴奏だけのステム（指定長・オフセット適用） */
    public static double[][] accompStem(double[] accL, double[] accR,
            int length, int sampleRate, double volume, double offsetSec) {
        double[] l = new double[length], r = new double[length];
        mixAccompStereo(l, r, accL, accR, sampleRate, volume, offsetSec);
        return new double[][]{l, r};
    }
    /** 長さを伴奏込みで必要な長さへ伸ばす（ボーカル長と伴奏終わりの大きい方） */
    public static int mixLength(int vocalLen, int accompLen,
            int sampleRate, double offsetSec) {
        int accEnd = accompLen + (int) Math.round(offsetSec * sampleRate);
        return Math.max(vocalLen, Math.max(0, accEnd));
    }

    /** コンプレッサー: amount 0..1（閾値-18dB相当、レシオ最大4:1、メイクアップ付き） */
    public static void compress(double[] x, int sampleRate, double amount) {
        if (amount <= 0) return;
        double threshold = 0.25;
        double ratio = 1 + amount * 3;
        double attack = Math.exp(-1.0 / (0.003 * sampleRate));
        double release = Math.exp(-1.0 / (0.12 * sampleRate));
        double env = 0;
        double makeup = 1 + amount * 0.5;
        for (int i = 0; i < x.length; i++) {
            double a = Math.abs(x[i]);
            double coef = a > env ? attack : release;
            env = coef * env + (1 - coef) * a;
            double gain = 1;
            if (env > threshold) {
                double over = env / threshold;
                double reduced = Math.pow(over, 1.0 / ratio - 1);
                gain = 1 + (reduced - 1) * amount;
            }
            x[i] *= gain * makeup;
        }
    }
    /** リミッター: ceilingを超えないようソフトに抑える */
    public static void limit(double[] x, double ceiling) {
        if (ceiling <= 0) ceiling = 0.98;
        for (int i = 0; i < x.length; i++) {
            double v = x[i];
            double a = Math.abs(v);
            if (a > ceiling) {
                // tanh系ソフトクリップで天井に漸近
                double over = (a - ceiling) / ceiling;
                double shaped = ceiling
                    + (1 - ceiling) * Math.tanh(over * 2) * 0.9;
                x[i] = Math.signum(v) * Math.min(shaped, 0.999);
            }
        }
    }
    /** ディエッサー簡易: 高域（差分）が大きい区間だけ高域成分を抑える */
    public static void deess(double[] x, int sampleRate, double amount) {
        if (amount <= 0 || x.length < 2) return;
        double alpha = 1 - Math.exp(-2 * Math.PI * 5000 / sampleRate);
        double lp = 0, env = 0;
        double attack = Math.exp(-1.0 / (0.001 * sampleRate));
        double release = Math.exp(-1.0 / (0.05 * sampleRate));
        for (int i = 0; i < x.length; i++) {
            lp += alpha * (x[i] - lp);
            double high = x[i] - lp;
            double a = Math.abs(high);
            double coef = a > env ? attack : release;
            env = coef * env + (1 - coef) * a;
            double threshold = 0.08;
            double reduction = 0;
            if (env > threshold)
                reduction = Math.min(0.85,
                    (env - threshold) / threshold * 0.5) * amount;
            x[i] = lp + high * (1 - reduction);
        }
    }
    /** ステレオへマスタリング一式（ディエッサー→コンプ→リミッター） */
    public static void master(double[] left, double[] right,
            int sampleRate, Settings s) {
        if (s.deesser > 0) {
            deess(left, sampleRate, s.deesser);
            deess(right, sampleRate, s.deesser);
        }
        if (s.compressor > 0) {
            compress(left, sampleRate, s.compressor);
            compress(right, sampleRate, s.compressor);
        }
        if (s.limiterOn) {
            limit(left, s.limiterCeiling);
            limit(right, s.limiterCeiling);
        }
    }
    public static double peak(double[] x) {
        double p = 0;
        for (double v : x) p = Math.max(p, Math.abs(v));
        return p;
    }
    public static double rms(double[] x) {
        if (x.length == 0) return 0;
        double s = 0;
        for (double v : x) s += v * v;
        return Math.sqrt(s / x.length);
    }
}
