package jp.kurowa.syndroid;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/**
 * SynSpace画面: 作った歌を公開する広場。
 * サーバー（設定で変更可、デフォルト SynSpace.DEFAULT_BASE_URL）から
 * 曲一覧を取得し、WAV再生・いいね・.sdpプロジェクトを開く。
 * 投稿はエディターの「その他」タブから行う。
 */
public class SynSpaceActivity extends Activity {
    final List<SynSpace.Song> songs = new ArrayList<SynSpace.Song>();
    int total = 0;
    boolean loading = false;
    boolean refreshPending = false;
    int playSeq = 0;  // 再生ダウンロードの世代（古い結果を捨てる）
    static final int MAX_DISPLAYED = 1000;
    LinearLayout listContainer;
    TextView statusLabel;
    Button refreshBtn;
    Button moreBtn;

    MediaPlayer player;
    String playingId = null;      // 再生中（ダウンロード中含む）の曲id
    boolean playLoading = false;
    final Map<String, File> audioCache = new HashMap<String, File>();
    final Set<String> likeInFlight = new HashSet<String>();
    final Set<String> projectInFlight = new HashSet<String>();
    volatile boolean destroyed = false;

    static String L(String ja, String en) { return Strings.en ? en : ja; }
    int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
    int resId(String type, String name) {
        return getResources().getIdentifier(name, type, getPackageName());
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Strings.load(this);
        BetaUi.installCrashGuard(this, null);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFDF8);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(0xFFF7F1E3);
        header.setPadding(dp(20), dp(20), dp(20), dp(14));
        TextView title = new TextView(this);
        title.setText("🌐 SynSpace");
        title.setTextColor(0xFF2B2B2B);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);
        TextView sub = new TextView(this);
        sub.setText(L("みんなが投稿した歌を聞ける広場です。"
                + "投稿はエディターの「その他」タブからできます。",
            "A place to listen to songs everyone posted. "
                + "Post yours from the editor's More tab."));
        sub.setTextColor(0xFF6B5D43);
        sub.setTextSize(13);
        header.addView(sub);
        root.addView(header);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setPadding(dp(16), dp(10), dp(16), dp(4));
        refreshBtn = flatButton(L("🔄 更新", "🔄 Refresh"),
            new View.OnClickListener() {
                public void onClick(View v) { refresh(); }
            });
        toolbar.addView(refreshBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button settingsBtn = flatButton(L("サーバー設定", "Server"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    SynSpaceUi.showServerSettings(
                        SynSpaceActivity.this, new Runnable() {
                            public void run() { refresh(); }
                        });
                }
            });
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        setLp.leftMargin = dp(8);
        toolbar.addView(settingsBtn, setLp);
        Button backBtn = flatButton(L("戻る", "Back"),
            new View.OnClickListener() {
                public void onClick(View v) { finish(); }
            });
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        backLp.leftMargin = dp(8);
        toolbar.addView(backBtn, backLp);
        root.addView(toolbar);

        statusLabel = new TextView(this);
        statusLabel.setTextSize(13);
        statusLabel.setTextColor(0xFF666666);
        statusLabel.setPadding(dp(20), dp(4), dp(20), dp(4));
        root.addView(statusLabel);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(16), dp(4), dp(16), dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(listContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        BetaUi.applyTextScale(root, BetaUi.textScale(this));
        setContentView(root);
        refresh();
    }

    Button flatButton(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setContentDescription(text);
        AppUi.styleFlatButton(this, b, 0xFFFFFDF8, 0xFFB8A88F, 0xFF2B2B2B);
        b.setOnClickListener(listener);
        return b;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        stopPlayer();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        stopPlayer();
        finish();
        overridePendingTransition(resId("anim", "slide_in_left"),
            resId("anim", "slide_out_right"));
    }

    // ---------- 一覧 ----------
    void refresh() {
        if (loading) { refreshPending = true; return; }
        stopPlayer();
        songs.clear();
        total = 0;
        loadPage(0);
    }

    void loadPage(final int offset) {
        if (loading) return;
        loading = true;
        if (refreshBtn != null) refreshBtn.setEnabled(false);
        statusLabel.setText(L("読み込んでいます…（",
            "Loading… (") + SynSpaceUi.baseUrl(this) + ")");
        new Thread(new Runnable() { public void run() {
            try {
                final SynSpace.SongList result =
                    SynSpaceUi.fetchSongs(SynSpaceActivity.this, offset);
                runOnUiThread(new Runnable() { public void run() {
                    loading = false;
                    if (refreshBtn != null) refreshBtn.setEnabled(true);
                    if (destroyed) return;
                    if (refreshPending) {
                        refreshPending = false;
                        refresh();
                        return;
                    }
                    if (offset == 0) songs.clear();
                    // ページ境界のずれや細工応答で同じ曲が重ならないよう
                    // idで重複を除き、表示件数にも上限を付ける
                    java.util.HashSet<String> have =
                        new java.util.HashSet<String>();
                    for (SynSpace.Song s0 : songs) have.add(s0.id);
                    for (SynSpace.Song s0 : result.songs) {
                        if (songs.size() >= MAX_DISPLAYED) break;
                        if (have.add(s0.id)) songs.add(s0);
                    }
                    total = result.total;
                    renderList();
                    String route = SynSpaceUi.fallbackInUse(
                        SynSpaceActivity.this)
                        ? L("（同一PC内アドレス・平文httpで接続中）",
                            " (connected via the same-PC plain-http "
                                + "address)")
                        : "";
                    statusLabel.setText((songs.isEmpty()
                        ? L("まだ投稿がありません。最初の1曲を投稿してみよう！",
                            "No songs yet. Post the first one!")
                        : L(songs.size() + " / " + total + " 曲",
                            songs.size() + " / " + total
                                + " song(s)")) + route);
                } });
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    loading = false;
                    if (refreshBtn != null) refreshBtn.setEnabled(true);
                    if (destroyed) return;
                    if (refreshPending) {
                        refreshPending = false;
                        refresh();
                        return;
                    }
                    renderList();
                    String msg = e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName();
                    statusLabel.setText(L(
                        "読み込めませんでした。サーバーが起動しているか、"
                            + "URLを確認してください。",
                        "Could not load. Check that the server is "
                            + "running and the URL is correct."));
                    AppToast.showError(SynSpaceActivity.this, L(
                        "SynSpaceを読み込めませんでした: ",
                        "Could not load SynSpace: ") + msg);
                } });
            }
        } }).start();
    }

    void renderList() {
        listContainer.removeAllViews();
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
            "yyyy/MM/dd HH:mm", Locale.getDefault());
        java.util.Set<String> liked = SynSpaceUi.likedIds(this);
        for (final SynSpace.Song song : songs) {
            listContainer.addView(songCard(song, fmt, liked));
        }
        if (songs.size() < total && songs.size() < MAX_DISPLAYED) {
            moreBtn = flatButton(L("もっと見る", "Load more"),
                new View.OnClickListener() {
                    public void onClick(View v) { loadPage(songs.size()); }
                });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            listContainer.addView(moreBtn, lp);
        }
    }

    View songCard(final SynSpace.Song song,
                  java.text.SimpleDateFormat fmt,
                  java.util.Set<String> likedIds) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(8));
        bg.setStroke(Math.max(2, dp(2)), 0xFFB8A88F);
        card.setBackground(bg);

        TextView title = new TextView(this);
        title.setText(song.title.isEmpty()
            ? L("（無題）", "(Untitled)") : song.title);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF2B2B2B);
        card.addView(title);

        TextView meta = new TextView(this);
        String author = song.author.isEmpty()
            ? L("名無し", "Anonymous") : song.author;
        long ms = song.createdAtMs();
        meta.setText(author + (ms > 0
            ? "  ·  " + fmt.format(new Date(ms)) : ""));
        meta.setMaxLines(1);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.setTextSize(12);
        meta.setTextColor(0xFF666666);
        card.addView(meta);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);

        boolean isPlaying = song.id.equals(playingId);
        Button playBtn = flatButton(isPlaying
                ? (playLoading ? L("読み込み中…", "Loading…")
                               : L("■ 停止", "■ Stop"))
                : L("▶ 再生", "▶ Play"),
            new View.OnClickListener() {
                public void onClick(View v) { togglePlay(song); }
            });
        row.addView(playBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean liked = likedIds.contains(song.id);
        Button likeBtn = flatButton(
            (liked ? "♥ " : "♡ ") + song.likes,
            new View.OnClickListener() {
                public void onClick(View v) { like(song); }
            });
        likeBtn.setContentDescription(L("いいね ", "Like ") + song.likes);
        if (liked) likeBtn.setTextColor(0xFFE91E63);
        likeBtn.setEnabled(!liked && !likeInFlight.contains(song.id));
        LinearLayout.LayoutParams likeLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        likeLp.leftMargin = dp(8);
        row.addView(likeBtn, likeLp);

        if (song.hasProject) {
            Button projBtn = flatButton(
                L("📁 プロジェクト", "📁 Project"),
                new View.OnClickListener() {
                    public void onClick(View v) { openProject(song); }
                });
            projBtn.setEnabled(projectInFlight.isEmpty());
            LinearLayout.LayoutParams projLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
            projLp.leftMargin = dp(8);
            row.addView(projBtn, projLp);
        }
        card.addView(row);

        // カード自体のタップでも再生/停止
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { togglePlay(song); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    // ---------- 再生 ----------
    void togglePlay(final SynSpace.Song song) {
        if (song.id.equals(playingId)) {
            stopPlayer();
            renderList();
            return;
        }
        stopPlayer();
        playingId = song.id;
        playLoading = true;
        final int seq = ++playSeq;
        renderList();
        final File cached = audioCache.get(song.id);
        if (cached != null && cached.exists()) {
            playFile(song, cached);
            return;
        }
        new Thread(new Runnable() { public void run() {
            File tmp = null;
            try {
                File dir = new File(getCacheDir(), "synspace");
                if (!dir.exists()) dir.mkdirs();
                // 同じ曲を選び直しても書き込みが競合しないよう
                // 一時ファイルへ落としてから差し替える
                tmp = new File(dir, "dl-" + seq + ".tmp");
                SynSpaceUi.fetchAudioToFile(
                    SynSpaceActivity.this, song.id, tmp,
                    new SynSpaceUi.Transfer() {
                        public void onProgress(long done, long total) {}
                        public boolean isCancelled() {
                            return destroyed || seq != playSeq;
                        }
                    });
                final File f = new File(dir, "song-"
                    + song.id.replaceAll("[^A-Za-z0-9._-]", "_") + ".wav");
                if (f.exists()) f.delete();
                if (!tmp.renameTo(f))
                    throw new IOException("cache write failed");
                tmp = null;
                runOnUiThread(new Runnable() { public void run() {
                    audioCache.put(song.id, f);
                    pruneAudioCache(f);
                    if (destroyed || seq != playSeq
                            || !song.id.equals(playingId)) return;
                    playFile(song, f);
                } });
            } catch (final Exception e) {
                if (tmp != null && tmp.exists()) tmp.delete();
                runOnUiThread(new Runnable() { public void run() {
                    if (destroyed || seq != playSeq
                            || !song.id.equals(playingId)) return;
                    playingId = null;
                    playLoading = false;
                    renderList();
                    AppToast.showError(SynSpaceActivity.this, L(
                        "再生できませんでした: ", "Could not play: ")
                        + (e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName()));
                } });
            }
        } }).start();
    }

    void playFile(final SynSpace.Song song, File f) {
        try {
            stopPlayerKeepId();
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.setOnPreparedListener(
                new MediaPlayer.OnPreparedListener() {
                    public void onPrepared(MediaPlayer mp) {
                        if (destroyed || mp != player
                                || !song.id.equals(playingId)) return;
                        playLoading = false;
                        mp.start();
                        renderList();
                    }
                });
            player.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer mp) {
                        if (mp != player) return;
                        stopPlayerKeepId();
                        if (song.id.equals(playingId)) {
                            playingId = null;
                            playLoading = false;
                            renderList();
                        }
                    }
                });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    if (mp == player) {
                        stopPlayerKeepId();
                        if (song.id.equals(playingId)) {
                            playingId = null;
                            playLoading = false;
                            renderList();
                            AppToast.showError(SynSpaceActivity.this, L(
                                "このWAVを再生できませんでした",
                                "Could not play this WAV"));
                        }
                    }
                    return true;
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            playingId = null;
            playLoading = false;
            renderList();
            AppToast.showError(this, L("再生できませんでした: ",
                "Could not play: ")
                + (e.getMessage() != null ? e.getMessage() : ""));
        }
    }

    void stopPlayerKeepId() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
    }
    void stopPlayer() {
        playSeq++;  // 進行中のダウンロード結果を無効化
        stopPlayerKeepId();
        playingId = null;
        playLoading = false;
    }

    /** キャッシュは直近の1曲だけ残す（容量を際限なく使わない） */
    void pruneAudioCache(File keep) {
        File dir = new File(getCacheDir(), "synspace");
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.equals(keep) && f.isFile()) f.delete();
            }
        }
        java.util.Iterator<Map.Entry<String, File>> it =
            audioCache.entrySet().iterator();
        while (it.hasNext()) {
            if (!it.next().getValue().equals(keep)) it.remove();
        }
    }

    // ---------- いいね ----------
    void like(final SynSpace.Song song) {
        if (SynSpaceUi.isLiked(this, song.id)) {
            AppToast.show(this, L("いいね済みです", "Already liked"));
            return;
        }
        if (likeInFlight.contains(song.id)) return; // 連打防止
        likeInFlight.add(song.id);
        renderList();
        new Thread(new Runnable() { public void run() {
            try {
                final int likes =
                    SynSpaceUi.like(SynSpaceActivity.this, song.id);
                runOnUiThread(new Runnable() { public void run() {
                    likeInFlight.remove(song.id);
                    if (destroyed) return;
                    // -1: 件数は読めなかったがいいねは記録済み
                    song.likes = likes >= 0 ? likes : song.likes + 1;
                    SynSpaceUi.markLiked(SynSpaceActivity.this, song.id);
                    renderList();
                    AppToast.show(SynSpaceActivity.this,
                        L("いいねしました ♥", "Liked ♥"));
                } });
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    likeInFlight.remove(song.id);
                    if (destroyed) return;
                    renderList();
                    AppToast.showError(SynSpaceActivity.this, L(
                        "いいねできませんでした: ", "Could not like: ")
                        + (e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName()));
                } });
            }
        } }).start();
    }

    // ---------- プロジェクトを開く ----------
    void openProject(final SynSpace.Song song) {
        // 同時ダウンロードで一時ファイルを取り違えないよう1件ずつ
        if (!projectInFlight.isEmpty()) return;
        projectInFlight.add(song.id);
        renderList();
        AppToast.show(this, L("プロジェクトをダウンロードしています…",
            "Downloading project…"));
        new Thread(new Runnable() { public void run() {
            try {
                byte[] sdp = SynSpaceUi.fetchProject(
                    SynSpaceActivity.this, song.id,
                    new SynSpaceUi.Transfer() {
                        public void onProgress(long done, long total) {}
                        public boolean isCancelled() { return destroyed; }
                    });
                // 壊れたプロジェクトでエディターを開かない
                Sdp.parse(sdp);
                File f = new File(getCacheDir(), "synspace-open-"
                    + song.id.replaceAll("[^A-Za-z0-9._-]", "_") + ".sdp");
                FileOutputStream out = new FileOutputStream(f);
                out.write(sdp);
                out.close();
                final String path = f.getAbsolutePath();
                runOnUiThread(new Runnable() { public void run() {
                    projectInFlight.remove(song.id);
                    if (destroyed) return;
                    renderList();
                    stopPlayer();
                    Intent intent = new Intent(SynSpaceActivity.this,
                        NoteEditActivity.class);
                    intent.putExtra("sdpFile", path);
                    startActivity(intent);
                    overridePendingTransition(
                        resId("anim", "slide_in_right"),
                        resId("anim", "slide_out_left"));
                } });
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    projectInFlight.remove(song.id);
                    if (destroyed) return;
                    renderList();
                    AppToast.showError(SynSpaceActivity.this, L(
                        "プロジェクトを開けませんでした: ",
                        "Could not open the project: ")
                        + (e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName()));
                } });
            }
        } }).start();
    }
}
