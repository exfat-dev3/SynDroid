package jp.kurowa.syndroid;

import java.io.*;
import java.util.*;

/**
 * LineUnU: ENUNU音源形式に対応するオンデバイス推論エンジン（純Java）。
 *
 * パイプライン:
 *   歌詞（ひらがな）→ 音素列 → 言語特徴量 → durationモデル（ONNX）
 *   → フレーム展開 → acousticモデル（ONNX）→ mgc/lf0/vuv/bap
 *   → WORLD方式の簡易ボコーダで波形化
 *
 * 正直な制限:
 * - ENUNU/nnsvs の正確な質問セット（HTS full-context label の
 *   バイナリ特徴量）はモデルごとに異なるため、本実装の言語特徴量は
 *   「音素one-hot＋前後音素＋音程・長さ等の連続量」をモデル入力次元に
 *   合わせて詰める近似である。実ENUNU音源での発音品質は未検証。
 * - 対応モデル構成: duration（任意）/ timelag（任意、未使用でも可）/
 *   acoustic（必須）。入力は [1, T, F] または [T, F]、出力は
 *   [1, T, D] または [T, D] の float テンソルを想定する。
 * - acoustic出力の内訳は enuconfig.yaml の stream_sizes 等が読めれば
 *   それに従い、読めなければ mgc=40, lf0=1, vuv=1, bap=残り と仮定する。
 * - 未対応オペレータを含むモデルは Onnx.UnsupportedOpException で知らせる。
 * Android依存なし（デスクトップテスト対象）。
 */
public class LineUnu {
    public static final String ENGINE_NAME = "LineUnU";
    public static final int FRAME_SHIFT_MS = 5;
    public static final int SR = FaveEngine.SR;

    // ---------------- 音素変換 ----------------
    static final Map<String, String[]> KANA_PHONEMES = new HashMap<String, String[]>();
    static {
        String[][] rows = {
            {"あ","a"},{"い","i"},{"う","u"},{"え","e"},{"お","o"},
            {"か","k a"},{"き","k i"},{"く","k u"},{"け","k e"},{"こ","k o"},
            {"さ","s a"},{"し","sh i"},{"す","s u"},{"せ","s e"},{"そ","s o"},
            {"た","t a"},{"ち","ch i"},{"つ","ts u"},{"て","t e"},{"と","t o"},
            {"な","n a"},{"に","n i"},{"ぬ","n u"},{"ね","n e"},{"の","n o"},
            {"は","h a"},{"ひ","h i"},{"ふ","f u"},{"へ","h e"},{"ほ","h o"},
            {"ま","m a"},{"み","m i"},{"む","m u"},{"め","m e"},{"も","m o"},
            {"や","y a"},{"ゆ","y u"},{"よ","y o"},
            {"ら","r a"},{"り","r i"},{"る","r u"},{"れ","r e"},{"ろ","r o"},
            {"わ","w a"},{"を","o"},{"ん","N"},
            {"が","g a"},{"ぎ","g i"},{"ぐ","g u"},{"げ","g e"},{"ご","g o"},
            {"ざ","z a"},{"じ","j i"},{"ず","z u"},{"ぜ","z e"},{"ぞ","z o"},
            {"だ","d a"},{"ぢ","j i"},{"づ","z u"},{"で","d e"},{"ど","d o"},
            {"ば","b a"},{"び","b i"},{"ぶ","b u"},{"べ","b e"},{"ぼ","b o"},
            {"ぱ","p a"},{"ぴ","p i"},{"ぷ","p u"},{"ぺ","p e"},{"ぽ","p o"},
            {"きゃ","ky a"},{"きゅ","ky u"},{"きょ","ky o"},
            {"しゃ","sh a"},{"しゅ","sh u"},{"しょ","sh o"},
            {"ちゃ","ch a"},{"ちゅ","ch u"},{"ちょ","ch o"},
            {"にゃ","ny a"},{"にゅ","ny u"},{"にょ","ny o"},
            {"ひゃ","hy a"},{"ひゅ","hy u"},{"ひょ","hy o"},
            {"みゃ","my a"},{"みゅ","my u"},{"みょ","my o"},
            {"りゃ","ry a"},{"りゅ","ry u"},{"りょ","ry o"},
            {"ぎゃ","gy a"},{"ぎゅ","gy u"},{"ぎょ","gy o"},
            {"じゃ","j a"},{"じゅ","j u"},{"じょ","j o"},
            {"びゃ","by a"},{"びゅ","by u"},{"びょ","by o"},
            {"ぴゃ","py a"},{"ぴゅ","py u"},{"ぴょ","py o"},
            {"ふぁ","f a"},{"ふぃ","f i"},{"ふぇ","f e"},{"ふぉ","f o"},
            {"てぃ","t i"},{"でぃ","d i"},{"とぅ","t u"},{"どぅ","d u"},
            {"うぃ","w i"},{"うぇ","w e"},{"うぉ","w o"},
            {"ゔぁ","v a"},{"ゔぃ","v i"},{"ゔ","v u"},{"ゔぇ","v e"},{"ゔぉ","v o"},
            {"っ","cl"},{"ー","a"},{"R","pau"},{"r","pau"},
        };
        for (String[] r : rows) KANA_PHONEMES.put(r[0], r[1].split(" "));
    }
    static final String[] PHONEME_SET = {
        "pau","a","i","u","e","o","k","g","s","z","sh","j","t","d","ch","ts",
        "n","h","f","b","p","m","y","r","w","N","cl","ky","gy","ny","hy",
        "my","ry","by","py","v"
    };
    static int phonemeIndex(String ph) {
        for (int i = 0; i < PHONEME_SET.length; i++)
            if (PHONEME_SET[i].equals(ph)) return i;
        return 0;
    }
    static boolean isVowel(String ph) {
        return ph.equals("a") || ph.equals("i") || ph.equals("u")
            || ph.equals("e") || ph.equals("o") || ph.equals("N");
    }

    /** 歌詞1ノート分を音素列へ。連続音「a か」形式は後半を採用 */
    public static List<String> lyricToPhonemes(String lyric) {
        List<String> out = new ArrayList<String>();
        if (lyric == null) return out;
        String s = lyric.trim();
        int sp = s.lastIndexOf(' ');
        if (sp >= 0) s = s.substring(sp + 1);
        if (s.startsWith("-")) s = s.substring(1).trim();
        // カタカナ→ひらがな
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'ァ' && c <= 'ヶ') c = (char) (c - 0x60);
            sb.append(c);
        }
        s = sb.toString();
        int i = 0;
        while (i < s.length()) {
            String two = i + 1 < s.length() ? s.substring(i, i + 2) : null;
            String one = s.substring(i, i + 1);
            if (two != null && KANA_PHONEMES.containsKey(two)) {
                for (String ph : KANA_PHONEMES.get(two)) out.add(ph);
                i += 2;
            } else if (KANA_PHONEMES.containsKey(one)) {
                for (String ph : KANA_PHONEMES.get(one)) out.add(ph);
                i += 1;
            } else {
                i += 1; // 読めない文字は飛ばす
            }
        }
        if (out.isEmpty()) out.add("a");
        return out;
    }

    // ---------------- 特徴量 ----------------
    static class Phone {
        String ph; double startSec, durSec; int midi; int noteIndex;
    }
    /** ノート列→音素列（開始時刻・長さ付き） */
    public static List<Phone> notesToPhones(List<Sdp.NoteData> notes, double bpm) {
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(notes);
        Collections.sort(sorted, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        double spb = 60.0 / Math.max(1, bpm);
        List<Phone> out = new ArrayList<Phone>();
        double cursor = 0;
        int ni = 0;
        for (Sdp.NoteData n : sorted) {
            double start = n.beat * spb;
            if (start > cursor + 0.01) {
                Phone pau = new Phone();
                pau.ph = "pau"; pau.startSec = cursor;
                pau.durSec = start - cursor; pau.midi = n.midi;
                pau.noteIndex = ni;
                out.add(pau);
            }
            List<String> phs = lyricToPhonemes(n.lyric);
            double noteDur = Math.max(0.05, n.len * spb);
            // 子音は短く（最大80ms）、残りを母音へ
            double consTotal = 0;
            for (String ph : phs) if (!isVowel(ph)) consTotal += 0.08;
            double vowelDur = Math.max(0.03, noteDur - consTotal);
            double t = start;
            for (String ph : phs) {
                Phone p = new Phone();
                p.ph = ph; p.startSec = t; p.midi = n.midi; p.noteIndex = ni;
                p.durSec = isVowel(ph) ? vowelDur : Math.min(0.08, noteDur / phs.size());
                out.add(p);
                t += p.durSec;
            }
            cursor = Math.max(cursor, start + noteDur);
            ni++;
        }
        return out;
    }

    /**
     * 言語特徴量 [T][featureDim]。音素one-hot＋前後音素＋連続量を詰める近似。
     * featureDim が小さい場合は先頭から詰める。
     */
    public static float[][] linguisticFeatures(List<Phone> phones, int featureDim) {
        int t = phones.size();
        float[][] out = new float[t][Math.max(1, featureDim)];
        int phDim = PHONEME_SET.length;
        for (int i = 0; i < t; i++) {
            Phone p = phones.get(i);
            float[] row = out[i];
            int pos = 0;
            // 現在音素 one-hot
            for (int j = 0; j < phDim && pos < row.length; j++, pos++)
                row[pos] = phonemeIndex(p.ph) == j ? 1f : 0f;
            // 前音素 one-hot
            String prev = i > 0 ? phones.get(i - 1).ph : "pau";
            for (int j = 0; j < phDim && pos < row.length; j++, pos++)
                row[pos] = phonemeIndex(prev) == j ? 1f : 0f;
            // 次音素 one-hot
            String next = i + 1 < t ? phones.get(i + 1).ph : "pau";
            for (int j = 0; j < phDim && pos < row.length; j++, pos++)
                row[pos] = phonemeIndex(next) == j ? 1f : 0f;
            // 連続量: 音程（正規化）、長さ、母音か、位置
            double[] cont = {
                (p.midi - 60) / 12.0,
                Math.log(Math.max(0.01, p.durSec)),
                isVowel(p.ph) ? 1 : 0,
                t <= 1 ? 0 : (double) i / (t - 1),
                p.startSec,
            };
            for (double v : cont) {
                if (pos >= row.length) break;
                row[pos++] = (float) v;
            }
        }
        return out;
    }

    static int inputFeatureDim(Onnx.Model m, int fallback) {
        for (int[] shape : m.inputShapes.values()) {
            if (shape.length >= 2 && shape[shape.length - 1] > 0)
                return shape[shape.length - 1];
        }
        return fallback;
    }
    static Onnx.Tensor toTensor(float[][] rows) {
        int t = rows.length, f = t == 0 ? 0 : rows[0].length;
        Onnx.Tensor tensor = new Onnx.Tensor(new int[]{1, t, f});
        for (int i = 0; i < t; i++)
            System.arraycopy(rows[i], 0, tensor.data, i * f, f);
        return tensor;
    }
    static float[][] fromTensor(Onnx.Tensor t) {
        int[] s = t.shape;
        int rows, cols;
        if (s.length >= 3) { rows = s[s.length - 2]; cols = s[s.length - 1]; }
        else if (s.length == 2) { rows = s[0]; cols = s[1]; }
        else if (s.length == 1) { rows = s[0]; cols = 1; }
        else { rows = 1; cols = t.data.length; }
        float[][] out = new float[rows][cols];
        int offset = t.data.length - rows * cols;
        if (offset < 0) offset = 0;
        for (int i = 0; i < rows; i++)
            System.arraycopy(t.data, offset + i * cols, out[i], 0,
                Math.min(cols, t.data.length - offset - i * cols));
        return out;
    }

    // ---------------- エンジン本体 ----------------
    public static class Engine {
        public Onnx.Model durationModel, acousticModel, timelagModel;
        /** SimpleEnunu形式（.pth）音源の場合に使う */
        public SimpleEnunu.Voicebank simple;
        public Enunu.Info info;
        public int mgcDim = 40, bapDim = 0;
        public final List<String> warnings = new ArrayList<String>();
        // 推論キャッシュ（同じプロジェクト内容なら再推論しない）
        String cacheKey;
        double[] cacheWave;
        public int cacheHits = 0;

        public boolean ready() {
            return acousticModel != null || simple != null;
        }
        public String describe(boolean en) {
            StringBuilder sb = new StringBuilder();
            sb.append(ENGINE_NAME);
            if (info != null && info.name != null && !info.name.isEmpty())
                sb.append(" / ").append(info.name);
            sb.append(en ? " (on-device ENUNU inference)" : "（ENUNU音源・スマホ単体推論）");
            return sb.toString();
        }
    }

    /** ENUNU音源ZIPからLineUnUエンジンを構築する */
    public static Engine load(File zip) throws IOException {
        Enunu.ModelFiles mf = Enunu.loadModels(zip);
        Engine e = new Engine();
        e.info = mf.info;
        if (mf.onnx.isEmpty()) {
            // ONNXが無ければSimpleEnunu形式（.pth）を試す
            if (SimpleEnunu.isSimpleEnunu(zip)) {
                e.simple = SimpleEnunu.load(zip);
                e.warnings.addAll(e.simple.warnings);
                if (e.info == null) e.info = new Enunu.Info();
                if (e.info.name == null || e.info.name.isEmpty())
                    e.info.name = e.simple.name;
                e.mgcDim = 60; e.bapDim = 5;
                return e;
            }
            throw new IOException("ENUNU音源にモデルが見つかりません。"
                + "ONNX形式かSimpleEnunu形式（config.yaml＋*_model.pth＋"
                + "qst.hed）の音源を選んでください"
                + "（" + mf.summary + "）");
        }
        for (Map.Entry<String, byte[]> en : mf.onnx.entrySet()) {
            String key = en.getKey().toLowerCase(Locale.ROOT);
            Onnx.Model model;
            try {
                model = Onnx.parse(en.getValue());
            } catch (IOException ex) {
                throw new IOException("モデル " + key + " を読めませんでした: "
                    + ex.getMessage());
            }
            List<String> unsupported = model.unsupportedOps();
            if (!unsupported.isEmpty())
                e.warnings.add(key + ": 未対応オペレータ " + unsupported);
            if (key.contains("vocoder")) {
                // uSFGAN等のvocoderはacousticと誤認しない（現状未使用）
                e.warnings.add(key + ": vocoderモデルは未使用");
            }
            else if (key.contains("duration")) e.durationModel = model;
            else if (key.contains("timelag")) e.timelagModel = model;
            else if (key.contains("acoustic")) e.acousticModel = model;
            else if (e.acousticModel == null) e.acousticModel = model;
        }
        if (e.acousticModel == null)
            throw new IOException("acousticモデルが見つかりません。"
                + "この音源構成にはLineUnUは対応していません"
                + "（見つかったモデル: " + mf.foundPaths + " / "
                + mf.summary + "）");
        parseStreamDims(e, mf.configText);
        return e;
    }

    static void parseStreamDims(Engine e, String config) {
        if (config == null) return;
        // stream_sizes: [180, 3, 1, 15] のような行、または mgc: 60 等を拾う
        for (String line : config.split("\\r?\\n")) {
            String t = line.trim().toLowerCase(Locale.ROOT);
            if (t.startsWith("mgc") && t.contains(":")) {
                Integer v = firstInt(t.substring(t.indexOf(':') + 1));
                if (v != null && v > 0 && v < 500) e.mgcDim = v;
            }
            if (t.startsWith("bap") && t.contains(":")) {
                Integer v = firstInt(t.substring(t.indexOf(':') + 1));
                if (v != null && v >= 0 && v < 500) e.bapDim = v;
            }
        }
    }
    static Integer firstInt(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) sb.append(c);
            else if (sb.length() > 0) break;
        }
        if (sb.length() == 0) return null;
        try { return Integer.parseInt(sb.toString()); }
        catch (NumberFormatException ex) { return null; }
    }

    /**
     * プロジェクトをLineUnUで歌唱合成する。
     * @return 44100Hzモノラル波形（-1..1）
     */
    /** 進捗コールバック（0..1）。キャンセルは例外で知らせる */
    public interface Progress {
        void onProgress(double ratio, String stage) throws IOException;
    }
    static String cacheKeyOf(Sdp.ProjectData proj) {
        StringBuilder sb = new StringBuilder();
        sb.append(proj.bpm).append('|').append(proj.singerId);
        for (Sdp.NoteData n : proj.notes)
            sb.append('|').append(n.beat).append(',').append(n.len)
              .append(',').append(n.midi).append(',').append(n.lyric);
        return sb.toString();
    }
    public static double[] synthesize(Engine e, Sdp.ProjectData proj)
            throws IOException {
        return synthesize(e, proj, null);
    }
    public static double[] synthesize(Engine e, Sdp.ProjectData proj,
            Progress progress) throws IOException {
        if (e == null || !e.ready())
            throw new IOException("LineUnU: acousticモデルが読み込まれていません");
        String key = cacheKeyOf(proj);
        if (key.equals(e.cacheKey) && e.cacheWave != null) {
            e.cacheHits++;
            if (progress != null) progress.onProgress(1.0, "cache");
            return e.cacheWave.clone();
        }
        if (e.simple != null) {
            double[] wave = SimpleEnunu.synthesize(e.simple, proj, progress);
            e.cacheKey = key;
            e.cacheWave = wave.clone();
            return wave;
        }
        if (progress != null) progress.onProgress(0.05, "phones");
        List<Phone> phones = notesToPhones(proj.notes, proj.bpm);
        if (phones.isEmpty()) return new double[SR / 2];

        // durationモデルがあれば音素長を推定して上書き（異常値は無視）
        if (progress != null) progress.onProgress(0.2, "duration");
        if (e.durationModel != null) {
            try {
                int dim = inputFeatureDim(e.durationModel, 128);
                float[][] feat = linguisticFeatures(phones, dim);
                float[][] dur = fromTensor(e.durationModel.run1(toTensor(feat)));
                double t = 0;
                for (int i = 0; i < phones.size() && i < dur.length; i++) {
                    double v = dur[i].length > 0 ? dur[i][0] : Double.NaN;
                    // フレーム数（5ms）か秒かは値の大きさで判定
                    double sec = v > 5 ? v * FRAME_SHIFT_MS / 1000.0 : v;
                    if (sec > 0.01 && sec < 5) phones.get(i).durSec = sec;
                    phones.get(i).startSec = t;
                    t += phones.get(i).durSec;
                }
            } catch (Onnx.UnsupportedOpException ex) {
                throw new IOException("LineUnU: durationモデルが未対応構成です: "
                    + ex.getMessage());
            }
        }

        // フレーム展開（5msシフト）
        double totalSec = 0;
        for (Phone p : phones) totalSec = Math.max(totalSec, p.startSec + p.durSec);
        int frames = Math.max(1, (int) Math.ceil(totalSec * 1000 / FRAME_SHIFT_MS));
        if (frames > 200_000)
            throw new IOException("LineUnU: 曲が長すぎます（フレーム数上限）");
        int dim = inputFeatureDim(e.acousticModel, 128);
        float[][] phoneFeat = linguisticFeatures(phones, dim);
        float[][] frameFeat = new float[frames][dim];
        int[] frameMidi = new int[frames];
        String[] framePh = new String[frames];
        for (int f = 0; f < frames; f++) {
            double time = f * FRAME_SHIFT_MS / 1000.0;
            int pi = phones.size() - 1;
            for (int i = 0; i < phones.size(); i++) {
                if (time < phones.get(i).startSec + phones.get(i).durSec) {
                    pi = i; break;
                }
            }
            System.arraycopy(phoneFeat[pi], 0, frameFeat[f], 0, dim);
            frameMidi[f] = phones.get(pi).midi;
            framePh[f] = phones.get(pi).ph;
        }

        if (progress != null) progress.onProgress(0.45, "acoustic");
        float[][] acoustic;
        try {
            acoustic = fromTensor(e.acousticModel.run1(toTensor(frameFeat)));
        } catch (Onnx.UnsupportedOpException ex) {
            throw new IOException("LineUnU: acousticモデルが未対応構成です: "
                + ex.getMessage());
        }
        if (acoustic.length == 0)
            throw new IOException("LineUnU: acousticモデルの出力が空です");
        if (progress != null) progress.onProgress(0.8, "vocode");
        double[] wave = vocode(e, acoustic, frameMidi, framePh);
        e.cacheKey = key;
        e.cacheWave = wave.clone();
        if (progress != null) progress.onProgress(1.0, "done");
        return wave;
    }

    /**
     * mgc/lf0/vuv/bap → 波形（WORLD方式の簡易ボコーダ）。
     * フレーム境界の不連続を避けるため、F0・スペクトル包絡・有声ゲイン・
     * 非周期性をすべてフレーム間で滑らかに補間してから合成する。
     * mgcはメルケプストラムとしてスペクトル包絡に変換し、
     * lf0は対数F0（異常値・欠落時はノート音程で補完）、
     * vuvは有声判定、bapは非周期性（ノイズ量）として使う。
     * 出力は44100Hz（音源のsample_rateが48kHzでも特徴量はフレーム単位
     * のため、包絡の周波数軸を出力SRに合わせて展開する）。
     */
    public static double[] vocode(Engine e, float[][] acoustic,
            int[] frameMidi, String[] framePh) {
        int frames = Math.min(acoustic.length, frameMidi.length);
        int outDim = frames > 0 ? acoustic[0].length : 0;
        int mgcDim = Math.min(e.mgcDim, Math.max(1, outDim - 2));
        int hop = SR * FRAME_SHIFT_MS / 1000;
        int bins = 1025;
        if (frames == 0) return new double[0];

        // ---- フレーム特徴の抽出 ----
        double[] logF0 = new double[frames];
        double[] voiceGain = new double[frames];
        double[] noiseAmt = new double[frames];
        double[] energy = new double[frames];
        double[][] logEnv = new double[frames][bins];
        double melMax = 2595 * Math.log10(1 + (SR / 2.0) / 700.0);
        for (int f = 0; f < frames; f++) {
            float[] row = acoustic[f];
            double noteF0 = 440.0 * Math.pow(2, (frameMidi[f] - 69) / 12.0);
            double lf0 = mgcDim < outDim ? row[mgcDim] : 0;
            double vuv = mgcDim + 1 < outDim ? row[mgcDim + 1] : 1;
            double f0 = noteF0;
            if (lf0 > 3 && lf0 < 8) {
                double cand = Math.exp(lf0);
                if (cand > noteF0 / 2 && cand < noteF0 * 2) {
                    // 予測lf0のずれを譜面音程へ寄せる（近似特徴量の
                    // 誤差で音程が外れるのを抑え、抑揚は残す）
                    f0 = noteF0 * Math.pow(cand / noteF0, 0.6);
                }
            }
            logF0[f] = Math.log(f0);
            boolean rest = "pau".equals(framePh[f]) || "sil".equals(framePh[f]);
            boolean cl = "cl".equals(framePh[f]);
            double vg = Math.max(0, Math.min(1, (vuv - 0.2) / 0.6));
            if (rest || cl) vg = 0;
            voiceGain[f] = vg;
            double bap = 0;
            if (e.bapDim > 0 && mgcDim + 2 < outDim) {
                double sum = 0; int cnt = 0;
                for (int i = mgcDim + 2;
                        i < Math.min(outDim, mgcDim + 2 + e.bapDim); i++) {
                    sum += Math.abs(row[i]); cnt++;
                }
                bap = cnt > 0 ? Math.min(1, sum / cnt) : 0;
            }
            noiseAmt[f] = rest ? 0 : cl ? 0.05
                : vg > 0.05 ? bap * 0.18 : 0.30;
            energy[f] = mgcDim > 0 ? row[0] : 0;
            // mgc → 対数スペクトル包絡（c0はエネルギーとして分離）
            for (int b = 0; b < bins; b++) {
                double freq = b * (SR / 2.0) / (bins - 1);
                double mel = 2595 * Math.log10(1 + freq / 700.0);
                double x = mel / melMax * Math.PI;
                double sum = 0;
                for (int c = 1; c < mgcDim; c++)
                    sum += 2 * row[c] * Math.cos(c * x);
                // 高域の過剰な明るさを抑える緩やかな傾斜
                double tilt = -0.15 * Math.log1p(freq / 5000.0);
                logEnv[f][b] = Math.max(-8, Math.min(4, sum)) + tilt;
            }
        }
        // ---- フレーム間平滑化（境界不連続・ジッタ対策） ----
        smooth(logF0, 0.35);
        smooth(voiceGain, 0.4);
        smooth(noiseAmt, 0.4);
        // エネルギー（c0）から振幅包絡: 中央値基準で穏やかに反映
        double[] sortedE = energy.clone();
        Arrays.sort(sortedE);
        double medE = sortedE[frames / 2];
        double[] amp = new double[frames];
        for (int f = 0; f < frames; f++)
            amp[f] = Math.max(0.25, Math.min(1.6,
                Math.exp((energy[f] - medE) * 0.35)));
        smooth(amp, 0.3);
        // 包絡も時間方向に軽く平滑化
        for (int b = 0; b < bins; b++) {
            double prev = logEnv[0][b];
            for (int f = 1; f < frames; f++) {
                double cur = logEnv[f][b];
                logEnv[f][b] = prev + (cur - prev) * 0.55;
                prev = logEnv[f][b];
            }
        }

        // ---- 合成（フレーム間を線形補間） ----
        double[] out = new double[frames * hop + hop];
        double phase = 0;
        Random rnd = new Random(12345);
        double noiseSm = 0;
        double[] env = new double[bins];
        for (int f = 0; f < frames; f++) {
            int f1 = Math.min(frames - 1, f + 1);
            for (int i = 0; i < hop; i++) {
                double t = (double) i / hop;
                double lf = logF0[f] + (logF0[f1] - logF0[f]) * t;
                double f0 = Math.exp(lf);
                double vg = voiceGain[f]
                    + (voiceGain[f1] - voiceGain[f]) * t;
                double na = noiseAmt[f]
                    + (noiseAmt[f1] - noiseAmt[f]) * t;
                double am = amp[f] + (amp[f1] - amp[f]) * t;
                double s = 0;
                if (vg > 0.001) {
                    phase += 2 * Math.PI * f0 / SR;
                    if (phase > 2 * Math.PI * 1024)
                        phase %= 2 * Math.PI;
                    // 補間した包絡を倍音位置で引く
                    for (int h = 1; h <= 48; h++) {
                        double freq = f0 * h;
                        if (freq > SR / 2.0 - 100) break;
                        double binPos = freq / (SR / 2.0) * (bins - 1);
                        int b0 = (int) binPos;
                        double bt = binPos - b0;
                        double le0 = logEnv[f][b0]
                            + (logEnv[f1][b0] - logEnv[f][b0]) * t;
                        double le1 = logEnv[f][Math.min(bins - 1, b0 + 1)]
                            + (logEnv[f1][Math.min(bins - 1, b0 + 1)]
                               - logEnv[f][Math.min(bins - 1, b0 + 1)]) * t;
                        double envV = Math.exp(le0 + (le1 - le0) * bt);
                        s += Math.sin(phase * h) * envV;
                    }
                    s *= 0.42 * vg * am;
                }
                if (na > 0.001) {
                    noiseSm = noiseSm * 0.82
                        + (rnd.nextDouble() * 2 - 1) * 0.18;
                    s += noiseSm * na * am;
                }
                out[f * hop + i] = s;
            }
        }
        // ソフトクリップ＋ピーク正規化（0.89上限）
        double peak = 0;
        for (double v : out) peak = Math.max(peak, Math.abs(v));
        double g = peak > 0.89 ? 0.89 / peak : 1.0;
        for (int i = 0; i < out.length; i++) {
            double v = out[i] * g;
            out[i] = Math.tanh(v * 1.1) / Math.tanh(1.1) * 0.95;
        }
        int trim = Math.min(out.length, frames * hop + hop);
        return Arrays.copyOf(out, trim);
    }

    /** 指数平滑化（前後2回で位相遅れを抑える） */
    private static void smooth(double[] a, double alpha) {
        if (a.length < 2) return;
        double prev = a[0];
        for (int i = 1; i < a.length; i++) {
            prev = prev + (a[i] - prev) * alpha;
            a[i] = prev;
        }
        prev = a[a.length - 1];
        for (int i = a.length - 2; i >= 0; i--) {
            prev = prev + (a[i] - prev) * alpha;
            a[i] = prev;
        }
    }
}
