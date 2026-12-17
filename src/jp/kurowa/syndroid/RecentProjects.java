package jp.kurowa.syndroid;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 最近使ったプロジェクト履歴（純Java、デスクトップテスト対象）。
 * SharedPreferences には serialize() の文字列をそのまま保存する。
 * 各行: URI \t 更新日時(ms) \t プロジェクト名 \t シンガー名（URLエンコード済み）
 */
public class RecentProjects {
    public static final int MAX = 10;

    public static class Entry {
        public String uri = "";
        public String name = "";
        public String singerName = "";
        public long updatedAt = 0;
        public Entry() {}
        public Entry(String uri, String name, String singerName, long updatedAt) {
            this.uri = uri == null ? "" : uri;
            this.name = name == null ? "" : name;
            this.singerName = singerName == null ? "" : singerName;
            this.updatedAt = updatedAt;
        }
    }

    /** 先頭に追加。同じURIは重複させず最新位置へ寄せ、最大MAX件に切り詰める。 */
    public static List<Entry> add(List<Entry> list, Entry e) {
        List<Entry> out = new ArrayList<Entry>();
        if (e == null || e.uri.isEmpty()) {
            out.addAll(list);
            return trim(out);
        }
        out.add(e);
        for (Entry o : list)
            if (!o.uri.equals(e.uri)) out.add(o);
        return trim(out);
    }

    public static List<Entry> remove(List<Entry> list, String uri) {
        List<Entry> out = new ArrayList<Entry>();
        for (Entry o : list)
            if (!o.uri.equals(uri)) out.add(o);
        return out;
    }

    static List<Entry> trim(List<Entry> list) {
        while (list.size() > MAX) list.remove(list.size() - 1);
        return list;
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { return ""; }
    }
    static String dec(String s) {
        try { return URLDecoder.decode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return s == null ? "" : s; }
    }

    public static String serialize(List<Entry> list) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(enc(e.uri)).append('\t')
              .append(e.updatedAt).append('\t')
              .append(enc(e.name)).append('\t')
              .append(enc(e.singerName));
        }
        return sb.toString();
    }

    public static List<Entry> deserialize(String s) {
        List<Entry> out = new ArrayList<Entry>();
        if (s == null || s.isEmpty()) return out;
        for (String line : s.split("\n")) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 1 || f[0].isEmpty()) continue;
            Entry e = new Entry();
            e.uri = dec(f[0]);
            if (f.length > 1) {
                try { e.updatedAt = Long.parseLong(f[1]); }
                catch (NumberFormatException ignored) {}
            }
            if (f.length > 2) e.name = dec(f[2]);
            if (f.length > 3) e.singerName = dec(f[3]);
            out.add(e);
        }
        return trim(out);
    }
}
