package jp.kurowa.syndroid;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.util.List;

/**
 * 複数Activityで共用するUI/保存ヘルパー:
 * リリースノート表示、最近使ったプロジェクト履歴、試験運用機能セクション。
 */
public class AppUi {
    static int dp(Activity a, int v) {
        return (int)(v * a.getResources().getDisplayMetrics().density);
    }
    // ---------- SynDroid独自UI（Material風にしない） ----------
    // フラット・角丸8dp・はっきりした枠線・影なし・押下/無効状態が分かる。
    public static int shade(int color, float f) {
        int a = (color >>> 24) & 0xFF;
        int r = Math.min(255, (int)(((color >> 16) & 0xFF) * f));
        int g = Math.min(255, (int)(((color >> 8) & 0xFF) * f));
        int b = Math.min(255, (int)((color & 0xFF) * f));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
    public static GradientDrawable flatBg(Activity a, int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, 8));
        d.setStroke(Math.max(2, dp(a, 2)), stroke);
        return d;
    }
    /** 押下で濃くなり枠が太く、無効で薄くなるボタン背景（影・リップルなし） */
    public static StateListDrawable buttonBg(Activity a, int fill, int stroke) {
        GradientDrawable pressed = flatBg(a, shade(fill, 0.82f), stroke);
        pressed.setStroke(Math.max(3, dp(a, 3)), stroke);
        int disFill = (fill & 0x00FFFFFF) | 0x66000000;
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, pressed);
        s.addState(new int[]{-android.R.attr.state_enabled},
            flatBg(a, disFill, stroke));
        s.addState(new int[]{}, flatBg(a, fill, stroke));
        return s;
    }
    public static void styleFlatButton(Activity a, Button b,
            int fill, int stroke, int textColor) {
        b.setBackground(buttonBg(a, fill, stroke));
        b.setTextColor(textColor);
        b.setAllCaps(false);
        b.setElevation(0);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(a, 48));
        b.setMinimumHeight(dp(a, 48));
        b.setMinWidth(dp(a, 48));
        b.setMinimumWidth(dp(a, 48));
    }
    static void showAnimated(Activity a, AlertDialog d) {
        int id = a.getResources().getIdentifier("DialogAnim", "style",
            a.getPackageName());
        if (id != 0 && d.getWindow() != null)
            d.getWindow().setWindowAnimations(id);
        d.show();
    }

    // ---------- リリースノート ----------
    public static void showReleaseNotes(Activity a) {
        TextView body = new TextView(a);
        body.setText(ReleaseNotes.text(Strings.en));
        body.setTextSize(14);
        body.setPadding(dp(a, 20), dp(a, 12), dp(a, 20), dp(a, 12));
        ScrollView scroll = new ScrollView(a);
        scroll.addView(body);
        AlertDialog d = new AlertDialog.Builder(a)
            .setTitle(Strings.releaseNotes + " (v" + ReleaseNotes.VERSION_NAME + ")")
            .setView(scroll)
            .setPositiveButton(Strings.ok, null)
            .create();
        showAnimated(a, d);
    }

    /**
     * バージョンが上がった初回起動時にリリースノートを自動表示する。
     * 旧バージョンには記録が無いため、記録なし（初回インストール含む）でも
     * 1回だけ表示する（閉じれば次回からは出ない）。
     */
    public static void maybeShowReleaseNotes(Activity a) {
        SharedPreferences p = a.getSharedPreferences("syndroid",
            Context.MODE_PRIVATE);
        int seen = p.getInt("lastSeenVersionCode", 0);
        if (seen < ReleaseNotes.VERSION_CODE) {
            p.edit().putInt("lastSeenVersionCode", ReleaseNotes.VERSION_CODE).apply();
            showReleaseNotes(a);
        }
    }

    // ---------- 最近使ったプロジェクト ----------
    public static List<RecentProjects.Entry> loadRecent(Context c) {
        String s = c.getSharedPreferences("syndroid", Context.MODE_PRIVATE)
            .getString("recentProjects", "");
        return RecentProjects.deserialize(s);
    }
    public static void saveRecent(Context c, List<RecentProjects.Entry> list) {
        c.getSharedPreferences("syndroid", Context.MODE_PRIVATE).edit()
            .putString("recentProjects", RecentProjects.serialize(list)).apply();
    }
    /**
     * .sdp の保存/読み込み履歴を記録する。
     * SAFの永続化権限が取れれば取り、次回起動後も開けるようにする。
     */
    public static void recordRecent(Context c, Uri uri, int grantFlags,
            String name, String singerName) {
        if (uri == null) return;
        int flags = grantFlags
            & (Intent.FLAG_GRANT_READ_URI_PERMISSION
               | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (flags == 0) flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        try {
            c.getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (Exception ignored) {
            // 永続化できないURIでも履歴自体は残す（開けなければ削除案内）
        }
        List<RecentProjects.Entry> list = RecentProjects.add(loadRecent(c),
            new RecentProjects.Entry(uri.toString(), name, singerName,
                System.currentTimeMillis()));
        saveRecent(c, list);
    }
    public static void removeRecent(Context c, String uri) {
        saveRecent(c, RecentProjects.remove(loadRecent(c), uri));
        try {
            c.getContentResolver().releasePersistableUriPermission(
                Uri.parse(uri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {}
    }

    // ---------- 自動保存 ----------
    public static File autosaveFile(Context c) {
        return new File(c.getFilesDir(), "autosave.sdp");
    }
    /** 自動保存を書き出す（tmp経由で置き換え、書き込み途中の破損を避ける） */
    public static void writeAutosave(Context c, byte[] bytes) {
        try {
            File tmp = new File(c.getFilesDir(), "autosave.sdp.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(bytes); out.close();
            if (!tmp.renameTo(autosaveFile(c))) {
                FileOutputStream out2 = new FileOutputStream(autosaveFile(c));
                out2.write(bytes); out2.close();
                tmp.delete();
            }
        } catch (Exception ignored) {
            // 自動保存の失敗で編集を止めない
        }
    }
    /** 自動保存を読む。無い/壊れている場合は null（壊れていたら消す）。 */
    public static AutoSave.Data readAutosave(Context c) {
        File f = autosaveFile(c);
        if (!f.exists()) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return AutoSave.decode(bos.toByteArray());
        } catch (Exception e) {
            f.delete();
            return null;
        }
    }
    public static void clearAutosave(Context c) {
        autosaveFile(c).delete();
        new File(c.getFilesDir(), "autosave.sdp.tmp").delete();
    }

    // ---------- 試験運用機能（開発者モードONのときだけ） ----------
    public static boolean devMode(Context c) {
        return c.getSharedPreferences("syndroid", Context.MODE_PRIVATE)
            .getBoolean("devMode", false);
    }
    public static boolean expEnabled(Context c, String flag) {
        return devMode(c) && c.getSharedPreferences("syndroid",
            Context.MODE_PRIVATE).getBoolean(flag, false);
    }

    /**
     * 設定フォームに「試験運用機能」セクションを追加する。
     * 開発者モードOFF時はセクション自体を追加しない（存在を明かさない）。
     * 追加したら true。
     */
    public static boolean addExperimentalSection(final Activity a,
            LinearLayout form, final Runnable onChanged) {
        if (!devMode(a)) return false;
        TextView label = new TextView(a);
        label.setText(Strings.experimental);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(0, dp(a, 16), 0, dp(a, 4));
        form.addView(label);
        for (final String flag : Experimental.ALL) {
            final CheckBox check = new CheckBox(a);
            if (Experimental.FLAG_RANDOM_NOTES.equals(flag)) {
                check.setText(Strings.expRandomNotes);
            } else {
                check.setText(flag);
            }
            check.setChecked(a.getSharedPreferences("syndroid",
                Context.MODE_PRIVATE).getBoolean(flag, false));
            check.setOnCheckedChangeListener(
                new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        a.getSharedPreferences("syndroid", Context.MODE_PRIVATE)
                            .edit().putBoolean(flag, on).apply();
                        if (onChanged != null) onChanged.run();
                    }
                });
            form.addView(check);
            if (Experimental.FLAG_RANDOM_NOTES.equals(flag)) {
                TextView desc = new TextView(a);
                desc.setText(Strings.expRandomNotesDesc);
                desc.setTextSize(12);
                desc.setPadding(dp(a, 32), 0, 0, dp(a, 4));
                form.addView(desc);
            }
        }
        return true;
    }
}
