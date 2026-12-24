package jp.kurowa.syndroid;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * SynSpace（作った歌を公開する広場）のAPIクライアント純ロジック。
 * Android依存なし、テスト対象。実際の通信・UIは SynSpaceUi /
 * SynSpaceActivity が担当する。JSON解析は既存の Sde.JsonParser を流用。
 *
 * サーバーAPI仕様:
 *   GET  /api/songs?offset=0&limit=50
 *        -> {"songs":[{id,title,author,singer,likes,created_at,
 *            has_project,project_ext}],"total":N}（新しい順）
 *   POST /api/songs  {"title","author","singer","wav_base64",
 *            "sdpj_base64"(任意。旧 "sdp_base64" もサーバーは受付)}
 *        -> 201 {"id":"..."} / エラー {"error":"..."}
 *   GET  /api/songs/<id>/audio    -> WAV
 *   GET  /api/songs/<id>/project  -> .sdpj（旧投稿は .sdp。無ければ404）
 *   POST /api/songs/<id>/like     -> {"likes":N}
 *   POST /api/admin/login {"password"} -> {"token","expires_at"}
 *   POST /api/admin/logout（Bearer） / DELETE /api/songs/<id>（Bearer可）
 */
public class SynSpace {
    /**
     * デフォルトのSynSpaceサーバーURL。差し替えはここ1か所だけ。
     * （将来 Tailscale Funnel の https://<マシン名>.<tailnet>.ts.net
     *   固定URLが取れたら、この定数を書き換える）
     */
    public static final String DEFAULT_BASE_URL = "https://nmakadt-diginnos-pc.tail8adbc1.ts.net";

    /**
     * デフォルトサーバーへのフォールバック先（同一PC内のWaydroid用）。
     * Waydroid内ではFunnel URLがMagicDNSでTailscale IPに解決され、
     * tailscaledの443へブリッジ経由で届かないため、デフォルト使用時に
     * 到達不能だった場合だけ、WaydroidブリッジIPの平文httpへ切り替える。
     * 平文httpの許可は network security config でこのホストのみに限定。
     */
    public static final String FALLBACK_BASE_URL = "http://192.168.240.1:8940";

    /** 一覧の1ページ件数 */
    public static final int PAGE_LIMIT = 50;

    // サーバー応答（手動設定サーバー・MITM想定）を信頼しないための上限。
    // 巨大タイトルや大量の曲でUI生成・メモリを潰されないようにする。
    public static final int MAX_SONGS_PER_PAGE = 200;
    public static final int MAX_ID_CHARS = 128;
    public static final int MAX_TITLE_CHARS = 200;
    public static final int MAX_AUTHOR_CHARS = 100;
    public static final int MAX_SINGER_CHARS = 100;
    public static final int MAX_LIKES = 1000000000;
    public static final int MAX_TOTAL = 1000000;
    /** created_at の上限（2100年のミリ秒） */
    public static final long MAX_CREATED_AT = 4102444800000L;

    /** 投稿1件分 */
    public static class Song {
        public String id = "";
        public String title = "";
        public String author = "";
        /** 使っている歌声（音源名）。旧投稿は空 */
        public String singer = "";
        /** プロジェクト拡張子 "sdpj"/"sdp"/""（無し） */
        public String projectExt = "";
        public int likes = 0;
        /** 投稿日時（epoch秒。サーバーがミリ秒で返した場合はそのまま保持） */
        public long createdAt = 0;
        public boolean hasProject = false;

        /** 表示用の投稿日時ミリ秒（秒/ミリ秒どちらで来ても扱う） */
        public long createdAtMs() {
            if (createdAt <= 0) return 0;
            // 2100年（秒）より大きければミリ秒とみなす
            return createdAt > 4102444800L ? createdAt : createdAt * 1000L;
        }
    }

    /** 一覧レスポンス */
    public static class SongList {
        public final List<Song> songs = new ArrayList<Song>();
        public int total = 0;
    }

    // ---------- URL ----------

    /**
     * サーバーURLを正規化する。前後の空白と末尾スラッシュを取り除き、
     * スキームが無ければ https:// を補う（同一PC内フォールバック用
     * ホスト 192.168.240.1 のときだけ http://）。不正なURLなら null。
     * 空文字は null（呼び出し側でデフォルトへ落とす）。
     */
    public static String normalizeBaseUrl(String url) {
        if (url == null) return null;
        String u = url.trim();
        if (u.isEmpty()) return null;
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\\') return null;
        }
        int schemeEnd = u.indexOf("://");
        if (schemeEnd < 0) {
            // スキーム省略時は https を既定にする（平文へ落とさない）。
            // フォールバック用ホストだけは http が正規の経路。
            String h = u;
            int cut = h.length();
            int sl = h.indexOf('/'); if (sl >= 0) cut = Math.min(cut, sl);
            int qq = h.indexOf('?'); if (qq >= 0) cut = Math.min(cut, qq);
            int ff = h.indexOf('#'); if (ff >= 0) cut = Math.min(cut, ff);
            String hostPort0 = h.substring(0, cut);
            int colon0 = hostPort0.lastIndexOf(':');
            String host0 = colon0 >= 0
                ? hostPort0.substring(0, colon0) : hostPort0;
            u = ("192.168.240.1".equals(host0) ? "http://" : "https://") + u;
            schemeEnd = u.indexOf("://");
        }
        String scheme = u.substring(0, schemeEnd)
            .toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https"))
            return null;
        String rest = u.substring(schemeEnd + 3);
        // クエリ・フラグメントはサーバーURLには付けない
        int q = rest.indexOf('?');
        if (q >= 0) rest = rest.substring(0, q);
        int f = rest.indexOf('#');
        if (f >= 0) rest = rest.substring(0, f);
        while (rest.endsWith("/"))
            rest = rest.substring(0, rest.length() - 1);
        if (rest.isEmpty()) return null;
        // ホスト部（最初の / まで）が空・userinfo付きは不正
        int slash = rest.indexOf('/');
        String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
        if (hostPort.isEmpty() || hostPort.indexOf('@') >= 0)
            return null;
        String host = hostPort;
        int colon = hostPort.lastIndexOf(':');
        if (colon >= 0 && hostPort.indexOf(']') < colon) {
            host = hostPort.substring(0, colon);
            String port = hostPort.substring(colon + 1);
            if (port.isEmpty()) return null;
            for (int i = 0; i < port.length(); i++)
                if (!Character.isDigit(port.charAt(i))) return null;
            try {
                int p = Integer.parseInt(port);
                if (p < 1 || p > 65535) return null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (host.isEmpty()) return null;
        return scheme + "://" + rest;
    }

    /** 保存値（空・不正ならデフォルト）から使うベースURLを決める */
    public static String baseUrlOrDefault(String saved) {
        String n = normalizeBaseUrl(saved);
        return n != null ? n : DEFAULT_BASE_URL;
    }

    /** 平文httpのURLか（投稿前の注意表示用） */
    public static boolean isPlaintextUrl(String url) {
        String n = normalizeBaseUrl(url);
        return n != null && n.startsWith("http://");
    }

    /**
     * 接続候補のベースURL一覧（試す順）。
     * デフォルト使用時（未設定・不正・デフォルトと同一の保存値）のみ
     * [Funnel https, ブリッジフォールバック] の複数候補を返し、
     * preferred（前回成功した候補）が候補内にあれば先頭へ繰り上げる
     * （毎回タイムアウト待ちしないため）。
     * ユーザーが手動設定したURL（デフォルトと異なる保存値）は
     * その1件だけを返し、フォールバックしない。
     */
    public static List<String> candidateBaseUrls(String saved,
                                                 String preferred) {
        List<String> out = new ArrayList<String>();
        String n = normalizeBaseUrl(saved);
        if (n != null && !n.equals(DEFAULT_BASE_URL)) {
            out.add(n);
            return out;
        }
        String pref = normalizeBaseUrl(preferred);
        if (FALLBACK_BASE_URL.equals(pref)) {
            out.add(FALLBACK_BASE_URL);
            out.add(DEFAULT_BASE_URL);
        } else {
            out.add(DEFAULT_BASE_URL);
            out.add(FALLBACK_BASE_URL);
        }
        return out;
    }

    /**
     * 「サーバーへ到達できなかった」系の例外か（フォールバック可否判定）。
     * 接続拒否・名前解決失敗・タイムアウト・経路なし等のみ true。
     * HTTPエラー応答（4xx/5xx）や解析エラー等の通常IOExceptionは false
     * （サーバーには届いているので別候補へ切り替えない）。
     */
    public static boolean isUnreachable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException
                    || t instanceof java.net.UnknownHostException
                    || t instanceof java.net.SocketTimeoutException
                    || t instanceof java.net.NoRouteToHostException
                    || t instanceof java.net.PortUnreachableException)
                return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    public static String songsUrl(String base, int offset, int limit) {
        return baseUrlOrDefault(base) + "/api/songs?offset="
            + Math.max(0, offset) + "&limit=" + Math.max(1, limit);
    }
    public static String postSongUrl(String base) {
        return baseUrlOrDefault(base) + "/api/songs";
    }
    public static String audioUrl(String base, String id) {
        return baseUrlOrDefault(base) + "/api/songs/"
            + encodeSegment(id) + "/audio";
    }
    public static String projectUrl(String base, String id) {
        return baseUrlOrDefault(base) + "/api/songs/"
            + encodeSegment(id) + "/project";
    }
    public static String composeUrl(String base) {
        return baseUrlOrDefault(base) + "/api/compose";
    }
    public static String adminLoginUrl(String base) {
        return baseUrlOrDefault(base) + "/api/admin/login";
    }
    public static String adminLogoutUrl(String base) {
        return baseUrlOrDefault(base) + "/api/admin/logout";
    }
    public static String deleteSongUrl(String base, String id) {
        return baseUrlOrDefault(base) + "/api/songs/" + encodeSegment(id);
    }
    public static String likeUrl(String base, String id) {
        return baseUrlOrDefault(base) + "/api/songs/"
            + encodeSegment(id) + "/like";
    }

    /** パスセグメント用パーセントエンコード（非予約文字以外） */
    public static String encodeSegment(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            byte[] bytes = s.getBytes("UTF-8");
            for (byte b : bytes) {
                int c = b & 0xFF;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')
                        || c == '-' || c == '.' || c == '_' || c == '~') {
                    sb.append((char) c);
                } else {
                    sb.append('%');
                    sb.append(Character.toUpperCase(
                        Character.forDigit(c >> 4, 16)));
                    sb.append(Character.toUpperCase(
                        Character.forDigit(c & 0xF, 16)));
                }
            }
        } catch (Exception e) {
            return "";
        }
        return sb.toString();
    }

    // ---------- レスポンス解析 ----------

    /** GET /api/songs のJSONを解析する。idの無い要素は読み飛ばす */
    @SuppressWarnings("unchecked")
    public static SongList parseSongs(String json) throws IOException {
        Object root = new Sde.JsonParser(json).parse();
        if (!(root instanceof Map))
            throw new IOException("unexpected JSON");
        Map<String, Object> m = (Map<String, Object>) root;
        SongList out = new SongList();
        Object songs = m.get("songs");
        if (songs instanceof List) {
            java.util.HashSet<String> seen =
                new java.util.HashSet<String>();
            for (Object o : (List<Object>) songs) {
                if (out.songs.size() >= MAX_SONGS_PER_PAGE) break;
                if (!(o instanceof Map)) continue;
                Map<String, Object> s = (Map<String, Object>) o;
                Song song = new Song();
                song.id = cleanId(idString(s.get("id")));
                if (song.id.isEmpty() || !seen.add(song.id)) continue;
                song.title = sanitizeText(str(s.get("title")),
                    MAX_TITLE_CHARS);
                song.author = sanitizeText(str(s.get("author")),
                    MAX_AUTHOR_CHARS);
                song.likes = clampLikes(num(s.get("likes"), 0));
                double created = num(s.get("created_at"), 0);
                song.createdAt = created <= 0 ? 0
                    : (long) Math.min(created, (double) MAX_CREATED_AT);
                song.singer = sanitizeText(str(s.get("singer")),
                    MAX_SINGER_CHARS);
                song.hasProject = Boolean.TRUE.equals(s.get("has_project"));
                String ext = sanitizeText(str(s.get("project_ext")), 8)
                    .toLowerCase(java.util.Locale.ROOT);
                song.projectExt = ("sdpj".equals(ext) || "sdp".equals(ext))
                    ? ext : (song.hasProject ? "sdpj" : "");
                out.songs.add(song);
            }
        }
        double total = num(m.get("total"), out.songs.size());
        out.total = total <= 0 ? out.songs.size()
            : (int) Math.min(total, MAX_TOTAL);
        if (out.total < out.songs.size()) out.total = out.songs.size();
        return out;
    }

    /** POST /api/songs/<id>/like の {"likes":N} を読む */
    @SuppressWarnings("unchecked")
    public static int parseLikes(String json) throws IOException {
        Object root = new Sde.JsonParser(json).parse();
        if (!(root instanceof Map))
            throw new IOException("unexpected JSON");
        Object v = ((Map<String, Object>) root).get("likes");
        if (!(v instanceof Number))
            throw new IOException("likes missing");
        return clampLikes(((Number) v).doubleValue());
    }

    /** POST /api/songs の 201 {"id":"..."} を読む（無ければ空文字） */
    @SuppressWarnings("unchecked")
    public static String parseCreatedId(String json) {
        try {
            Object root = new Sde.JsonParser(json).parse();
            if (root instanceof Map)
                return cleanId(idString(
                    ((Map<String, Object>) root).get("id")));
        } catch (Exception ignored) {
        }
        return "";
    }

    /** エラーレスポンス {"error":"..."} の本文（無ければ null） */
    @SuppressWarnings("unchecked")
    public static String parseError(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            Object root = new Sde.JsonParser(json).parse();
            if (root instanceof Map) {
                String e = sanitizeText(
                    str(((Map<String, Object>) root).get("error")), 300);
                return e.isEmpty() ? null : e;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** POST /api/admin/login の {"token":...} を読む（無ければ空文字） */
    @SuppressWarnings("unchecked")
    public static String parseAdminToken(String json) {
        try {
            Object root = new Sde.JsonParser(json).parse();
            if (root instanceof Map) {
                String tok = str(((Map<String, Object>) root).get("token"));
                // トークンは表示しない。制御文字・過大なものは捨てる
                if (tok.length() > 512) return "";
                for (int i = 0; i < tok.length(); i++) {
                    char c = tok.charAt(i);
                    if (c < 0x21 || c == 0x7F) return "";
                }
                return tok;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** 管理ログインJSON（パスワードはそのまま送る。保存しない） */
    public static String buildAdminLoginJson(String password) {
        return "{\"password\":\"" + Sde.esc(password == null ? "" : password)
            + "\"}";
    }

    // ---------- 投稿JSON生成 ----------

    /** 制御文字を取り除く（Sde.esc が扱わない分を先に落とす） */
    public static String sanitizeText(String s, int maxChars) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < maxChars; i++) {
            char c = s.charAt(i);
            // 双方向制御文字（表示偽装）やBOMは落とす
            if ((c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069)
                    || c == 0x200E || c == 0x200F || c == 0xFEFF)
                continue;
            if (c < 0x20 || c == 0x7F) {
                if (c == '\n' || c == '\r' || c == '\t') sb.append(' ');
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /**
     * 投稿JSONの前半（wav_base64 の値の直前まで）。
     * 大きいWAVでも全体を文字列化せず、ストリーミング送信できるよう
     * 前半・中間・後半に分けている（buildPostJson はその組み立て）。
     */
    public static String postJsonPrefix(String title, String author) {
        return postJsonPrefix(title, author, "");
    }
    public static String postJsonPrefix(String title, String author,
                                        String singer) {
        return "{\"title\":\"" + Sde.esc(sanitizeText(title, 200))
            + "\",\"author\":\"" + Sde.esc(sanitizeText(author, 100))
            + "\",\"singer\":\""
            + Sde.esc(sanitizeText(singer, MAX_SINGER_CHARS))
            + "\",\"wav_base64\":\"";
    }
    /** wav_base64 の後ろ（プロジェクトがある場合は sdpj_base64 の直前まで） */
    public static String postJsonMiddle(boolean hasSdp) {
        return hasSdp ? "\",\"sdpj_base64\":\"" : "\"}";
    }
    /** sdp_base64 の後ろ */
    public static String postJsonSuffix() { return "\"}"; }

    /** 投稿JSON全体（base64文字列が手元にある場合・テスト用） */
    public static String buildPostJson(String title, String author,
                                       String wavBase64, String sdpBase64) {
        return buildPostJson(title, author, "", wavBase64, sdpBase64);
    }
    public static String buildPostJson(String title, String author,
                                       String singer, String wavBase64,
                                       String sdpBase64) {
        boolean hasSdp = sdpBase64 != null && !sdpBase64.isEmpty();
        StringBuilder sb = new StringBuilder();
        sb.append(postJsonPrefix(title, author, singer));
        sb.append(wavBase64 == null ? "" : wavBase64);
        sb.append(postJsonMiddle(hasSdp));
        if (hasSdp) sb.append(sdpBase64).append(postJsonSuffix());
        return sb.toString();
    }

    /** base64（改行なし）の文字数。Content-Length 計算用 */
    public static long base64Length(long byteCount) {
        if (byteCount <= 0) return 0;
        return ((byteCount + 2) / 3) * 4;
    }

    /** 投稿JSON全体のバイト数（UTF-8、ストリーミング送信用） */
    public static long postJsonLength(String title, String author,
                                      long wavBytes, long sdpBytes)
            throws IOException {
        return postJsonLength(title, author, "", wavBytes, sdpBytes);
    }
    public static long postJsonLength(String title, String author,
                                      String singer, long wavBytes,
                                      long sdpBytes) throws IOException {
        long len = postJsonPrefix(title, author, singer)
            .getBytes("UTF-8").length
            + base64Length(wavBytes)
            + postJsonMiddle(sdpBytes > 0).getBytes("UTF-8").length;
        if (sdpBytes > 0)
            len += base64Length(sdpBytes)
                + postJsonSuffix().getBytes("UTF-8").length;
        return len;
    }

    // ---------- いいね済み記録 ----------

    /** いいね済みID集合の保存形式（1行1ID）への変換 */
    public static String serializeLiked(java.util.Collection<String> ids) {
        StringBuilder sb = new StringBuilder();
        if (ids != null) {
            for (String id : ids) {
                if (id == null || id.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(id.replace('\n', ' ').replace('\r', ' '));
            }
        }
        return sb.toString();
    }
    public static java.util.LinkedHashSet<String> deserializeLiked(String s) {
        java.util.LinkedHashSet<String> out =
            new java.util.LinkedHashSet<String>();
        if (s == null) return out;
        for (String line : s.split("\n")) {
            if (out.size() >= 1000) break;
            String id = cleanId(line.trim());
            if (!id.isEmpty()) out.add(id);
        }
        return out;
    }

    // ---------- 小物 ----------

    static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }
    /** id は文字列想定だが、数値で来ても文字列化して受ける */
    static String idString(Object o) {
        if (o instanceof String) return ((String) o).trim();
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            if (d == Math.floor(d) && !Double.isInfinite(d))
                return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return "";
    }
    /** id から制御文字を取り除き長さを制限する（保存形式を壊さない） */
    static String cleanId(String id) {
        if (id == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length()
                && sb.length() < MAX_ID_CHARS; i++) {
            char c = id.charAt(i);
            if (c < 0x20 || c == 0x7F) continue;
            sb.append(c);
        }
        return sb.toString().trim();
    }
    static int clampLikes(double v) {
        if (Double.isNaN(v) || v <= 0) return 0;
        return (int) Math.min(v, MAX_LIKES);
    }
    static double num(Object o, double def) {
        if (!(o instanceof Number)) return def;
        double v = ((Number) o).doubleValue();
        return Double.isNaN(v) || Double.isInfinite(v) ? def : v;
    }
}
