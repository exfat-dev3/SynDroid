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
        public String label(boolean en) {
            if (builtin) return en ? "Built-in Voice" : "内蔵ボイス";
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
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    len += n;
                }
            } finally { out.close(); in.close(); }
            Voicebank vb = Voicebank.loadZip(tmp); // 解析のみ（WAVは読まない）
            String name = vb.name;
            int count = vb.aliasCount();
            vb.close();
            StringBuilder hex = new StringBuilder();
            byte[] digest = md.digest();
            for (int i = 0; i < 8; i++) hex.append(String.format("%02x", digest[i] & 0xFF));
            String id = "s" + hex + "_" + len;
            File dest = new File(d, id + ".zip");
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("音源ZIPを保存できません");
            writeBytes(new File(d, id + ".meta"),
                (name + "\n" + count + "\n").getBytes(Charset.forName("UTF-8")));
            Singer s = new Singer();
            s.id = id; s.name = name; s.aliasCount = count;
            return s;
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            throw e;
        }
    }

    /** シンガーの音源を開く（解析のみ、WAVは遅延読み込み）。内蔵ボイスなら null。 */
    public static Voicebank loadBank(Context c, String id) throws IOException {
        if (id == null || BUILTIN_ID.equals(id)) return null;
        File f = new File(dir(c), id + ".zip");
        if (!f.exists()) throw new IOException("singer not found: " + id);
        return Voicebank.loadZip(f);
    }

    public static boolean delete(Context c, String id) {
        if (id == null || BUILTIN_ID.equals(id)) return false;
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
