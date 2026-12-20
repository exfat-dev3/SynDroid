package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.*;

/**
 * .sde エンジンファイル: ZIPパッケージ（engine.json 必須）。
 * の type は "lisyn" のみ = 内蔵LiSynコアのパラメータセット。
 * 未知の type は読み込まない（将来のコード実行型のために予約）。
 */
public class Sde {
    public String id, name, version, author, type, description;
    public int formatVersion = 1;
    public Params params = new Params();
    public byte[] rawZip;      // 読み込んだ元データ（保存用）
    public String fileName;    // アプリ内保存ファイル名

    public static final String BUILTIN_ID = "lisyn-builtin";
    public static final String TSURU_ID = "tsuru-builtin";
    public static final String FSYN_ID = "fsyn-builtin";

    public boolean isTsuru() { return TSURU_ID.equals(id); }
    public boolean isFsyn() { return FSYN_ID.equals(id); }
    public boolean isBuiltin() {
        return BUILTIN_ID.equals(id) || TSURU_ID.equals(id)
            || FSYN_ID.equals(id);
    }

    public static Sde builtin() {
        Sde s = new Sde();
        s.id = BUILTIN_ID; s.name = "LiSyn (Fave)"; s.version = "1.0";
        s.author = "SynDroid"; s.type = "lisyn";
        s.description = "内蔵エンジン。tsuru Fave (MIT) の移植。";
        s.params = new Params();
        return s;
    }

    /** 第二の内蔵エンジン: WORLD方式のTSURU（デフォルトはFave） */
    public static Sde builtinTsuru() {
        Sde s = new Sde();
        s.id = TSURU_ID; s.name = "TSURU (WORLD)"; s.version = "1.0";
        s.author = "SynDroid"; s.type = "tsuru";
        s.description = "WORLD方式エンジン。tsuru (MIT, delta-kimigatame) の"
            + "標準エンジン構成に基づく純Java実装。";
        s.params = new Params();
        return s;
    }

    /** 第三の内蔵エンジン: 速さ優先のFSynEngine（デフォルトはFave） */
    public static Sde builtinFsyn() {
        Sde s = new Sde();
        s.id = FSYN_ID; s.name = "FSynEngine"; s.version = "1.0";
        s.author = "SynDroid"; s.type = "fsyn";
        s.description = "速さ優先エンジン。解析結果キャッシュ＋軽量合成で"
            + "高速に、フォルマント保持で音質を確保する純Java実装。";
        s.params = new Params();
        return s;
    }

    /** ZIP内のJSONエントリを上限付きで読む（zip bomb対策）。無ければnull */
    static String readZipJson(byte[] zipBytes, String baseName, int maxBytes)
            throws IOException {
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes));
        try {
            ZipEntry e;
            byte[] buf = new byte[16384];
            int entries = 0;
            while ((e = zis.getNextEntry()) != null) {
                if (++entries > 10000)
                    throw new IOException("ZIPのエントリが多すぎます");
                String base = e.getName().replace('\\', '/');
                base = base.substring(base.lastIndexOf('/') + 1);
                if (!base.equals(baseName)) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                int n;
                while ((n = zis.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > maxBytes)
                        throw new IOException(baseName + " が大きすぎます");
                }
                return new String(bos.toByteArray(), Charset.forName("UTF-8"));
            }
            return null;
        } finally {
            zis.close();
        }
    }

    public static Sde parse(byte[] zipBytes) throws IOException {
        String json = readZipJson(zipBytes, "engine.json", 4 * 1024 * 1024);
        if (json == null) throw new IOException("engine.json がありません");
        Object root = new JsonParser(json).parse();
        if (!(root instanceof Map)) throw new IOException("engine.json の形式が不正です");
        Map<?,?> m = (Map<?,?>) root;
        Sde s = new Sde();
        s.formatVersion = (int) num(m.get("formatVersion"), 0);
        if (s.formatVersion != 1)
            throw new IOException("未対応の formatVersion: " + s.formatVersion);
        s.id = str(m.get("id")); s.name = str(m.get("name"));
        s.version = str(m.get("version")); s.author = str(m.get("author"));
        s.type = str(m.get("type")); s.description = str(m.get("description"));
        if (s.id.isEmpty() || !s.id.matches("[A-Za-z0-9._-]+"))
            throw new IOException("id が不正です（英数字と ._- のみ）");
        if (s.name.isEmpty()) throw new IOException("name がありません");
        if (!"lisyn".equals(s.type))
            throw new IOException("未対応のエンジン type: " + s.type);
        Object po = m.get("params");
        if (po instanceof Map) {
            Map<?,?> pm = (Map<?,?>) po;
            Params p = s.params;
            p.g = num(pm.get("g"), p.g); p.B = num(pm.get("B"), p.B);
            p.O = num(pm.get("O"), p.O); p.T = num(pm.get("T"), p.T);
            p.S = num(pm.get("S"), p.S); p.b = num(pm.get("b"), p.b);
            p.H = num(pm.get("H"), p.H); p.t = num(pm.get("t"), p.t);
            p.P = num(pm.get("P"), p.P); p.w = num(pm.get("w"), p.w);
            p.s = num(pm.get("s"), p.s);
            p.velocity = num(pm.get("velocity"), p.velocity);
            p.modulation = num(pm.get("modulation"), p.modulation);
            p.formantScale = num(pm.get("formantScale"), p.formantScale);
            p.intensity = num(pm.get("intensity"), p.intensity);
            p.clampAll();
        }
        s.rawZip = zipBytes;
        return s;
    }

    public byte[] toZip() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        zos.putNextEntry(new ZipEntry("engine.json"));
        zos.write(toJson().getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("README.txt"));
        zos.write((name + " " + version + "\n" + description
            + "\n\nSynDroid .sde engine (type: lisyn)\n").getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    public String toJson() {
        Params p = params;
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"formatVersion\": 1,\n");
        field(sb, "id", id, true); field(sb, "name", name, true);
        field(sb, "version", version, true); field(sb, "author", author, true);
        field(sb, "type", type, true); field(sb, "description", description, true);
        sb.append("  \"params\": {\n");
        numField(sb, "g", p.g, true); numField(sb, "B", p.B, true);
        numField(sb, "O", p.O, true); numField(sb, "T", p.T, true);
        numField(sb, "S", p.S, true); numField(sb, "b", p.b, true);
        numField(sb, "H", p.H, true); numField(sb, "t", p.t, true);
        numField(sb, "P", p.P, true); numField(sb, "w", p.w, true);
        numField(sb, "s", p.s, true); numField(sb, "velocity", p.velocity, true);
        numField(sb, "modulation", p.modulation, true);
        numField(sb, "formantScale", p.formantScale, true);
        numField(sb, "intensity", p.intensity, false);
        sb.append("  }\n}\n");
        return sb.toString();
    }
    static void field(StringBuilder sb, String k, String v, boolean comma) {
        sb.append("  \"").append(k).append("\": \"").append(esc(v == null ? "" : v))
          .append(comma ? "\",\n" : "\"\n");
    }
    static void numField(StringBuilder sb, String k, double v, boolean comma) {
        String s = v == Math.floor(v) ? String.valueOf((long)v) : String.valueOf(v);
        sb.append("    \"").append(k).append("\": ").append(s).append(comma ? ",\n" : "\n");
    }
    static String esc(String s) {
        return s.replace("\\","\\\\").replace("\"","\\\"")
                .replace("\n","\\n").replace("\r","\\r").replace("\t","\\t");
    }
    static String str(Object o) { return o instanceof String ? (String)o : ""; }
    static double num(Object o, double def) {
        if (!(o instanceof Number)) return def;
        double v = ((Number) o).doubleValue();
        // 1e999等のInfinity/NaNは既定値へ（描画・合成の暴走防止）
        return Double.isNaN(v) || Double.isInfinite(v) ? def : v;
    }

    /** 最小JSONパーサ（object/array/string/number/bool/null） */
    static class JsonParser {
        final String s; int pos; int depth;
        JsonParser(String s) { this.s = s; }
        Object parse() throws IOException {
            Object v = value(); ws();
            if (pos != s.length()) throw new IOException("JSONの末尾が不正です");
            return v;
        }
        void ws() { while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0) pos++; }
        Object value() throws IOException {
            ws();
            if (pos >= s.length()) throw new IOException("JSONが途中で終わっています");
            char c = s.charAt(pos);
            if (c == '{' || c == '[') {
                // [[[[... のような深い入れ子でスタックを溢れさせない
                if (++depth > 100)
                    throw new IOException("JSONの入れ子が深すぎます");
                try {
                    return c == '{' ? object() : array();
                } finally {
                    depth--;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            int start = pos;
            while (pos < s.length() && "-+0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos) throw new IOException("JSON値が読めません: " + c);
            try { return Double.parseDouble(s.substring(start, pos)); }
            catch (NumberFormatException e) { throw new IOException("数値が不正です"); }
        }
        Map<String,Object> object() throws IOException {
            Map<String,Object> m = new LinkedHashMap<String,Object>();
            pos++; ws();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return m; }
            while (true) {
                ws(); String k = string(); ws();
                if (pos >= s.length() || s.charAt(pos) != ':') throw new IOException("':' がありません");
                pos++; m.put(k, value()); ws();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == '}') { pos++; return m; }
                throw new IOException("'}' がありません");
            }
        }
        List<Object> array() throws IOException {
            List<Object> l = new ArrayList<Object>();
            pos++; ws();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return l; }
            while (true) {
                l.add(value()); ws();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == ']') { pos++; return l; }
                throw new IOException("']' がありません");
            }
        }
        String string() throws IOException {
            if (pos >= s.length() || s.charAt(pos) != '"') throw new IOException("文字列がありません");
            pos++; StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\' && pos < s.length()) {
                    char e = s.charAt(pos++);
                    if (e == 'n') sb.append('\n'); else if (e == 't') sb.append('\t');
                    else if (e == 'r') sb.append('\r'); else if (e == 'b') sb.append('\b');
                    else if (e == 'f') sb.append('\f');
                    else if (e == 'u' && pos + 4 <= s.length()) {
                        try {
                            sb.append((char)Integer.parseInt(
                                s.substring(pos, pos+4), 16));
                        } catch (NumberFormatException ex) {
                            throw new IOException("JSONの\\uエスケープが不正です");
                        }
                        pos += 4;
                    } else sb.append(e);
                } else sb.append(c);
            }
            throw new IOException("文字列が閉じていません");
        }
    }
}
