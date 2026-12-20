package jp.kurowa.syndroid;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public class StartPageActivity extends Activity {
    static final int REQ_SDP = 1, REQ_BANK = 2;
    TextView engineLabel;
    TextView versionLabel;
    int devTaps = 0;
    long devTapAt = 0;
    // 新規プロジェクトダイアログの状態
    Spinner singerSpinner;
    List<Singers.Singer> dialogSingers;
    AlertDialog newDialog;
    Spinner settingsSingerSpinner;
    List<Singers.Singer> settingsSingers;
    LinearLayout recentContainer;
    LinearLayout autosaveContainer;
    LinearLayout shiftroidAdContainer;

    boolean devMode() {
        return getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("devMode", false);
    }
    void updateVersionLabel() {
        if (versionLabel != null)
            versionLabel.setText("v" + ReleaseNotes.VERSION_NAME
                + (devMode() ? " (" + Strings.dev + ")" : ""));
    }
    /** アイコン/タイトル/バージョンを7回連打で開発者モード切替（隠し機能） */
    void onDevTap() {
        long now = System.currentTimeMillis();
        if (now - devTapAt > 3000) devTaps = 0;
        devTapAt = now;
        devTaps++;
        if (devTaps >= 7) {
            devTaps = 0;
            boolean on = !devMode();
            getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                .putBoolean("devMode", on).apply();
            AppToast.show(this, on ? Strings.devModeOn : Strings.devModeOff);
            updateVersionLabel();
        } else if (devTaps >= 3) {
            AppToast.show(this, Strings.devCountdown(7 - devTaps));
        }
    }

    int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
    int resId(String type, String name) {
        return getResources().getIdentifier(name, type, getPackageName());
    }
    void showAnimated(AlertDialog d) {
        if (d.getWindow() != null)
            d.getWindow().setWindowAnimations(resId("style", "DialogAnim"));
        d.show();
    }
    void launchEditor(Intent i) {
        startActivity(i);
        overridePendingTransition(resId("anim", "slide_in_right"),
            resId("anim", "slide_out_left"));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Strings.load(this);
        BetaUi.installCrashGuard(this, null);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xFFF7F1E3);
        header.setPadding(dp(24), dp(32), dp(24), dp(26));

        ImageView icon = new ImageView(this);
        int iconId = resId("drawable", "ic_launcher");
        if (iconId != 0) icon.setImageResource(iconId);
        icon.setContentDescription("SynDroid");
        icon.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onDevTap(); }
        });
        header.addView(icon, new LinearLayout.LayoutParams(dp(84), dp(84)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(16), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("SynDroid");
        title.setTextColor(0xFF2B2B2B);
        title.setTextSize(34);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView sub = new TextView(this);
        sub.setText(Strings.subtitle);
        sub.setTextColor(0xFF6B5D43);
        sub.setTextSize(15);
        title.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onDevTap(); }
        });
        titleCol.addView(title);
        titleCol.addView(sub);
        TextView stableLabel = new TextView(this);
        stableLabel.setText(Strings.en
            ? "Stable"
            : "Stable（正式版）");
        stableLabel.setTextColor(0xFF3A7BD5);
        stableLabel.setTextSize(12);
        stableLabel.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(stableLabel);
        header.addView(titleCol);
        root.addView(header);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(24), dp(24), dp(24));

        Button newProject = new Button(this);
        newProject.setText(Strings.newProjectBtn);
        newProject.setAllCaps(false);
        newProject.setTextColor(0xFFFFFFFF);
        newProject.setTextSize(17);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF3A7BD5);
        bg.setCornerRadius(dp(8));
        bg.setStroke(Math.max(2, dp(2)), 0xFF2A5CA8);
        newProject.setBackground(bg);
        newProject.setPadding(dp(20), dp(12), dp(20), dp(12));
        newProject.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showNewProjectDialog(); }
        });
        body.addView(newProject);

        Button openProject = new Button(this);
        openProject.setText(Strings.openProjectBtn + " (.sdpj/.ust/.ustx)");
        openProject.setAllCaps(false);
        openProject.setTextSize(16);
        openProject.setPadding(dp(20), dp(10), dp(20), dp(10));
        openProject.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pick(REQ_SDP); }
        });
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        openLp.topMargin = dp(12);
        body.addView(openProject, openLp);

        Button sampleBtn = new Button(this);
        sampleBtn.setText(Strings.en ? "▶ Play the sample song"
            : "▶ サンプル曲を聞く");
        sampleBtn.setAllCaps(false);
        sampleBtn.setTextSize(16);
        sampleBtn.setContentDescription(sampleBtn.getText());
        sampleBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        sampleBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openSampleSong(); }
        });
        LinearLayout.LayoutParams sampleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        sampleLp.topMargin = dp(12);
        body.addView(sampleBtn, sampleLp);

        Button synSpaceBtn = new Button(this);
        synSpaceBtn.setText(Strings.en
            ? "🌐 SynSpace (listen to shared songs)"
            : "🌐 SynSpace（みんなの曲を聞く）");
        synSpaceBtn.setAllCaps(false);
        synSpaceBtn.setTextSize(16);
        synSpaceBtn.setContentDescription(synSpaceBtn.getText());
        synSpaceBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        synSpaceBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(StartPageActivity.this,
                    SynSpaceActivity.class);
                startActivity(i);
                overridePendingTransition(resId("anim", "slide_in_right"),
                    resId("anim", "slide_out_left"));
            }
        });
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = dp(12);
        body.addView(synSpaceBtn, lsLp);

        LinearLayout helpRow = new LinearLayout(this);
        helpRow.setOrientation(LinearLayout.HORIZONTAL);
        Button tutorialBtn = new Button(this);
        tutorialBtn.setText(Strings.en ? "Tutorial" : "チュートリアル");
        tutorialBtn.setAllCaps(false);
        tutorialBtn.setContentDescription(tutorialBtn.getText());
        tutorialBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                BetaUi.showTutorial(StartPageActivity.this, null);
            }
        });
        Button faqBtn = new Button(this);
        faqBtn.setText(Strings.en ? "Help / FAQ" : "ヘルプ / よくある質問");
        faqBtn.setAllCaps(false);
        faqBtn.setContentDescription(faqBtn.getText());
        faqBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                BetaUi.showFaq(StartPageActivity.this);
            }
        });
        helpRow.addView(tutorialBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        helpRow.addView(faqBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams helpLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        helpLp.topMargin = dp(12);
        body.addView(helpRow, helpLp);

        // 姉妹アプリ Shiftroid の紹介カード（常時表示）
        shiftroidAdContainer = new LinearLayout(this);
        shiftroidAdContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(shiftroidAdContainer);
        refreshShiftroidAd();

        // 前回の編集を復元（自動保存があるときだけ表示）
        autosaveContainer = new LinearLayout(this);
        autosaveContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(autosaveContainer);
        refreshAutosave();

        // 最近使ったプロジェクト
        TextView recentTitle = new TextView(this);
        recentTitle.setText(Strings.recentProjects);
        recentTitle.setTypeface(Typeface.DEFAULT_BOLD);
        recentTitle.setTextSize(16);
        recentTitle.setPadding(0, dp(20), 0, dp(6));
        body.addView(recentTitle);
        recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(recentContainer);
        refreshRecent();

        Button singerMaker = new Button(this);
        singerMaker.setText(Strings.singerMaker);
        singerMaker.setAllCaps(false);
        singerMaker.setTextSize(16);
        singerMaker.setPadding(dp(20), dp(10), dp(20), dp(10));
        singerMaker.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(StartPageActivity.this,
                    SingerMakerActivity.class);
                startActivity(i);
                overridePendingTransition(resId("anim", "slide_in_right"),
                    resId("anim", "slide_out_left"));
            }
        });
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smLp.topMargin = dp(12);
        body.addView(singerMaker, smLp);

        engineLabel = new TextView(this);
        engineLabel.setTextSize(14);
        engineLabel.setPadding(0, dp(20), 0, dp(8));
        body.addView(engineLabel);

        Button lang = new Button(this);
        lang.setText(Strings.en ? "日本語" : "English");
        lang.setAllCaps(false);
        lang.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Strings.save(StartPageActivity.this, !Strings.en);
                recreate();
            }
        });
        body.addView(lang);

        Button settings = new Button(this);
        settings.setText(Strings.settingsBtn);
        settings.setAllCaps(false);
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettingsDialog(); }
        });
        body.addView(settings);

        versionLabel = new TextView(this);
        versionLabel.setTextColor(0xFF888888);
        versionLabel.setTextSize(12);
        versionLabel.setPadding(0, dp(16), dp(24), dp(12));
        versionLabel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onDevTap(); }
        });
        updateVersionLabel();
        body.addView(versionLabel);

        ScrollView bodyScroll = new ScrollView(this);
        bodyScroll.addView(body);
        root.addView(bodyScroll);
        BetaUi.applyTextScale(root, BetaUi.textScale(this));
        setContentView(root);
        BetaUi.maybeShowCrashNotice(this);
        if (!BetaUi.tutorialDone(this)) {
            BetaUi.showTutorial(this, null);
        } else {
            AppUi.maybeShowReleaseNotes(this);
        }
        // OTAアップデート自動確認（設定ON・1日1回まで、新版時のみ通知）
        UpdateUi.maybeAutoCheck(this);
    }

    /** サンプル曲（内蔵ボイスですぐ再生できるデモ）を開く */
    void openSampleSong() {
        new Thread(new Runnable() { public void run() {
            try {
                Sdp.ProjectData proj = Beta.sampleSong(Strings.en);
                File f = new File(getCacheDir(), "sample.sdpj");
                FileOutputStream out = new FileOutputStream(f);
                out.write(Sdp.toZip(proj)); out.close();
                final String path = f.getAbsolutePath();
                runOnUiThread(new Runnable() { public void run() {
                    Intent intent = new Intent(StartPageActivity.this,
                        NoteEditActivity.class);
                    intent.putExtra("sdpFile", path);
                    launchEditor(intent);
                } });
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    AppToast.showError(StartPageActivity.this,
                        Strings.en ? "Could not open the sample song"
                            : "サンプル曲を開けませんでした");
                } });
            }
        } }).start();
    }

    /** 自動保存があれば「前回の編集を復元」カードを表示する */
    void refreshAutosave() {
        if (autosaveContainer == null) return;
        autosaveContainer.removeAllViews();
        final AutoSave.Data data = AppUi.readAutosave(this);
        if (!AutoSave.worthRestoring(data)) return;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFFFFF3E0);
        cardBg.setCornerRadius(dp(8));
        cardBg.setStroke(dp(1), 0xFFFFB74D);
        card.setBackground(cardBg);
        TextView title = new TextView(this);
        title.setText(Strings.restoreAutosave);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFFE65100);
        card.addView(title);
        TextView meta = new TextView(this);
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
            "yyyy/MM/dd HH:mm", Locale.getDefault());
        String singer = data.project.singerName == null
            || data.project.singerName.isEmpty()
            ? Strings.builtinSinger : data.project.singerName;
        meta.setText(data.project.name + " · " + singer + " · "
            + data.project.notes.size() + (Strings.en ? " note(s)" : "ノート")
            + (data.savedAt > 0
                ? " · " + fmt.format(new java.util.Date(data.savedAt)) : ""));
        meta.setTextSize(12);
        meta.setTextColor(0xFF666666);
        card.addView(meta);
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent intent = new Intent(StartPageActivity.this,
                    NoteEditActivity.class);
                intent.putExtra("sdpFile",
                    AppUi.autosaveFile(StartPageActivity.this)
                        .getAbsolutePath());
                intent.putExtra("autosaveRestore", true);
                launchEditor(intent);
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                AlertDialog d = new AlertDialog.Builder(StartPageActivity.this)
                    .setTitle(Strings.restoreAutosave)
                    .setMessage(Strings.discardAutosave + "?")
                    .setPositiveButton(Strings.delete,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface dlg, int w) {
                                AppUi.clearAutosave(StartPageActivity.this);
                                refreshAutosave();
                            }
                        })
                    .setNegativeButton(Strings.cancel, null)
                    .create();
                showAnimated(d);
                return true;
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        autosaveContainer.addView(card, lp);
    }

    /** 最近使ったプロジェクト一覧を描き直す */
    void refreshRecent() {
        if (recentContainer == null) return;
        recentContainer.removeAllViews();
        final List<RecentProjects.Entry> list = AppUi.loadRecent(this);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(Strings.recentEmpty);
            empty.setTextColor(0xFF888888);
            empty.setTextSize(13);
            empty.setPadding(0, dp(2), 0, dp(6));
            recentContainer.addView(empty);
            return;
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
            "yyyy/MM/dd HH:mm", Locale.getDefault());
        for (final RecentProjects.Entry e : list) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            GradientDrawable itemBg = new GradientDrawable();
            itemBg.setColor(0xFFF3E5F5);
            itemBg.setCornerRadius(dp(8));
            item.setBackground(itemBg);
            TextView name = new TextView(this);
            name.setText(e.name.isEmpty() ? "Untitled" : e.name);
            name.setTextSize(16);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            item.addView(name);
            TextView meta = new TextView(this);
            String singer = e.singerName.isEmpty()
                ? Strings.builtinSinger : e.singerName;
            meta.setText(singer + "  ·  "
                + (e.updatedAt > 0 ? fmt.format(new java.util.Date(e.updatedAt)) : ""));
            meta.setTextSize(12);
            meta.setTextColor(0xFF666666);
            item.addView(meta);
            item.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openRecent(e); }
            });
            item.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    confirmRemoveRecent(e);
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            recentContainer.addView(item, lp);
        }
    }
    void confirmRemoveRecent(final RecentProjects.Entry e) {
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(e.name.isEmpty() ? "Untitled" : e.name)
            .setMessage(Strings.deleteFromHistory + "?")
            .setPositiveButton(Strings.delete, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    AppUi.removeRecent(StartPageActivity.this, e.uri);
                    refreshRecent();
                    AppToast.show(StartPageActivity.this, Strings.recentRemoved);
                }
            })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(d);
    }
    /** 履歴のURIからプロジェクトを開く。開けなければ削除を案内する。 */
    void openRecent(final RecentProjects.Entry e) {
        new Thread(new Runnable() { public void run() {
            try {
                Uri uri = Uri.parse(e.uri);
                byte[] bytes = readAll(uri);
                String name = e.name, singer = e.singerName;
                if (!Ust.looksLikeUst(bytes) && !Ustx.looksLikeUstx(bytes)) {
                    Sdp.ProjectData p = Sdp.parse(bytes);
                    name = p.name; singer = p.singerName;
                    AppUi.recordRecent(StartPageActivity.this, uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION, name, singer);
                }
                File f = new File(getCacheDir(), "open.sdpj");
                FileOutputStream out = new FileOutputStream(f);
                out.write(bytes); out.close();
                final String path = f.getAbsolutePath();
                runOnUiThread(new Runnable() { public void run() {
                    refreshRecent();
                    Intent intent = new Intent(StartPageActivity.this,
                        NoteEditActivity.class);
                    intent.putExtra("sdpFile", path);
                    launchEditor(intent);
                } });
            } catch (final Exception ex) {
                runOnUiThread(new Runnable() { public void run() {
                    AlertDialog d = new AlertDialog.Builder(StartPageActivity.this)
                        .setTitle(e.name.isEmpty() ? "Untitled" : e.name)
                        .setMessage(Strings.recentOpenFail)
                        .setPositiveButton(Strings.delete,
                            new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface dlg, int w) {
                                    AppUi.removeRecent(StartPageActivity.this, e.uri);
                                    refreshRecent();
                                    AppToast.show(StartPageActivity.this,
                                        Strings.recentRemoved);
                                }
                            })
                        .setNegativeButton(Strings.cancel, null)
                        .create();
                    showAnimated(d);
                } });
            }
        } }).start();
    }

    void refreshSingerSpinner(String selectId) {
        if (singerSpinner == null) return;
        dialogSingers = Singers.list(this);
        List<String> labels = new ArrayList<String>();
        int sel = 0;
        for (int i = 0; i < dialogSingers.size(); i++) {
            labels.add(dialogSingers.get(i).label(Strings.en));
            if (dialogSingers.get(i).id.equals(selectId)) sel = i;
        }
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        singerSpinner.setAdapter(ad);
        singerSpinner.setSelection(sel);
    }

    void showNewProjectDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView nameLabel = new TextView(this);
        nameLabel.setText(Strings.projectName);
        form.addView(nameLabel);
        final EditText nameIn = new EditText(this);
        nameIn.setText(Strings.en ? "Untitled" : "新規プロジェクト");
        nameIn.setSelectAllOnFocus(true);
        form.addView(nameIn);
        TextView singerLabel = new TextView(this);
        singerLabel.setText(Strings.singer);
        singerLabel.setPadding(0, dp(12), 0, 0);
        form.addView(singerLabel);
        singerSpinner = new Spinner(this);
        form.addView(singerSpinner);
        refreshSingerSpinner(Singers.BUILTIN_ID);
        Button addZip = new Button(this);
        addZip.setText(Strings.addSingerZip);
        addZip.setAllCaps(false);
        addZip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pick(REQ_BANK); }
        });
        form.addView(addZip);
        Button previewSinger = new Button(this);
        previewSinger.setText(Strings.en ? "Preview singer (\"a\")"
            : "シンガー試聴（「あ」）");
        previewSinger.setAllCaps(false);
        previewSinger.setContentDescription(previewSinger.getText());
        previewSinger.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int i = singerSpinner.getSelectedItemPosition();
                String id = i >= 0 && i < dialogSingers.size()
                    ? dialogSingers.get(i).id : Singers.BUILTIN_ID;
                BetaUi.previewSinger(StartPageActivity.this, id);
            }
        });
        form.addView(previewSinger);
        Button delSinger = new Button(this);
        delSinger.setText(Strings.deleteSinger);
        delSinger.setAllCaps(false);
        delSinger.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int i = singerSpinner.getSelectedItemPosition();
                if (i > 0 && i < dialogSingers.size()) {
                    Singers.delete(StartPageActivity.this, dialogSingers.get(i).id);
                    refreshSingerSpinner(Singers.BUILTIN_ID);
                    AppToast.show(StartPageActivity.this, Strings.singerDeleted);
                }
            }
        });
        form.addView(delSinger);

        newDialog = new AlertDialog.Builder(this)
            .setTitle(Strings.newProjectBtn)
            .setView(form)
            .setPositiveButton(Strings.create, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String name = nameIn.getText().toString().trim();
                    if (name.isEmpty()) name = "Untitled";
                    int i = singerSpinner.getSelectedItemPosition();
                    String singerId = i >= 0 && i < dialogSingers.size()
                        ? dialogSingers.get(i).id : Singers.BUILTIN_ID;
                    Intent intent = new Intent(StartPageActivity.this,
                        NoteEditActivity.class);
                    intent.putExtra("projectName", name);
                    intent.putExtra("singerId", singerId);
                    launchEditor(intent);
                }
            })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(newDialog);
    }

    void pick(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        // 最近使ったプロジェクトから次回も開けるよう永続化権限を要求
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, req);
    }
    byte[] readAll(Uri uri) throws IOException {
        return readAll(uri, 64L * 1024 * 1024);
    }
    /** 上限付き読み込み（巨大ファイル・無限ストリームでOOMさせない） */
    byte[] readAll(Uri uri, long maxBytes) throws IOException {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("ファイルを開けません");
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + n > maxBytes)
                    throw new IOException("ファイルが大きすぎます（上限"
                        + (maxBytes / 1048576) + "MB）");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (req == REQ_SDP) {
            final int grantFlags = data.getFlags();
            new Thread(new Runnable() { public void run() {
                try {
                    byte[] bytes = readAll(uri);
                    if (!Ust.looksLikeUst(bytes) && !Ustx.looksLikeUstx(bytes)) {
                        try {
                            Sdp.ProjectData p = Sdp.parse(bytes);
                            AppUi.recordRecent(StartPageActivity.this, uri,
                                grantFlags, p.name, p.singerName);
                        } catch (Exception ignored) {}
                    }
                    // エディターへ渡すためキャッシュに置く
                    File f = new File(getCacheDir(), "open.sdpj");
                    FileOutputStream out = new FileOutputStream(f);
                    out.write(bytes); out.close();
                    final String path = f.getAbsolutePath();
                    runOnUiThread(new Runnable() { public void run() {
                        Intent intent = new Intent(StartPageActivity.this,
                            NoteEditActivity.class);
                        intent.putExtra("sdpFile", path);
                        launchEditor(intent);
                    } });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() { public void run() {
                        AppToast.showError(StartPageActivity.this,
                            Strings.projectOpenFail(e.getMessage()));
                    } });
                }
            } }).start();
        } else if (req == REQ_BANK) {
            new Thread(new Runnable() { public void run() {
                try {
                    final Singers.Singer s = Singers.importZip(
                        StartPageActivity.this,
                        getContentResolver().openInputStream(uri));
                    runOnUiThread(new Runnable() { public void run() {
                        refreshSingerSpinner(s.id);
                        refreshSettingsSingers(s.id);
                        AppToast.show(StartPageActivity.this,
                            Strings.singerAdded(s.name));
                    } });
                } catch (final Throwable e) { // OOM含め落とさない
                    runOnUiThread(new Runnable() { public void run() {
                        AppToast.showError(StartPageActivity.this,
                            Strings.bankLoadFail(e.getMessage() != null
                                ? e.getMessage() : e.getClass().getSimpleName()));
                    } });
                }
            } }).start();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        String name = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getString("engineName", "LiSyn (Fave)");
        engineLabel.setText(Strings.currentEngine + name);
        refreshAutosave();
        refreshRecent();
        updateVersionLabel();
        // インストール許可の設定から戻ったら保留中の更新を再開
        UpdateUi.maybeResumeInstall(this);
    }

    void refreshSettingsSingers(String selectId) {
        if (settingsSingerSpinner == null) return;
        settingsSingers = Singers.list(this);
        List<String> labels = new ArrayList<String>();
        int sel = 0;
        for (int i = 0; i < settingsSingers.size(); i++) {
            labels.add(settingsSingers.get(i).label(Strings.en));
            if (settingsSingers.get(i).id.equals(selectId)) sel = i;
        }
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        settingsSingerSpinner.setAdapter(ad);
        settingsSingerSpinner.setSelection(sel);
    }
    /** 読み込み済み.sde一覧（内蔵＋files/engines） */
    List<Sde> loadEngineList() {
        List<Sde> engines = new ArrayList<Sde>();
        engines.add(Sde.builtin());
        engines.add(Sde.builtinTsuru());
        engines.add(Sde.builtinFsyn());
        File[] fs = new File(getFilesDir(), "engines").listFiles();
        if (fs != null) {
            Arrays.sort(fs);
            for (File f : fs) {
                if (!f.getName().toLowerCase(Locale.ROOT).endsWith(".sde")) continue;
                try {
                    FileInputStream in = new FileInputStream(f);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384]; int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    Sde sde = Sde.parse(bos.toByteArray());
                    sde.fileName = f.getName();
                    engines.add(sde);
                } catch (Exception ignored) {}
            }
        }
        return engines;
    }
    TextView sectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
        return tv;
    }

    void openShiftroidPage() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/exfat-dev3/ShiftRoid")));
        } catch (Exception e) {
            AppToast.show(this, Strings.en
                ? "Could not open the Shiftroid page"
                : "Shiftroidのページを開けませんでした");
        }
    }
    void refreshShiftroidAd() {
        if (shiftroidAdContainer == null) return;
        shiftroidAdContainer.removeAllViews();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF0B1F4A);
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(Math.max(2, dp(2)), 0xFFFFD400);
        card.setBackground(cardBg);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setContentDescription(Strings.en
            ? "Sister app Shiftroid, a VocalShifter-style pitch editor. Tap to open GitHub."
            : "姉妹アプリ Shiftroid、VocalShifter風ピッチ編集アプリ。タップでGitHubを開きます。");
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openShiftroidPage(); }
        });

        TextView badge = new TextView(this);
        badge.setText("S");
        badge.setTextColor(0xFF0B1F4A);
        badge.setTextSize(22);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xFFFFD400);
        badgeBg.setCornerRadius(dp(10));
        badge.setBackground(badgeBg);
        card.addView(badge, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(4), 0);
        TextView adTitle = new TextView(this);
        adTitle.setText(Strings.en
            ? "Sister app: Shiftroid"
            : "姉妹アプリ Shiftroid");
        adTitle.setTextColor(0xFFFFD400);
        adTitle.setTextSize(17);
        adTitle.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(adTitle);
        TextView adBody = new TextView(this);
        adBody.setText(Strings.en
            ? "A VocalShifter-style pitch editor (TD-PSOLA). Tap to view on GitHub."
            : "VocalShifter風ピッチ編集アプリ（TD-PSOLA合成）。タップでGitHubへ。");
        adBody.setTextColor(0xFFFFFFFF);
        adBody.setTextSize(13);
        texts.addView(adBody);
        card.addView(texts, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));


        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(12);
        shiftroidAdContainer.addView(card, cardLp);
    }
    void showSettingsDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(4), dp(20), dp(8));

        // 言語
        form.addView(sectionLabel(Strings.language));
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        Button jaBtn = new Button(this);
        jaBtn.setText("日本語" + (!Strings.en ? " ✓" : ""));
        jaBtn.setAllCaps(false);
        jaBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (Strings.en) { Strings.save(StartPageActivity.this, false); recreate(); }
            }
        });
        Button enBtn = new Button(this);
        enBtn.setText("English" + (Strings.en ? " ✓" : ""));
        enBtn.setAllCaps(false);
        enBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!Strings.en) { Strings.save(StartPageActivity.this, true); recreate(); }
            }
        });
        langRow.addView(jaBtn);
        langRow.addView(enBtn);
        form.addView(langRow);

        // 歌詞変換モード（Normal / a→あ）
        form.addView(sectionLabel(Strings.lyricConvert));
        LinearLayout lyricRow = new LinearLayout(this);
        lyricRow.setOrientation(LinearLayout.HORIZONTAL);
        final boolean romaji = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("lyricRomaji", false);
        final Button normalBtn = new Button(this);
        final Button romajiBtn = new Button(this);
        normalBtn.setAllCaps(false);
        romajiBtn.setAllCaps(false);
        final Runnable updateLyricBtns = new Runnable() {
            public void run() {
                boolean r = getSharedPreferences("syndroid", MODE_PRIVATE)
                    .getBoolean("lyricRomaji", false);
                normalBtn.setText("Normal" + (!r ? " ✓" : ""));
                romajiBtn.setText("a→あ" + (r ? " ✓" : ""));
            }
        };
        normalBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                    .putBoolean("lyricRomaji", false).apply();
                updateLyricBtns.run();
            }
        });
        romajiBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                    .putBoolean("lyricRomaji", true).apply();
                updateLyricBtns.run();
            }
        });
        updateLyricBtns.run();
        lyricRow.addView(normalBtn);
        lyricRow.addView(romajiBtn);
        form.addView(lyricRow);

        // デフォルトエンジン
        form.addView(sectionLabel(Strings.defaultEngine));
        final List<Sde> engines = loadEngineList();
        final Spinner engineSpinner = new Spinner(this);
        List<String> engineLabels = new ArrayList<String>();
        String prefId = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getString("engineId", Sde.BUILTIN_ID);
        int engineSel = 0;
        for (int i = 0; i < engines.size(); i++) {
            engineLabels.add(engines.get(i).name + " " + engines.get(i).version
                + (Sde.BUILTIN_ID.equals(engines.get(i).id)
                    ? Strings.defaultMark : ""));
            if (engines.get(i).id.equals(prefId)) engineSel = i;
        }
        ArrayAdapter<String> engineAd = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, engineLabels);
        engineAd.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        engineSpinner.setAdapter(engineAd);
        engineSpinner.setSelection(engineSel);
        engineSpinner.setOnItemSelectedListener(
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent, View v,
                        int pos, long id) {
                    Sde sde = engines.get(pos);
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putString("engineId", sde.id)
                        .putString("engineName", sde.name)
                        .apply();
                    engineLabel.setText(Strings.currentEngine + sde.name);
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        form.addView(engineSpinner);

        // シンガーライブラリ管理
        form.addView(sectionLabel(Strings.singerLibrary));
        settingsSingerSpinner = new Spinner(this);
        form.addView(settingsSingerSpinner);
        refreshSettingsSingers(Singers.BUILTIN_ID);
        Button addZip = new Button(this);
        addZip.setText(Strings.addSingerZip);
        addZip.setAllCaps(false);
        addZip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pick(REQ_BANK); }
        });
        form.addView(addZip);
        Button delSinger = new Button(this);
        delSinger.setText(Strings.deleteSinger);
        delSinger.setAllCaps(false);
        delSinger.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int i = settingsSingerSpinner.getSelectedItemPosition();
                if (i > 0 && i < settingsSingers.size()) {
                    Singers.delete(StartPageActivity.this, settingsSingers.get(i).id);
                    refreshSettingsSingers(Singers.BUILTIN_ID);
                    AppToast.show(StartPageActivity.this, Strings.singerDeleted);
                }
            }
        });
        form.addView(delSinger);

        // ピッチカーブ表示デフォルト
        form.addView(sectionLabel(Strings.showPitchCurve));
        final CheckBox curveCheck = new CheckBox(this);
        curveCheck.setText(Strings.showPitchCurve);
        curveCheck.setChecked(getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("showPitchCurve", true));
        curveCheck.setOnCheckedChangeListener(
            new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putBoolean("showPitchCurve", checked).apply();
                }
            });
        form.addView(curveCheck);

        // 開発者モード（ONのときだけ表示）
        if (devMode()) {
            form.addView(sectionLabel(Strings.dev));
            TextView devStatus = new TextView(this);
            devStatus.setText(Strings.devModeStatus);
            form.addView(devStatus);
            Button devOff = new Button(this);
            devOff.setText(Strings.devModeOff);
            devOff.setAllCaps(false);
            devOff.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putBoolean("devMode", false).apply();
                    updateVersionLabel();
                    AppToast.show(StartPageActivity.this, Strings.devModeOff);
                    recreate();
                }
            });
            form.addView(devOff);
            // 試験運用機能（開発者モードONのときだけ）
            AppUi.addExperimentalSection(this, form, null);
        }


        // アップデート（OTA: GitHub Releases確認）
        form.addView(sectionLabel(Strings.en ? "Updates" : "アップデート"));
        final CheckBox autoUpdateCheck = new CheckBox(this);
        autoUpdateCheck.setText(Strings.en
            ? "Check for updates automatically (once a day)"
            : "起動時に自動でアップデートを確認（1日1回まで）");
        autoUpdateCheck.setChecked(getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean(UpdateUi.PREF_AUTO, true));
        autoUpdateCheck.setOnCheckedChangeListener(
            new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putBoolean(UpdateUi.PREF_AUTO, checked).apply();
                }
            });
        form.addView(autoUpdateCheck);
        Button updateCheckBtn = new Button(this);
        updateCheckBtn.setText((Strings.en
            ? "Check for Updates" : "アップデートを確認")
            + " (v" + ReleaseNotes.VERSION_NAME + ")");
        updateCheckBtn.setAllCaps(false);
        updateCheckBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                UpdateUi.check(StartPageActivity.this, true);
            }
        });
        form.addView(updateCheckBtn);
        TextView updateNote = new TextView(this);
        updateNote.setText(Strings.en
            ? "Checks GitHub Releases only; no personal information is sent."
            : "確認先はGitHub Releasesのみで、個人情報は送信しません。");
        updateNote.setTextSize(12);
        form.addView(updateNote);

        // SynSpace（曲の公開広場）
        form.addView(sectionLabel("SynSpace"));
        Button synSpaceSettingsBtn = new Button(this);
        synSpaceSettingsBtn.setText(Strings.en
            ? "SynSpace Server URL…" : "SynSpaceサーバーURL…");
        synSpaceSettingsBtn.setAllCaps(false);
        synSpaceSettingsBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                SynSpaceUi.showServerSettings(
                    StartPageActivity.this, null);
            }
        });
        form.addView(synSpaceSettingsBtn);
        TextView synSpaceNote = new TextView(this);
        synSpaceNote.setText(Strings.en
            ? "Posting sends the title, author name, WAV (and the "
                + "project .sdpj if included) to the SynSpace server."
            : "投稿するとタイトル・作者名・WAV（と付けた場合は.sdpj）が"
                + "SynSpaceサーバーへ送られます。");
        synSpaceNote.setTextSize(12);
        form.addView(synSpaceNote);

        // リリースノート
        form.addView(sectionLabel(Strings.releaseNotes));
        Button releaseNotesBtn = new Button(this);
        releaseNotesBtn.setText(Strings.releaseNotes
            + " (v" + ReleaseNotes.VERSION_NAME + ")");
        releaseNotesBtn.setAllCaps(false);
        releaseNotesBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                AppUi.showReleaseNotes(StartPageActivity.this);
            }
        });
        form.addView(releaseNotesBtn);

        // クレジット
        form.addView(sectionLabel(Strings.credits));
        TextView credit = new TextView(this);
        credit.setText("SynDroid " + ReleaseNotes.VERSION_NAME + "\n"
            + Strings.infoBody);
        credit.setTextSize(13);
        form.addView(credit);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.settingsBtn)
            .setView(scroll)
            .setPositiveButton(Strings.ok, null)
            .create();
        showAnimated(d);
    }
}
