package jp.kurowa.syndroid;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.*;

/**
 * シンガーメーカーβ: マイク録音からUTAU音源を作る。
 * 録音はその都度 files/singermaker/draft/ に保存され、途中で閉じても再開できる。
 * 「このまま完成」で録音済みの音だけでもシンガーライブラリへ登録できる。
 * oto.ini は OtoEstimator で波形から自動生成する。
 */
public class SingerMakerActivity extends Activity {
    static final int REQ_MIC = 1, REQ_ZIP_OUT = 2;
    static final int SR = 44100;

    static final String[] LIST_VOWELS = {"あ","い","う","え","お","ん"};
    static final String[] LIST_BASIC = {
        "あ","い","う","え","お",
        "か","き","く","け","こ","さ","し","す","せ","そ",
        "た","ち","つ","て","と","な","に","ぬ","ね","の",
        "は","ひ","ふ","へ","ほ","ま","み","む","め","も",
        "や","ゆ","よ","ら","り","る","れ","ろ","わ","を","ん"};
    static final String[] LIST_FULL = {
        "あ","い","う","え","お",
        "か","き","く","け","こ","さ","し","す","せ","そ",
        "た","ち","つ","て","と","な","に","ぬ","ね","の",
        "は","ひ","ふ","へ","ほ","ま","み","む","め","も",
        "や","ゆ","よ","ら","り","る","れ","ろ","わ","を","ん",
        "が","ぎ","ぐ","げ","ご","ざ","じ","ず","ぜ","ぞ",
        "だ","ぢ","づ","で","ど","ば","び","ぶ","べ","ぼ",
        "ぱ","ぴ","ぷ","ぺ","ぽ",
        "きゃ","きゅ","きょ","しゃ","しゅ","しょ","ちゃ","ちゅ","ちょ",
        "にゃ","にゅ","にょ","ひゃ","ひゅ","ひょ","みゃ","みゅ","みょ",
        "りゃ","りゅ","りょ","ぎゃ","ぎゅ","ぎょ","じゃ","じゅ","じょ",
        "びゃ","びゅ","びょ","ぴゃ","ぴゅ","ぴょ",
        "ふぁ","ふぃ","ふぇ","ふぉ","てぃ","でぃ","とぅ","っ"};

    String[] currentList = LIST_BASIC;
    int listIndex = 1;
    EditText nameField;
    TextView progressLabel, statusLabel;
    LinearLayout listLayout;
    final Map<String, TextView> rowStatus = new HashMap<String, TextView>();
    final Map<String, Button> rowRecBtn = new HashMap<String, Button>();

    volatile boolean recording = false;
    String recordingLyric = null;
    AudioRecord recorder;
    Thread recThread;
    AudioTrack playTrack;
    final android.os.Handler handler =
        new android.os.Handler(android.os.Looper.getMainLooper());

    int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
    File draftDir() {
        File d = new File(getFilesDir(), "singermaker/draft");
        d.mkdirs();
        return d;
    }
    File wavFile(String lyric) { return new File(draftDir(), lyric + ".wav"); }
    boolean isRecorded(String lyric) {
        File f = wavFile(lyric);
        return f.exists() && f.length() > 1000;
    }
    int recordedCount() {
        int n = 0;
        for (String l : currentList) if (isRecorded(l)) n++;
        return n;
    }
    /** 下書き全体の録音済み歌詞（リスト外も含む） */
    List<String> allRecorded() {
        List<String> out = new ArrayList<String>();
        File[] fs = draftDir().listFiles();
        if (fs != null) {
            Arrays.sort(fs);
            for (File f : fs) {
                String name = f.getName();
                if (name.endsWith(".wav") && f.length() > 1000)
                    out.add(name.substring(0, name.length() - 4));
            }
        }
        return out;
    }
    String singerName() {
        String n = nameField != null ? nameField.getText().toString().trim() : "";
        return n.isEmpty() ? (Strings.en ? "My Singer" : "マイシンガー") : n;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Strings.load(this);
        if (saved != null) listIndex = saved.getInt("stateListIndex", 1);
        currentList = listIndex == 0 ? LIST_VOWELS
            : listIndex == 2 ? LIST_FULL : LIST_BASIC;
        buildUi();
        if (saved != null && nameField != null) {
            String n = saved.getString("stateName");
            if (n != null) nameField.setText(n);
        }
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        // 録音済み下書きはファイル保存済み。名前とリスト選択も戻せるようにする
        out.putInt("stateListIndex", listIndex);
        if (nameField != null)
            out.putString("stateName", nameField.getText().toString());
    }
    @Override public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);   // 再生成なし、状態そのまま
    }

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xFFF7F1E3);
        header.setPadding(dp(12), dp(10), dp(12), dp(10));
        Button back = new Button(this);
        back.setText("←");
        back.setAllCaps(false);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        header.addView(back);
        TextView title = new TextView(this);
        title.setText(Strings.singerMaker);
        title.setTextColor(0xFF2B2B2B);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title);
        root.addView(header);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(12), dp(16), dp(8));

        nameField = new EditText(this);
        nameField.setHint(Strings.singerNameHint);
        String savedName = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getString("singerMakerName", "");
        nameField.setText(savedName);
        form.addView(nameField);

        LinearLayout listRow = new LinearLayout(this);
        listRow.setOrientation(LinearLayout.HORIZONTAL);
        listRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView listLabel = new TextView(this);
        listLabel.setText(Strings.recList + ": ");
        listRow.addView(listLabel);
        final Spinner listSpinner = new Spinner(this);
        String[] listNames = Strings.en
            ? new String[]{"Vowels only", "Basic CV", "Full (voiced/yoon)"}
            : new String[]{"母音のみ", "基本（清音）", "全部（濁音・拗音含む）"};
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, listNames);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        listSpinner.setAdapter(ad);
        listSpinner.setSelection(listIndex);
        listSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                listIndex = pos;
                currentList = pos == 0 ? LIST_VOWELS : pos == 2 ? LIST_FULL : LIST_BASIC;
                rebuildList();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        listRow.addView(listSpinner);
        form.addView(listRow);

        progressLabel = new TextView(this);
        progressLabel.setTextSize(15);
        progressLabel.setPadding(0, dp(8), 0, dp(4));
        form.addView(progressLabel);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        Button finishBtn = new Button(this);
        finishBtn.setText(Strings.finishSinger);
        finishBtn.setAllCaps(false);
        finishBtn.setTextColor(0xFFFFFFFF);
        android.graphics.drawable.GradientDrawable bg =
            new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF3A7BD5);
        bg.setCornerRadius(dp(8));
        finishBtn.setBackground(bg);
        finishBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        finishBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finishSinger(); }
        });
        actionRow.addView(finishBtn);
        Button zipBtn = new Button(this);
        zipBtn.setText(Strings.exportSingerZip);
        zipBtn.setAllCaps(false);
        zipBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/zip");
                i.putExtra(Intent.EXTRA_TITLE, singerName() + ".zip");
                startActivityForResult(i, REQ_ZIP_OUT);
            }
        });
        actionRow.addView(zipBtn);
        form.addView(actionRow);

        statusLabel = new TextView(this);
        statusLabel.setTextSize(12);
        statusLabel.setTextColor(0xFF666666);
        statusLabel.setPadding(0, dp(6), 0, 0);
        form.addView(statusLabel);
        root.addView(form);

        ScrollView scroll = new ScrollView(this);
        listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        listLayout.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(listLayout);
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        rebuildList();
    }

    void rebuildList() {
        if (listLayout == null) return;
        listLayout.removeAllViews();
        rowStatus.clear();
        rowRecBtn.clear();
        for (final String lyric : currentList) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(3), 0, dp(3));
            TextView name = new TextView(this);
            name.setText(lyric);
            name.setTextSize(20);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setWidth(dp(64));
            row.addView(name);
            TextView st = new TextView(this);
            st.setTextSize(12);
            st.setWidth(dp(84));
            row.addView(st);
            rowStatus.put(lyric, st);
            final Button rec = new Button(this);
            rec.setAllCaps(false);
            rec.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { toggleRecord(lyric); }
            });
            row.addView(rec);
            rowRecBtn.put(lyric, rec);
            Button play = new Button(this);
            play.setText(Strings.playRec);
            play.setAllCaps(false);
            play.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { playRecorded(lyric); }
            });
            row.addView(play);
            listLayout.addView(row);
            refreshRow(lyric);
        }
        updateProgress();
    }
    void refreshRow(String lyric) {
        TextView st = rowStatus.get(lyric);
        Button rec = rowRecBtn.get(lyric);
        boolean done = isRecorded(lyric);
        boolean isRec = recording && lyric.equals(recordingLyric);
        if (st != null) {
            st.setText(isRec ? Strings.recordingNow
                : done ? "✓ " + Strings.recordedMark : Strings.notRecorded);
            st.setTextColor(isRec ? 0xFFE91E63 : done ? 0xFF2E7D32 : 0xFF999999);
        }
        if (rec != null)
            rec.setText(isRec ? "■ " + Strings.stopRec
                : done ? Strings.rerecord : "● " + Strings.record);
    }
    void updateProgress() {
        if (progressLabel != null)
            progressLabel.setText(Strings.recProgress(recordedCount(), currentList.length)
                + (Strings.en ? "  (draft auto-saved)" : "（下書き自動保存）"));
    }
    void setStatus(String s) {
        if (statusLabel != null) statusLabel.setText(s);
    }

    // ---------- 録音 ----------
    void toggleRecord(String lyric) {
        if (recording) {
            stopRecording();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            pendingLyric = lyric;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startRecording(lyric);
    }
    String pendingLyric;
    @Override public void onRequestPermissionsResult(int req, String[] perms,
            int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_MIC) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                if (pendingLyric != null) startRecording(pendingLyric);
            } else {
                setStatus(Strings.micDenied);
                AppToast.showError(this, Strings.micDenied);
            }
            pendingLyric = null;
        }
    }

    void startRecording(final String lyric) {
        int minBuf = AudioRecord.getMinBufferSize(SR,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            setStatus(Strings.micUnavailable);
            AppToast.showError(this, Strings.micUnavailable);
            return;
        }
        try {
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, SR,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, SR));
        } catch (Exception e) {
            setStatus(Strings.micUnavailable);
            AppToast.showError(this, Strings.micUnavailable);
            return;
        }
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
            setStatus(Strings.micUnavailable);
            AppToast.showError(this, Strings.micUnavailable);
            return;
        }
        recording = true;
        recordingLyric = lyric;
        refreshRow(lyric);
        setStatus(Strings.recordingNow + " " + lyric);
        final AudioRecord rec = recorder;
        recThread = new Thread(new Runnable() {
            public void run() {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                short[] buf = new short[4096];
                try {
                    rec.startRecording();
                    long startAt = System.currentTimeMillis();
                    while (recording) {
                        int n = rec.read(buf, 0, buf.length);
                        if (n > 0) {
                            for (int i = 0; i < n; i++) {
                                bos.write(buf[i] & 0xFF);
                                bos.write((buf[i] >> 8) & 0xFF);
                            }
                        } else if (n < 0) {
                            break;
                        }
                        if (System.currentTimeMillis() - startAt > 5000) break; // 最大5秒
                    }
                } catch (Exception ignored) {
                } finally {
                    try { rec.stop(); } catch (Exception ignored) {}
                    try { rec.release(); } catch (Exception ignored) {}
                }
                final byte[] pcm = bos.toByteArray();
                runOnUiThread(new Runnable() {
                    public void run() { saveRecording(lyric, pcm); }
                });
            }
        });
        recThread.start();
    }
    void stopRecording() {
        recording = false;
    }
    void saveRecording(String lyric, byte[] pcm) {
        recording = false;
        recordingLyric = null;
        recorder = null;
        if (pcm.length < SR / 5) {   // 0.1秒未満は保存しない
            refreshRow(lyric);
            setStatus(Strings.micUnavailable);
            AppToast.showError(this, Strings.micUnavailable);
            return;
        }
        int frames = pcm.length / 2;
        double[] samples = new double[frames];
        for (int i = 0; i < frames; i++) {
            int v = (pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8);
            samples[i] = v / 32768.0;
        }
        try {
            FileOutputStream out = new FileOutputStream(wavFile(lyric));
            out.write(Voicebank.encodeWav(samples));
            out.close();
            getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                .putString("singerMakerName", singerName()).apply();
            OtoEstimator.Result est = OtoEstimator.estimate(samples, SR);
            setStatus(String.format(Locale.ROOT, "%s: oto left=%.0f pre=%.0f overlap=%.0f",
                lyric, est.leftMs, est.preutteranceMs, est.overlapMs));
        } catch (IOException e) {
            setStatus(String.valueOf(e.getMessage()));
            AppToast.showError(this, String.valueOf(e.getMessage()));
        }
        refreshRow(lyric);
        updateProgress();
    }

    void playRecorded(String lyric) {
        stopPlay();
        File f = wavFile(lyric);
        if (!f.exists()) { setStatus(Strings.notRecorded + ": " + lyric); return; }
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            double[] samples = Voicebank.decodeWav(bos.toByteArray());
            short[] pcm = new short[samples.length];
            for (int i = 0; i < samples.length; i++)
                pcm[i] = (short) Math.round(
                    Math.max(-1, Math.min(1, samples[i])) * 32767);
            int minBuf = AudioTrack.getMinBufferSize(SR,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            playTrack = new AudioTrack(AudioManager.STREAM_MUSIC, SR,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, pcm.length * 2), AudioTrack.MODE_STATIC);
            playTrack.write(pcm, 0, pcm.length);
            playTrack.play();
        } catch (Exception e) {
            setStatus(String.valueOf(e.getMessage()));
            AppToast.showError(this, String.valueOf(e.getMessage()));
        }
    }
    void stopPlay() {
        if (playTrack != null) {
            try { playTrack.stop(); } catch (Exception ignored) {}
            playTrack.release();
            playTrack = null;
        }
    }

    // ---------- 完成 / ZIP書き出し ----------
    /** 録音済み分から音源ZIP（WAV+oto.ini+character.txt）をファイルに作る */
    File buildSingerZip() throws IOException {
        List<String> lyrics = allRecorded();
        if (lyrics.isEmpty())
            throw new IOException(Strings.en
                ? "No recordings yet" : "まだ録音がありません");
        String name = singerName();
        File zipFile = new File(getCacheDir(), "singermaker.zip");
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile));
        StringBuilder oto = new StringBuilder();
        for (String lyric : lyrics) {
            File wav = wavFile(lyric);
            byte[] bytes = readFile(wav);
            double[] samples = Voicebank.decodeWav(bytes);
            OtoEstimator.Result est = OtoEstimator.estimate(samples, SR);
            String fileName = lyric + ".wav";
            oto.append(OtoEstimator.otoLine(fileName, "- " + lyric, est))
               .append("\r\n");
            // 単独音エイリアス「- あ」と素の「あ」の両方を登録
            oto.append(OtoEstimator.otoLine(fileName, lyric, est)).append("\r\n");
            zos.putNextEntry(new ZipEntry(fileName));
            zos.write(bytes);
            zos.closeEntry();
        }
        zos.putNextEntry(new ZipEntry("oto.ini"));
        zos.write(oto.toString().getBytes(Charset.forName("Shift_JIS")));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("character.txt"));
        zos.write(("name=" + name + "\r\n").getBytes(Charset.forName("Shift_JIS")));
        zos.closeEntry();
        zos.close();
        return zipFile;
    }
    byte[] readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    void finishSinger() {
        if (recording) stopRecording();
        final int count = allRecorded().size();
        if (count == 0) {
            AppToast.showLong(this, Strings.en
                ? "Record at least one sound first" : "まず1音以上録音してください");
            return;
        }
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putString("singerMakerName", singerName()).apply();
        setStatus(Strings.rendering);
        new Thread(new Runnable() {
            public void run() {
                try {
                    File zip = buildSingerZip();
                    final Singers.Singer s = Singers.importZip(
                        SingerMakerActivity.this, new FileInputStream(zip));
                    runOnUiThread(new Runnable() {
                        public void run() {
                            String msg = Strings.singerFinished(s.name, count);
                            setStatus(msg);
                            AppToast.showError(SingerMakerActivity.this, msg);
                            new AlertDialog.Builder(SingerMakerActivity.this)
                                .setTitle(Strings.singerMaker)
                                .setMessage(msg + "\n" + (Strings.en
                                    ? "You can now select this singer in a project."
                                    : "プロジェクトでこのシンガーを選んで歌わせられます。"))
                                .setPositiveButton(Strings.ok, null)
                                .show();
                        }
                    });
                } catch (final Throwable e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            String msg = Strings.bankLoadFail(
                                e.getMessage() != null ? e.getMessage()
                                    : e.getClass().getSimpleName());
                            setStatus(msg);
                            AppToast.showError(SingerMakerActivity.this, msg);
                        }
                    });
                }
            }
        }).start();
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_ZIP_OUT || result != RESULT_OK
                || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(new Runnable() {
            public void run() {
                try {
                    File zip = buildSingerZip();
                    OutputStream out = getContentResolver().openOutputStream(uri);
                    out.write(readFile(zip));
                    out.close();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            AppToast.show(SingerMakerActivity.this,
                                Strings.en ? "Singer ZIP exported"
                                           : "シンガーZIPを書き出しました");
                        }
                    });
                } catch (final Throwable e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            AppToast.showError(SingerMakerActivity.this,
                                String.valueOf(e.getMessage()));
                        }
                    });
                }
            }
        }).start();
    }

    @Override protected void onDestroy() {
        recording = false;
        stopPlay();
        super.onDestroy();
    }
}
