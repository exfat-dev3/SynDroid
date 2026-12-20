package jp.kurowa.syndroid;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * OTAアップデートのUI・通信担当。
 * 通信先は GitHub Releases API（最新リリース確認）と、そのAPKアセット
 * ダウンロードのみ。個人情報は送信しない（User-Agentはアプリ名と版のみ）。
 * バージョン比較とJSON解析は UpdateCheck（純ロジック）。
 */
public class UpdateUi {
    static final String PREF_AUTO = "autoUpdateCheck";
    static final String PREF_LAST = "lastUpdateCheck";
    static final String PREF_PENDING = "pendingUpdateApk";
    private static boolean checking = false;
    private static boolean awaitingInstallPermission = false;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("syndroid", Context.MODE_PRIVATE);
    }
    static boolean en() { return Strings.en; }
    static String L(String ja, String en) { return en() ? en : ja; }
    static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }

    /** 起動時の自動確認（設定ONかつ1日1回まで）。最新なら何も出さない */
    public static void maybeAutoCheck(final Activity activity) {
        SharedPreferences p = prefs(activity);
        if (!p.getBoolean(PREF_AUTO, true)) return;
        long now = System.currentTimeMillis();
        if (!UpdateCheck.shouldAutoCheck(p.getLong(PREF_LAST, 0), now)) return;
        check(activity, false);
    }

    /** アップデート確認。manual=true なら「最新です」も表示する */
    public static void check(final Activity activity, final boolean manual) {
        synchronized (UpdateUi.class) {
            if (checking) {
                if (manual) AppToast.show(activity,
                    L("アップデートを確認中です…", "Checking for updates…"));
                return;
            }
            checking = true;
        }
        // 手動確認は回数制限なし。開発者モードでは自動確認の
        // 1日1回枠も消費しない（何回押しても自動確認に影響しない）
        boolean devMode = prefs(activity).getBoolean("devMode", false);
        if (!(manual && devMode)) {
            prefs(activity).edit()
                .putLong(PREF_LAST, System.currentTimeMillis()).apply();
        }
        if (manual) AppToast.show(activity,
            L("アップデートを確認しています…", "Checking for updates…"));
        new Thread(new Runnable() {
            public void run() {
                UpdateCheck.Release release = null;
                String error = null;
                try {
                    release = fetchLatest();
                } catch (Exception e) {
                    error = e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName();
                }
                final UpdateCheck.Release r = release;
                final String err = error;
                synchronized (UpdateUi.class) { checking = false; }
                activity.runOnUiThread(new Runnable() {
                    public void run() {
                        if (activity.isFinishing()) return;
                        if (err != null) {
                            AppToast.showError(activity, L(
                                "アップデート確認に失敗しました: ",
                                "Update check failed: ") + err);
                        } else if (UpdateCheck.isNewer(r.tag,
                                ReleaseNotes.VERSION_NAME)) {
                            showUpdateDialog(activity, r);
                        } else if (manual) {
                            AppToast.show(activity, L(
                                "最新版です（v" + ReleaseNotes.VERSION_NAME + "）",
                                "You are up to date (v"
                                    + ReleaseNotes.VERSION_NAME + ")"));
                        }
                    }
                });
            }
        }).start();
    }

    /** GitHub Releases API から最新リリースを取得（ワーカースレッド用） */
    static UpdateCheck.Release fetchLatest() throws Exception {
        HttpURLConnection conn = open(UpdateCheck.API_URL);
        try {
            int code = conn.getResponseCode();
            if (code == 403 || code == 429)
                throw new java.io.IOException(L(
                    "GitHub APIの利用制限に達しました。しばらく待ってから"
                        + "もう一度試してください",
                    "GitHub API rate limit reached. Please try again later"));
            if (code != 200)
                throw new java.io.IOException("HTTP " + code);
            String json = readAll(conn.getInputStream(), 2 * 1024 * 1024);
            return UpdateCheck.parseRelease(json);
        } catch (java.net.UnknownHostException e) {
            throw new java.io.IOException(L(
                "ネットワークに接続できません（オフライン？）",
                "No network connection (offline?)"));
        } catch (java.net.SocketTimeoutException e) {
            throw new java.io.IOException(L(
                "通信がタイムアウトしました", "Network timed out"));
        } finally {
            conn.disconnect();
        }
    }

    static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn =
            (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent",
            "SynDroid/" + ReleaseNotes.VERSION_NAME);
        return conn;
    }

    static String readAll(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > maxBytes)
                throw new java.io.IOException("response too large");
        }
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 新版ありダイアログ（バージョン＋リリースノート冒頭） */
    static void showUpdateDialog(final Activity activity,
                                 final UpdateCheck.Release r) {
        StringBuilder msg = new StringBuilder();
        msg.append(L("新しいバージョン v", "Version v")).append(r.version())
           .append(L(" が公開されています（現在 v",
                       " is available (you have v"))
           .append(ReleaseNotes.VERSION_NAME).append("）");
        if (r.apkSize > 0)
            msg.append("\nAPK: ")
               .append(String.format(java.util.Locale.US, "%.1f MB",
                       r.apkSize / 1048576.0));
        String notes = UpdateCheck.notesHead(r.body, 600);
        if (!notes.isEmpty()) msg.append("\n\n").append(notes);
        if (!r.hasApk())
            msg.append("\n\n").append(L(
                "このリリースにはAPKが添付されていないため、"
                    + "リリースページから入手してください。",
                "This release has no APK attached; please get it "
                    + "from the release page."));

        TextView tv = new TextView(activity);
        tv.setText(msg.toString());
        tv.setTextSize(14);
        tv.setPadding(dp(activity, 20), dp(activity, 12),
                      dp(activity, 20), dp(activity, 4));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(tv);

        AlertDialog.Builder b = new AlertDialog.Builder(activity)
            .setTitle(L("アップデートがあります", "Update available"))
            .setView(scroll)
            .setNegativeButton(L("あとで", "Later"), null);
        if (r.hasApk()) {
            b.setPositiveButton(L("ダウンロードしてインストール",
                    "Download & install"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        download(activity, r);
                    }
                });
        } else {
            b.setPositiveButton(L("リリースページを開く", "Open release page"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        openPage(activity, r.htmlUrl.isEmpty()
                            ? UpdateCheck.RELEASES_URL : r.htmlUrl);
                    }
                });
        }
        b.show();
    }

    static void openPage(Activity activity, String url) {
        try {
            activity.startActivity(
                new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            AppToast.showError(activity,
                L("ページを開けませんでした", "Could not open the page"));
        }
    }

    /** APKダウンロード（進捗表示・キャンセル可）→インストーラー起動 */
    static void download(final Activity activity,
                         final UpdateCheck.Release r) {
        final String fileName = "syndroid-"
            + r.version().replaceAll("[^A-Za-z0-9._-]", "_") + ".apk";
        final File dir = new File(activity.getCacheDir(), "share");
        if (!dir.exists()) dir.mkdirs();
        final File outFile = new File(dir, fileName);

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
        status.setText(L("ダウンロード中…", "Downloading…"));
        status.setTextSize(13);
        form.addView(status);

        final boolean[] cancelled = {false};
        final HttpURLConnection[] connRef = {null};
        final AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle(L("v", "Downloading v") + r.version()
                + L(" をダウンロード中", ""))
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
                    if (!UpdateCheck.isTrustedDownloadUrl(r.apkUrl))
                        throw new java.io.IOException(L(
                            "ダウンロード先がGitHubではないため中止しました",
                            "Download aborted: not a GitHub URL"));
                    HttpURLConnection conn = open(r.apkUrl);
                    connRef[0] = conn;
                    int code = conn.getResponseCode();
                    if (code != 200)
                        throw new java.io.IOException("HTTP " + code);
                    // リダイレクト先もGitHub配下であることを確認
                    if (!UpdateCheck.isTrustedDownloadUrl(
                            conn.getURL().toString()))
                        throw new java.io.IOException(L(
                            "リダイレクト先がGitHubではないため中止しました",
                            "Download aborted: redirect left GitHub"));
                    long total = conn.getContentLength();
                    if (total <= 0) total = r.apkSize;
                    InputStream in = conn.getInputStream();
                    FileOutputStream out = new FileOutputStream(outFile);
                    byte[] buf = new byte[16384];
                    long done = 0;
                    int n;
                    // 宣言サイズ（無ければ200MB）を超えたら打ち切る
                    long cap = r.apkSize > 0 ? r.apkSize
                        : 200L * 1024 * 1024;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled[0]) break;
                        done += n;
                        if (done > cap)
                            throw new java.io.IOException(L(
                                "ダウンロードサイズが想定を超えました",
                                "Download larger than expected"));
                        out.write(buf, 0, n);
                        final long d = done, t = total;
                        activity.runOnUiThread(new Runnable() {
                            public void run() {
                                if (t > 0) {
                                    int pct = (int) (d * 100 / t);
                                    bar.setProgress(pct);
                                    status.setText(pct + "%  ("
                                        + String.format(java.util.Locale.US,
                                            "%.1f / %.1f MB",
                                            d / 1048576.0, t / 1048576.0)
                                        + ")");
                                } else {
                                    status.setText(String.format(
                                        java.util.Locale.US, "%.1f MB",
                                        d / 1048576.0));
                                }
                            }
                        });
                    }
                    out.close();
                    in.close();
                    conn.disconnect();
                    if (cancelled[0]) {
                        outFile.delete();
                        error = "cancelled";
                    } else if (r.apkSize > 0 && outFile.length() != r.apkSize) {
                        outFile.delete();
                        throw new java.io.IOException(L(
                            "ダウンロードが不完全です（サイズ不一致）",
                            "Download incomplete (size mismatch)"));
                    } else if (outFile.length() == 0) {
                        outFile.delete();
                        throw new java.io.IOException(L(
                            "ダウンロードしたファイルが空です",
                            "Downloaded file is empty"));
                    }
                } catch (Exception e) {
                    if (cancelled[0]) {
                        outFile.delete();
                        error = "cancelled";
                    } else {
                        error = e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName();
                    }
                }
                final String err = error;
                activity.runOnUiThread(new Runnable() {
                    public void run() {
                        dialog.dismiss();
                        if (activity.isFinishing()) return;
                        if ("cancelled".equals(err)) {
                            AppToast.show(activity, L(
                                "ダウンロードをキャンセルしました",
                                "Download cancelled"));
                        } else if (err != null) {
                            AppToast.showError(activity, L(
                                "ダウンロードに失敗しました: ",
                                "Download failed: ") + err);
                        } else {
                            install(activity, fileName);
                        }
                    }
                });
            }
        }).start();
    }

    static boolean canInstall(Activity activity) {
        if (Build.VERSION.SDK_INT < 26) return true;
        return activity.getPackageManager().canRequestPackageInstalls();
    }

    /**
     * ダウンロード済みAPKが自アプリと同一パッケージ・同一署名か確認する。
     * すり替えられたAPKをインストーラーへ渡さないための事前検証
     * （最終的にはAndroidの上書きインストール判定でも弾かれる）。
     */
    static boolean verifyApk(Activity activity, String fileName) {
        try {
            File f = new File(new File(activity.getCacheDir(), "share"),
                fileName);
            android.content.pm.PackageManager pm =
                activity.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                : android.content.pm.PackageManager.GET_SIGNATURES;
            android.content.pm.PackageInfo archive =
                pm.getPackageArchiveInfo(f.getAbsolutePath(), flags);
            if (archive == null
                    || !activity.getPackageName().equals(archive.packageName))
                return false;
            // 古い版への差し戻し（ダウングレード）も受け付けない
            long archiveCode = Build.VERSION.SDK_INT >= 28
                ? archive.getLongVersionCode() : archive.versionCode;
            if (archiveCode <= ReleaseNotes.VERSION_CODE) return false;
            android.content.pm.PackageInfo self =
                pm.getPackageInfo(activity.getPackageName(), flags);
            java.util.Set<String> a = signerDigests(archive);
            java.util.Set<String> b = signerDigests(self);
            return !a.isEmpty() && a.equals(b);
        } catch (Exception e) {
            return false;
        }
    }

    static java.util.Set<String> signerDigests(
            android.content.pm.PackageInfo info) throws Exception {
        java.util.Set<String> out = new java.util.HashSet<String>();
        android.content.pm.Signature[] sigs;
        if (Build.VERSION.SDK_INT >= 28
                && info.signingInfo != null) {
            sigs = info.signingInfo.getApkContentsSigners();
        } else {
            sigs = info.signatures;
        }
        if (sigs == null) return out;
        java.security.MessageDigest md =
            java.security.MessageDigest.getInstance("SHA-256");
        for (android.content.pm.Signature sig : sigs) {
            byte[] d = md.digest(sig.toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte v : d) sb.append(String.format("%02x", v & 0xFF));
            out.add(sb.toString());
        }
        return out;
    }

    /** ダウンロード済みAPKのインストーラーを開く */
    static void install(Activity activity, String fileName) {
        if (!verifyApk(activity, fileName)) {
            new File(new File(activity.getCacheDir(), "share"),
                fileName).delete();
            prefs(activity).edit().remove(PREF_PENDING).apply();
            AppToast.showError(activity, L(
                "ダウンロードしたAPKの署名を確認できなかったため"
                    + "インストールを中止しました",
                "Install aborted: APK signature could not be verified"));
            return;
        }
        if (!canInstall(activity)) {
            // 「不明なアプリのインストール許可」へ誘導し、戻ったら再開する
            prefs(activity).edit().putString(PREF_PENDING, fileName).apply();
            awaitingInstallPermission = true;
            new AlertDialog.Builder(activity)
                .setTitle(L("インストール許可が必要です",
                            "Install permission needed"))
                .setMessage(L(
                    "アップデートをインストールするには、このアプリに"
                        + "「不明なアプリのインストール」を許可してください。"
                        + "設定画面で許可して戻ると、インストールが始まります。",
                    "To install the update, allow this app to install "
                        + "unknown apps. After allowing it in Settings and "
                        + "coming back, installation will start."))
                .setPositiveButton(L("設定を開く", "Open Settings"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            openInstallSettings(activity);
                        }
                    })
                .setNegativeButton(L("あとで", "Later"), null)
                .show();
            return;
        }
        launchInstaller(activity, fileName);
    }

    static void openInstallSettings(Activity activity) {
        try {
            Intent i = new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
        } catch (Exception e) {
            try {
                activity.startActivity(
                    new Intent(Settings.ACTION_SECURITY_SETTINGS));
            } catch (Exception e2) {
                AppToast.showError(activity, L(
                    "設定画面を開けませんでした。端末の設定から"
                        + "「不明なアプリのインストール」を許可してください",
                    "Could not open Settings. Please allow installing "
                        + "unknown apps in your device settings"));
            }
        }
    }

    /**
     * 許可設定から戻ったときに、保留中のインストールを再開する。
     * 各ActivityのonResumeから呼ぶ（案内を出した直後のセッションのみ）。
     */
    public static void maybeResumeInstall(Activity activity) {
        if (!awaitingInstallPermission) return;
        String fileName = prefs(activity).getString(PREF_PENDING, null);
        if (fileName == null) {
            awaitingInstallPermission = false;
            return;
        }
        File f = new File(new File(activity.getCacheDir(), "share"), fileName);
        if (!f.exists()) {
            prefs(activity).edit().remove(PREF_PENDING).apply();
            awaitingInstallPermission = false;
            return;
        }
        if (canInstall(activity)) {
            prefs(activity).edit().remove(PREF_PENDING).apply();
            awaitingInstallPermission = false;
            launchInstaller(activity, fileName);
        }
        // まだ許可されていない場合はそのまま（次回onResumeで再判定）
    }

    static void launchInstaller(Activity activity, String fileName) {
        Uri uri = Uri.parse("content://jp.kurowa.syndroid.share/"
            + Uri.encode(fileName));
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri("apk", uri));
        try {
            activity.startActivity(i);
        } catch (Exception e) {
            AppToast.showError(activity, L(
                "インストーラーを開けませんでした: ",
                "Could not open the installer: ")
                + (e.getMessage() != null ? e.getMessage() : ""));
        }
    }
}
