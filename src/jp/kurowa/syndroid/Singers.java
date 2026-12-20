package jp.kurowa.syndroid;

import android.content.Context;
import java.io.*;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.*;

/**
 * シンガーライブラリ: 読み込んだ音源ZIPをアプリ内ストレージ
 * (files/singers/<id>.zip + <id>.meta) に保存し、一覧・削除できる。
 */
public class Singers {
    public static final String BUILTIN_ID = "builtin";

    public static class Singer {
        public String id, name;
        public int aliasCount;
        public boolean builtin;
        public boolean enunu;      // ENUNU音源形式（enuconfig.yamlあり）
        public String format = ""; // 表示用: UTAU / ENUNU など
        public long sizeBytes = 0;  // ZIP容量
        public String label(boolean en) {
            if (builtin) return en ? "Built-in Voice" : "内蔵ボイス";
            if (enunu) return name + (en ? " [ENUNU / LineUnU (beta feature)]" : " [ENUNU・LineUnU（ベータ機能）]");
            return name + " (" + aliasCount + (en ? " samples)" : "音)");
        }
    }

    static File dir(Context c) { return new File(c.getFilesDir(), "singers"); }

    public static Singer builtin() {
        Singer s = new Singer();
        s.id = BUILTIN_ID; s.name = ""; s.aliasCount = 0; s.builtin = true;
        return s;
    }

    /** 内蔵ボイス＋保存済みシンガー一覧（名前順） */
    public static List<Singer> list(Context c) {
        List<Singer> out = new ArrayList<Singer>();
        out.add(builtin());
        File[] fs = dir(c).listFiles();
        List<Singer> saved = new ArrayList<Singer>();
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".meta")) continue;
                try {
                    String id = f.getName().substring(0, f.getName().length() - 5);
                    if (!new File(dir(c), id + ".zip").exists()) continue;
                    String[] lines = readText(f).split("\n", -1);
                    Singer s = new Singer();
                    s.id = id;
                    s.name = lines.length > 0 ? lines[0] : id;
                    s.aliasCount = lines.length > 1
                        ? Integer.parseInt(lines[1].trim()) : 0;
                    if (lines.length > 2) {
                        s.format = lines[2].trim();
                        s.enunu = "ENUNU".equalsIgnoreCase(s.format);
                    }
                    s.sizeBytes = new File(dir(c), id + ".zip").length();
                    saved.add(s);
                } catch (Exception ignored) {}
            }
        }
        Collections.sort(saved, new Comparator<Singer>() {
            public int compare(Singer a, Singer b) { return a.name.compareTo(b.name); }
        });
        out.addAll(saved);
        return out;
    }

    public static Singer findById(Context c, String id) {
        if (id == null) return null;
        for (Singer s : list(c)) if (s.id.equals(id)) return s;
        return null;
    }
    public static Singer findByName(Context c, String name) {
        if (name == null || name.isEmpty()) return null;
        for (Singer s : list(c)) if (!s.builtin && s.name.equals(name)) return s;
        return null;
    }

    /**
     * 音源ZIPを取り込んで保存する。ZIP全体をメモリに読まず、
     * ストリーミングでファイルへコピーしながらハッシュを取り、
     * oto.ini等の解析だけで検証する。同じ内容なら上書き。
     * パース失敗時は例外（保存ファイルは残さない）。
     */
    public static Singer importZip(Context c, InputStream in) throws IOException {
        File d = dir(c); d.mkdirs();
        File tmp = new File(d, "import_" + System.nanoTime() + ".tmp");
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (Exception e) { throw new IOException(e); }
        long len = 0;
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) {
                    len += n;
                    if (len > 2L * 1024 * 1024 * 1024)
                        throw new IOException(
                            "音源ZIPが大きすぎます（上限2GB）"
                            + " / voicebank ZIP too large (limit 2GB)");
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                }
            } finally { out.close(); in.close(); }
            Enunu.Info enunuInfo = null;
            Exception inspectError = null;
            try { enunuInfo = Enunu.inspectZip(tmp); }
            catch (Exception e) { inspectError = e; }
            boolean isEnunu = enunuInfo != null && enunuInfo.enunu;
            String name; int count;
            if (isEnunu) {
                // ENUNU判定を優先: 空のoto.ini等があってもUTAU経路に落とさない
                name = enunuInfo.name == null || enunuInfo.name.isEmpty()
                    ? "ENUNU Singer" : enunuInfo.name;
                count = 0;
            } else {
                try {
                    Voicebank vb = Voicebank.loadZip(tmp); // 解析のみ（WAVは読まない）
                    name = vb.name;
                    count = vb.aliasCount();
                    vb.close();
                } catch (IOException e) {
                    String hint = "。ENUNU音源の場合は、ZIP内に enuconfig.yaml"
                        + " か ONNXモデル（.onnx）が入っているか確認してください"
                        + " / For ENUNU voicebanks, make sure the ZIP contains"
                        + " enuconfig.yaml or ONNX models (.onnx)";
                    if (inspectError != null)
                        hint += "（ENUNU判定エラー: " + inspectError.getMessage() + "）";
                    throw new IOException(e.getMessage() + hint);
                }
            }
            StringBuilder hex = new StringBuilder();
            byte[] digest = md.digest();
            for (int i = 0; i < 8; i++) hex.append(String.format("%02x", digest[i] & 0xFF));
            String id = "s" + hex + "_" + len;
            File dest = new File(d, id + ".zip");
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("音源ZIPを保存できません");
            // metaは改行区切りのため、音源名の改行で壊れないよう除去
            name = name.replaceAll("[\r\n]+", " ").trim();
            if (name.isEmpty()) name = "Singer";
            writeBytes(new File(d, id + ".meta"),
                (name + "\n" + count + "\n" + (isEnunu ? "ENUNU" : "UTAU") + "\n")
                    .getBytes(Charset.forName("UTF-8")));
            Singer s = new Singer();
            s.id = id; s.name = name; s.aliasCount = count;
            s.enunu = isEnunu; s.format = isEnunu ? "ENUNU" : "UTAU";
            s.sizeBytes = dest.length();
            return s;
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            throw e;
        }
    }

    /**
     * シンガーIDの形式検証。プロジェクトファイル由来のIDで
     * singers/ の外（../等）を指せないようにする。
     */
    static boolean validId(String id) {
        return id != null && id.matches("s[0-9a-f]{16}_[0-9]{1,12}");
    }

    /** シンガーの音源を開く（解析のみ、WAVは遅延読み込み）。内蔵ボイスなら null。 */
    public static Voicebank loadBank(Context c, String id) throws IOException {
        if (id == null || BUILTIN_ID.equals(id)) return null;
        if (!validId(id)) throw new IOException("singer not found: " + id);
        File f = new File(dir(c), id + ".zip");
        if (!f.exists()) throw new IOException("singer not found: " + id);
        return Voicebank.loadZip(f);
    }

    /** シンガーのZIPファイル（LineUnU推論用）。無ければ null */
    public static File zipFile(Context c, String id) {
        if (id == null || BUILTIN_ID.equals(id) || !validId(id)) return null;
        File f = new File(dir(c), id + ".zip");
        return f.exists() ? f : null;
    }

    public static boolean delete(Context c, String id) {
        if (id == null || BUILTIN_ID.equals(id) || !validId(id)) return false;
        boolean a = new File(dir(c), id + ".zip").delete();
        boolean b = new File(dir(c), id + ".meta").delete();
        return a || b;
    }

    static String readText(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096]; int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), Charset.forName("UTF-8"));
    }
    static void writeBytes(File f, byte[] data) throws IOException {
        FileOutputStream out = new FileOutputStream(f);
        out.write(data); out.close();
    }
}
