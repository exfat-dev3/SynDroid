package jp.kurowa.syndroid;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.media.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** ベータ版の一般ユーザー向けUI部品: チュートリアル/FAQ/クラッシュガード/試聴/共有 */
public class BetaUi {
    static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }
    static String L(String ja, String en) { return Strings.en ? en : ja; }

    // ---------- クラッシュガード ----------
    private static boolean guardInstalled = false;
    /**
     * 未捕捉例外時に編集内容を自動保存してから終了する。
     * saveAction は例外発生スレッドから呼ばれるので軽い処理にすること。
     */
    public static void installCrashGuard(final Activity a, final Runnable saveAction) {
        if (guardInstalled) return;
        guardInstalled = true;
        final Thread.UncaughtExceptionHandler prev =
            Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
            new Thread.UncaughtExceptionHandler() {
                public void uncaughtException(Thread t, Throwable e) {
                    try { if (saveAction != null) saveAction.run(); }
                    catch (Throwable ignored) {}
                    try {
                        SharedPreferences p = a.getSharedPreferences(
                            "syndroid", Context.MODE_PRIVATE);
                        p.edit().putBoolean("crashedLastTime", true)
                            .putString("crashMessage",
                                e.getClass().getSimpleName() + ": "
                                + e.getMessage())
                            .commit();
                    } catch (Throwable ignored) {}
                    if (prev != null) prev.uncaughtException(t, e);
                    else System.exit(1);
                }
            });
    }
    /** 前回クラッシュしていたら知らせる（1回だけ） */
    public static void maybeShowCrashNotice(final Activity a) {
        SharedPreferences p = a.getSharedPreferences("syndroid", Context.MODE_PRIVATE);
        if (!p.getBoolean("crashedLastTime", false)) return;
        p.edit().putBoolean("crashedLastTime", false).apply();
        new AlertDialog.Builder(a)
            .setTitle(L("前回、問題が発生しました", "Something went wrong last time"))
            .setMessage(L("ごめんなさい。前回の終了時に編集中の内容は自動保存してあります。"
                + "スタート画面の「前回の編集を復元」から戻せます。\n\n"
                + "これはベータ版です。同じ操作で繰り返す場合は、その操作を避けてください。",
                "Sorry about that. Your edits were autosaved before closing; "
                + "restore them from the start screen.\n\nThis is a beta build. "
                + "If the same action keeps failing, please avoid it for now."))
            .setPositiveButton(L("わかった", "OK"), null)
            .show();
    }

    // ---------- チュートリアル ----------
    public static void showTutorial(final Activity a, final Runnable onDone) {
        final String[][] pages = Beta.tutorial(Strings.en);
        final int[] page = {0};
        final TextView title = new TextView(a);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        final TextView body = new TextView(a);
        body.setTextSize(16);
        body.setPadding(0, dp(a, 12), 0, dp(a, 8));
        final TextView dots = new TextView(a);
        dots.setGravity(Gravity.CENTER);
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(a, 24), dp(a, 16), dp(a, 24), dp(a, 8));
        form.addView(title);
        form.addView(body);
        form.addView(dots);
        final AlertDialog[] holder = new AlertDialog[1];
        final Runnable render = new Runnable() {
            public void run() {
                title.setText(pages[page[0]][0]);
                body.setText(pages[page[0]][1]);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < pages.length; i++)
                    sb.append(i == page[0] ? "●" : "○");
                dots.setText(sb.toString());
                if (holder[0] != null) {
                    Button next = holder[0].getButton(AlertDialog.BUTTON_POSITIVE);
                    if (next != null) next.setText(page[0] >= pages.length - 1
                        ? L("はじめる", "Start") : L("次へ", "Next"));
                }
            }
        };
        AlertDialog d = new AlertDialog.Builder(a)
            .setView(form)
            .setPositiveButton(L("次へ", "Next"), null)
            .setNegativeButton(L("スキップ", "Skip"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        finishTutorial(a, onDone);
                    }
                })
            .setCancelable(false)
            .create();
        holder[0] = d;
        d.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface dlg) {
                render.run();
                Button next = holder[0].getButton(AlertDialog.BUTTON_POSITIVE);
                next.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        if (page[0] >= pages.length - 1) {
                            holder[0].dismiss();
                            finishTutorial(a, onDone);
                        } else {
                            page[0]++;
                            render.run();
                        }
                    }
                });
            }
        });
        d.show();
    }
    static void finishTutorial(Activity a, Runnable onDone) {
        a.getSharedPreferences("syndroid", Context.MODE_PRIVATE).edit()
            .putBoolean("tutorialDone", true).apply();
        if (onDone != null) onDone.run();
    }
    public static boolean tutorialDone(Activity a) {
        return a.getSharedPreferences("syndroid", Context.MODE_PRIVATE)
            .getBoolean("tutorialDone", false);
    }

    // ---------- FAQ ----------
    public static void showFaq(Activity a) {
        String[][] faq = Beta.faq(Strings.en);
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 12));
        for (String[] qa : faq) {
            TextView q = new TextView(a);
            q.setText("Q. " + qa[0]);
            q.setTypeface(Typeface.DEFAULT_BOLD);
            q.setTextSize(15);
            q.setPadding(0, dp(a, 14), 0, dp(a, 4));
            form.addView(q);
            TextView ans = new TextView(a);
            ans.setText(qa[1]);
            ans.setTextSize(14);
            form.addView(ans);
        }
        ScrollView scroll = new ScrollView(a);
        scroll.addView(form);
        new AlertDialog.Builder(a)
            .setTitle(L("ヘルプ / よくある質問", "Help / FAQ"))
            .setView(scroll)
            .setPositiveButton(L("閉じる", "Close"), null)
            .show();
    }

    // ---------- シンガー試聴 ----------
    /** 音源の「あ」をその場で再生する（内蔵ボイスは簡易フォルマント音） */
    public static void previewSinger(final Activity a, final String singerId) {
        new Thread(new Runnable() { public void run() {
            try {
                double[] samples;
                if (singerId == null || Singers.BUILTIN_ID.equals(singerId)) {
                    samples = builtinPreview();
                } else if (isEnunu(a, singerId)) {
                    // ENUNU音源はLineUnUで「あ」1音を推論して試聴
                    java.io.File zip = Singers.zipFile(a, singerId);
                    if (zip == null) throw new java.io.IOException(
                        "音源ファイルが見つかりません");
                    LineUnu.Engine engine = LineUnu.load(zip);
                    Sdp.ProjectData proj = new Sdp.ProjectData();
                    Sdp.NoteData nd = new Sdp.NoteData();
                    nd.beat = 0; nd.len = 1; nd.midi = 60; nd.lyric = "あ";
                    proj.notes.add(nd);
                    samples = LineUnu.synthesize(engine, proj);
                } else {
                    Voicebank vb = Singers.loadBank(a, singerId);
                    if (vb == null) { samples = builtinPreview(); }
                    else {
                        Voicebank.Oto oto = vb.resolve("あ", 60, "");
                        if (oto == null) oto = vb.resolve("a", 60, "");
                        if (oto == null) {
                            vb.close();
                            toast(a, L("この音源には「あ」が見つかりませんでした",
                                "No \"a\" sample in this voicebank"));
                            return;
                        }
                        Voicebank.Segment seg = vb.segment(oto);
                        samples = seg.samples;
                        vb.close();
                    }
                }
                playSamples(samples);
            } catch (final Throwable e) {
                toast(a, L("試聴できませんでした: ",
                    "Preview failed: ")
                    + (e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName()));
            }
        } }).start();
    }
    static double[] builtinPreview() {
        int sr = FaveEngine.SR, len = sr * 3 / 4;
        double[] out = new double[len];
        double f0 = 261.63, phase = 0;
        for (int i = 0; i < len; i++) {
            phase += 2 * Math.PI * f0 / sr;
            double env = Math.min(1, i / (0.03 * sr))
                * Math.exp(-i / (0.45 * sr));
            double s = 0;
            for (int h = 1; h <= 12; h++)
                s += Math.sin(phase * h) / h;
            out[i] = s * 0.35 * env;
        }
        return out;
    }
    public static void playSamples(double[] samples) {
        int sr = FaveEngine.SR;
        int len = Math.min(samples.length, sr * 3);
        short[] buf = new short[len];
        for (int i = 0; i < len; i++)
            buf[i] = (short) Math.round(
                Math.max(-1, Math.min(1, samples[i])) * 32767);
        int minBuf = AudioTrack.getMinBufferSize(sr,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack tr = new AudioTrack(AudioManager.STREAM_MUSIC, sr,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, buf.length * 2), AudioTrack.MODE_STATIC);
        if (tr.getState() != AudioTrack.STATE_INITIALIZED) { tr.release(); return; }
        tr.write(buf, 0, buf.length);
        tr.play();
        try { Thread.sleep(len * 1000L / sr + 100); }
        catch (InterruptedException ignored) {}
        try { tr.stop(); } catch (Exception ignored) {}
        tr.release();
    }
    static boolean isEnunu(Activity a, String singerId) {
        Singers.Singer s = Singers.findById(a, singerId);
        return s != null && s.enunu;
    }
    static void toast(final Activity a, final String msg) {
        a.runOnUiThread(new Runnable() {
            public void run() { AppToast.showError(a, msg); }
        });
    }

    // ---------- 共有 ----------
    /** cache/share に置いて他アプリへ共有する */
    public static void shareBytes(Activity a, String fileName, byte[] data,
            String mime) {
        try {
            File dir = new File(a.getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, new File(fileName).getName());
            FileOutputStream out = new FileOutputStream(f);
            out.write(data); out.close();
            Uri uri = Uri.parse("content://" + a.getPackageName()
                + ".share/" + Uri.encode(f.getName()));
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i,
                L("共有", "Share")));
        } catch (Exception e) {
            AppToast.showError(a, L("共有できませんでした: ",
                "Sharing failed: ")
                + (e.getMessage() != null ? e.getMessage() : ""));
        }
    }

    // ---------- 文字サイズ ----------
    public static float textScale(Activity a) {
        return a.getSharedPreferences("syndroid", Context.MODE_PRIVATE)
            .getFloat("uiTextScale", 1.0f);
    }
    /** ビュー階層のTextView文字サイズに倍率をかける */
    public static void applyTextScale(View root, float scale) {
        if (root == null || scale == 1.0f) return;
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                tv.getTextSize() * scale);
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++)
                applyTextScale(g.getChildAt(i), scale);
        }
    }
}
