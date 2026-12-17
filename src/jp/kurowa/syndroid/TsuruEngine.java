package jp.kurowa.syndroid;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * TSURU エンジン: delta-kimigatame/tsuru (MIT) の標準エンジンが使う
 * WORLD 方式（F0推定 → スペクトル包絡推定 → 非周期性指標 →
 * ボコーダ合成）を純Javaで実装したもの。Fave（OLA伸縮＋フォルマント
 * フィルタ）とは合成方式が異なる第二の内蔵エンジン。Android依存なし。
 *
 * 解析: フレーム毎にケプストラム平滑化でスペクトル包絡（CheapTrick相当の
 * 簡易版）と、倍音ピーク/谷の比から帯域別非周期性指標（D4C相当の簡易版）
 * を求め、サンプル単位でLRUキャッシュする。
 * 合成: パルス列＋ノイズ励振を最小位相フィルタ（包絡）へ通し
 * overlap-add する WORLD 合成相当の処理。
 */
public class TsuruEngine {
    public static final int SR = FaveEngine.SR;
    static final int FFT = 1024, HOP = 128, AN_HOP = 256, BINS = FFT / 2 + 1;
    static final double[] BAND_EDGES =
        {0, 1000, 2000, 3000, 4000, 6000, 8000, 12000, SR / 2.0};
    static final int BANDS = BAND_EDGES.length - 1;
    // 合成側の群遅延補正（サンプル）。最小位相フィルタと窓の平滑化で
    // 母音の頭が遅れる分を、包絡参照位置を進めて合わせる。
    static final double ADVANCE = -220;

    // ---------- 解析キャッシュ（LRU） ----------
    static class Analysis {
        float[][] env;    // [frame][bin] スペクトル包絡（線形振幅）
        float[][] ap;     // [frame][band] 非周期性 0..1
        double[] f0;      // [frame] 解析F0（0=無声）
        int frames;
    }
    private static final Map<Long, Analysis> CACHE =
        new LinkedHashMap<Long, Analysis>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(
                    Map.Entry<Long, Analysis> e) { return size() > 12; }
        };
    public static synchronized int cacheSize() { return CACHE.size(); }
    public static synchronized void clearCache() { CACHE.clear(); }

    static long contentKey(double[] x, double frqAvg) {
        long h = x.length * 1000003L + (long)(frqAvg * 100);
        for (int i = 0; i < x.length; i += 997)
            h = h * 31 + (long)(x[i] * 1e6);
        if (x.length > 0) h = h * 31 + (long)(x[x.length - 1] * 1e6);
        return h;
    }

    static double clamp(double v, double lo, double hi) {
        return FaveEngine.clamp(v, lo, hi);
    }

    /** frq（256サンプル周期）から任意位置のF0を補間 */
    static double frqAt(FaveEngine.Frq frq, double samplePos) {
        if (frq == null || frq.frq.length == 0) return 0;
        double pos = samplePos / 256.0;
        int i = (int)Math.floor(pos);
        if (i < 0) return frq.frq[0];
        if (i >= frq.frq.length - 1) return frq.frq[frq.frq.length - 1];
        double a = frq.frq[i], b = frq.frq[i + 1], f = pos - i;
        if (a > 0 && b > 0) return Math.exp(Math.log(a) * (1 - f) + Math.log(b) * f);
        return a > 0 ? a : b;
    }

    /** ケプストラム平滑化によるスペクトル包絡（log振幅→平滑化log振幅） */
    static double[] cepstralEnvelope(double[] mag, double f0, double sFlag) {
        double[] re = new double[FFT], im = new double[FFT];
        double floor = 1e-7;
        for (int i = 0; i < BINS; i++) {
            double v = Math.log(Math.max(mag[i], floor));
            re[i] = v;
            if (i > 0 && i < FFT / 2) re[FFT - i] = v;
        }
        FaveEngine.fftInPlace(re, im, true);   // 実ケプストラム
        double period = f0 > 0 ? SR / f0 : 200;
        // 包絡の滑らかさ: s が大きいほど低ケフレンシーのみ残す
        // 倍音構造（周期ピーク）を残さないよう、周期より十分小さい
        // ケフレンシーだけ残す。s が大きいほど滑らかにする。
        double q0 = period * (0.22 - 0.14 * clamp(sFlag, 0, 100) / 100.0);
        q0 = clamp(q0, 6, 48);
        for (int q = 0; q < FFT; q++) {
            int d = Math.min(q, FFT - q);
            double w = Math.exp(-(d * d) / (2 * q0 * q0));
            re[q] *= w; im[q] *= w;
        }
        FaveEngine.fftInPlace(re, im, false);
        double[] env = new double[BINS];
        for (int i = 0; i < BINS; i++) env[i] = Math.exp(clamp(re[i], -16, 8));
        return env;
    }

    /** 帯域別非周期性: 倍音ピーク振幅と倍音間（谷）振幅の比 */
    static float[] aperiodicity(double[] mag, double f0) {
        float[] ap = new float[BANDS];
        if (!(f0 > 0)) {
            for (int b = 0; b < BANDS; b++) ap[b] = 1f;
            return ap;
        }
        double binHz = (double)SR / FFT;
        for (int b = 0; b < BANDS; b++) {
            double lo = BAND_EDGES[b], hi = BAND_EDGES[b + 1];
            double peak = 0, valley = 0; int cnt = 0;
            for (double f = Math.ceil(lo / f0) * f0; f < hi; f += f0) {
                if (f < f0 * 0.9) continue;
                int pi = (int)Math.round(f / binHz);
                int vi = (int)Math.round((f + f0 / 2) / binHz);
                if (pi >= BINS || vi >= BINS) break;
                peak += Math.max(mag[pi],
                    Math.max(mag[Math.max(0, pi - 1)], mag[Math.min(BINS - 1, pi + 1)]));
                valley += mag[vi];
                cnt++;
            }
            if (cnt == 0 || peak <= 0) {
                // 帯域内に倍音が無い高域は非周期寄り
                ap[b] = (float)clamp(0.35 + 0.1 * b, 0, 1);
            } else {
                double ratio = valley / peak;
                ap[b] = (float)clamp(Math.sqrt(ratio) * 0.9, 0.02, 1);
            }
        }
        return ap;
    }

    static Analysis analyze(double[] input, FaveEngine.Frq frq, double sFlag) {
        long key = contentKey(input, frq != null ? frq.avg : 0)
            + (long)(sFlag * 7);
        synchronized (CACHE) {
            Analysis hit = CACHE.get(key);
            if (hit != null) return hit;
        }
        int frames = Math.max(1, (int)Math.ceil((double)input.length / AN_HOP) + 1);
        Analysis an = new Analysis();
        an.frames = frames;
        an.env = new float[frames][BINS];
        an.ap = new float[frames][BANDS];
        an.f0 = new double[frames];
        double[] window = new double[FFT];
        for (int i = 0; i < FFT; i++)
            window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT);
        double[] re = new double[FFT], im = new double[FFT];
        for (int fr = 0; fr < frames; fr++) {
            int center = fr * AN_HOP;
            double f0 = frqAt(frq, center);
            an.f0[fr] = f0;
            for (int i = 0; i < FFT; i++) {
                int idx = center - FFT / 2 + i;
                re[i] = ((idx >= 0 && idx < input.length) ? input[idx] : 0) * window[i];
                im[i] = 0;
            }
            FaveEngine.fftInPlace(re, im, false);
            double[] mag = new double[BINS];
            for (int i = 0; i < BINS; i++) mag[i] = Math.hypot(re[i], im[i]);
            double[] env = cepstralEnvelope(mag, f0 > 0 ? f0
                : (frq != null && frq.avg > 0 ? frq.avg : 220), sFlag);
            for (int i = 0; i < BINS; i++) an.env[fr][i] = (float)env[i];
            an.ap[fr] = aperiodicity(mag, f0);
        }
        synchronized (CACHE) { CACHE.put(key, an); }
        return an;
    }

    /** 解析フレーム列から任意サンプル位置の包絡/APを線形補間 */
    static void interpFrame(Analysis an, double samplePos,
            double[] envOut, double[] apOut) {
        double pos = clamp(samplePos / AN_HOP, 0, an.frames - 1);
        int i = (int)Math.floor(pos);
        int j = Math.min(an.frames - 1, i + 1);
        double f = pos - i;
        for (int b = 0; b < BINS; b++)
            envOut[b] = an.env[i][b] * (1 - f) + an.env[j][b] * f;
        for (int b = 0; b < BANDS; b++)
            apOut[b] = an.ap[i][b] * (1 - f) + an.ap[j][b] * f;
    }
    static double f0At(Analysis an, double samplePos) {
        double pos = clamp(samplePos / AN_HOP, 0, an.frames - 1);
        int i = (int)Math.floor(pos);
        int j = Math.min(an.frames - 1, i + 1);
        double a = an.f0[i], b = an.f0[j], f = pos - i;
        if (a > 0 && b > 0) return Math.exp(Math.log(a) * (1 - f) + Math.log(b) * f);
        return a > 0 ? a : b;
    }
    static int bandOf(double freq) {
        for (int b = 0; b < BANDS; b++)
            if (freq < BAND_EDGES[b + 1]) return b;
        return BANDS - 1;
    }

    static double[] irfft(double[] spec) {
        double[] re = new double[FFT], im = new double[FFT];
        for (int i = 0; i < BINS; i++) { re[i] = spec[i * 2]; im[i] = spec[i * 2 + 1]; }
        for (int i = 1; i < FFT / 2; i++) { re[FFT - i] = re[i]; im[FFT - i] = -im[i]; }
        FaveEngine.fftInPlace(re, im, true);
        return re;
    }

    static double srcPos(double out, int outputFixed, double velocityRate,
            int inputFixed, double effStretch, int inputLen, int inStretch) {
        double pos = out < outputFixed ? out / velocityRate
            : inputFixed + (out - outputFixed) / effStretch;
        if (pos >= inputLen && inStretch > HOP)
            pos = inputFixed + (pos - inputFixed) % inStretch;
        return clamp(pos, 0, Math.max(0, inputLen - 1));
    }

    /**
     * 1ノート分を合成する。引数は FaveEngine.render と同じ。
     */
    public static double[] render(double[] input, FaveEngine.Frq frq, Params p,
            double targetMs, double fixedMs, double bpm,
            FaveEngine.F0Curve curve) {
        p = p.copy(); p.clampAll();
        if (frq == null || p.forceYin) frq = FaveEngine.analyzeYin(input);
        Analysis an = analyze(input, frq, p.s);
        int targetFrames = Math.max(1, (int)Math.floor(targetMs / 1000 * SR));
        double velocityRate = Math.pow(2, (100 - p.velocity) / 100);
        int inputFixed = Math.min(input.length,
            Math.max(0, (int)Math.round(fixedMs / 1000 * SR)));
        int outputFixed = (int)Math.ceil(inputFixed * velocityRate);
        int inStretch = input.length - inputFixed;
        int outStretch = targetFrames - outputFixed;
        double stretchRate = inStretch > 0 ? (double)outStretch / inStretch : 1;
        double effStretch = stretchRate < 1 ? 1 : stretchRate;

        // 出力サンプル位置 → 原音サンプル位置（伸縮区間はループ）
        // 励振生成（パルス列＋ノイズ）と包絡参照で共通に使う

        // 合成: 倍音（位相連続の正弦波群）＋帯域APで重み付けしたノイズ。
        // 包絡は解析フレーム中心を基準に補間し、窓の未来漏れ分だけ
        // 参照位置を遅らせて（ADVANCE<0）タイミングを合わせる。
        double warp = Math.pow(2, (-clamp(p.g, -100, 100) / 100) * 0.5)
            * p.formantScale;
        double breath = clamp((p.B - 50) / 50.0, -1, 1);
        double binHz = (double)SR / FFT;
        int nFrames = targetFrames / HOP + 2;
        // フレーム毎の倍音振幅（最大64倍音）とノイズ用包絡を先に作る
        final int MAXH = 64;
        double[][] harmAmp = new double[nFrames][MAXH];
        double[] frameF0 = new double[nFrames];
        boolean[] frameVoiced = new boolean[nFrames];
        double[][] noiseEnv = new double[nFrames][BINS];
        double[] env = new double[BINS], ap = new double[BANDS];
        double[] gainTable = new double[BINS];
        for (int i = 0; i < BINS; i++)
            gainTable[i] = p.noFormant ? 1.0
                : FaveEngine.openingGain(i, p.O) * FaveEngine.tensionGain(i, p.T)
                * FaveEngine.sharpGain(i, p.S) * FaveEngine.brightnessGain(i, p.b)
                * FaveEngine.highCutGain(i, p.H) * FaveEngine.breathGain(i, p.B)
                * FaveEngine.breathToneAtt(i, p.B);
        for (int fr = 0; fr < nFrames; fr++) {
            int center = fr * HOP;
            double sp = srcPos(Math.max(0, center) + ADVANCE,
                outputFixed, velocityRate, inputFixed, effStretch,
                input.length, inStretch);
            interpFrame(an, sp, env, ap);
            double[] warped = p.noFormant ? null
                : FaveEngine.warpEnvelope(env, warp);
            double envMax = 0;
            if (warped != null)
                for (double v : warped) envMax = Math.max(envMax, v);
            double sec = (double)center / SR;
            double f0 = curve.at(sec) * Math.pow(2, p.t / 1200);
            if (p.w > 0) {
                double stepMs = 1000.0 / SR;
                f0 *= Math.pow(2, (2 * (Math.sin(center * 3 * stepMs / 2) * p.w)) / 100 / 12);
            }
            double inF0 = f0At(an, sp);
            if (p.modulation != 0 && frq.avg > 0 && inF0 > 0)
                f0 *= Math.pow(inF0 / frq.avg, p.modulation / 100);
            frameF0[fr] = f0;
            frameVoiced[fr] = inF0 > 0 && f0 > 0;
            for (int i = 0; i < BINS; i++) {
                double h = p.noFormant ? 1.0
                    : warped[i] / Math.max(envMax, 1e-9);
                h *= gainTable[i];
                double apBand = clamp(ap[bandOf(i * binHz)] + breath * 0.35, 0, 1);
                noiseEnv[fr][i] = h * Math.sqrt(apBand);
                if (i < MAXH) {
                    double hf = f0 * (i + 1);
                    if (frameVoiced[fr] && hf < SR / 2.0) {
                        double pos = hf / binHz;
                        int bi = (int)Math.floor(pos);
                        double bf = pos - bi;
                        double hv = bi >= BINS - 1 ? h
                            : (p.noFormant ? 1.0
                                : (warped[bi] * (1 - bf) + warped[bi + 1] * bf)
                                    / Math.max(envMax, 1e-9));
                        hv *= gainTable[Math.min(BINS - 1,
                            (int)Math.round(pos))];
                        double apH = clamp(ap[bandOf(hf)] + breath * 0.35, 0, 1);
                        harmAmp[fr][i] = hv * Math.sqrt(Math.max(0, 1 - apH))
                            / (i + 1);
                    }
                }
            }
        }
        double[] out = new double[targetFrames];
        double[] phase = new double[MAXH];
        for (int k = 0; k < MAXH; k++) phase[k] = (k * 0.7) % 1.0;
        // 高速化用サインテーブル
        final int SIN_N = 8192;
        double[] sinTab = new double[SIN_N + 1];
        for (int i = 0; i <= SIN_N; i++)
            sinTab[i] = Math.sin(2 * Math.PI * i / SIN_N);
        for (int i = 0; i < targetFrames; i++) {
            double fpos = (double)i / HOP;
            int fr = Math.min(nFrames - 2, (int)Math.floor(fpos));
            double ff = fpos - fr;
            double f0 = frameF0[fr] * (1 - ff) + frameF0[fr + 1] * ff;
            if (!frameVoiced[fr] && !frameVoiced[fr + 1]) continue;
            double s = 0;
            for (int k = 0; k < MAXH; k++) {
                double hf = f0 * (k + 1);
                if (hf >= 9000) break;
                double amp = harmAmp[fr][k] * (1 - ff) + harmAmp[fr + 1][k] * ff;
                if (amp <= 0) continue;
                phase[k] += hf / SR;
                if (phase[k] >= 1) phase[k] -= Math.floor(phase[k]);
                double tp = phase[k] * SIN_N;
                int ti = (int)tp;
                s += amp * (sinTab[ti] + (sinTab[ti + 1] - sinTab[ti]) * (tp - ti));
            }
            out[i] = s * 0.5;
        }
        // ノイズ成分: 包絡×APで整形してOLA
        Random rnd = new Random(contentKey(input, frq.avg));
        double[] noise = new double[targetFrames + FFT];
        for (int i = 0; i < noise.length; i++) noise[i] = rnd.nextGaussian() * 0.5;
        double[] window = new double[FFT];
        for (int i = 0; i < FFT; i++)
            window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT);
        double[] winSum = new double[targetFrames];
        for (int fr = 0; fr < nFrames; fr += 2) {
            int start = fr * HOP - FFT / 2;
            double[] re = new double[FFT], im = new double[FFT];
            for (int i = 0; i < FFT; i++) {
                int idx = start + i;
                re[i] = ((idx >= 0 && idx < noise.length) ? noise[idx] : 0) * window[i];
            }
            FaveEngine.fftInPlace(re, im, false);
            double[] spec = new double[2 * BINS];
            for (int i = 0; i < BINS; i++) {
                double m = noiseEnv[fr][i] * 0.35;
                spec[i * 2] = re[i] * m;
                spec[i * 2 + 1] = im[i] * m;
            }
            spec[1] = 0;
            if (FFT + 1 < spec.length) spec[FFT + 1] = 0;
            double[] frame = irfft(spec);
            for (int i = 0; i < FFT; i++) {
                int pos = start + i;
                if (pos >= 0 && pos < targetFrames) {
                    out[pos] += frame[i];
                    winSum[pos] += window[i];
                }
            }
        }
        for (int i = 0; i < targetFrames; i++)
            if (winSum[i] > 0.5) out[i] /= Math.max(1, winSum[i]);
        double[] corrected = FaveEngine.ampCorrect(out, frq.amp,
            inputFixed, outputFixed, velocityRate, effStretch);
        return FaveEngine.peakCompress(corrected, p.P, p.intensity);
    }
}
