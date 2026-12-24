package jp.kurowa.syndroid;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.util.Base64;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * SynSpace の通信・共通UI担当（OTA の UpdateUi と同じ方式）。
 * 通信先は設定されたSynSpaceサーバー（デフォルトは
 * SynSpace.DEFAULT_BASE_URL）のみ。デフォルト使用時は到達不能の
 * 場合に限り SynSpace.FALLBACK_BASE_URL（Waydroidブリッジ）へ
 * フォールバックする。投稿時はタイトル・作者名・
 * WAV（と任意で.sdpj）がそのサーバーへ送られる。
 * 純ロジック（URL正規化・JSON解析/生成）は SynSpace。
 */
public class SynSpaceUi {
    static final String PREF_URL = "synSpaceUrl";
    static final String PREF_AUTHOR = "synSpaceAuthor";
    static final String PREF_LIKED = "synSpaceLiked";
    /** 前回成功した接続候補（デフォルト使用時の優先順位用） */
    static final String PREF_PREFERRED = "synSpacePreferredUrl";

    /** 一覧・エラー等の小さいJSONの上限 */
    static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    /** WAVダウンロード上限（巨大応答でOOMさせない） */
    static final long MAX_AUDIO_BYTES = 128L * 1024 * 1024;
    /** .sdpjダウンロード上限（中身はproject.jsonのみの形式） */
    static final long MAX_PROJECT_BYTES = 32L * 1024 * 1024;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("syndroid", Context.MODE_PRIVATE);
    }
    static boolean en() { return Strings.en; }
    static String L(String ja, String en) { return en() ? en : ja; }
    static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }

    /** 現在のサーバーURL（未設定・不正ならデフォルト） */
    public static String baseUrl(Context c) {
        return SynSpace.baseUrlOrDefault(
            prefs(c).getString(PREF_URL, ""));
    }
    public static String savedAuthor(Context c) {
        return prefs(c).getString(PREF_AUTHOR, "");
    }
    public static void saveAuthor(Context c, String author) {
        prefs(c).edit().putString(PREF_AUTHOR,
            SynSpace.sanitizeText(author, 100)).apply();
    }

    /** 次回最初に試す候補が平文httpか（投稿前の注意表示用） */
    public static boolean plaintextRouteLikely(Context c) {
        java.util.List<String> candidates = SynSpace.candidateBaseUrls(
            prefs(c).getString(PREF_URL, ""),
            prefs(c).getString(PREF_PREFERRED, ""));
        return !candidates.isEmpty()
            && SynSpace.isPlaintextUrl(candidates.get(0));
    }
    /** 前回成功した候補が平文フォールバックか（接続経路の表示用） */
    public static boolean fallbackInUse(Context c) {
        return SynSpace.FALLBACK_BASE_URL.equals(
            prefs(c).getString(PREF_PREFERRED, ""))
            && SynSpace.candidateBaseUrls(
                prefs(c).getString(PREF_URL, ""), "").size() > 1;
    }

    // ---------- いいね済み（端末に記録して二重いいね防止） ----------
    public static Set<String> likedIds(Context c) {
        return SynSpace.deserializeLiked(
            prefs(c).getString(PREF_LIKED, ""));
    }
    public static boolean isLiked(Context c, String id) {
        return likedIds(c).contains(id);
    }
    public static void markLiked(Context c, String id) {
        LinkedHashSet<String> set =
            SynSpace.deserializeLiked(prefs(c).getString(PREF_LIKED, ""));
        set.add(id);
        // 際限なく増えないよう古いものから間引く（直近1000件）
        while (set.size() > 1000) {
            java.util.Iterator<String> it = set.iterator();
            it.next();
            it.remove();
        }
        prefs(c).edit().putString(PREF_LIKED,
            SynSpace.serializeLiked(set)).apply();
    }

    // ---------- HTTP ----------
    static HttpURLConnection open(String url, String method)
            throws Exception {
        HttpURLConnection conn =
            (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        // リダイレクトで別ホストへ誘導されない（APIは直接応答する前提。
        // https→httpへの格下げや内部アドレスへの誘導を防ぐ）
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent",
            "SynDroid/" + ReleaseNotes.VERSION_NAME);
        return conn;
    }

    /** 通信例外を理由付きの IOException に言い換える */
    static IOException friendly(Exception e) {
        if (e instanceof java.net.UnknownHostException)
            return new IOException(L(
                "サーバーに接続できません（オフラインか、サーバーURLが"
                    + "違う可能性があります）",
                "Cannot reach the server (offline, or the server URL "
                    + "may be wrong)"));
        if (e instanceof java.net.SocketTimeoutException)
            return new IOException(L(
                "通信がタイムアウトしました", "Network timed out"));
        String msg = e.getMessage();
        if (msg != null && msg.indexOf("Cleartext") >= 0)
            return new IOException(L(
                "平文httpは使えません。"
                    + "httpsのURLを設定してください",
                "Plain http is not allowed. "
                    + "Please use an https URL"));
        if (e instanceof IOException) return (IOException) e;
        return new IOException(msg != null ? msg
            : e.getClass().getSimpleName());
    }

    /** エラー応答から {"error":...} を読んで例外にする */
    static IOException httpError(HttpURLConnection conn, int code) {
        String detail = null;
        try {
            InputStream err = conn.getErrorStream();
            if (err != null) {
                String body = readText(err, MAX_JSON_BYTES);
                detail = SynSpace.parseError(body);
            }
        } catch (Exception ignored) {
        }
        if (code == 404 && detail == null)
            detail = L("見つかりませんでした", "Not found");
        return new IOException(detail != null
            ? detail + " (HTTP " + code + ")" : "HTTP " + code);
    }

    static String readText(InputStream in, int maxBytes) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            // 少しずつ流し続けるサーバーでスレッドを占有されないよう
            // 全体にも期限を付ける
            long deadline = System.currentTimeMillis() + 60000;
            while ((n = in.read(buf)) > 0) {
                if (System.currentTimeMillis() > deadline)
                    throw new IOException(L(
                        "通信がタイムアウトしました", "Network timed out"));
                bos.write(buf, 0, n);
                if (bos.size() > maxBytes)
                    throw new IOException(L(
                        "サーバーの応答が大きすぎます",
                        "Response too large"));
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    /** 進捗・キャンセル付きダウンロードの受け口 */
    public interface Transfer {
        void onProgress(long done, long total);
        boolean isCancelled();
    }

    static byte[] download(String url, long maxBytes, Transfer transfer)
            throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(url, "GET");
            int code = conn.getResponseCode();
            if (code != 200) throw httpError(conn, code);
            long total = conn.getContentLength();
            if (total > maxBytes)
                throw new IOException(L(
                    "ファイルが大きすぎます", "File too large"));
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                long deadline = System.currentTimeMillis() + 300000;
                while ((n = in.read(buf)) > 0) {
                    if (transfer != null && transfer.isCancelled())
                        throw new IOException("cancelled");
                    if (System.currentTimeMillis() > deadline)
                        throw new IOException(L(
                            "通信がタイムアウトしました",
                            "Network timed out"));
                    done += n;
                    if (done > maxBytes)
                        throw new IOException(L(
                            "ファイルが大きすぎます", "File too large"));
                    bos.write(buf, 0, n);
                    if (transfer != null) transfer.onProgress(done, total);
                }
                return bos.toByteArray();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------- API（ワーカースレッド用） ----------
    /**
     * 1候補への試行。phase.sent が true になった後の失敗は
     * 「送信開始後」とみなす（投稿・いいねの二重送信防止）。
     */
    interface Attempt<T> {
        T run(String base, Phase phase) throws Exception;
    }
    static class Phase { boolean sent = false; }

    /**
     * 候補を順に試す。次の候補へ進むのは、到達不能系の例外
     * （SynSpace.isUnreachable）で、かつ preSendOnly の場合は
     * 送信開始前の失敗のときだけ。HTTPエラー応答（4xx/5xx）では
     * フォールバックしない。成功した候補は保存して次回優先する。
     */
    static <T> T withFallback(Context c, boolean preSendOnly,
                              Attempt<T> attempt) throws Exception {
        java.util.List<String> candidates = SynSpace.candidateBaseUrls(
            prefs(c).getString(PREF_URL, ""),
            prefs(c).getString(PREF_PREFERRED, ""));
        Exception last = null;
        for (int i = 0; i < candidates.size(); i++) {
            Phase phase = new Phase();
            try {
                T result = attempt.run(candidates.get(i), phase);
                if (candidates.size() > 1)
                    prefs(c).edit().putString(PREF_PREFERRED,
                        candidates.get(i)).apply();
                return result;
            } catch (Exception e) {
                last = e;
                boolean canRetry = i + 1 < candidates.size()
                    && SynSpace.isUnreachable(e)
                    && !(preSendOnly && phase.sent)
                    && !"cancelled".equals(e.getMessage());
                if (!canRetry) break;
            }
        }
        throw friendly(last);
    }

    public static SynSpace.SongList fetchSongs(Context c, int offset)
            throws Exception {
        return withFallback(c, false, new Attempt<SynSpace.SongList>() {
            public SynSpace.SongList run(String base, Phase phase)
                    throws Exception {
                HttpURLConnection conn = null;
                try {
                    conn = open(SynSpace.songsUrl(base, offset,
                        SynSpace.PAGE_LIMIT), "GET");
                    int code = conn.getResponseCode();
                    if (code != 200) throw httpError(conn, code);
                    return SynSpace.parseSongs(
                        readText(conn.getInputStream(), MAX_JSON_BYTES));
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
    }

    /**
     * WAVをファイルへストリーミング保存する（全体をメモリに載せない。
     * 失敗・キャンセル時は部分ファイルを消す）。
     */
    public static void fetchAudioToFile(Context c, final String id,
                                        final File dest,
                                        final Transfer transfer)
            throws Exception {
        withFallback(c, false, new Attempt<Boolean>() {
            public Boolean run(String base, Phase phase) throws Exception {
                downloadToFile(SynSpace.audioUrl(base, id),
                    MAX_AUDIO_BYTES, transfer, dest);
                return Boolean.TRUE;
            }
        });
    }

    static void downloadToFile(String url, long maxBytes,
                               Transfer transfer, File dest)
            throws Exception {
        HttpURLConnection conn = null;
        boolean ok = false;
        try {
            conn = open(url, "GET");
            int code = conn.getResponseCode();
            if (code != 200) throw httpError(conn, code);
            long total = conn.getContentLength();
            if (total > maxBytes)
                throw new IOException(L(
                    "ファイルが大きすぎます", "File too large"));
            InputStream in = conn.getInputStream();
            try {
                OutputStream out = new FileOutputStream(dest);
                try {
                    byte[] buf = new byte[65536];
                    long done = 0;
                    int n;
                    long deadline = System.currentTimeMillis() + 600000;
                    while ((n = in.read(buf)) > 0) {
                        if (transfer != null && transfer.isCancelled())
                            throw new IOException("cancelled");
                        if (System.currentTimeMillis() > deadline)
                            throw new IOException(L(
                                "通信がタイムアウトしました",
                                "Network timed out"));
                        done += n;
                        if (done > maxBytes)
                            throw new IOException(L(
                                "ファイルが大きすぎます",
                                "File too large"));
                        out.write(buf, 0, n);
                        if (transfer != null)
                            transfer.onProgress(done, total);
                    }
                } finally {
                    out.close();
                }
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
            ok = true;
        } finally {
            if (conn != null) conn.disconnect();
            if (!ok && dest.exists()) dest.delete();
        }
    }

    public static byte[] fetchProject(Context c, final String id,
                                      final Transfer transfer)
            throws Exception {
        return withFallback(c, false, new Attempt<byte[]>() {
            public byte[] run(String base, Phase phase) throws Exception {
                return download(SynSpace.projectUrl(base, id),
                    MAX_PROJECT_BYTES, transfer);
            }
        });
    }

    /** いいねを送り、更新後のいいね数を返す（送信開始後の失敗では再送しない） */
    public static int like(Context c, final String id) throws Exception {
        Integer result = withFallback(c, true, new Attempt<Integer>() {
            public Integer run(String base, Phase phase) throws Exception {
                HttpURLConnection conn = null;
                try {
                    conn = open(SynSpace.likeUrl(base, id), "POST");
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(0);
                    conn.connect();  // 接続確立前の失敗だけフォールバック可
                    phase.sent = true;
                    conn.getOutputStream().close();
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 201)
                        throw httpError(conn, code);
                    try {
                        return Integer.valueOf(SynSpace.parseLikes(
                            readText(conn.getInputStream(),
                                MAX_JSON_BYTES)));
                    } catch (Exception parseFail) {
                        // いいね自体は記録済み。件数が読めなくても
                        // 再送で二重いいねしないよう -1 で知らせる
                        return Integer.valueOf(-1);
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
        return result.intValue();
    }

    /**
     * 曲を投稿する。WAV/.sdpj は base64 化しながら少しずつ書き、
     * 全体を1つの文字列にしない。キャンセル時は "cancelled" 例外。
     * 戻り値はサーバーが返した id（無ければ空文字）。
     * フォールバックは接続確立前（connect失敗等）のみで、
     * 送信開始後は二重投稿を避けるため別候補へ再送しない。
     */
    public static String postSong(Context c, final String title,
                                  final String author, final String singer,
                                  final byte[] wav, final byte[] sdp,
                                  final Transfer transfer,
                                  final HttpURLConnection[] connRef)
            throws Exception {
        final boolean hasSdp = sdp != null && sdp.length > 0;
        final long total = SynSpace.postJsonLength(title, author, singer,
            wav.length, hasSdp ? sdp.length : 0);
        try {
            return withFallback(c, true, new Attempt<String>() {
                public String run(String base, Phase phase)
                        throws Exception {
                    HttpURLConnection conn = null;
                    try {
                        conn = open(SynSpace.postSongUrl(base), "POST");
                        if (connRef != null) connRef[0] = conn;
                        conn.setReadTimeout(60000);
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type",
                            "application/json; charset=utf-8");
                        conn.setFixedLengthStreamingMode(total);
                        conn.connect();  // ここまでの失敗だけフォールバック可
                        phase.sent = true;
                        OutputStream out = conn.getOutputStream();
                        long[] done = {0};
                        writePart(out, SynSpace.postJsonPrefix(title, author, singer)
                            .getBytes("UTF-8"), done, total, transfer);
                        writeBase64(out, wav, done, total, transfer);
                        writePart(out, SynSpace.postJsonMiddle(hasSdp)
                            .getBytes("UTF-8"), done, total, transfer);
                        if (hasSdp) {
                            writeBase64(out, sdp, done, total, transfer);
                            writePart(out, SynSpace.postJsonSuffix()
                                .getBytes("UTF-8"), done, total, transfer);
                        }
                        out.flush();
                        out.close();
                        if (transfer != null && transfer.isCancelled())
                            throw new IOException("cancelled");
                        int code = conn.getResponseCode();
                        if (code != 200 && code != 201)
                            throw httpError(conn, code);
                        String body = readText(conn.getInputStream(),
                            MAX_JSON_BYTES);
                        return SynSpace.parseCreatedId(body);
                    } finally {
                        if (conn != null) conn.disconnect();
                    }
                }
            });
        } catch (Exception e) {
            if (transfer != null && transfer.isCancelled())
                throw new IOException("cancelled");
            throw e;
        }
    }

    static void writePart(OutputStream out, byte[] bytes, long[] done,
                          long total, Transfer transfer) throws Exception {
        if (transfer != null && transfer.isCancelled())
            throw new IOException("cancelled");
        out.write(bytes);
        done[0] += bytes.length;
        if (transfer != null) transfer.onProgress(done[0], total);
    }

    /** 3の倍数バイトずつ base64 化して書く（途中改行なし） */
    static void writeBase64(OutputStream out, byte[] data, long[] done,
                            long total, Transfer transfer) throws Exception {
        final int chunk = 3 * 16384;
        for (int off = 0; off < data.length; off += chunk) {
            if (transfer != null && transfer.isCancelled())
                throw new IOException("cancelled");
            int len = Math.min(chunk, data.length - off);
            byte[] part = new byte[len];
            System.arraycopy(data, off, part, 0, len);
            byte[] encoded = Base64.encode(part, Base64.NO_WRAP);
            out.write(encoded);
            done[0] += encoded.length;
            if (transfer != null) transfer.onProgress(done[0], total);
        }
    }

    /** 平文httpが許可される同一PC内フォールバック用ホストのURLか */
    static boolean isFallbackHostUrl(String normalized) {
        String prefix = "http://192.168.240.1";
        if (normalized == null || !normalized.startsWith(prefix))
            return false;
        if (normalized.length() == prefix.length()) return true;
        char c = normalized.charAt(prefix.length());
        return c == ':' || c == '/';
    }

    // ---------- 管理ログイン（アプリ内管理モード） ----------
    /** 管理ログイン。成功でセッショントークン（保存しない・表示しない） */
    public static String adminLogin(Context c, final String password)
            throws Exception {
        return withFallback(c, true, new Attempt<String>() {
            public String run(String base, Phase phase) throws Exception {
                HttpURLConnection conn = null;
                try {
                    conn = open(SynSpace.adminLoginUrl(base), "POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type",
                        "application/json; charset=utf-8");
                    byte[] body = SynSpace.buildAdminLoginJson(password)
                        .getBytes("UTF-8");
                    conn.setFixedLengthStreamingMode(body.length);
                    conn.connect();
                    phase.sent = true;
                    OutputStream out = conn.getOutputStream();
                    out.write(body);
                    out.close();
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 201)
                        throw httpError(conn, code);
                    String token = SynSpace.parseAdminToken(
                        readText(conn.getInputStream(), MAX_JSON_BYTES));
                    if (token.isEmpty())
                        throw new IOException(L(
                            "管理ログインの応答が不正です",
                            "Invalid admin login response"));
                    return token;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
    }

    /**
     * Gemini作曲支援（サーバー経由）。APIキーはサーバー側 api.txt に
     * あり、アプリには無い。送信開始後の失敗では別候補へ再送しない
     * （Geminiの無料枠を二重に消費しないため）。
     */
    public static GeminiCompose.Result compose(Context c,
            final String requestJson) throws Exception {
        return withFallback(c, true, new Attempt<GeminiCompose.Result>() {
            public GeminiCompose.Result run(String base, Phase phase)
                    throws Exception {
                HttpURLConnection conn = null;
                try {
                    conn = open(SynSpace.composeUrl(base), "POST");
                    conn.setReadTimeout(90000);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type",
                        "application/json; charset=utf-8");
                    byte[] body = requestJson.getBytes("UTF-8");
                    conn.setFixedLengthStreamingMode(body.length);
                    conn.connect();
                    phase.sent = true;
                    OutputStream out = conn.getOutputStream();
                    out.write(body);
                    out.close();
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 201)
                        throw httpError(conn, code);
                    return GeminiCompose.parseResponse(
                        readText(conn.getInputStream(), MAX_JSON_BYTES));
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
    }

    public static void adminLogout(Context c, final String token) {
        try {
            withFallback(c, true, new Attempt<Boolean>() {
                public Boolean run(String base, Phase phase)
                        throws Exception {
                    HttpURLConnection conn = null;
                    try {
                        conn = open(SynSpace.adminLogoutUrl(base), "POST");
                        conn.setRequestProperty("Authorization",
                            "Bearer " + token);
                        conn.setDoOutput(true);
                        conn.setFixedLengthStreamingMode(0);
                        conn.connect();
                        phase.sent = true;
                        conn.getOutputStream().close();
                        conn.getResponseCode();
                        return Boolean.TRUE;
                    } finally {
                        if (conn != null) conn.disconnect();
                    }
                }
            });
        } catch (Exception ignored) {
            // ログアウト失敗でも端末側のトークンは捨てる
        }
    }

    /** 管理セッションで曲を削除する */
    public static void adminDeleteSong(Context c, final String id,
                                       final String token)
            throws Exception {
        withFallback(c, true, new Attempt<Boolean>() {
            public Boolean run(String base, Phase phase) throws Exception {
                HttpURLConnection conn = null;
                try {
                    conn = open(SynSpace.deleteSongUrl(base, id), "DELETE");
                    conn.setRequestProperty("Authorization",
                        "Bearer " + token);
                    conn.connect();
                    phase.sent = true;
                    int code = conn.getResponseCode();
                    if (code != 200 && code != 204)
                        throw httpError(conn, code);
                    return Boolean.TRUE;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
    }

    // ---------- サーバーURL設定ダイアログ ----------
    /**
     * サーバーURL設定。保存したら onChanged を呼ぶ（null可）。
     * 空欄で保存するとデフォルトに戻る。
     */
    public static void showServerSettings(final Activity activity,
                                          final Runnable onChanged) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(activity, 20), dp(activity, 8),
                        dp(activity, 20), dp(activity, 8));
        TextView label = new TextView(activity);
        label.setText(L("SynSpaceサーバーURL", "SynSpace server URL"));
        form.addView(label);
        final EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setText(baseUrl(activity));
        input.setHint(SynSpace.DEFAULT_BASE_URL);
        form.addView(input);
        TextView note = new TextView(activity);
        note.setTextSize(12);
        note.setPadding(0, dp(activity, 8), 0, 0);
        note.setText(L(
            "投稿すると、タイトル・作者名・WAV（と.sdpjを付けた場合は"
                + "プロジェクト）がこのサーバーへ送られます。"
                + "空欄で保存するとデフォルト（"
                + SynSpace.DEFAULT_BASE_URL + "）に戻ります。"
                + "デフォルトのときは、接続できない場合に同一PC内の"
                + "Waydroid用アドレス（" + SynSpace.FALLBACK_BASE_URL
                + "）へ自動で切り替えます。手動で設定したURLは"
                + "そのURLだけを使います。平文httpは上記アドレス以外"
                + "使えないので、httpsのURLにしてください。",
            "When you post, the title, author name and WAV (plus the "
                + "project .sdpj if included) are sent to this server. "
                + "Save an empty field to return to the default ("
                + SynSpace.DEFAULT_BASE_URL + "). With the default, if "
                + "it cannot be reached the app automatically falls "
                + "back to the same-PC Waydroid address ("
                + SynSpace.FALLBACK_BASE_URL + "); a manually set URL "
                + "is used alone. Plain http is not allowed except "
                + "for that address; please use an https URL."));
        form.addView(note);

        new AlertDialog.Builder(activity)
            .setTitle(L("SynSpace設定", "SynSpace Settings"))
            .setView(form)
            .setPositiveButton(L("保存", "Save"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String raw = input.getText().toString().trim();
                        if (raw.isEmpty()) {
                            prefs(activity).edit().remove(PREF_URL)
                                .remove(PREF_PREFERRED).apply();
                            AppToast.show(activity, L(
                                "デフォルトのサーバーに戻しました",
                                "Back to the default server"));
                            if (onChanged != null) onChanged.run();
                            return;
                        }
                        String normalized =
                            SynSpace.normalizeBaseUrl(raw);
                        if (normalized != null
                                && SynSpace.isPlaintextUrl(normalized)
                                && !isFallbackHostUrl(normalized)) {
                            AppToast.showError(activity, L(
                                "平文httpは同一PC内アドレス以外"
                                    + "使えません。httpsのURLに"
                                    + "してください",
                                "Plain http is only allowed for the "
                                    + "same-PC address. Please use an "
                                    + "https URL"));
                            return;
                        }
                        if (normalized == null) {
                            AppToast.showError(activity, L(
                                "URLの形式が正しくありません",
                                "That URL does not look valid"));
                            return;
                        }
                        prefs(activity).edit()
                            .putString(PREF_URL, normalized)
                            .remove(PREF_PREFERRED).apply();
                        AppToast.show(activity, L(
                            "サーバーURLを保存しました: ",
                            "Server URL saved: ") + normalized);
                        if (onChanged != null) onChanged.run();
                    }
                })
            .setNegativeButton(L("キャンセル", "Cancel"), null)
            .show();
    }

    // ---------- 投稿（進捗ダイアログ付き） ----------
    /**
     * WAV（と任意で.sdpj）を投稿する。進捗表示・キャンセル可。
     * 成功/失敗/キャンセルはトーストで知らせ、成功時は onSuccess。
     */
    public static void postWithProgress(final Activity activity,
                                        final String title,
                                        final String author,
                                        final String singer,
                                        final byte[] wav,
                                        final byte[] sdp,
                                        final Runnable onSuccess) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(activity, 20), dp(activity, 16),
                        dp(activity, 20), dp(activity, 8));
        final ProgressBar bar = new ProgressBar(activity, null,
            android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        form.addView(bar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 24)));
        final TextView status = new TextView(activity);
        status.setText(L("投稿しています…", "Posting…"));
        status.setTextSize(13);
        form.addView(status);

        final boolean[] cancelled = {false};
        final HttpURLConnection[] connRef = {null};
        final AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle(L("SynSpaceに投稿", "Post to SynSpace"))
            .setView(form)
            .setCancelable(false)
            .setNegativeButton(L("キャンセル", "Cancel"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        cancelled[0] = true;
                        if (connRef[0] != null) connRef[0].disconnect();
                    }
                })
            .create();
        dialog.show();

        new Thread(new Runnable() {
            public void run() {
                String error = null;
                try {
                    postSong(activity, title, author, singer, wav, sdp,
                        new Transfer() {
                            public void onProgress(final long done,
                                                   final long total) {
                                activity.runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (total > 0) {
                                            int pct = (int) (done * 100
                                                / total);
                                            bar.setProgress(pct);
                                            status.setText(pct + "%  ("
                                                + String.format(
                                                    java.util.Locale.US,
                                                    "%.1f / %.1f MB",
                                                    done / 1048576.0,
                                                    total / 1048576.0)
                                                + ")");
                                        }
                                    }
                                });
                            }
                            public boolean isCancelled() {
                                return cancelled[0];
                            }
                        }, connRef);
                } catch (Exception e) {
                    error = cancelled[0] ? "cancelled"
                        : (e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName());
                }
                final String err = error;
                activity.runOnUiThread(new Runnable() {
                    public void run() {
                        try { dialog.dismiss(); }
                        catch (Exception ignored) {}
                        if (activity.isFinishing()) return;
                        if ("cancelled".equals(err)) {
                            AppToast.show(activity, L(
                                "投稿をキャンセルしました",
                                "Post cancelled"));
                        } else if (err != null) {
                            AppToast.showError(activity, L(
                                "投稿に失敗しました: ",
                                "Post failed: ") + err);
                        } else {
                            saveAuthor(activity, author);
                            AppToast.show(activity,
                                SynSpaceUi.fallbackInUse(activity)
                                ? L("SynSpaceに投稿しました！"
                                        + "（同一PC内アドレス経由）",
                                    "Posted to SynSpace! "
                                        + "(via the same-PC address)")
                                : L("SynSpaceに投稿しました！",
                                    "Posted to SynSpace!"));
                            if (onSuccess != null) onSuccess.run();
                        }
                    }
                });
            }
        }).start();
    }
}
