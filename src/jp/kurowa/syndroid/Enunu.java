package jp.kurowa.syndroid;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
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
        /** ZIP内の .onnx ファイル数。 */
        public int onnxCount = 0;

        /** 表示用要約。en=true で英語。 */
        public String summary(boolean en) {
            String n = name == null || name.isEmpty()
                ? (en ? "(unnamed)" : "（名前なし）") : name;
            if (!enunu) {
                return en ? n + " - not an ENUNU voicebank (no enuconfig / ONNX model)"
                          : n + " - ENUNU形式ではありません（enuconfig・ONNXモデルなし）";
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
        /** 探索した範囲の要約（エラー表示用）。 */
        public String summary = "";
        /** 見つかったモデルファイルのパス一覧。 */
        public List<String> foundPaths = new ArrayList<String>();
    }

    /**
     * ZIPを見て ENUNU形式かどうかと音源名・モデル種別を返す。
     * enuconfig.yaml/yml・.onnxモデル・character.yamlのenunu指定・
     * config.yamlのモデル参照（いずれもサブフォルダ可）のどれかがあれば
     * enunu=true。名前は設定の name:/model_name:/singer: 等、
     * 無ければ character.yaml の name: をフォールバックにする。
     * enuconfig が無くても例外にせず enunu=false で返す。
     * ZIPとして壊れている場合のみ IOException。
     */
    public static Info inspectZip(File zip) throws IOException {
        Collected c = collect(zip);
        try {
            return inspect(c);
        } finally {
            c.close();
        }
    }

    /**
     * ZIP内の .onnx ファイル群と enuconfig.yaml 本文を読み込む。
     * スタイル別サブフォルダ・任意の深さ・大文字拡張子・ZIP内ZIP
     * （ネストした .zip、深さ3まで）も再帰的に探索する。
     * enuconfig.yaml が参照するパス（バックスラッシュ区切り可）の
     * ファイルは拡張子が .onnx でなくてもモデル候補にする。
     * 各ONNX上限256MB・合計上限512MBを超えたら分かりやすい IOException。
     */
    public static ModelFiles loadModels(File zip) throws IOException {
        Collected c = collect(zip);
        try {
            ModelFiles mf = new ModelFiles();
            mf.info = inspect(c);
            mf.summary = c.summary();

            Item config = findConfig(c);
            if (config != null) {
                mf.configText = decodeText(readItem(config, MAX_CONFIG_BYTES));
            }
            Map<String, String> fileToKey = modelFileKeys(mf.configText);
            List<String> referenced = referencedPaths(mf.configText);
            for (Item it : c.items) {
                String b = baseName(it.path).toLowerCase(Locale.ROOT);
                if (!b.endsWith(".yaml") && !b.endsWith(".yml")) continue;
                String t = readTextItem(it);
                if (t.toLowerCase(Locale.ROOT).contains(".onnx")) {
                    for (Map.Entry<String, String> kv
                            : modelFileKeys(t).entrySet())
                        if (!fileToKey.containsKey(kv.getKey()))
                            fileToKey.put(kv.getKey(), kv.getValue());
                    for (String r : referencedPaths(t))
                        if (!referenced.contains(r)) referenced.add(r);
                    if (mf.configText.isEmpty()) mf.configText = t;
                }
            }

            List<Item> candidates = new ArrayList<Item>();
            for (Item it : c.items) {
                String base = baseName(it.path).trim();
                String lower = base.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".onnx") || isReferenced(it.path, referenced))
                    candidates.add(it);
            }
            // 浅い階層・パス順を優先（5styles等では最初のスタイルを使う）。
            // config参照されているものを最優先にする。
            final List<String> ref = referenced;
            Collections.sort(candidates, new Comparator<Item>() {
                public int compare(Item a, Item b) {
                    boolean ra = isReferenced(a.path, ref);
                    boolean rb = isReferenced(b.path, ref);
                    if (ra != rb) return ra ? -1 : 1;
                    int sa = styleIndex(a.path), sb = styleIndex(b.path);
                    if (sa != sb) return sa - sb;
                    int da = depth(a.path), db = depth(b.path);
                    if (da != db) return da - db;
                    return a.path.compareToIgnoreCase(b.path);
                }
            });

            long total = 0;
            for (Item it : candidates) {
                String base = baseName(it.path).trim();
                if (it.entry.size > MAX_ONNX_BYTES) {
                    throw new IOException("ONNXモデルが大きすぎます: " + it.path
                        + "（" + mb(it.entry.size) + "MB、上限256MB）"
                        + " / ONNX model too large: " + it.path
                        + " (" + mb(it.entry.size) + "MB, limit 256MB)");
                }
                String key = fileToKey.get(base.toLowerCase(Locale.ROOT));
                if (key == null || key.isEmpty()) key = classify(it.path);
                if (key == null || key.isEmpty()) {
                    key = base.toLowerCase(Locale.ROOT);
                    if (key.endsWith(".onnx"))
                        key = key.substring(0, key.length() - 5);
                }
                // 正規キー（duration/acoustic/timelag/vocoder）は先勝ち。
                // それ以外は同名衝突時に親フォルダ名を付けて保持する。
                if (mf.onnx.containsKey(key)) {
                    if (isCanonical(key)) continue;
                    String parent = parentName(it.path);
                    String k2 = parent.isEmpty() ? key : parent + "/" + key;
                    if (mf.onnx.containsKey(k2)) continue;
                    key = k2;
                }
                total += Math.max(0, it.entry.size);
                if (total > MAX_TOTAL_ONNX_BYTES) {
                    throw new IOException("ONNXモデルの合計が大きすぎます"
                        + "（上限512MB）。この音源は大きすぎて読み込めません"
                        + " / ONNX models too large in total (limit 512MB)");
                }
                mf.onnx.put(key, readItem(it, (int) MAX_ONNX_BYTES));
                mf.foundPaths.add(it.path);
            }
            return mf;
        } finally {
            c.close();
        }
    }

    static boolean isCanonical(String key) {
        return "duration".equals(key) || "acoustic".equals(key)
            || "timelag".equals(key) || "vocoder".equals(key);
    }

    /** パス名からモデル種別を推定する。vocoderをacousticと誤認しない。 */
    static String classify(String path) {
        String p = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (p.contains("vocoder") || p.contains("usfgan")
                || p.contains("sfgan") || p.contains("hifigan")
                || p.contains("nsf-hifigan") || p.contains("hn-usfgan"))
            return "vocoder";
        if (p.contains("duration")) return "duration";
        if (p.contains("timelag") || p.contains("time_lag")) return "timelag";
        if (p.contains("acoustic")) return "acoustic";
        return "";
    }

    /** パス中の style1/style2 等の番号（無ければ大きい値）。 */
    static int styleIndex(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        int i = p.indexOf("style");
        while (i >= 0) {
            int j = i + 5;
            while (j < p.length() && !Character.isDigit(p.charAt(j))
                    && p.charAt(j) != '/' && p.charAt(j) != '_'
                    && p.charAt(j) != '-') j++;
            int k = j;
            while (k < p.length() && Character.isDigit(p.charAt(k))) k++;
            if (k > j) {
                try { return Integer.parseInt(p.substring(j, k)); }
                catch (NumberFormatException ignored) {}
            }
            i = p.indexOf("style", i + 5);
        }
        return Integer.MAX_VALUE;
    }

    static int depth(String path) {
        int n = 0;
        for (int i = 0; i < path.length(); i++)
            if (path.charAt(i) == '/') n++;
        return n;
    }

    static String parentName(String path) {
        String p = path.replace('\\', '/');
        int i = p.lastIndexOf('/');
        if (i <= 0) return "";
        int j = p.lastIndexOf('/', i - 1);
        return p.substring(j + 1, i).toLowerCase(Locale.ROOT);
    }

    /** config本文から参照されているモデルパス一覧（正規化済み小文字）。 */
    static List<String> referencedPaths(String configText) {
        List<String> out = new ArrayList<String>();
        if (configText == null) return out;
        for (String v : parseSimpleYaml(configText).values()) {
            if (v == null) continue;
            String t = v.trim().replace('\\', '/');
            String lower = t.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".onnx") && !out.contains(lower))
                out.add(lower);
        }
        return out;
    }

    static boolean isReferenced(String path, List<String> referenced) {
        String p = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        for (String r : referenced) {
            if (p.equals(r) || p.endsWith("/" + r)
                    || baseName(p).equals(baseName(r)))
                return true;
        }
        return false;
    }

    // ---- ZIP再帰探索（ネストZIP対応） ----

    static class Item {
        String path;
        SjisZip zip;
        SjisZip.Entry entry;
    }

    static class Collected {
        final List<Item> items = new ArrayList<Item>();
        final List<SjisZip> zips = new ArrayList<SjisZip>();
        final List<File> temps = new ArrayList<File>();
        int nestedZips = 0;
        long nestedBytes = 0;

        void close() {
            for (SjisZip z : zips) z.close();
            for (File f : temps) f.delete();
        }

        /** 探索範囲の要約: エントリ数・拡張子の内訳・トップフォルダ。 */
        String summary() {
            Map<String, Integer> ext = new LinkedHashMap<String, Integer>();
            List<String> folders = new ArrayList<String>();
            for (Item it : items) {
                String base = baseName(it.path).toLowerCase(Locale.ROOT);
                int dot = base.lastIndexOf('.');
                String e = dot >= 0 ? base.substring(dot) : "(なし)";
                Integer n = ext.get(e);
                ext.put(e, n == null ? 1 : n + 1);
                int slash = it.path.indexOf('/');
                if (slash > 0) {
                    String f = it.path.substring(0, slash);
                    if (!folders.contains(f) && folders.size() < 8)
                        folders.add(f);
                }
            }
            List<Map.Entry<String, Integer>> sorted =
                new ArrayList<Map.Entry<String, Integer>>(ext.entrySet());
            Collections.sort(sorted,
                new Comparator<Map.Entry<String, Integer>>() {
                    public int compare(Map.Entry<String, Integer> a,
                                       Map.Entry<String, Integer> b) {
                        return b.getValue() - a.getValue();
                    }
                });
            StringBuilder sb = new StringBuilder();
            sb.append("探索: ").append(items.size()).append("ファイル");
            if (nestedZips > 0)
                sb.append("（内ZIP ").append(nestedZips).append("個も探索）");
            if (!folders.isEmpty())
                sb.append(" / フォルダ: ").append(join(folders, ", "));
            sb.append(" / 拡張子: ");
            for (int i = 0; i < Math.min(8, sorted.size()); i++) {
                if (i > 0) sb.append(", ");
                sb.append(sorted.get(i).getKey())
                  .append("×").append(sorted.get(i).getValue());
            }
            return sb.toString();
        }
    }

    static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    // 入れ子ZIPの総量上限（zip bombでメモリ/ディスクを食い潰さない）
    static final int MAX_NESTED_ZIPS = 16;
    static final int MAX_ITEMS = 200000;

    static Collected collect(File zip) throws IOException {
        Collected c = new Collected();
        try {
            SjisZip z = new SjisZip(zip);
            c.zips.add(z);
            collectInto(c, z, "", 0);
            return c;
        } catch (IOException | RuntimeException e) {
            c.close();
            throw e;
        }
    }

    private static void collectInto(Collected c, SjisZip z,
                                    String prefix, int depth) {
        for (SjisZip.Entry e : z.entries) {
            if (e.isDirectory()) continue;
            if (c.items.size() >= MAX_ITEMS) return;
            Item it = new Item();
            it.path = prefix + e.name;
            it.zip = z;
            it.entry = e;
            c.items.add(it);
            String base = baseName(e.name).toLowerCase(Locale.ROOT);
            if (depth < 3 && base.endsWith(".zip")
                    && c.nestedZips < MAX_NESTED_ZIPS
                    && e.size > 0 && e.size <= MAX_TOTAL_ONNX_BYTES
                    && c.nestedBytes + e.size <= MAX_TOTAL_ONNX_BYTES) {
                try {
                    byte[] bytes = z.read(e, (int) MAX_TOTAL_ONNX_BYTES);
                    c.nestedBytes += bytes.length;
                    File tmp = File.createTempFile("enunu-nested", ".zip");
                    FileOutputStream out = new FileOutputStream(tmp);
                    out.write(bytes);
                    out.close();
                    SjisZip inner = new SjisZip(tmp);
                    c.temps.add(tmp);
                    c.zips.add(inner);
                    c.nestedZips++;
                    collectInto(c, inner, it.path + "!/", depth + 1);
                } catch (Exception ignored) {
                    // 読めない内ZIPは飛ばす（要約の拡張子内訳には残る）
                }
            }
        }
    }

    static byte[] readItem(Item it, int maxBytes) throws IOException {
        return it.zip.read(it.entry, maxBytes);
    }

    static String readTextItem(Item it) {
        try {
            return decodeText(readItem(it, MAX_CONFIG_BYTES));
        } catch (Exception ex) {
            return "";
        }
    }

    // ---- 内部処理 ----

    private static Info inspect(Collected c) throws IOException {
        Info info = new Info();
        boolean pthModel = false, qst = false;
        for (Item it : c.items) {
            String b = baseName(it.path).trim().toLowerCase(Locale.ROOT);
            if (b.endsWith(".onnx"))
                info.onnxCount++;
            if (b.endsWith("_model.pth")) pthModel = true;
            if (b.equals("qst.hed")) qst = true;
        }
        Item enu = findEntry(c, "enuconfig.yaml", "enuconfig.yml");
        Item ch = findEntry(c, "character.yaml", "character.yml");
        String chText = ch == null ? "" : readTextItem(ch);
        boolean chEnunu = chText.toLowerCase(Locale.ROOT).contains("enunu");
        Item cfg = findModelConfig(c);
        // ENUNU判定: enuconfig / .onnxモデル / character.yamlのenunu指定 /
        // config.yamlのモデル参照 のどれかでENUNUとして扱う（oto.iniより優先）
        info.enunu = enu != null || info.onnxCount > 0 || chEnunu || cfg != null
            || (pthModel && qst); // SimpleEnunu形式（.pth）
        Item config = enu != null ? enu : (cfg != null ? cfg
                                 : (chEnunu ? ch : null));
        if (config != null) {
            info.configPath = config.path;
            String text = readTextItem(config);
            Map<String, String> kv = parseSimpleYaml(text);
            info.name = firstOf(kv, "name", "model_name", "singer",
                                "singer_name", "voicebank", "character");
            info.modelType = firstOf(kv, "model_type", "modeltype",
                                     "wav_synthesizer", "extensions", "type");
        }
        if (info.name.isEmpty() && ch != null) {
            Map<String, String> kv = parseSimpleYaml(chText);
            info.name = firstOf(kv, "name", "singer", "singer_name");
        }
        if (info.name.isEmpty() && info.enunu) {
            String path = !info.configPath.isEmpty() ? info.configPath : "";
            if (path.isEmpty()) {
                for (Item it : c.items) {
                    if (baseName(it.path).trim().toLowerCase(Locale.ROOT)
                            .endsWith(".onnx")) {
                        path = it.path; break;
                    }
                }
            }
            String p = path.replace('\\', '/');
            int slash = p.indexOf('/');
            if (slash > 0) info.name = p.substring(0, slash);
        }
        return info;
    }

    /**
     * config.yaml / config.yml のうち、本文が .onnx や enunu に
     * 言及しているものをENUNU設定として返す（無ければ null）。
     */
    private static Item findModelConfig(Collected c) {
        Item best = null;
        for (Item it : c.items) {
            String base = baseName(it.path).toLowerCase(Locale.ROOT);
            if (!base.equals("config.yaml") && !base.equals("config.yml"))
                continue;
            String t = readTextItem(it).toLowerCase(Locale.ROOT);
            if (t.contains(".onnx") || t.contains("enunu")
                    || t.contains("acoustic") || t.contains("duration_model")) {
                if (best == null || it.path.length() < best.path.length())
                    best = it;
            }
        }
        return best;
    }

    private static Item findConfig(Collected c) {
        Item enu = findEntry(c, "enuconfig.yaml", "enuconfig.yml");
        if (enu != null) return enu;
        Item cfg = findModelConfig(c);
        if (cfg != null) return cfg;
        Item ch = findEntry(c, "character.yaml", "character.yml");
        if (ch != null && readTextItem(ch)
                .toLowerCase(Locale.ROOT).contains("enunu"))
            return ch;
        return null;
    }

    /** ベース名が候補のどれかと一致（大文字小文字無視）する最初の項目。 */
    private static Item findEntry(Collected c, String... baseNames) {
        Item best = null;
        for (Item it : c.items) {
            String base = baseName(it.path).toLowerCase(Locale.ROOT);
            for (String cand : baseNames) {
                if (base.equals(cand)) {
                    if (best == null || it.path.length() < best.path.length()) {
                        best = it;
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
