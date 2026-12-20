package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FSyn エンジン: 速さ優先の第三の内蔵エンジン（v2.3.0向け、純Java、
 * Android依存なし）。
 *
 * 方式: PSOLA（ピッチ同期グレイン重畳）＋解析キャッシュ。
 * - 解析（初回のみ）: frq/YINのF0からピッチマーク列（波形ピークへ
 *   スナップ済み）、フレームF0、振幅包絡、float化した原音を作り、
 *   内容ハッシュをキーにLRUキャッシュする（上限: 24件かつ約32MB。
 *   上限を超える巨大サンプルはキャッシュせずその場で使うだけ）。
 *   フラグや音程・長さが変わっても解析は再利用できるので、
 *   再レンダリングは合成のみで済む。Gフラグ（forceYin）/frq無しの
 *   ときはYIN結果もキャッシュに入る。
 * - 合成: 出力ピッチ周期ごとに、原音の1周期ぶん（×s係数）の
 *   Hann窓グレインを重ねる。グレインは原音そのものなので
 *   フォルマントはピッチシフトしても保持される（声が細くならない）。
 *   FFTは一切回さない。フラグEQが中立（デフォルト）ならEQ処理自体を
 *   スキップし、EQが要るときも時間領域バイカッド数段で済ませる。
 * - g/formantScale/N（フォルマント移動）はグレインの読み出し速度
 *   （warp）で実現する。読み出しを速くするとフォルマントが上がり、
 *   グレイン間隔（=ピッチ）は別に決まるので音程は変わらない。
 * - 無声部（子音・息）は固定長グレインのOLAで時間伸縮のみ行い、
 *   ピッチは付けない（Faveの固定区間無声部と同挙動）。
 * - 振幅補正とピークコンプはFaveEngineのものを共用するので、
 *   音量感・P・intensityの効きはFaveと揃う。
 *
 * 統合方法（親向け）:
 * - エンジンID案: "fsyn"（Sde側は既存流儀に合わせ
 *   FSYN_ID = "fsyn-builtin"、type = "fsyn"、表示名
 *   "FSyn (高速)" を推奨。本クラスの ENGINE_ID / DISPLAY_NAME 参照）。
 * - 入口は FaveEngine.render / TsuruEngine.render と完全同一:
 *     FSynEngine.render(seg, frq, params, targetMs, fixedMs, bpm, curve)
 *   なので NoteEditActivity の三項分岐を
 *   isTsuru() ? Tsuru : isFsyn() ? FSyn : Fave に広げるだけでよい。
 * - Sde.parse は type "lisyn" 以外を拒否するので、.sde で fsyn を
 *   受け付ける場合はそちらの許可リスト追加が別途必要（内蔵選択のみ
 *   なら不要）。
 * - キャッシュはプロセス内static。音源切替で消す必要はない
 *   （内容ハッシュキー＋LRU上限）。明示的に消すなら clearCache()。
 * - test.sh の PURE リストへ FSynEngine を足すとデスクトップ
 *   テスト対象になる。
 *
 * フラグ対応表（Params経由。未知フラグはParams側で無視され、
 * 本エンジンも未知値で落ちない）:
 *   g   ○ 包絡ワープ相当（グレイン読み出し速度。符号・量はFaveと
 *         同じ式 warp = 2^(-g/100*0.5) * formantScale）
 *   B   ○ 息っぽさ（EQ近似＋B>50で高域ノイズ付加。FaveのFFT版と
 *         完全同一ではないが方向と量は合わせた）
 *   O   ○ 開口度（低域シェルフ近似。Mo別名もParams側で解決）
 *   T   ○ 張り（1.5kHzピークEQ近似。Mt別名同上）
 *   S   ○ 明瞭感（高域シェルフ近似。ME別名同上）
 *   b   ○ 明るさ（低/高シェルフのティルト近似）
 *   H   ○ 8kHz以上カット（高域シェルフ近似）
 *   t   ○ 音高cent（Faveと同じ式）
 *   P   ○ ピークコンプ（Fave共用）
 *   w   ○ グロウル（Faveと同じ式。MG別名同上）
 *   s   △ 包絡ぼかし→グレイン長係数に読み替え（大きいほど滑らか
 *         だが時間方向ににじむ。デフォルト20で標準の2周期グレイン）
 *   N   ○ フォルマント無効（warp=ピッチ比でフォルマントが音程に
 *         追従。Fave同様EQ/息ノイズも無効）
 *   G   ○ frqを使わずYIN解析（結果はキャッシュされる）
 *   velocity / modulation / intensity / formantScale ○ Faveと同意味
 * ピッチベンド/ビブラート/ポルタメントは F0Curve 経由で反映
 * （グレイン間隔ごとにカーブを評価する）。
 */
public class FSynEngine {
    public static final int SR = FaveEngine.SR;
    public static final String ENGINE_ID = "fsyn";
    public static final String DISPLAY_NAME = "FSyn (高速)";

    static final int FRAME = 256;              // frqフレーム周期（サンプル）
    static final int UNVOICED_SPACING = 128;   // 無声グレイン間隔
    static final int UNVOICED_HALF = 256;      // 無声グレイン半長
    static final double MIN_F0 = 40, MAX_F0 = 1500;
    static final int MAX_CACHE_ENTRIES = 24;
    static final long MAX_CACHE_BYTES = 32L * 1024 * 1024;
    static final int MAX_TARGET_FRAMES = SR * 300;  // 暴走入力の上限（5分）

    // Hann窓テーブル（0..1 → 1..0）。cosをサンプル毎に呼ばないため。
    static final int WIN_N = 1024;
    static final float[] WIN = new float[WIN_N + 1];
    static {
        for (int i = 0; i <= WIN_N; i++)
            WIN[i] = (float)(0.5 + 0.5 * Math.cos(Math.PI * i / WIN_N));
    }

    // ---------- FaveEngineと同構成のpublic API（委譲） ----------
    public static double[] resampleCubic(double[] data, int fromSr, int toSr) {
        return FaveEngine.resampleCubic(data, fromSr, toSr);
    }
    public static FaveEngine.Frq parseFrq(byte[] buf) {
        return FaveEngine.parseFrq(buf);
    }
    public static FaveEngine.Frq sliceFrq(FaveEngine.Frq f,
            double offsetMs, double wavMs) {
        return FaveEngine.sliceFrq(f, offsetMs, wavMs);
    }
    public static FaveEngine.Frq analyzeYin(double[] wav) {
        return FaveEngine.analyzeYin(wav);
    }

    // ---------- 解析キャッシュ ----------
    static class Analysis {
        float[] src;        // float化した原音
        int[] marks;        // ピッチマーク（サンプル位置、昇順）
        float[] frameF0;    // FRAME周期のF0（0=無声）
        FaveEngine.Frq frq; // 振幅補正用（コピー）
        long bytes;
        long seed;          // 息ノイズ用乱数シード（内容ハッシュ）
    }

    private static final Map<Long, Analysis> CACHE =
        new LinkedHashMap<Long, Analysis>(16, 0.75f, true);
    private static long cacheBytes = 0;

    public static synchronized int cacheSize() { return CACHE.size(); }
    public static synchronized long cacheBytes() { return cacheBytes; }
    public static synchronized void clearCache() {
        CACHE.clear();
        cacheBytes = 0;
    }

    /** 内容ハッシュ（全サンプル＋frq）。再レンダリング判定に使う。 */
    static long contentKey(double[] x, FaveEngine.Frq frq, boolean yin) {
        long h = 0xcbf29ce484222325L;
        h = mix(h, x.length);
        h = mix(h, yin ? 0x59L : 0x46L);
        for (int i = 0; i < x.length; i++) {
            double v = x[i];
            int q = Double.isFinite(v)
                ? (int)Math.round(FaveEngine.clamp(v, -1, 1) * 32767) : 0;
            h = mix(h, q & 0xffffL);
        }
        if (!yin && frq != null) {
            h = mix(h, frq.frq.length);
            h = mix(h, (long)(frq.avg * 1000));
            for (int i = 0; i < frq.frq.length; i++)
                h = mix(h, (long)(frq.frq[i] * 100));
        }
        return h;
    }
    private static long mix(long h, long v) {
        h ^= v + 0x9e3779b97f4a7c15L;
        h *= 0x100000001b3L;
        return h;
    }

    static Analysis analyze(double[] input, FaveEngine.Frq frq, boolean yin) {
        long key = contentKey(input, frq, yin);
        synchronized (FSynEngine.class) {
            Analysis hit = CACHE.get(key);
            if (hit != null) return hit;
        }
        FaveEngine.Frq use = yin ? FaveEngine.analyzeYin(input) : frq;
        Analysis an = buildAnalysis(input, use, key);
        if (an.bytes <= MAX_CACHE_BYTES) {
            synchronized (FSynEngine.class) {
                Analysis old = CACHE.put(key, an);
                cacheBytes += an.bytes - (old != null ? old.bytes : 0);
                while (CACHE.size() > MAX_CACHE_ENTRIES
                        || cacheBytes > MAX_CACHE_BYTES) {
                    Map.Entry<Long, Analysis> eldest =
                        CACHE.entrySet().iterator().next();
                    // 自分自身が最古になることはない（挿入直後は最新）
                    CACHE.remove(eldest.getKey());
                    cacheBytes -= eldest.getValue().bytes;
                }
            }
        }
        return an;
    }

    static Analysis buildAnalysis(double[] input, FaveEngine.Frq frq,
            long seed) {
        Analysis an = new Analysis();
        an.seed = seed;
        int n = input.length;
        an.src = new float[n];
        double maxPos = 0, maxNeg = 0;
        for (int i = 0; i < n; i++) {
            double v = Double.isFinite(input[i]) ? input[i] : 0;
            an.src[i] = (float)v;
            if (v > maxPos) maxPos = v;
            if (-v > maxNeg) maxNeg = -v;
        }
        // frqをコピーして保持（呼び出し側の変更に影響されない）
        int frames = Math.max(1, (int)Math.ceil((double)n / FRAME) + 1);
        double[] f0 = new double[frames];
        double[] amp = new double[frames];
        if (frq != null) {
            int m = Math.min(frames, frq.frq.length);
            System.arraycopy(frq.frq, 0, f0, 0, m);
            int ma = Math.min(frames, frq.amp.length);
            System.arraycopy(frq.amp, 0, amp, 0, ma);
            for (int i = m; i < frames; i++) f0[i] = m > 0 ? f0[m - 1] : 0;
            for (int i = ma; i < frames; i++) amp[i] = ma > 0 ? amp[ma - 1] : 0;
        }
        double avg = (frq != null && frq.avg > 0) ? frq.avg : 0;
        if (!(avg > 0)) {
            double sum = 0; int cnt = 0;
            for (double v : f0) if (v > 0) { sum += v; cnt++; }
            avg = cnt > 0 ? sum / cnt : 0;
        }
        an.frq = new FaveEngine.Frq(f0, amp, avg);
        an.frameF0 = new float[frames];
        for (int i = 0; i < frames; i++)
            an.frameF0[i] = (f0[i] >= MIN_F0 && f0[i] <= MAX_F0)
                ? (float)f0[i] : 0f;

        // ピッチマーク: F0周期で進み、波形ピーク（極性は全体で判定）へ
        // スナップする。無声区間は固定間隔。
        float sign = maxPos >= maxNeg ? 1f : -1f;
        List<Integer> marks = new ArrayList<Integer>();
        double pos = 0;
        while (pos < n) {
            double f = frameF0At(an, pos);
            double period = f > 0 ? SR / f : FRAME;
            int mark = (int)Math.round(pos);
            if (marks.isEmpty() || mark > marks.get(marks.size() - 1))
                marks.add(mark);
            double next = pos + period;
            double nf = frameF0At(an, next);
            if (nf > 0 && next < n) {
                double nPeriod = SR / nf;
                int lo = (int)Math.max(pos + period * 0.5,
                    next - nPeriod * 0.4);
                int hi = (int)Math.min(n - 1,
                    Math.min(pos + period * 1.6, next + nPeriod * 0.4));
                int best = -1;
                float bestV = -Float.MAX_VALUE;
                for (int i = Math.max(0, lo); i <= hi; i++) {
                    float v = sign * an.src[i];
                    if (v > bestV) { bestV = v; best = i; }
                }
                if (best > pos) next = best;
            }
            if (next <= pos) next = pos + period;  // 念のため前進保証
            pos = next;
        }
        if (marks.isEmpty()) marks.add(0);
        an.marks = new int[marks.size()];
        for (int i = 0; i < marks.size(); i++) an.marks[i] = marks.get(i);
        an.bytes = 4L * an.src.length + 4L * an.marks.length
            + 4L * an.frameF0.length + 16L * frames + 256;
        return an;
    }

    static double frameF0At(Analysis an, double samplePos) {
        int i = (int)Math.round(samplePos / FRAME);
        if (i < 0) i = 0;
        if (i >= an.frameF0.length) i = an.frameF0.length - 1;
        return an.frameF0[i];
    }

    // ---------- フラグEQ（バイカッド近似） ----------
    static class Biquad {
        float b0, b1, b2, a1, a2;
        float x1, x2, y1, y2;
        void process(float[] x) {
            for (int i = 0; i < x.length; i++) {
                float in = x[i];
                float out = b0 * in + b1 * x1 + b2 * x2
                    - a1 * y1 - a2 * y2;
                x2 = x1; x1 = in; y2 = y1; y1 = out;
                x[i] = out;
            }
        }
    }
    // type: 0=peaking 1=lowshelf 2=highshelf（RBJ）
    static Biquad biquad(int type, double fc, double q, double gainDb) {
        double A = Math.pow(10, gainDb / 40);
        double w = 2 * Math.PI * FaveEngine.clamp(fc, 20, SR / 2.0 - 100) / SR;
        double alpha = Math.sin(w) / (2 * q);
        double cos = Math.cos(w);
        double b0, b1, b2, a0, a1, a2;
        if (type == 0) {
            b0 = 1 + alpha * A; b1 = -2 * cos; b2 = 1 - alpha * A;
            a0 = 1 + alpha / A; a1 = -2 * cos; a2 = 1 - alpha / A;
        } else if (type == 1) {
            double s = 2 * Math.sqrt(A) * alpha;
            b0 = A * ((A + 1) - (A - 1) * cos + s);
            b1 = 2 * A * ((A - 1) - (A + 1) * cos);
            b2 = A * ((A + 1) - (A - 1) * cos - s);
            a0 = (A + 1) + (A - 1) * cos + s;
            a1 = -2 * ((A - 1) + (A + 1) * cos);
            a2 = (A + 1) + (A - 1) * cos - s;
        } else {
            double s = 2 * Math.sqrt(A) * alpha;
            b0 = A * ((A + 1) + (A - 1) * cos + s);
            b1 = -2 * A * ((A - 1) + (A + 1) * cos);
            b2 = A * ((A + 1) + (A - 1) * cos - s);
            a0 = (A + 1) - (A - 1) * cos + s;
            a1 = 2 * ((A - 1) - (A + 1) * cos);
            a2 = (A + 1) - (A - 1) * cos - s;
        }
        Biquad bq = new Biquad();
        bq.b0 = (float)(b0 / a0); bq.b1 = (float)(b1 / a0);
        bq.b2 = (float)(b2 / a0); bq.a1 = (float)(a1 / a0);
        bq.a2 = (float)(a2 / a0);
        return bq;
    }

    /** EQが中立でないフラグだけバイカッド段を作る（中立なら空） */
    static List<Biquad> eqChain(Params p) {
        List<Biquad> chain = new ArrayList<Biquad>();
        if (p.noFormant) return chain;
        if (Math.abs(p.O) >= 0.5)
            chain.add(biquad(1, 800, 0.7, 6 * p.O / 100));
        if (Math.abs(p.T) >= 0.5)
            chain.add(biquad(0, 1500, 1.2, 5 * p.T / 100));
        if (Math.abs(p.S) >= 0.5)
            chain.add(biquad(2, 3000, 0.7, 8 * p.S / 100));
        if (Math.abs(p.b) >= 0.5) {
            chain.add(biquad(1, 400, 0.7, -7 * p.b / 100));
            chain.add(biquad(2, 4000, 0.7, 7 * p.b / 100));
        }
        if (p.H >= 0.5) {
            double pass = Math.max(0.01, 1 - p.H / 100);
            chain.add(biquad(2, 8000, 0.7, 20 * Math.log10(pass)));
        }
        double breath = (p.B - 50) / 50.0;
        if (breath > 0.01) {
            // 息っぽい: 低域を落として相対的に高域/息を立てる
            chain.add(biquad(1, 350, 0.7, -7 * breath));
        } else if (breath < -0.01) {
            // 息を減らす: 高域を落とす
            chain.add(biquad(2, 3000, 0.7, 9 * breath));
        }
        return chain;
    }

    // ---------- 合成 ----------
    /**
     * 1ノート分を合成する。引数は FaveEngine.render と同じ。
     * input は oto の offset〜cutoff 区間（44100Hz）、fixedMs は子音部、
     * frq は同区間に切り出したもの（null なら YIN、結果はキャッシュ）。
     */
    public static double[] render(double[] input, FaveEngine.Frq frq,
            Params p, double targetMs, double fixedMs, double bpm,
            FaveEngine.F0Curve curve) {
        if (p == null) p = new Params();
        p = p.copy(); p.clampAll();
        int targetFrames = (int)Math.floor(
            FaveEngine.clamp(targetMs, 0, MAX_TARGET_FRAMES * 1000.0 / SR)
                / 1000 * SR);
        targetFrames = Math.max(1, Math.min(MAX_TARGET_FRAMES, targetFrames));
        if (input == null || input.length == 0)
            return new double[targetFrames];

        boolean yin = frq == null || p.forceYin;
        Analysis an = analyze(input, frq, yin);
        double frqAvg = an.frq.avg;

        double velocityRate = Math.pow(2, (100 - p.velocity) / 100);
        int inputFixed = Math.min(input.length,
            Math.max(0, (int)Math.round(
                FaveEngine.clamp(fixedMs, 0, 60000) / 1000 * SR)));
        int outputFixed = (int)Math.ceil(inputFixed * velocityRate);
        int inStretch = input.length - inputFixed;
        int outStretch = targetFrames - outputFixed;
        double stretchRate = inStretch > 0
            ? (double)outStretch / inStretch : 1;
        double effStretch = stretchRate < 1 ? 1 : stretchRate;

        double baseWarp = Math.pow(2, (-p.g / 100) * 0.5) * p.formantScale;
        // s=20 で1.0（2周期）。長すぎるグレインは倍周期化するので上限付き
        double grainFactor = Math.min(1.3, 0.8 + 0.01 * p.s);
        double tRatio = Math.pow(2, p.t / 1200);

        float[] acc = new float[targetFrames];
        float[] winSum = new float[targetFrames];
        float[] src = an.src;
        int srcLen = src.length;
        int markIdx = 0;

        double synthPos = 0;
        while (synthPos < targetFrames) {
            // 出力位置 → 原音位置（Fave/Tsuruと同じ伸縮マッピング）
            double srcPos = synthPos < outputFixed
                ? synthPos / velocityRate
                : inputFixed + (synthPos - outputFixed) / effStretch;
            if (srcPos > srcLen - 1) srcPos = srcLen - 1;
            if (srcPos < 0) srcPos = 0;

            double inF0 = frameF0At(an, srcPos);
            double outF0 = curve != null
                ? curve.at(synthPos / SR) : (frqAvg > 0 ? frqAvg : 220);
            if (!Double.isFinite(outF0) || outF0 <= 0)
                outF0 = frqAvg > 0 ? frqAvg : 220;
            outF0 *= tRatio;
            if (p.w > 0) {
                // グロウルは239Hzと速く、グレイン間隔で瞬時値を取ると
                // エイリアシングで周期性が壊れる。1周期ぶん平均した値を
                // 使う（Faveのサンプル毎ステップ積分に相当）。
                double dPhase = 1500.0 / outF0;  // 1周期の位相進行
                double sinc = Math.sin(dPhase / 2) / (dPhase / 2);
                double mid = (synthPos + SR / outF0 / 2) / SR * 1500;
                outF0 *= Math.pow(2,
                    (2 * Math.sin(mid) * sinc * p.w) / 100 / 12);
            }
            if (p.modulation != 0 && frqAvg > 0 && inF0 > 0)
                outF0 *= Math.pow(inF0 / frqAvg, p.modulation / 100);
            outF0 = FaveEngine.clamp(outF0, MIN_F0, MAX_F0);

            boolean voiced = inF0 > 0;
            double spacing, halfIn, warp;
            if (voiced) {
                spacing = SR / outF0;
                warp = p.noFormant
                    ? FaveEngine.clamp(outF0 / inF0, 0.4, 2.5)
                    : FaveEngine.clamp(baseWarp, 0.4, 2.5);
                halfIn = (SR / inF0) * grainFactor;
            } else {
                spacing = UNVOICED_SPACING;
                halfIn = UNVOICED_HALF;
                warp = 1;
            }
            double halfOut = halfIn / warp;

            // srcPosを挟むピッチマーク（単調前進ポインタ）。有声部は
            // 隣接2マークを距離で重み付けして重ねる: マーク選択の
            // 位相ジッタ（最大±半周期）が消えて歪みが減る。
            while (markIdx + 1 < an.marks.length
                    && an.marks[markIdx + 1] <= srcPos)
                markIdx++;
            int cOut = (int)Math.round(synthPos);
            if (voiced && markIdx + 1 < an.marks.length) {
                double m0 = an.marks[markIdx], m1 = an.marks[markIdx + 1];
                double f = m1 > m0
                    ? FaveEngine.clamp((srcPos - m0) / (m1 - m0), 0, 1) : 0;
                if (f < 0.02) {
                    addGrain(acc, winSum, src, cOut, m0, halfOut, warp, 1f);
                } else if (f > 0.98) {
                    addGrain(acc, winSum, src, cOut, m1, halfOut, warp, 1f);
                } else {
                    addGrain(acc, winSum, src, cOut, m0, halfOut, warp,
                        (float)(1 - f));
                    addGrain(acc, winSum, src, cOut, m1, halfOut, warp,
                        (float)f);
                }
            } else if (voiced) {
                addGrain(acc, winSum, src, cOut, an.marks[markIdx],
                    halfOut, warp, 1f);
            } else {
                // 無声部はマークが粗いので原音位置そのものを中心にする
                addGrain(acc, winSum, src, cOut, srcPos, halfOut, warp, 1f);
            }
            synthPos += spacing;
        }

        // 窓和で正規化（ピッチ比で重なり数が変わっても音量一定）
        float[] out = new float[targetFrames];
        for (int i = 0; i < targetFrames; i++) {
            float ws = winSum[i];
            out[i] = ws > 0.25f ? acc[i] / ws : acc[i] / 0.25f;
        }

        // フラグEQ（中立ならスキップ）
        for (Biquad bq : eqChain(p)) bq.process(out);

        // 息ノイズ（B>50）: 高域寄りノイズを振幅包絡に沿って加える
        if (!p.noFormant && p.B > 50.5) {
            double rate = (p.B - 50) / 50.0;
            // 高速乱数（xorshift）＋帯域整形。nextGaussianは遅い。
            long rng = an.seed | 1;
            float lpFast = 0, lpSlow = 0;
            float gain = 0;
            for (int i = 0; i < targetFrames; i++) {
                if ((i & 127) == 0) {
                    double srcPos = i < outputFixed
                        ? i / velocityRate
                        : inputFixed + (i - outputFixed) / effStretch;
                    int fi = (int)Math.round(srcPos / FRAME);
                    fi = Math.max(0, Math.min(an.frq.amp.length - 1, fi));
                    double amp = an.frq.amp[fi] / 32768.0;
                    gain = (float)(amp * rate * 0.35);
                }
                rng ^= rng << 13; rng ^= rng >>> 7; rng ^= rng << 17;
                float white = ((rng >>> 40) & 0xffffff) / 8388608f - 1f;
                lpFast += 0.22f * (white - lpFast);
                lpSlow += 0.045f * (white - lpSlow);
                out[i] += (lpFast - lpSlow) * gain;
            }
        }

        double[] outD = new double[targetFrames];
        for (int i = 0; i < targetFrames; i++) outD[i] = out[i];

        // 振幅補正（frq振幅が全ゼロなら掛けない。Faveは無音化するが
        // ここは落ちない・消えない方を優先）
        double ampMax = 0;
        for (double v : an.frq.amp) if (v > ampMax) ampMax = v;
        double[] corrected = ampMax > 0
            ? FaveEngine.ampCorrect(outD, an.frq.amp,
                inputFixed, outputFixed, velocityRate, effStretch)
            : outD;
        return FaveEngine.peakCompress(corrected, p.P, p.intensity);
    }

    /** Hann窓グレイン1つを重畳する。centerは原音側中心（サンプル）。 */
    static void addGrain(float[] acc, float[] winSum, float[] src,
            int cOut, double center, double halfOut, double warp,
            float weight) {
        int targetFrames = acc.length;
        int srcLen = src.length;
        int jFrom = Math.max(-(int)Math.ceil(halfOut), -cOut);
        int jTo = Math.min((int)Math.ceil(halfOut),
            targetFrames - 1 - cOut);
        double invHalf = 1.0 / halfOut;
        for (int j = jFrom; j <= jTo; j++) {
            double srcIdx = center + j * warp;
            float v;
            if (srcIdx >= 0 && srcIdx < srcLen - 1) {
                int i0 = (int)srcIdx;
                float f = (float)(srcIdx - i0);
                v = src[i0] + (src[i0 + 1] - src[i0]) * f;
            } else if (srcIdx >= -1 && srcIdx <= srcLen) {
                int i0 = (int)Math.floor(srcIdx);
                float f = (float)(srcIdx - i0);
                float a = (i0 >= 0 && i0 < srcLen) ? src[i0] : 0f;
                float b = (i0 + 1 >= 0 && i0 + 1 < srcLen) ? src[i0 + 1] : 0f;
                v = a + (b - a) * f;
            } else {
                continue;
            }
            int wi = (int)(Math.abs(j) * invHalf * WIN_N);
            if (wi > WIN_N) wi = WIN_N;
            float w = WIN[wi] * weight;
            acc[cOut + j] += w * v;
            winSum[cOut + j] += w;
        }
    }
}
