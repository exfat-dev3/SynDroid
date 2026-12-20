package jp.kurowa.syndroid;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * OTAアップデート確認の純ロジック（Android依存なし、テスト対象）。
 * GitHub Releases API の latest レスポンス解析とバージョン比較を行う。
 * 実際の通信・ダウンロード・インストールは UpdateUi が担当する。
 */
public class UpdateCheck {
    public static final String API_URL =
        "https://api.github.com/repos/exfat-dev3/SynDroid/releases/latest";
    public static final String RELEASES_URL =
        "https://github.com/exfat-dev3/SynDroid/releases";
    /** 自動確認は1日1回まで */
    public static final long AUTO_INTERVAL_MS = 24L * 60 * 60 * 1000;

    /** GitHubリリース1件分 */
    public static class Release {
        public String tag = "";        // 例: "v2.1.0"
        public String name = "";       // リリースタイトル
        public String body = "";       // リリースノート本文
        public String htmlUrl = "";    // リリースページURL
        public boolean prerelease = false;
        public String apkUrl = "";     // .apkアセットのダウンロードURL
        public String apkName = "";    // .apkアセットのファイル名
        public long apkSize = -1;      // .apkアセットのバイト数（不明なら-1）
        /** "v" を除いたバージョン表記 */
        public String version() { return stripV(tag); }
        public boolean hasApk() { return apkUrl != null && !apkUrl.isEmpty(); }
    }

    public static String stripV(String v) {
        if (v == null) return "";
        v = v.trim();
        if (v.length() > 1 && (v.charAt(0) == 'v' || v.charAt(0) == 'V')
                && Character.isDigit(v.charAt(1)))
            return v.substring(1);
        return v;
    }

    /**
     * バージョン比較。a<b なら負、a==b なら0、a>b なら正。
     * "v2.0.2" のような v 接頭辞、"2.1" のような桁不足（=2.1.0）、
     * "1.4.0-beta.7" のようなプレリリース、"+build" メタデータを扱う。
     * プレリリースは同じ数値部の正式版より古い（semver準拠）。
     */
    public static int compareVersions(String a, String b) {
        String[] pa = splitPre(stripV(a));
        String[] pb = splitPre(stripV(b));
        int c = compareCore(pa[0], pb[0]);
        if (c != 0) return c;
        // 数値部が同じ: プレリリースなし（正式版）の方が新しい
        if (pa[1] == null && pb[1] == null) return 0;
        if (pa[1] == null) return 1;
        if (pb[1] == null) return -1;
        return comparePre(pa[1], pb[1]);
    }

    /** latestTag が currentVersion より新しければ true */
    public static boolean isNewer(String latestTag, String currentVersion) {
        if (latestTag == null || latestTag.trim().isEmpty()) return false;
        return compareVersions(latestTag, currentVersion) > 0;
    }

    /** [数値部, プレリリース部 or null] に分ける（+以降は捨てる） */
    static String[] splitPre(String v) {
        if (v == null) v = "";
        int plus = v.indexOf('+');
        if (plus >= 0) v = v.substring(0, plus);
        int dash = v.indexOf('-');
        if (dash < 0) return new String[]{v, null};
        String pre = v.substring(dash + 1);
        return new String[]{v.substring(0, dash), pre.isEmpty() ? null : pre};
    }

    static int compareCore(String a, String b) {
        String[] as = a.split("\\.", -1);
        String[] bs = b.split("\\.", -1);
        int n = Math.max(as.length, bs.length);
        for (int i = 0; i < n; i++) {
            long x = i < as.length ? parseNum(as[i]) : 0;
            long y = i < bs.length ? parseNum(bs[i]) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    static int comparePre(String a, String b) {
        String[] as = a.split("\\.", -1);
        String[] bs = b.split("\\.", -1);
        int n = Math.max(as.length, bs.length);
        for (int i = 0; i < n; i++) {
            // 前方一致なら識別子が少ない方が古い
            if (i >= as.length) return -1;
            if (i >= bs.length) return 1;
            String x = as[i], y = bs[i];
            boolean xn = isNumeric(x), yn = isNumeric(y);
            if (xn && yn) {
                long xv = parseNum(x), yv = parseNum(y);
                if (xv != yv) return xv < yv ? -1 : 1;
            } else if (xn != yn) {
                // 数値識別子は英字識別子より古い（semver）
                return xn ? -1 : 1;
            } else {
                int c = x.compareTo(y);
                if (c != 0) return c < 0 ? -1 : 1;
            }
        }
        return 0;
    }

    static boolean isNumeric(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++)
            if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    /** 先頭の数字部分だけ読む（読めなければ0） */
    static long parseNum(String s) {
        if (s == null) return 0;
        long v = 0;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') break;
            v = v * 10 + (c - '0');
            any = true;
            if (v > 1000000000L) break; // 桁あふれ防止
        }
        return any ? v : 0;
    }

    /**
     * APKダウンロードURLとして信頼できるか。
     * GitHub ReleasesのアセットURL（github.com）と、そのリダイレクト先
     * （*.githubusercontent.com）のみ許可し、平文httpや他ホストは弾く。
     */
    public static boolean isTrustedDownloadUrl(String url) {
        String host = httpsHost(url);
        return host != null && (host.equals("github.com")
            || host.endsWith(".githubusercontent.com"));
    }

    /** リリースページURLとして信頼できるか（httpsのgithub.comのみ） */
    public static boolean isTrustedPageUrl(String url) {
        return "github.com".equals(httpsHost(url));
    }

    /** https URLなら小文字ホスト名、それ以外（http・不正・userinfo付き）はnull */
    static String httpsHost(String url) {
        if (url == null) return null;
        try {
            java.net.URI u = new java.net.URI(url.trim());
            if (!"https".equalsIgnoreCase(u.getScheme())) return null;
            if (u.getUserInfo() != null) return null;
            String host = u.getHost();
            return host == null ? null : host.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /** 自動確認してよい時刻か（前回から24時間以上、または未確認） */
    public static boolean shouldAutoCheck(long lastCheckMs, long nowMs) {
        if (lastCheckMs <= 0) return true;
        if (nowMs < lastCheckMs) // 時計が戻った場合は1日分まで待つ
            return lastCheckMs - nowMs > AUTO_INTERVAL_MS;
        return nowMs - lastCheckMs >= AUTO_INTERVAL_MS;
    }

    /** リリースノート冒頭（ダイアログ表示用に切り詰める） */
    public static String notesHead(String body, int maxChars) {
        if (body == null) return "";
        String s = body.replace("\r\n", "\n").trim();
        if (s.length() <= maxChars) return s;
        return s.substring(0, maxChars).trim() + "…";
    }

    /**
     * GitHub Releases API（latest）のJSONを解析する。
     * .apkアセットが複数ある場合は syndroid.apk を優先し、なければ最初の.apk。
     */
    @SuppressWarnings("unchecked")
    public static Release parseRelease(String json) throws IOException {
        Object root = new Sde.JsonParser(json).parse();
        if (!(root instanceof Map))
            throw new IOException("unexpected JSON");
        Map<String, Object> m = (Map<String, Object>) root;
        Release r = new Release();
        r.tag = str(m.get("tag_name"));
        r.name = str(m.get("name"));
        r.body = str(m.get("body"));
        r.htmlUrl = str(m.get("html_url"));
        if (!isTrustedPageUrl(r.htmlUrl)) r.htmlUrl = "";
        r.prerelease = Boolean.TRUE.equals(m.get("prerelease"));
        Object assets = m.get("assets");
        if (assets instanceof List) {
            Release fallback = null;
            for (Object o : (List<Object>) assets) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> a = (Map<String, Object>) o;
                String name = str(a.get("name"));
                if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk"))
                    continue;
                String url = str(a.get("browser_download_url"));
                // GitHub以外を指すAPKはダウンロード対象にしない
                if (!isTrustedDownloadUrl(url)) continue;
                long size = -1;
                Object sz = a.get("size");
                if (sz instanceof Number) size = ((Number) sz).longValue();
                if ("syndroid.apk".equalsIgnoreCase(name)) {
                    r.apkName = name; r.apkUrl = url; r.apkSize = size;
                    fallback = null;
                    break;
                }
                if (fallback == null) {
                    fallback = new Release();
                    fallback.apkName = name; fallback.apkUrl = url;
                    fallback.apkSize = size;
                }
            }
            if (fallback != null) {
                r.apkName = fallback.apkName;
                r.apkUrl = fallback.apkUrl;
                r.apkSize = fallback.apkSize;
            }
        }
        if (r.tag.isEmpty())
            throw new IOException("tag_name missing");
        return r;
    }

    static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }
}
