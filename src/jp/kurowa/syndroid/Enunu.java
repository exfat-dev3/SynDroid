package jp.kurowa.syndroid;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * ENUNU音源パッケージの読み込み・認識（純Java、Android依存なし）。
 *
 * スマホ単体推論のための前段だけを担当する: ZIP内の enuconfig.yaml を
 * 検出して音源名・モデル種別を拾い（inspectZip）、.onnx モデル群と
 * enuconfig.yaml 本文をメモリへ読み込む（loadModels）。
 * ONNX推論エンジン本体は別ファイル（親実装）が担当する。
 */
public class Enunu {

    /** 1つの .onnx ファイルの上限（256MB）。 */
    public static final long MAX_ONNX_BYTES = 256L * 1024 * 1024;
    /** .onnx 合計の上限（512MB）。 */
    public static final long MAX_TOTAL_ONNX_BYTES = 512L * 1024 * 1024;
    /** enuconfig.yaml / character.yaml 本文の読み込み上限（1MB）。 */
    static final int MAX_CONFIG_BYTES = 1024 * 1024;

    /** 音源パッケージの認識結果。 */
    public static class Info {
        public String name = "";
        public boolean enunu;
        public String configPath = "";
        public String modelType = "";

        /** 表示用要約。en=true で英語。 */
        public String summary(boolean en) {
            String n = name == null || name.isEmpty()
                ? (en ? "(unnamed)" : "（名前なし）") : name;
            if (!enunu) {
                return en ? n + " - not an ENUNU voicebank (no enuconfig.yaml)"
                          : n + " - ENUNU形式ではありません（enuconfig.yaml なし）";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(n).append(en ? " - ENUNU voicebank" : " - ENUNU音源");
            if (modelType != null && !modelType.isEmpty()) {
                sb.append(en ? " / model: " : " / モデル: ").append(modelType);
            }
            if (configPath != null && !configPath.isEmpty()) {
                sb.append(" (").append(configPath).append(")");
            }
            return sb.toString();
        }
    }

    /** loadModels の結果: ONNXモデル群＋設定本文＋認識結果。 */
    public static class ModelFiles {
        /**
         * キー = モデル名（小文字）。enuconfig.yaml の
         * duration_model: xxx.onnx 等の対応が読めれば "duration" 等の
         * 正規キー、読めなければファイル名から拡張子を除いた小文字。
         * 同名キーが重なった場合は先勝ち（後続は上書きしない）。
         */
        public Map<String, byte[]> onnx = new LinkedHashMap<String, byte[]>();
        /** enuconfig.yaml 本文（無ければ空文字）。 */
        public String configText = "";
        /** inspectZip 相当の認識結果（null にはならない）。 */
        public Info info;
    }

    /**
     * ZIPを見て ENUNU形式かどうかと音源名・モデル種別を返す。
     * enuconfig.yaml / enuconfig.yml（大文字小文字無視、サブフォルダ可）が
     * あれば enunu=true。名前は enuconfig の name:/model_name:/singer: 等、
     * 無ければ character.yaml の name: をフォールバックにする。
     * enuconfig が無くても例外にせず enunu=false で返す。
     * ZIPとして壊れている場合のみ IOException。
     */
    public static Info inspectZip(File zip) throws IOException {
        SjisZip z = new SjisZip(zip);
        try {
            return inspect(z);
        } finally {
            z.close();
        }
    }

    /**
     * ZIP内の .onnx ファイル群と enuconfig.yaml 本文を読み込む。
     * 各ONNX上限256MB・合計上限512MBを超えたら分かりやすい IOException。
     * enuconfig が無いZIPでも、.onnx があればファイル名キーで読み込む
     * （info.enunu=false で区別できる）。ZIPとして壊れていれば例外。
     */
    public static ModelFiles loadModels(File zip) throws IOException {
        SjisZip z = new SjisZip(zip);
        try {
            ModelFiles mf = new ModelFiles();
            mf.info = inspect(z);

            // enuconfig 本文（キー対応付けにも使う）
            SjisZip.Entry config = findConfig(z);
            if (config != null) {
                mf.configText = decodeText(z.read(config, MAX_CONFIG_BYTES));
            }
            Map<String, String> fileToKey = modelFileKeys(mf.configText);

            long total = 0;
            for (SjisZip.Entry e : z.entries) {
                if (e.isDirectory()) continue;
                String base = baseName(e.name);
                if (!base.toLowerCase(Locale.ROOT).endsWith(".onnx")) continue;
                if (e.size > MAX_ONNX_BYTES) {
                    throw new IOException("ONNXモデルが大きすぎます: " + e.name
                        + "（" + mb(e.size) + "MB、上限256MB）"
                        + " / ONNX model too large: " + e.name
                        + " (" + mb(e.size) + "MB, limit 256MB)");
                }
                total += Math.max(0, e.size);
                if (total > MAX_TOTAL_ONNX_BYTES) {
                    throw new IOException("ONNXモデルの合計が大きすぎます"
                        + "（上限512MB）。この音源は大きすぎて読み込めません"
                        + " / ONNX models too large in total (limit 512MB)");
                }
                String key = fileToKey.get(base.toLowerCase(Locale.ROOT));
                if (key == null || key.isEmpty()) {
                    key = base.substring(0, base.length() - ".onnx".length())
                              .toLowerCase(Locale.ROOT);
                }
                if (mf.onnx.containsKey(key)) continue; // 先勝ち
                mf.onnx.put(key, z.read(e, (int) MAX_ONNX_BYTES));
            }
            return mf;
        } finally {
            z.close();
        }
    }

    // ---- 内部処理 ----

    private static Info inspect(SjisZip z) throws IOException {
        Info info = new Info();
        SjisZip.Entry config = findConfig(z);
        if (config != null) {
            info.enunu = true;
            info.configPath = config.name;
            String text = decodeText(z.read(config, MAX_CONFIG_BYTES));
            Map<String, String> kv = parseSimpleYaml(text);
            info.name = firstOf(kv, "name", "model_name", "singer",
                                "singer_name", "voicebank", "character");
            info.modelType = firstOf(kv, "model_type", "modeltype",
                                     "wav_synthesizer", "extensions", "type");
        }
        if (info.name.isEmpty()) {
            // character.yaml の name をフォールバックに
            SjisZip.Entry ch = findEntry(z, "character.yaml", "character.yml");
            if (ch != null) {
                Map<String, String> kv = parseSimpleYaml(
                    decodeText(z.read(ch, MAX_CONFIG_BYTES)));
                info.name = firstOf(kv, "name", "singer", "singer_name");
            }
        }
        return info;
    }

    private static SjisZip.Entry findConfig(SjisZip z) {
        return findEntry(z, "enuconfig.yaml", "enuconfig.yml");
    }

    /** ベース名が候補のどれかと一致（大文字小文字無視）する最初のエントリ。 */
    private static SjisZip.Entry findEntry(SjisZip z, String... baseNames) {
        SjisZip.Entry best = null;
        for (SjisZip.Entry e : z.entries) {
            if (e.isDirectory()) continue;
            String base = baseName(e.name).toLowerCase(Locale.ROOT);
            for (String cand : baseNames) {
                if (base.equals(cand)) {
                    // 浅い階層（パスが短い方）を優先する
                    if (best == null || e.name.length() < best.name.length()) {
                        best = e;
                    }
                }
            }
        }
        return best;
    }

    static String baseName(String path) {
        String p = path == null ? "" : path.replace('\\', '/');
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    private static long mb(long bytes) {
        return Math.max(1, Math.round(bytes / (1024.0 * 1024.0)));
    }

    /** UTF-8前提、BOM除去。読めないバイトは置換文字になる（簡易）。 */
    static String decodeText(byte[] b) {
        String s = new String(b, Charset.forName("UTF-8"));
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        return s;
    }

    /**
     * 簡易YAMLパース: "key: value" 行だけを拾う（インデント可、キー小文字化）。
     * 同名キーは先勝ち。値のクォートと行末コメント（" #..."）を外す。
     * リスト項目（"- ..."）や値なしキー（"extensions:"）は値空として入る
     * ことがあるが、firstOf は空値を飛ばすので問題ない。
     */
    static Map<String, String> parseSimpleYaml(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (text == null) return out;
        String[] lines = text.split("\r\n|\r|\n", -1);
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("-")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).trim()
                             .toLowerCase(Locale.ROOT);
            // キーらしくないもの（空白・括弧入り等）は無視
            if (key.isEmpty() || key.indexOf(' ') >= 0
                    || key.indexOf('\t') >= 0) continue;
            String value = cleanValue(line.substring(colon + 1));
            if (!out.containsKey(key)) out.put(key, value);
        }
        return out;
    }

    private static String cleanValue(String v) {
        String s = v == null ? "" : v.trim();
        if (s.length() >= 2
                && ((s.startsWith("\"") && s.endsWith("\""))
                    || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        int hash = s.indexOf(" #");
        if (hash >= 0) s = s.substring(0, hash).trim();
        return s;
    }

    private static String firstOf(Map<String, String> kv, String... keys) {
        for (String k : keys) {
            String v = kv.get(k);
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    /**
     * enuconfig.yaml から「モデルファイル名（小文字ベース名）→正規キー」の
     * 対応を読む。例: duration_model: duration.onnx → {duration.onnx=duration}
     *       acoustic: model/acoustic.onnx  → {acoustic.onnx=acoustic}
     * 値が .onnx で終わる行だけ対象。読めなければ空マップ。
     */
    static Map<String, String> modelFileKeys(String configText) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        Map<String, String> kv = parseSimpleYaml(configText);
        for (Map.Entry<String, String> en : kv.entrySet()) {
            String value = en.getValue();
            if (value == null) continue;
            String base = baseName(value.trim()).toLowerCase(Locale.ROOT);
            if (!base.endsWith(".onnx")) continue;
            String key = en.getKey();
            if (key.endsWith("_model")) {
                key = key.substring(0, key.length() - "_model".length());
            } else if (key.endsWith("_model_path")) {
                key = key.substring(0, key.length() - "_model_path".length());
            } else if (key.endsWith("_path")) {
                key = key.substring(0, key.length() - "_path".length());
            }
            if (!key.isEmpty() && !out.containsKey(base)) out.put(base, key);
        }
        return out;
    }
}
