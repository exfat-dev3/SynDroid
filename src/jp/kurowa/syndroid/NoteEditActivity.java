package jp.kurowa.syndroid;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public class NoteEditActivity extends Activity {
    static final int REQ_BANK = 1, REQ_SDE = 2, REQ_WAV = 3, REQ_SDE_OUT = 4,
        REQ_SDP_OUT = 5, REQ_SDP_IN = 6, REQ_UST_IN = 7, REQ_UST_OUT = 8,
        REQ_MIDI_IN = 9, REQ_MIDI_OUT = 10, REQ_SDP_DUP = 11,
        REQ_ACCOMP = 12, REQ_USTX_IN = 13, REQ_STEM_VOCAL = 14,
        REQ_STEM_ACCOMP = 15;

    static class Note {
        double beat, len = 1; int midi; String lyric = "あ", flags = "";
        // ピッチベンド制御点（ratio 0..1, cents）とビブラート
        final List<PitchCurve.BendPoint> bend = new ArrayList<PitchCurve.BendPoint>();
        final PitchCurve.Vibrato vibrato = new PitchCurve.Vibrato();
        // ノート単位パラメータ上書き（NaN = エンジン設定のまま）
        double intensity = Double.NaN, modulation = Double.NaN, velocity = Double.NaN;
        double portamentoMs = Double.NaN;   // NaN = プロジェクト設定
        double preutteranceMs = Double.NaN, overlapMs = Double.NaN; // UST上書き
        final Envelope.Env env = new Envelope.Env();  // エンベロープ
        Note(double b, int m, String l) { beat=b; midi=m; lyric=l; }
        Note copy() {
            Note n = new Note(beat, midi, lyric);
            n.len = len; n.flags = flags;
            for (PitchCurve.BendPoint p : bend)
                n.bend.add(new PitchCurve.BendPoint(p.ratio, p.cents));
            n.vibrato.on = vibrato.on;
            n.vibrato.depthCents = vibrato.depthCents;
            n.vibrato.periodMs = vibrato.periodMs;
            n.vibrato.startPct = vibrato.startPct;
            n.vibrato.fadeInPct = vibrato.fadeInPct;
            n.vibrato.fadeOutPct = vibrato.fadeOutPct;
            n.intensity = intensity; n.modulation = modulation; n.velocity = velocity;
            n.portamentoMs = portamentoMs;
            n.preutteranceMs = preutteranceMs; n.overlapMs = overlapMs;
            n.env.attackMs = env.attackMs; n.env.decayMs = env.decayMs;
            n.env.sustainPct = env.sustainPct; n.env.releaseMs = env.releaseMs;
            return n;
        }
    }

    /** Undo/Redo用スナップショット（ノート＋BPM＋拍子） */
    static class Snapshot {
        final List<Note> notes = new ArrayList<Note>();
        String bpmText; int beatsPerBar; int selectedIndex; double portamentoMs;
    }
    Snapshot snapshot(String bpmText) {
        Snapshot sn = new Snapshot();
        for (Note n : notes) sn.notes.add(n.copy());
        sn.bpmText = bpmText;
        sn.beatsPerBar = beatsPerBar;
        sn.portamentoMs = portamentoMs;
        sn.selectedIndex = selected != null ? notes.indexOf(selected) : -1;
        return sn;
    }
    Snapshot snapshot() { return snapshot(bpmField != null ? bpmField.getText().toString() : lastBpmText); }
    /** 編集前に呼ぶ（未保存フラグも立てる） */
    void pushHistory() {
        history.push(snapshot()); dirty = true; updateUndoButtons();
        scheduleAutosave(); updateSongInfo();
    }
    void restore(Snapshot sn) {
        notes.clear();
        for (Note n : sn.notes) notes.add(n.copy());
        selected = sn.selectedIndex >= 0 && sn.selectedIndex < notes.size()
            ? notes.get(sn.selectedIndex) : null;
        multiSelection.clear();
        beatsPerBar = sn.beatsPerBar;
        portamentoMs = sn.portamentoMs;
        dirty = true;
        if (barButton != null) barButton.setText(beatsPerBar + "/4");
        if (bpmField != null) bpmField.setText(sn.bpmText);
        lastBpmText = sn.bpmText;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        updateUndoButtons();
        scheduleAutosave(); updateSongInfo();
    }
    void doUndo() {
        Snapshot sn = history.undo(snapshot());
        if (sn != null) restore(sn);
    }
    void doRedo() {
        Snapshot sn = history.redo(snapshot());
        if (sn != null) restore(sn);
    }
    void updateUndoButtons() {
        if (undoButton != null) {
            undoButton.setEnabled(history.canUndo());
            undoButton.setAlpha(history.canUndo() ? 1f : 0.35f);
        }
        if (redoButton != null) {
            redoButton.setEnabled(history.canRedo());
            redoButton.setAlpha(history.canRedo() ? 1f : 0.35f);
        }
    }

    // ---------- サイン波プレビュー ----------
    AudioTrack previewTrack;
    int previewGen = 0;
    void stopPreview() {
        previewGen++;
        if (previewTrack != null) {
            try { previewTrack.stop(); } catch (Exception ignored) {}
            previewTrack.release();
            previewTrack = null;
        }
    }
    void previewSine(int midi) {
        if (playing) return;
        stopPreview();
        double freq = 440.0 * Math.pow(2, (midi - 69) / 12.0);
        int sr = FaveEngine.SR;
        int len = sr * 2 / 5;   // 0.4秒
        short[] buf = new short[len];
        for (int i = 0; i < len; i++) {
            double t = (double)i / sr;
            double env = 0.45 * Math.exp(-t / 0.13) * (1 - Math.exp(-t / 0.005));
            buf[i] = (short)Math.round(Math.sin(2 * Math.PI * freq * t) * env * 32767);
        }
        int minBuf = AudioTrack.getMinBufferSize(sr,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack tr = new AudioTrack(AudioManager.STREAM_MUSIC, sr,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, buf.length * 2), AudioTrack.MODE_STATIC);
        if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
            tr.release();
            tr = new AudioTrack(AudioManager.STREAM_MUSIC, sr,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf * 4, buf.length * 4), AudioTrack.MODE_STATIC);
            if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
                tr.release(); return;
            }
        }
        tr.write(buf, 0, buf.length);
        previewTrack = tr;
        final AudioTrack ftr = tr;
        final int gen = ++previewGen;
        tr.play();
        handler.postDelayed(new Runnable() {
            public void run() {
                if (gen == previewGen && previewTrack == ftr) stopPreview();
            }
        }, 700);
    }

    // ---------- 自動保存 ----------
    final Runnable autosaveRunnable = new Runnable() {
        public void run() { writeAutosaveNow(); }
    };
    /** 変更のたびにデバウンスして自動保存を予約する */
    void scheduleAutosave() {
        handler.removeCallbacks(autosaveRunnable);
        handler.postDelayed(autosaveRunnable, 800);
    }
    void writeAutosaveNow() {
        if (!dirty) return;
        try {
            final byte[] bytes = AutoSave.encode(toProjectData(),
                System.currentTimeMillis());
            new Thread(new Runnable() { public void run() {
                AppUi.writeAutosave(NoteEditActivity.this, bytes);
            } }).start();
        } catch (Exception ignored) {}
    }
    // ---------- 画面サイズ変更・再生成対策 ----------
    @Override public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // configChanges指定でActivityは再生成されない。編集中状態はそのまま。
        // ドラッグ中でも壊れないよう、表示だけ再レイアウト・再描画する。
        if (roll != null) { roll.requestLayout(); roll.invalidate(); }
        if (bendLane != null) bendLane.invalidate();
        if (roll != null) roll.invalidate();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        try {
            // 再生成されても編集中プロジェクトを丸ごと戻せるようにする
            out.putByteArray("stateProject", Sdp.toZip(toProjectData()));
        } catch (Exception ignored) {}
        out.putBoolean("stateDirty", dirty);
        out.putInt("stateSelected", selected != null ? notes.indexOf(selected) : -1);
        int[] multi = new int[multiSelection.size()];
        int mi = 0;
        for (Note n : multiSelection) multi[mi++] = notes.indexOf(n);
        out.putIntArray("stateMulti", multi);
        out.putInt("stateTool", currentTool);
        out.putDouble("statePlayhead", playheadBeat);
        out.putBoolean("stateLoop", loop);
        if (roll != null) {
            out.putDouble("stateBeatOffset", roll.beatOffset);
            out.putDouble("stateTopMidi", roll.topMidi);
            out.putDouble("stateZoomX", roll.zoomX);
            out.putDouble("stateZoomY", roll.zoomY);
        }
        if (bpmField != null) out.putString("stateBpm", bpmField.getText().toString());
        if (lyricField != null) out.putString("stateLyric", lyricField.getText().toString());
        if (flagsField != null) out.putString("stateFlags", flagsField.getText().toString());
        // オートセーブにも確実に残す（プロセスごと落ちた場合の保険）
        handler.removeCallbacks(autosaveRunnable);
        writeAutosaveNow();
    }
    void restoreInstanceState(Bundle saved) {
        try {
            Sdp.ProjectData p = Sdp.parse(saved.getByteArray("stateProject"));
            applyProjectData(p, true);   // 自動保存は消さない
        } catch (Exception e) {
            toastError(Strings.projectOpenFail(e.getMessage()));
            return;
        }
        dirty = saved.getBoolean("stateDirty", dirty);
        int sel = saved.getInt("stateSelected", -1);
        selected = sel >= 0 && sel < notes.size() ? notes.get(sel) : null;
        multiSelection.clear();
        int[] multi = saved.getIntArray("stateMulti");
        if (multi != null) for (int idx : multi)
            if (idx >= 0 && idx < notes.size()) multiSelection.add(notes.get(idx));
        currentTool = saved.getInt("stateTool", TOOL_NOTE);
        updateToolButtons();
        playheadBeat = saved.getDouble("statePlayhead", 0);
        loop = saved.getBoolean("stateLoop", false);
        updateLoopButton();
        if (roll != null) {
            roll.beatOffset = saved.getDouble("stateBeatOffset", 0);
            roll.topMidi = saved.getDouble("stateTopMidi", 72);
            roll.zoomX = saved.getDouble("stateZoomX", 1);
            roll.zoomY = saved.getDouble("stateZoomY", 1);
        }
        String bpmText = saved.getString("stateBpm");
        if (bpmText != null && bpmField != null) {
            bpmField.setText(bpmText); lastBpmText = bpmText;
        }
        syncFields();
        String lyric = saved.getString("stateLyric");
        if (lyric != null && lyricField != null) lyricField.setText(lyric);
        String flags = saved.getString("stateFlags");
        if (flags != null && flagsField != null) flagsField.setText(flags);
        updateTimeLabel(); updateSongInfo(); updateUndoButtons();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        if (roll != null) roll.invalidate();
        if (dirty) scheduleAutosave();
    }
    @Override protected void onResume() {
        super.onResume();
        // インストール許可の設定から戻ったら保留中の更新を再開
        UpdateUi.maybeResumeInstall(this);
    }
    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(autosaveRunnable);
        writeAutosaveNow();   // バックグラウンド移行前に確実に残す
        long now = System.currentTimeMillis();
        long addMin = (now - editStartMs) / 60000;
        if (addMin > 0) {
            SharedPreferences p = getSharedPreferences("syndroid",
                MODE_PRIVATE);
            p.edit().putLong("totalEditMinutes",
                p.getLong("totalEditMinutes", 0) + addMin).apply();
            editStartMs = now;
        }
    }

    /** 曲情報（ノート数・小節・秒）をステータス行に表示 */
    void updateSongInfo() {
        if (songInfoLabel == null) return;
        double totalBeat = 0;
        for (Note n : notes) totalBeat = Math.max(totalBeat, n.beat + n.len);
        double bars = beatsPerBar > 0 ? totalBeat / beatsPerBar : 0;
        double seconds = totalBeat * 60.0 / bpm();
        songInfoLabel.setText(Strings.songInfo(notes.size(), bars, seconds));
        if (guideLabel != null)
            guideLabel.setVisibility(notes.isEmpty()
                ? View.VISIBLE : View.GONE);
    }

    void refreshLanguage(boolean english) {
        Strings.save(this, english);
        String bpmText = bpmField.getText().toString();
        double bo = roll.beatOffset, tm = roll.topMidi;
        buildUi();
        bpmField.setText(bpmText);
        lastBpmText = bpmText;
        barButton.setText(beatsPerBar + "/4");
        updateLoopButton();
        playButton.setText(playing ? Strings.stop : Strings.play);
        refreshBankLabel();
        roll.beatOffset = bo; roll.topMidi = tm;
        syncFields(); updateTimeLabel(); updateUndoButtons();
        roll.invalidate(); bendLane.invalidate();
    }

    final List<Note> notes = new ArrayList<Note>();
    Note selected;
    // ツール
    static final int TOOL_NOTE = 0, TOOL_SELECT = 1, TOOL_PEN = 2, TOOL_ERASER = 3;
    int currentTool = TOOL_NOTE;
    final Set<Note> multiSelection =
        Collections.newSetFromMap(new IdentityHashMap<Note, Boolean>());
    final List<Note> clipboard = new ArrayList<Note>();
    Button[] toolButtons = new Button[4];
    Voicebank bank;
    final List<Sde> engines = new ArrayList<Sde>();
    Sde currentEngine = Sde.builtin();

    RollView roll;
    BendLaneView bendLane;
    TextView status, bankLabel, timeLabel, songInfoLabel;
    EditText lyricField, flagsField, bpmField;
    Button playButton, loopButton, barButton, bendRangeButton, undoButton, redoButton;
    Button metronomeButton, speedButton;
    final History<Snapshot> history = new History<Snapshot>(50);
    String lastBpmText = "120";
    boolean loop = false;
    boolean metronomeOn = false;   // 再生時メトロノーム（WAV書き出しには含めない）
    double playSpeed = 1.0;        // 再生速度（ピッチ不変、BPM換算）
    // v1.3 神機能の設定
    int loopStartBar = 0, loopEndBar = 0;  // 25 ループ範囲（小節、0=無効）
    boolean countIn = false;               // 26
    final Fx.Settings fx = new Fx.Settings(); // 27-36
    int themeIndex = 0;        // 37: 0OpenUtau風(デフォルト) 1ダーク 2従来紫 3システム
    boolean trackMuted = false, trackSolo = false;
    double trackVolume = 1.0;
    boolean propertyPanelOpen = false;
    boolean laneOpen = true;
    int laneHeightDp = 60;    // 表現レーンの高さ（ハンドルで変更、保存）
    LinearLayout trackRowView;
    TextView singerSmallLabel, guideLabel;
    boolean propDetailOpen = false;
    boolean pitchPatternAll = false; // ピッチパターン適用先: false=選択中 true=全ノート
    View laneHandleView;
    View drawerScrim;
    HorizontalScrollView editScroll;
    int laneMode = 1;          // 0=DYN 1=PITD 2=VEL
    LinearLayout propertyPanel;
    TextView trackNameLabel;
    LinearLayout editPage, morePage;
    final Button[] tabButtons = new Button[3];
    int currentTab = 0; // 0=ノート編集 1=その他（プロパティはダイアログ）
    // プロパティパネルの部品
    EditText propLyric, propMidi, propDetune, propPortamento, propIntensity,
        propVelocity, propModulation;
    CheckBox propVibOn;
    TextView propEmptyLabel;
    SeekBar propVibDepth, propVibPeriod, propVibStart, propVibFadeIn,
        propVibFadeOut;
    Button[] laneButtons = new Button[3];
    int noteColorTheme = 0;    // 38
    int noteColorMode = 0;     // 0=テーマ 1=音階 2=長さ（ベータ）
    boolean barBands = true;   // 小節ごとの色帯
    boolean useLineUnu = false; // LineUnU（ENUNUオンデバイス推論）を使う
    LineUnu.Engine lineUnuEngine;
    String lineUnuSingerId = "";
    String singerLoadError = ""; // 直近のシンガー読み込み失敗理由（通知用）
    int singerLoadSeq = 0;       // 非同期読み込みの世代（古い結果を捨てる）
    boolean guideOn = false;   // ガイド録音を再生に重ねる
    double[] guideSamples;
    // v1.4.0-beta.2
    double[] accompL, accompR;
    String accompName = "";
    final Mixer.Settings mixer = new Mixer.Settings();
    boolean harmonyOn = false;
    int harmonyInterval = -3;
    double harmonyVol = 0.7;
    boolean oneHandMode = false;
    int accentIndex = -1;      // -1=テーマ標準
    boolean swipeTab = true;
    String metaAuthor = "", metaComment = "", metaGenre = "";
    volatile double[] lastRenderMono;
    long editStartMs = System.currentTimeMillis();
    boolean practiceOn = false;
    int practiceRepeat = 0, practiceTotal = 5;
    double practiceStartSpeed = 0.6, practiceTargetSpeed = 1.0;
    double practiceRestartBeat = -1;
    LinearLayout oneHandBar;
    String timeSigLabel = "4/4";
    boolean showBarNumbers = true;  // 39
    boolean showNoteNames = true;   // 40
    double lyricTextScale = 1.0;    // 41
    boolean landscapeLock = false;  // 42
    boolean keepScreenOn = false;   // 43
    boolean headCenter = false;     // 46
    static String L(String ja, String en) { return Strings.en ? en : ja; }
    int beatsPerBar = 4;
    volatile boolean playing = false;
    volatile boolean seekRequested = false;
    volatile int seekSamplePos = 0;
    volatile int playSamplePos = 0;
    volatile double activeBpm = 120;   // 再生中レンダリングのBPM
    double playheadBeat = 0;           // 再生ヘッド位置（拍）。停止中も保持
    boolean scrubbing = false;         // ルーラーをドラッグ中
    long manualScrollAt = 0;           // 手動スクロール直後は追従で引き戻さない
    double lastTotalBeat = 0;
    AudioTrack track;
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    final Runnable timeUpdater = new Runnable() {
        public void run() {
            updateTimeLabel();
            if (playing) handler.postDelayed(this, 50);
        }
    };
    // なめらか再生ヘッド: フレームごとに補間してカクつきをなくす。
    // playSamplePos は書き込み単位で階段状に進むため、実時間で
    // 外挿しつつ実位置へ少しずつ寄せる（シーク/ループ時は即座に合わせる）。
    double smoothBeat = -1;
    long lastFrameNs = 0;
    boolean frameLoopOn = false;
    final Choreographer.FrameCallback frameCallback =
        new Choreographer.FrameCallback() {
            public void doFrame(long frameTimeNs) {
                if (!playing) {
                    frameLoopOn = false;
                    lastFrameNs = 0;
                    if (roll != null) roll.invalidate();
                    if (bendLane != null) bendLane.invalidate();
                    return;
                }
                if (!scrubbing) {
                    double target = playSamplePos / (double) FaveEngine.SR
                        * activeBpm / 60.0;
                    double dt = lastFrameNs == 0 ? 0
                        : Math.min(0.1, (frameTimeNs - lastFrameNs) / 1e9);
                    if (smoothBeat < 0 || Math.abs(target - smoothBeat) > 1.0) {
                        smoothBeat = target;  // 開始・シーク・ループ
                    } else {
                        // 実時間で進め、実位置との差をなめらかに詰める
                        smoothBeat += activeBpm / 60.0 * dt;
                        smoothBeat += (target - smoothBeat)
                            * Math.min(1.0, dt * 6.0);
                        if (smoothBeat < 0) smoothBeat = 0;
                    }
                    playheadBeat = smoothBeat;
                    followPlayhead(dt);
                }
                lastFrameNs = frameTimeNs;
                if (roll != null) roll.invalidate();
                if (bendLane != null) bendLane.invalidate();
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
    void startFrameLoop() {
        smoothBeat = -1;
        lastFrameNs = 0;
        if (!frameLoopOn) {
            frameLoopOn = true;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }
    }
    void updateTimeLabel() {
        if (timeLabel == null) return;
        double sec = playing && !scrubbing
            ? playSamplePos / (double)FaveEngine.SR
            : playheadBeat * 60.0 / bpm();
        timeLabel.setText(formatTime(sec));
    }
    /** 再生ヘッド追従スクロール（なめらかに補間。手動スクロール直後は待つ） */
    void followPlayhead(double dt) {
        if (roll == null) return;
        double vb = roll.visibleBeats();
        double desired;
        if (headCenter && playing) {
            desired = Math.max(0, playheadBeat - vb / 2);
        } else {
            if (System.currentTimeMillis() - manualScrollAt < 3000) return;
            if (playheadBeat < roll.beatOffset
                    || playheadBeat >= roll.beatOffset + vb) {
                desired = Math.floor(playheadBeat / vb) * vb;
            } else if (playheadBeat > roll.beatOffset + vb * 0.85) {
                // 右端に近づいたら少しずつ先送りしてヘッドを見失わない
                desired = playheadBeat - vb * 0.85;
            } else {
                return;
            }
        }
        double diff = desired - roll.beatOffset;
        if (Math.abs(diff) > vb) {
            roll.beatOffset = desired;  // 大きく離れたら即座に合わせる
        } else {
            roll.beatOffset += diff * Math.min(1.0, dt * 8.0);
            if (Math.abs(desired - roll.beatOffset) < 0.001)
                roll.beatOffset = desired;
        }
        if (roll.beatOffset < 0) roll.beatOffset = 0;
    }
    /** ヘッドを指定拍へ移動。再生中ならその位置から再生し直す。 */
    void seekToBeat(double beat) {
        playheadBeat = Math.max(0, beat);
        smoothBeat = playheadBeat;
        double b = playing ? activeBpm : bpm();
        playSamplePos = (int)Math.round(playheadBeat * 60.0 / b * FaveEngine.SR);
        if (playing) {
            seekSamplePos = playSamplePos;
            seekRequested = true;
        }
        updateTimeLabel();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
    }

    // プロジェクト状態
    String projectName = "Untitled";
    String singerId = Singers.BUILTIN_ID, singerName = "";
    double portamentoMs = 50;      // プロジェクト設定（0=OFF）
    boolean dirty = false;         // 未保存の変更あり
    boolean showPitchCurve = true;
    Voicebank.ResolveMode aliasMode = Voicebank.ResolveMode.VCV_FIRST;
    boolean lyricRomaji = false;   // 歌詞変換モード: false=Normal, true=a→あ
    double snapGrid = 0.25;        // スナップ単位（拍）: 1 / 0.5 / 0.25 / 0=なし
    boolean autosaveRestorePending = false;  // 自動保存からの復元中
    boolean autoPostSynSpace = false;  // 一覧画面から投稿（読込後に投稿ダイアログ）
    // Gemini作曲の会話履歴（画面を閉じても引き継ぐ。保存はしない）
    final List<GeminiCompose.Message> geminiHistory =
        new ArrayList<GeminiCompose.Message>();
    volatile int lastMissingCount = 0;  // 直近レンダリングで無音になったノート数
    Params pendingSdeParams;       // 開発者GUIから.sde書き出しへ渡す値
    final Map<String,double[]> builtinCache = new HashMap<String,double[]>();
    final Map<String,FaveEngine.Frq> builtinFrq = new HashMap<String,FaveEngine.Frq>();

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Strings.load(this);
        BetaUi.installCrashGuard(this, new Runnable() {
            public void run() { writeAutosaveNow(); }
        });
        loadEngines();
        showPitchCurve = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("showPitchCurve", true);
        lyricRomaji = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("lyricRomaji", false);
        snapGrid = UiMath.normalizeSnap(getSharedPreferences("syndroid",
            MODE_PRIVATE).getFloat("snapGrid", 0.25f));
        metronomeOn = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getBoolean("metronome", false);
        playSpeed = Playback.normalizeSpeed(getSharedPreferences("syndroid",
            MODE_PRIVATE).getFloat("playSpeed", 1.0f));
        loadGodSettings();
        selected = null;
        buildUi();
        if (!accompName.isEmpty()) {
            new Thread(new Runnable() { public void run() {
                loadAccompFile();
            } }).start();
        }
        if (saved != null && saved.getByteArray("stateProject") != null) {
            restoreInstanceState(saved);
            return;
        }
        Intent intent = getIntent();
        String sdpFile = intent != null ? intent.getStringExtra("sdpFile") : null;
        autosaveRestorePending = intent != null
            && intent.getBooleanExtra("autosaveRestore", false);
        autoPostSynSpace = intent != null
            && intent.getBooleanExtra("postSynSpace", false);
        if (sdpFile != null) {
            loadSdpFile(new File(sdpFile));
        } else {
            if (intent != null) {
                String pn = intent.getStringExtra("projectName");
                if (pn != null && !pn.isEmpty()) projectName = pn;
                String sid = intent.getStringExtra("singerId");
                if (sid != null) singerId = sid;
            }
            refreshBankLabel();
            if (!Singers.BUILTIN_ID.equals(singerId)) loadSinger(singerId, null);
            dirty = false;
            setStatus(Strings.statusEmpty);
        }
    }
    int resId(String type, String name) {
        return getResources().getIdentifier(name, type, getPackageName());
    }
    void showAnimated(AlertDialog d) {
        if (d.getWindow() != null)
            d.getWindow().setWindowAnimations(resId("style", "DialogAnim"));
        d.show();
    }
    void refreshBankLabel() {
        if (bankLabel == null) return;
        String singer = bank != null ? bank.name
            : Singers.BUILTIN_ID.equals(singerId) ? Strings.builtinSinger
            : singerName;
        if (trackNameLabel != null) trackNameLabel.setText(singer);
        if (singerSmallLabel != null) singerSmallLabel.setText("♪ " + singer);
        bankLabel.setText(projectName + " / " + Strings.singer + ": " + singer
            + (bank != null ? " (" + bank.aliasCount()
                + (Strings.en ? " samples)" : "音)") : "")
            + " / " + aliasModeLabel(aliasMode));
    }
    static String aliasModeLabel(Voicebank.ResolveMode m) {
        switch (m) {
            case CV_FIRST: return Strings.aliasCvFirst;
            case VCV_ONLY: return Strings.aliasVcvOnly;
            case CV_ONLY: return Strings.aliasCvOnly;
            default: return Strings.aliasVcvFirst;
        }
    }
    void setAliasMode(Voicebank.ResolveMode m) {
        aliasMode = m;
        dirty = true;
        scheduleAutosave();
        refreshBankLabel();
        setStatus(Strings.aliasModeStatus(aliasModeLabel(m)));
    }
    /** シンガーを切り替えて音源を読み込む（内蔵なら bank=null）。
     *  失敗しても無言で内蔵ボイスへ切り替えず、選択中のシンガーを
     *  保持したまま理由をトーストで知らせる。 */
    void loadSinger(final String id, final String nameHint) {
        final int seq = ++singerLoadSeq;
        singerId = id;
        singerLoadError = "";
        if (Singers.BUILTIN_ID.equals(id)) {
            bank = null; singerName = "";
            lineUnuEngine = null; lineUnuSingerId = ""; useLineUnu = false;
            refreshBankLabel();
            setStatus(Strings.singerSelected(Strings.builtinSinger));
            return;
        }
        // 読み込み完了前から名前を表示する（空欄→内蔵に見える誤解防止）
        Singers.Singer known = Singers.findById(this, id);
        if (known != null) singerName = known.name;
        else if (nameHint != null) singerName = nameHint;
        refreshBankLabel();
        setStatus(Strings.loadingBank);
        new Thread(new Runnable() { public void run() {
            final Singers.Singer singerInfo =
                Singers.findById(NoteEditActivity.this, id);
            if (singerInfo != null && singerInfo.enunu) {
                // ENUNU音源: LineUnU（スマホ単体推論）で歌う。
                // 失敗しても内蔵ボイスやotoサンプルへ落とさない。
                try {
                    File zip = Singers.zipFile(NoteEditActivity.this, id);
                    if (zip == null)
                        throw new IOException("音源ファイルが見つかりません");
                    LineUnu.Engine engine = LineUnu.load(zip);
                    if (seq != singerLoadSeq) return; // 古い読み込み結果
                    lineUnuEngine = engine;
                    lineUnuSingerId = id;
                    useLineUnu = true;
                    bank = null;
                    singerName = singerInfo.name;
                    runOnUiThread(new Runnable() { public void run() {
                        if (seq != singerLoadSeq) return;
                        refreshBankLabel();
                        setStatus(L("LineUnU（ベータ機能・ENUNUスマホ単体推論）: ",
                            "LineUnU (beta feature, ENUNU on-device): ") + singerName);
                    } });
                } catch (final Throwable e) {
                    if (seq != singerLoadSeq) return;
                    lineUnuEngine = null; lineUnuSingerId = "";
                    useLineUnu = false; bank = null;
                    singerName = singerInfo.name;
                    singerLoadError = errMsg(e);
                    runOnUiThread(new Runnable() { public void run() {
                        if (seq != singerLoadSeq) return;
                        refreshBankLabel();
                        toastError(L("LineUnUでこのENUNU音源を読めませんでした: ",
                            "LineUnU could not load this ENUNU voicebank: ")
                            + singerLoadError);
                    } });
                }
                return;
            }
            lineUnuEngine = null; lineUnuSingerId = ""; useLineUnu = false;
            try {
                final Voicebank vb = Singers.loadBank(NoteEditActivity.this, id);
                if (seq != singerLoadSeq) return;
                bank = vb; singerName = vb.name;
                runOnUiThread(new Runnable() { public void run() {
                    if (seq != singerLoadSeq) return;
                    refreshBankLabel();
                    setStatus(Strings.singerSelected(vb.name));
                } });
            } catch (final Throwable e) { // OOM含め落とさない
                if (seq != singerLoadSeq) return;
                // 内蔵ボイスへは切り替えない。選択を保持して理由を通知。
                bank = null;
                if (singerInfo != null) singerName = singerInfo.name;
                else if (nameHint != null) singerName = nameHint;
                singerLoadError = errMsg(e);
                runOnUiThread(new Runnable() { public void run() {
                    if (seq != singerLoadSeq) return;
                    refreshBankLabel();
                    toastError(Strings.bankLoadFail(singerLoadError));
                } });
            }
        } }).start();
    }
    // ---------- .sdpj プロジェクト ----------
    /** 合成時間の上限（異常な拍位置・長さで巨大確保しない） */
    void checkRenderDuration(double totalBeat, double bpm)
            throws IOException {
        double sec = totalBeat * 60.0 / Math.max(1, bpm);
        if (Double.isNaN(sec) || sec > 3600)
            throw new IOException(L(
                "曲が長すぎます（上限1時間）",
                "Song too long (limit 1 hour)"));
    }

    Sdp.ProjectData toProjectData() { return toProjectData(notes); }

    Sdp.ProjectData toProjectData(List<Note> srcNotes) {
        Sdp.ProjectData p = new Sdp.ProjectData();
        p.name = projectName;
        p.bpm = bpm();
        p.beatsPerBar = beatsPerBar;
        p.singerId = singerId;
        p.singerName = bank != null ? bank.name : singerName;
        p.singerSpecified = true;
        p.engineId = currentEngine.id;
        p.engineSpecified = true;
        p.portamentoMs = portamentoMs;
        p.aliasMode = aliasMode.id;
        p.author = metaAuthor; p.comment = metaComment; p.genre = metaGenre;
        for (Note n : srcNotes) {
            Sdp.NoteData nd = new Sdp.NoteData();
            nd.beat = n.beat; nd.len = n.len; nd.midi = n.midi;
            nd.lyric = n.lyric; nd.flags = n.flags;
            nd.intensity = n.intensity; nd.modulation = n.modulation;
            nd.velocity = n.velocity; nd.portamentoMs = n.portamentoMs;
            nd.preutteranceMs = n.preutteranceMs; nd.overlapMs = n.overlapMs;
            for (PitchCurve.BendPoint b : n.bend)
                nd.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
            nd.vibrato.on = n.vibrato.on;
            nd.vibrato.depthCents = n.vibrato.depthCents;
            nd.vibrato.periodMs = n.vibrato.periodMs;
            nd.vibrato.startPct = n.vibrato.startPct;
            nd.vibrato.fadeInPct = n.vibrato.fadeInPct;
            nd.vibrato.fadeOutPct = n.vibrato.fadeOutPct;
            nd.env.attackMs = n.env.attackMs; nd.env.decayMs = n.env.decayMs;
            nd.env.sustainPct = n.env.sustainPct; nd.env.releaseMs = n.env.releaseMs;
            p.notes.add(nd);
        }
        return p;
    }
    void applyProjectData(Sdp.ProjectData p) { applyProjectData(p, false); }
    void applyProjectData(Sdp.ProjectData p, boolean keepAutosave) {
        stopPlay();
        projectName = p.name;
        beatsPerBar = p.beatsPerBar;
        if (barButton != null) barButton.setText(beatsPerBar + "/4");
        if (bpmField != null) bpmField.setText(
            p.bpm == Math.floor(p.bpm) ? String.valueOf((long) p.bpm)
                                       : String.valueOf(p.bpm));
        lastBpmText = bpmField != null ? bpmField.getText().toString() : "120";
        portamentoMs = p.portamentoMs;
        aliasMode = Voicebank.ResolveMode.fromId(p.aliasMode);
        metaAuthor = p.author != null ? p.author : "";
        metaComment = p.comment != null ? p.comment : "";
        metaGenre = p.genre != null ? p.genre : "";
        if (p.engineSpecified)
            for (Sde s : engines) if (s.id.equals(p.engineId)) {
                currentEngine = s; saveEnginePref();
            }
        notes.clear();
        for (Sdp.NoteData nd : p.notes) {
            Note n = new Note(nd.beat, nd.midi, nd.lyric);
            n.len = nd.len; n.flags = nd.flags;
            n.intensity = nd.intensity; n.modulation = nd.modulation;
            n.velocity = nd.velocity; n.portamentoMs = nd.portamentoMs;
            n.preutteranceMs = nd.preutteranceMs; n.overlapMs = nd.overlapMs;
            for (PitchCurve.BendPoint b : nd.bend)
                n.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
            n.vibrato.on = nd.vibrato.on;
            n.vibrato.depthCents = nd.vibrato.depthCents;
            n.vibrato.periodMs = nd.vibrato.periodMs;
            n.vibrato.startPct = nd.vibrato.startPct;
            n.vibrato.fadeInPct = nd.vibrato.fadeInPct;
            n.vibrato.fadeOutPct = nd.vibrato.fadeOutPct;
            n.env.attackMs = nd.env.attackMs; n.env.decayMs = nd.env.decayMs;
            n.env.sustainPct = nd.env.sustainPct; n.env.releaseMs = nd.env.releaseMs;
            notes.add(n);
        }
        selected = null;
        multiSelection.clear();
        history.clear();
        seekToStart();
        syncFields(); updateUndoButtons();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        // シンガー解決: 指定なし（MIDI/UST/USTX）は現在のシンガーを維持。
        // 指定ありで見つからない場合も内蔵ボイスへ落とさず、
        // 指定を保持してトーストで知らせる。
        Singers.Singer found = p.singerSpecified
            ? Singers.findById(this, p.singerId) : null;
        if (found == null && p.singerSpecified)
            found = Singers.findByName(this, p.singerName);
        int resolve = Notice.resolveApply(p.singerSpecified,
            found != null ? found.id : null);
        if (resolve == Notice.LOAD_FOUND) {
            if (!found.id.equals(singerId) || bank == null && !useLineUnu)
                loadSinger(found.id, null);
            else { singerName = found.name; refreshBankLabel(); }
        } else if (resolve == Notice.NOT_FOUND_KEEP) {
            singerLoadSeq++; // 進行中の読み込み結果を無効化
            bank = null;
            lineUnuEngine = null; lineUnuSingerId = ""; useLineUnu = false;
            singerId = p.singerId;
            singerName = p.singerName != null ? p.singerName : "";
            singerLoadError = Strings.singerNotFound(singerName);
            refreshBankLabel();
            toastError(singerLoadError);
        } else {
            refreshBankLabel(); // 現在のシンガーのまま
        }
        dirty = false;
        // 明示的に開いたプロジェクトが正。古い自動保存は破棄する
        // （自動保存からの復元時は keepAutosave=true で残す）
        if (!keepAutosave) AppUi.clearAutosave(this);
        updateSongInfo();
    }
    void loadSdpFile(final File f) {
        setStatus(Strings.rendering);
        new Thread(new Runnable() { public void run() {
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                byte[] bytes = bos.toByteArray();
                final Sdp.ProjectData p = Ustx.looksLikeUstx(bytes)
                    ? Ustx.parse(bytes,
                        f.getName().replaceAll("(?i)\\.ustx$", ""))
                    : Ust.looksLikeUst(bytes)
                    ? Ust.parse(bytes, f.getName().replaceAll("(?i)\\.ust$", ""))
                    : Sdp.parse(bytes);
                runOnUiThread(new Runnable() { public void run() {
                    boolean restoring = autosaveRestorePending;
                    autosaveRestorePending = false;
                    applyProjectData(p, restoring);
                    if (restoring) {
                        dirty = true;   // 復元直後は未保存扱い
                        scheduleAutosave();
                        setStatus(Strings.autosaveRestored + " / " + p.name);
                    } else {
                        setStatus(Strings.ustImported(p.notes.size())
                            + " / " + p.name);
                    }
                    if (autoPostSynSpace) {
                        autoPostSynSpace = false;
                        // 音源の読み込みを少し待ってから投稿ダイアログ
                        handler.postDelayed(new Runnable() {
                            public void run() { showSynSpacePostDialog(); }
                        }, 600);
                    }
                } });
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    toastError(Strings.projectOpenFail(e.getMessage()));
                } });
            }
        } }).start();
    }
    /** スタート画面へ戻る（未保存なら警告） */
    void backToStart() {
        if (!dirty) { finishToStart(); return; }
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.unsavedTitle)
            .setMessage(Strings.unsavedMessage)
            .setPositiveButton(Strings.discardAndBack,
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) { finishToStart(); }
                })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(d);
    }
    void finishToStart() {
        stopPlay(); stopPreview();
        finish();
        overridePendingTransition(resId("anim", "slide_in_left"),
            resId("anim", "slide_out_right"));
    }
    @Override public void onBackPressed() { backToStart(); }

    // ---------- UI ----------
    int themeSurfaceColor() {
        return darkTheme() ? 0xFF2E2E33 : 0xFFFFFDF8;
    }
    int themeStrokeColor() {
        return darkTheme() ? 0xFF5A5A66
            : themeIndex == 2 ? 0xFF9575CD : 0xFFB8A88F;
    }
    int themeTextColor() {
        return darkTheme() ? 0xFFF2F2F2 : 0xFF2B2B2B;
    }
    Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this); b.setText(text); b.setOnClickListener(l);
        b.setContentDescription(text);
        b.setTextSize(15);
        AppUi.styleFlatButton(this, b, themeSurfaceColor(),
            themeStrokeColor(), themeTextColor());
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        // 状態で幅が跳ねないよう、文字が1行に収まる範囲で固定寄りに
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return b;
    }
    LinearLayout row(View... views) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        for (View v : views) l.addView(v);
        return l;
    }
    TextView label(String t) {
        TextView v = new TextView(this); v.setText(t);
        v.setTextSize(14);
        v.setTextColor(darkTheme() ? 0xFFEEEEEE : 0xFF333333);
        return v;
    }
    /** 入力欄の見た目（背景・枠・文字色を明示して背景と同化させない） */
    void styleInput(EditText input) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(darkTheme() ? 0xFF424242 : 0xFFFFFFFF);
        bg.setCornerRadius(dp(8));
        bg.setStroke(Math.max(2, dp(2)), themeStrokeColor());
        input.setBackground(bg);
        input.setTextColor(darkTheme() ? 0xFFFFFFFF : 0xFF212121);
        input.setHintTextColor(darkTheme() ? 0xFFBDBDBD : 0xFF9E9E9E);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setMinHeight(dp(40));
        input.setPadding(dp(8), dp(4), dp(8), dp(4));
    }

    /** 独自UIの面: 角丸は最大8dp、枠線付き、押下で濃くなる（ピル型・影なし） */
    android.graphics.drawable.Drawable roundBg(int color, int radiusDp) {
        int fill = color;
        if (color == 0xFFEEEEEE) fill = themeSurfaceColor();
        if (color == 0xFFF8BBD0)
            fill = darkTheme() ? 0xFF2C4A73 : 0xFFDCE9FA;
        int stroke = fill == themeAccentColor()
            ? AppUi.shade(fill, 0.65f) : themeStrokeColor();
        return AppUi.buttonBg(this, fill, stroke);
    }
    TextView menuLabel(String name, final int index) {
        TextView v = new TextView(this);
        v.setText(name); v.setTextColor(themeMenuTextColor()); v.setTextSize(15);
        // 独自UI: リップルなし、押下で濃くなるフラット背景
        v.setBackground(AppUi.buttonBg(this, themeMenuColor(),
            themeStrokeColor()));
        v.setMinHeight(dp(48));
        v.setPadding(dp(8), dp(6), dp(8), dp(6));
        v.setOnClickListener(new View.OnClickListener() {
            public void onClick(View anchor) { showMenu(index, anchor); }
        });
        return v;
    }
    void loadGodSettings() {
        SharedPreferences p = getSharedPreferences("syndroid", MODE_PRIVATE);
        loopStartBar = p.getInt("loopStartBar", 0);
        loopEndBar = p.getInt("loopEndBar", 0);
        countIn = p.getBoolean("countIn", false);
        fx.fadeInSec = p.getFloat("fxFadeIn", 0);
        fx.fadeOutSec = p.getFloat("fxFadeOut", 0);
        fx.normalize = p.getBoolean("fxNormalize", false);
        fx.reverb = p.getFloat("fxReverb", 0);
        fx.echo = p.getFloat("fxEcho", 0);
        fx.chorus = p.getFloat("fxChorus", 0);
        fx.eqLow = p.getFloat("fxEqLow", 1);
        fx.eqHigh = p.getFloat("fxEqHigh", 1);
        fx.pan = p.getFloat("fxPan", 0);
        fx.master = p.getFloat("fxMaster", 1);
        fx.breath = p.getBoolean("fxBreath", false);
        themeIndex = p.getInt("themeIndex", 0);
        laneOpen = p.getBoolean("laneOpen", true);
        laneHeightDp = Math.max(32, Math.min(200, p.getInt("laneHeightDp", 60)));
        noteColorTheme = p.getInt("noteColorTheme", 0);
        showBarNumbers = p.getBoolean("showBarNumbers", true);
        showNoteNames = p.getBoolean("showNoteNames", true);
        lyricTextScale = p.getFloat("lyricTextScale", 1.0f);
        landscapeLock = p.getBoolean("landscapeLock", false);
        keepScreenOn = p.getBoolean("keepScreenOn", false);
        headCenter = p.getBoolean("headCenter", false);
        trackMuted = p.getBoolean("trackMuted", false);
        trackVolume = p.getFloat("trackVolume", 1.0f);
        if (Double.isNaN(trackVolume) || trackVolume < 0) trackVolume = 1.0;
        if (trackVolume > 1.5) trackVolume = 1.5;
        fx.sanitize(); // 異常な0/NaNで無音にならないようデフォルトへ
        laneMode = p.getInt("laneMode", 1);
        noteColorMode = p.getInt("noteColorMode", 0);
        barBands = p.getBoolean("barBands", true);
        guideOn = p.getBoolean("guideOn", false);
        timeSigLabel = p.getString("timeSigLabel", "4/4");
        mixer.vocalVol = p.getFloat("mixVocal", 1f);
        mixer.accompVol = p.getFloat("mixAccomp", 0.8f);
        mixer.guideVol = p.getFloat("mixGuide", 0.8f);
        mixer.metroVol = p.getFloat("mixMetro", 1f);
        mixer.accompOffsetSec = p.getFloat("mixOffset", 0f);
        mixer.accompOn = p.getBoolean("mixAccompOn", true);
        mixer.compressor = p.getFloat("mixComp", 0f);
        mixer.deesser = p.getFloat("mixDeess", 0f);
        mixer.limiterOn = p.getBoolean("mixLimiter", true);
        mixer.sanitize();
        harmonyOn = p.getBoolean("harmonyOn", false);
        harmonyInterval = p.getInt("harmonyInterval", -3);
        harmonyVol = p.getFloat("harmonyVol", 0.7f);
        oneHandMode = p.getBoolean("oneHandMode", false);
        accentIndex = p.getInt("accentIndex", -1);
        swipeTab = p.getBoolean("swipeTab", true);
        accompName = p.getString("accompName", "");
        applyDisplaySettings();
    }
    void saveGodSettings() {
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putInt("loopStartBar", loopStartBar)
            .putInt("loopEndBar", loopEndBar)
            .putBoolean("countIn", countIn)
            .putFloat("fxFadeIn", (float) fx.fadeInSec)
            .putFloat("fxFadeOut", (float) fx.fadeOutSec)
            .putBoolean("fxNormalize", fx.normalize)
            .putFloat("fxReverb", (float) fx.reverb)
            .putFloat("fxEcho", (float) fx.echo)
            .putFloat("fxChorus", (float) fx.chorus)
            .putFloat("fxEqLow", (float) fx.eqLow)
            .putFloat("fxEqHigh", (float) fx.eqHigh)
            .putFloat("fxPan", (float) fx.pan)
            .putFloat("fxMaster", (float) fx.master)
            .putBoolean("fxBreath", fx.breath)
            .putInt("themeIndex", themeIndex)
            .putInt("noteColorTheme", noteColorTheme)
            .putBoolean("showBarNumbers", showBarNumbers)
            .putBoolean("showNoteNames", showNoteNames)
            .putFloat("lyricTextScale", (float) lyricTextScale)
            .putBoolean("landscapeLock", landscapeLock)
            .putBoolean("keepScreenOn", keepScreenOn)
            .putBoolean("headCenter", headCenter)
            .putBoolean("trackMuted", trackMuted)
            .putFloat("trackVolume", (float) trackVolume)
            .putInt("laneMode", laneMode)
            .putInt("laneHeightDp", laneHeightDp)
            .putInt("noteColorMode", noteColorMode)
            .putBoolean("barBands", barBands)
            .putBoolean("guideOn", guideOn)
            .putString("timeSigLabel", timeSigLabel)
            .putFloat("mixVocal", (float) mixer.vocalVol)
            .putFloat("mixAccomp", (float) mixer.accompVol)
            .putFloat("mixGuide", (float) mixer.guideVol)
            .putFloat("mixMetro", (float) mixer.metroVol)
            .putFloat("mixOffset", (float) mixer.accompOffsetSec)
            .putBoolean("mixAccompOn", mixer.accompOn)
            .putFloat("mixComp", (float) mixer.compressor)
            .putFloat("mixDeess", (float) mixer.deesser)
            .putBoolean("mixLimiter", mixer.limiterOn)
            .putBoolean("harmonyOn", harmonyOn)
            .putInt("harmonyInterval", harmonyInterval)
            .putFloat("harmonyVol", (float) harmonyVol)
            .putBoolean("oneHandMode", oneHandMode)
            .putInt("accentIndex", accentIndex)
            .putBoolean("swipeTab", swipeTab)
            .putString("accompName", accompName)
            .apply();
    }
    void applyDisplaySettings() {
        setRequestedOrientation(landscapeLock
            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (keepScreenOn)
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    boolean darkTheme() {
        if (themeIndex == 1) return true;
        if (themeIndex == 3) {
            int mode = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        }
        return false;
    }
    int themeMenuColor() {
        // OpenUtau風: 明るいグレー基調＋ピンク差し色 / 従来: 紫
        return darkTheme() ? 0xFF1C1C21
            : themeIndex == 2 ? 0xFF6200EE
            : themeIndex == 4 ? 0xFFFAF3E8 : 0xFFF7F1E3;
    }
    int themeMenuTextColor() {
        return darkTheme() || themeIndex == 2 ? 0xFFFFFFFF : 0xFF333333;
    }
    int themeBarColor() {
        return darkTheme() ? 0xFF24242A
            : themeIndex == 2 ? 0xFFF3E5F5
            : themeIndex == 4 ? 0xFFF3E9D8 : 0xFFFBF7EE;
    }
    int themeAccentColor() {
        if (accentIndex >= 0 && accentIndex < Beta2.ACCENT_COLORS.length)
            return Beta2.ACCENT_COLORS[accentIndex];
        return themeIndex == 2 ? 0xFF7B1FA2
            : themeIndex == 4 ? 0xFF1E6FD9 : 0xFF3A7BD5;
    }
    boolean fxActive() {
        return fx.anyStereo() || fx.fadeInSec > 0 || fx.fadeOutSec > 0
            || fx.normalize || fx.eqLow != 1 || fx.eqHigh != 1
            || fx.master != 1;
    }
    void rebuildUiPreserving() {
        String bpmText = bpmField != null ? bpmField.getText().toString() : lastBpmText;
        double bo = roll != null ? roll.beatOffset : 0;
        double tm = roll != null ? roll.topMidi : 72;
        double zx = roll != null ? roll.zoomX : 1;
        double zy = roll != null ? roll.zoomY : 1;
        buildUi();
        bpmField.setText(bpmText); lastBpmText = bpmText;
        barButton.setText(beatsPerBar + "/4");
        updateLoopButton(); updateMetronomeButton();
        if (speedButton != null) speedButton.setText(Playback.speedLabel(playSpeed));
        playButton.setText(playing ? Strings.stop : Strings.play);
        refreshBankLabel();
        roll.beatOffset = bo; roll.topMidi = tm;
        roll.zoomX = zx; roll.zoomY = zy;
        syncFields(); updateTimeLabel(); updateUndoButtons(); updateSongInfo();
        roll.invalidate(); bendLane.invalidate();
    }
    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(themeBarColor());

        // ===== 1段目: メニュー＋トランスポート統合バー（コンパクト） =====
        bpmField = new EditText(this); bpmField.setText("120");
        styleInput(bpmField);
        bpmField.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        bpmField.setWidth(dp(56)); bpmField.setTextSize(14);
        bpmField.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) {
                    String t = bpmField.getText().toString();
                    if (!t.equals(lastBpmText)) {
                        history.push(snapshot(lastBpmText));
                        dirty = true;
                        scheduleAutosave(); updateSongInfo();
                        lastBpmText = t;
                        updateUndoButtons();
                    }
                }
            }
        });
        barButton = btn("4/4", new View.OnClickListener() {
            public void onClick(View v) { toggleTimeSignature(); }
        });
        playButton = btn(Strings.play, new View.OnClickListener() {
            public void onClick(View v) { if (playing) stopPlay(); else startPlay(); }
        });
        playButton.setTextColor(0xFFFFFFFF); playButton.setTextSize(17);
        playButton.setTypeface(Typeface.DEFAULT_BOLD);
        playButton.setBackground(roundBg(themeAccentColor(), 8));
        playButton.setMinWidth(dp(104));
        playButton.setPadding(dp(20), dp(6), dp(20), dp(6));
        Button startButton = btn(L("|◀ 最初へ", "|◀ Start"),
            new View.OnClickListener() {
                public void onClick(View v) { seekToStart(); }
            });
        startButton.setContentDescription(L("最初に行く", "Go to start"));
        Button endButton = btn(L("最後へ ▶|", "End ▶|"),
            new View.OnClickListener() {
                public void onClick(View v) { seekToEnd(); }
            });
        endButton.setContentDescription(L("最後に行く", "Go to end"));
        loopButton = btn(Strings.loop, new View.OnClickListener() {
            public void onClick(View v) { loop = !loop; updateLoopButton(); }
        });
        updateLoopButton();
        metronomeButton = btn("♩ " + Strings.metronome, new View.OnClickListener() {
            public void onClick(View v) { setMetronome(!metronomeOn); }
        });
        metronomeButton.setContentDescription(Strings.metronome);
        updateMetronomeButton();
        speedButton = btn(Playback.speedLabel(playSpeed),
            new View.OnClickListener() {
                public void onClick(View v) {
                    double next = Playback.SPEEDS[0];
                    for (int i = 0; i < Playback.SPEEDS.length; i++)
                        if (Playback.SPEEDS[i] == playSpeed)
                            next = Playback.SPEEDS[
                                (i + 1) % Playback.SPEEDS.length];
                    setPlaySpeed(next);
                }
            });
        speedButton.setContentDescription(Strings.playSpeed);
        timeLabel = label("00:00.000");
        timeLabel.setTypeface(Typeface.MONOSPACE); timeLabel.setTextSize(14);
        undoButton = btn(Strings.undo, new View.OnClickListener() {
            public void onClick(View v) { doUndo(); }
        });
        undoButton.setContentDescription(Strings.undo);
        redoButton = btn(Strings.redo, new View.OnClickListener() {
            public void onClick(View v) { doRedo(); }
        });
        redoButton.setContentDescription(Strings.redo);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(themeMenuColor());
        topBar.setPadding(dp(4), dp(2), dp(4), dp(2));
        // メニューは「≡メニュー」1つに統合（カテゴリを選ぶと従来メニューが開く）
        final Button menuButton = btn("≡ " + L("メニュー", "Menu"),
            new View.OnClickListener() {
                public void onClick(View anchor) {
                    String[] menus = {Strings.file, Strings.edit,
                        Strings.project, Strings.tools, Strings.help,
                        Strings.settings};
                    PopupMenu popup = new PopupMenu(
                        NoteEditActivity.this, anchor);
                    for (int i = 0; i < menus.length; i++)
                        popup.getMenu().add(0, i, i, menus[i]);
                    popup.setOnMenuItemClickListener(
                        new PopupMenu.OnMenuItemClickListener() {
                            public boolean onMenuItemClick(
                                    android.view.MenuItem item) {
                                showMenu(item.getItemId(), anchor);
                                return true;
                            }
                        });
                    popup.show();
                }
            });
        topBar.addView(menuButton);
        singerSmallLabel = label("♪ " + Strings.builtinSinger);
        singerSmallLabel.setTextSize(12);
        singerSmallLabel.setSingleLine(true);
        singerSmallLabel.setPadding(dp(6), 0, dp(2), 0);
        topBar.addView(singerSmallLabel);
        topBar.addView(label(" BPM"));
        topBar.addView(bpmField);
        topBar.addView(startButton);
        topBar.addView(playButton);
        topBar.addView(endButton);
        topBar.addView(loopButton);
        topBar.addView(undoButton);
        topBar.addView(redoButton);
        topBar.addView(timeLabel);
        HorizontalScrollView topScroll = new HorizontalScrollView(this);
        topScroll.setBackgroundColor(themeMenuColor());
        topScroll.setHorizontalScrollBarEnabled(false);
        topScroll.addView(topBar);
        topScroll.setMinimumHeight(dp(56));
        root.addView(topScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 2段目: トラック＋パート帯を1段に統合（薄く） =====
        LinearLayout trackRow = new LinearLayout(this);
        trackRow.setOrientation(LinearLayout.HORIZONTAL);
        trackRow.setGravity(Gravity.CENTER_VERTICAL);
        trackRow.setBackgroundColor(themeBarColor());
        trackRow.setPadding(dp(6), dp(1), dp(6), dp(1));
        TextView singerIcon = label("♪");
        singerIcon.setTextSize(16);
        singerIcon.setTextColor(0xFFFFFFFF);
        singerIcon.setGravity(Gravity.CENTER);
        singerIcon.setBackground(roundBg(themeAccentColor(), 14));
        singerIcon.setWidth(dp(28)); singerIcon.setHeight(dp(28));
        trackRow.addView(singerIcon);
        trackNameLabel = label(Strings.builtinSinger);
        trackNameLabel.setTextSize(13);
        trackNameLabel.setTypeface(Typeface.DEFAULT_BOLD);
        trackNameLabel.setPadding(dp(6), 0, dp(6), 0);
        trackNameLabel.setSingleLine(true);
        trackRow.addView(trackNameLabel);
        final Button muteBtn = btn("M", new View.OnClickListener() {
            public void onClick(View v) {
                trackMuted = !trackMuted;
                saveGodSettings();
                v.setBackground(roundBg(trackMuted ? 0xFFD64545 : 0xFFEEEEEE, 12));
                setStatus(L("ミュート", "Mute") + ": " + (trackMuted ? "ON" : "OFF"));
            }
        });
        muteBtn.setBackground(roundBg(trackMuted ? 0xFFD64545 : 0xFFEEEEEE, 12));
        trackRow.addView(muteBtn);
        final Button soloBtn = btn("S", new View.OnClickListener() {
            public void onClick(View v) {
                trackSolo = !trackSolo;
                if (trackSolo) trackMuted = false;
                saveGodSettings();
                v.setBackground(roundBg(trackSolo ? 0xFFFFC107 : 0xFFEEEEEE, 12));
                setStatus(L("ソロ", "Solo") + ": " + (trackSolo ? "ON" : "OFF"));
            }
        });
        trackRow.addView(soloBtn);
        SeekBar volBar = new SeekBar(this);
        volBar.setMax(150);
        volBar.setProgress((int) Math.round(trackVolume * 100));
        volBar.setContentDescription(L("音量", "Volume"));
        volBar.setLayoutParams(new LinearLayout.LayoutParams(dp(72),
            ViewGroup.LayoutParams.WRAP_CONTENT));
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                trackVolume = progress / 100.0;
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) { saveGodSettings(); }
        });
        trackRow.addView(volBar);
        View spacer = new View(this);
        trackRow.addView(spacer, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        trackRowView = trackRow; // 「その他」タブへ移設（編集画面をすっきり）

        // ===== タブページ: ノート編集（ロール＋レーン＋編集行） =====
        editPage = new LinearLayout(this);
        editPage.setOrientation(LinearLayout.VERTICAL);
        root.addView(editPage, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ===== 中央: ピアノロール（主役）＋右浮遊ツール列 =====
        roll = new RollView(this);
        FrameLayout middle = new FrameLayout(this);
        middle.addView(roll, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout toolColumn = new LinearLayout(this);
        toolColumn.setOrientation(LinearLayout.VERTICAL);
        toolColumn.setBackground(roundBg(darkTheme() ? 0xCC303030 : 0xCCFFFFFF, 16));
        toolColumn.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] toolNames = {Strings.toolNote, Strings.toolSelect,
            Strings.toolPitchPen, Strings.toolEraser};
        for (int i = 0; i < 4; i++) {
            final int tool = i;
            toolButtons[i] = btn(toolNames[i], new View.OnClickListener() {
                public void onClick(View v) { setTool(tool); }
            });
            toolButtons[i].setTextSize(13);
            toolButtons[i].setPadding(dp(6), dp(4), dp(6), dp(4));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                dp(76), dp(48));
            tp.setMargins(0, dp(2), 0, dp(2));
            toolColumn.addView(toolButtons[i], tp);
        }
        FrameLayout.LayoutParams toolLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END | Gravity.CENTER_VERTICAL);
        toolLp.setMargins(0, 0, dp(6), 0);
        middle.addView(toolColumn, toolLp);
        // 空プロジェクト時の簡単ガイド（ノートを置くと消える）
        guideLabel = new TextView(this);
        guideLabel.setText(L(
            "① ピアノロールをタップしてノートを置く\n② 上の「▶ 再生」で歌を聞く\n歌詞はノートをダブルタップで変更",
            "1. Tap the piano roll to place notes\n2. Press Play above to listen\nDouble-tap a note to change its lyric"));
        guideLabel.setTextSize(15);
        guideLabel.setGravity(Gravity.CENTER);
        guideLabel.setTextColor(darkTheme() ? 0xFFEEEEEE : 0xFF555555);
        guideLabel.setBackground(roundBg(darkTheme() ? 0xCC303030 : 0xCCFFFFFF, 16));
        guideLabel.setPadding(dp(18), dp(14), dp(18), dp(14));
        FrameLayout.LayoutParams guideLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        middle.addView(guideLabel, guideLp);
        editPage.addView(middle, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        updateToolButtons();

        // ===== 表現レーン（高さを抑え、折りたたみ可能） =====
        bendRangeButton = btn("±200cent", new View.OnClickListener() {
            public void onClick(View v) {
                bendLane.rangeCents = bendLane.rangeCents == 200 ? 600
                    : bendLane.rangeCents == 600 ? 1200 : 200;
                bendRangeButton.setText("±" + bendLane.rangeCents + "cent");
                bendLane.invalidate();
            }
        });
        String[] laneNames = {"DYN", "PITD", "VEL"};
        LinearLayout laneRow = new LinearLayout(this);
        laneRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int mode = i;
            laneButtons[i] = btn(laneNames[i], new View.OnClickListener() {
                public void onClick(View v) { setLaneMode(mode); }
            });
            laneRow.addView(laneButtons[i]);
        }
        updateLaneButtons();
        final Button laneToggle = btn("", null);
        laneToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                laneOpen = !laneOpen;
                getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                    .putBoolean("laneOpen", laneOpen).apply();
                applyLaneVisibility(laneToggle);
            }
        });
        LinearLayout bendHeader = row(laneRow, bendRangeButton,
            btn(Strings.bendReset, new View.OnClickListener() {
                public void onClick(View v) { resetBend(); }
            }),
            btn(Strings.properties, new View.OnClickListener() {
                public void onClick(View v) { showNoteProperties(); }
            }),
            laneToggle);
        bendHeader.setBackgroundColor(themeBarColor());
        HorizontalScrollView bendScroll = new HorizontalScrollView(this);
        bendScroll.setHorizontalScrollBarEnabled(false);
        bendScroll.addView(bendHeader);
        bendScroll.setMinimumHeight(dp(52));
        editPage.addView(bendScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        laneHandleView = makeResizeHandle(false);
        editPage.addView(laneHandleView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(16)));
        bendLane = new BendLaneView(this);
        editPage.addView(bendLane, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(laneHeightDp)));
        applyLaneVisibility(laneToggle);

        // ===== 編集行（ノート選択時のみ表示） =====
        lyricField = new EditText(this); lyricField.setHint(Strings.lyricHint);
        styleInput(lyricField);
        lyricField.setLayoutParams(new LinearLayout.LayoutParams(dp(130),
            ViewGroup.LayoutParams.WRAP_CONTENT));
        flagsField = new EditText(this); flagsField.setHint(Strings.flagsHint);
        styleInput(flagsField);
        flagsField.setLayoutParams(new LinearLayout.LayoutParams(dp(130),
            ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView lyricLabel = label(Strings.lyric);
        lyricLabel.setPadding(dp(8), 0, dp(4), 0);
        TextView flagsLabel = label(Strings.flags.trim());
        flagsLabel.setPadding(dp(8), 0, dp(4), 0);
        LinearLayout editRow = row(
            btn("◀", new View.OnClickListener() { public void onClick(View v) { manualScrollAt = System.currentTimeMillis(); roll.beatOffset = Math.max(0, roll.beatOffset - 4); roll.invalidate(); bendLane.invalidate(); } }),
            btn("▶", new View.OnClickListener() { public void onClick(View v) { manualScrollAt = System.currentTimeMillis(); roll.beatOffset += 4; roll.invalidate(); bendLane.invalidate(); } }),
            btn(Strings.rangeUp, new View.OnClickListener() { public void onClick(View v) { roll.topMidi = Math.min(96, roll.topMidi + 12); roll.invalidate(); } }),
            btn(Strings.rangeDown, new View.OnClickListener() { public void onClick(View v) { roll.topMidi = Math.max(60, roll.topMidi - 12); roll.invalidate(); } }),
            lyricLabel, lyricField, flagsLabel, flagsField,
            btn(Strings.apply, new View.OnClickListener() { public void onClick(View v) { applyFields(); } }),
            btn(Strings.lenMinus, new View.OnClickListener() { public void onClick(View v) {
                if (selected != null) { pushHistory(); selected.len = Math.max(0.25, selected.len - 0.25); roll.invalidate(); bendLane.invalidate(); } } }),
            btn(Strings.lenPlus, new View.OnClickListener() { public void onClick(View v) {
                if (selected != null) {
                    double nl = clampLenFor(selected, selected.len + 0.25);
                    if (nl != selected.len) { pushHistory(); selected.len = nl; }
                    else setStatus(Strings.lenClamped);
                    roll.invalidate(); bendLane.invalidate(); } } }),
            btn(L("長さ…", "Length…"), new View.OnClickListener() { public void onClick(View v) { showLengthPresetDialog(); } }),
            btn(L("プロパティ", "Properties"), new View.OnClickListener() { public void onClick(View v) { showNoteProperties(); } }),
            btn(Strings.deleteNote, new View.OnClickListener() { public void onClick(View v) { deleteSelected(); } })
        );
        editScroll = new HorizontalScrollView(this);
        editScroll.setHorizontalScrollBarEnabled(false);
        editScroll.addView(editRow);
        editScroll.setVisibility(selected != null ? View.VISIBLE : View.GONE);
        editPage.addView(editScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        // ===== ステータス1行 =====
        bankLabel = label(Strings.bankBuiltin); bankLabel.setTextSize(11);
        bankLabel.setSingleLine(true);
        songInfoLabel = label(""); songInfoLabel.setTextSize(11);
        songInfoLabel.setSingleLine(true);
        songInfoLabel.setTextColor(themeAccentColor());
        status = label(""); status.setTextSize(11);
        status.setSingleLine(true);
        LinearLayout info = row(bankLabel, label("  "), songInfoLabel,
            label("  "), status);
        info.setPadding(dp(8), dp(1), dp(8), dp(2));
        HorizontalScrollView infoScroll = new HorizontalScrollView(this);
        infoScroll.setHorizontalScrollBarEnabled(false);
        infoScroll.addView(info);
        root.addView(infoScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));

        // ===== タブページ: その他（ノートプロパティはダイアログ） =====
        propertyPanel = buildPropertyPanel();
        morePage = buildMorePage();
        morePage.setVisibility(View.GONE);
        root.addView(morePage, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ===== 片手操作バー（下部に主要操作） =====
        if (oneHandMode) {
            oneHandBar = new LinearLayout(this);
            oneHandBar.setOrientation(LinearLayout.HORIZONTAL);
            oneHandBar.setBackgroundColor(themeMenuColor());
            oneHandBar.setPadding(dp(4), dp(3), dp(4), dp(3));
            Button ohPlay = btn(Strings.play, new View.OnClickListener() {
                public void onClick(View v) {
                    if (playing) stopPlay(); else startPlay();
                }
            });
            ohPlay.setBackground(roundBg(themeAccentColor(), 8));
            ohPlay.setTextColor(0xFFFFFFFF);
            ohPlay.setTypeface(Typeface.DEFAULT_BOLD);
            oneHandBar.addView(ohPlay, new LinearLayout.LayoutParams(
                0, dp(56), 1.4f));
            oneHandBar.addView(btn(L("最初へ", "Start"),
                new View.OnClickListener() {
                    public void onClick(View v) { seekToStart(); }
                }), new LinearLayout.LayoutParams(0, dp(56), 1f));
            oneHandBar.addView(btn(L("最後へ", "End"),
                new View.OnClickListener() {
                    public void onClick(View v) { seekToEnd(); }
                }), new LinearLayout.LayoutParams(0, dp(56), 1f));
            oneHandBar.addView(btn(L("戻す", "Undo"),
                new View.OnClickListener() {
                    public void onClick(View v) { doUndo(); }
                }), new LinearLayout.LayoutParams(0, dp(56), 1f));
            oneHandBar.addView(btn(L("ツール切替", "Tool"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        setTool((currentTool + 1) % 4);
                    }
                }), new LinearLayout.LayoutParams(0, dp(56), 1f));
            root.addView(oneHandBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        // ===== 下部タブバー =====
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(themeMenuColor());
        tabBar.setPadding(dp(4), dp(3), dp(4), dp(3));
        String[] tabNames = {L("ノート編集", "Note Edit"),
            L("その他", "More")};
        for (int i = 0; i < 2; i++) {
            final int tab = i;
            tabButtons[i] = btn(tabNames[i], new View.OnClickListener() {
                public void onClick(View v) { selectTab(tab); }
            });
            tabButtons[i].setTextSize(14);
            tabButtons[i].setTypeface(Typeface.DEFAULT_BOLD);
            tabButtons[i].setMinHeight(dp(52));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tp.setMargins(dp(2), 0, dp(2), 0);
            tabBar.addView(tabButtons[i], tp);
        }
        root.addView(tabBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        // スワイプでタブ切替（タブバー上の左右フリック）
        tabBar.setOnTouchListener(new View.OnTouchListener() {
            float downX = 0;
            public boolean onTouch(View v, MotionEvent ev) {
                if (!swipeTab) return false;
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX();
                } else if (ev.getActionMasked()
                        == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - downX;
                    if (dx < -dp(60) && currentTab == 0) selectTab(1);
                    else if (dx > dp(60) && currentTab == 1) selectTab(0);
                }
                return false;
            }
        });
        BetaUi.applyTextScale(root, BetaUi.textScale(this));
        setContentView(root);
        selectTab(0);
        syncFields();
        updateUndoButtons();
        updateSongInfo();
    }
    /** レーン境界のドラッグハンドル（中央≡ピル、ダブルタップで標準高さ） */
    View makeResizeHandle(final boolean parts) {
        TextView handle = new TextView(this);
        handle.setText("≡");
        handle.setTextSize(13);
        handle.setGravity(Gravity.CENTER);
        handle.setTextColor(darkTheme() ? 0xFFBDBDBD : 0xFF757575);
        handle.setBackgroundColor(themeBarColor());
        handle.setContentDescription(L("レーンの高さを変更", "Resize lane"));
        final float[] startY = new float[1];
        final int[] startH = new int[1];
        final long[] lastTap = new long[1];
        handle.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        long now = System.currentTimeMillis();
                        if (now - lastTap[0] < 350) {
                            laneHeightDp = 60;
                            applyPaneHeights(); saveGodSettings();
                            lastTap[0] = 0;
                            return true;
                        }
                        lastTap[0] = now;
                        startY[0] = ev.getRawY();
                        startH[0] = laneHeightDp;
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        float density = getResources().getDisplayMetrics().density;
                        int delta = Math.round((ev.getRawY() - startY[0]) / density);
                        laneHeightDp =
                            Math.max(32, Math.min(200, startH[0] + delta));
                        applyPaneHeights();
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveGodSettings();
                        return true;
                }
                return false;
            }
        });
        return handle;
    }
    void applyPaneHeights() {
        if (bendLane != null) {
            ViewGroup.LayoutParams lp = bendLane.getLayoutParams();
            lp.height = dp(laneHeightDp);
            bendLane.setLayoutParams(lp);
            bendLane.invalidate();
        }
        if (roll != null) roll.invalidate();
        if (roll != null) roll.invalidate();
    }
    void applyLaneVisibility(Button toggle) {
        if (bendLane != null)
            bendLane.setVisibility(laneOpen ? View.VISIBLE : View.GONE);
        if (laneHandleView != null)
            laneHandleView.setVisibility(laneOpen ? View.VISIBLE : View.GONE);
        if (toggle != null)
            toggle.setText(L("レーン", "Lane") + (laneOpen ? " ▼" : " ▲"));
    }
    void setMetronome(boolean on) {
        metronomeOn = on;
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putBoolean("metronome", on).apply();
        updateMetronomeButton();
        setStatus(Strings.metronome + ": " + (on ? "ON" : "OFF"));
    }
    void updateMetronomeButton() {
        if (metronomeButton == null) return;
        metronomeButton.setBackground(roundBg(
            metronomeOn ? 0xFFF8BBD0 : 0xFFEEEEEE, 18));
        metronomeButton.setTextColor(metronomeOn ? themeAccentColor() : themeTextColor());
    }
    void setPlaySpeed(double speed) {
        playSpeed = Playback.normalizeSpeed(speed);
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putFloat("playSpeed", (float) playSpeed).apply();
        if (speedButton != null)
            speedButton.setText(Playback.speedLabel(playSpeed));
        setStatus(Strings.playSpeed + ": " + Playback.speedLabel(playSpeed));
    }
    void updateLoopButton() {
        if (loopButton == null) return;
        loopButton.setBackground(roundBg(loop ? 0xFFF8BBD0 : 0xFFEEEEEE, 18));
        loopButton.setTextColor(loop ? themeAccentColor() : themeTextColor());
    }
    void setTool(int tool) {
        currentTool = tool;
        updateToolButtons();
        if (roll != null) roll.invalidate();
    }
    void updateToolButtons() {
        for (int i = 0; i < toolButtons.length; i++) {
            if (toolButtons[i] == null) continue;
            boolean active = i == currentTool;
            toolButtons[i].setBackground(roundBg(active ? themeAccentColor() : 0xFFEEEEEE, 14));
            toolButtons[i].setTextColor(active ? 0xFFFFFFFF : themeTextColor());
        }
    }
    List<double[]> noteSpansMidi() {
        List<double[]> list = new ArrayList<double[]>();
        for (Note n : notes) list.add(new double[]{n.beat, n.len, n.midi});
        return list;
    }
    void copySelection() {
        clipboard.clear();
        List<Note> src = new ArrayList<Note>();
        if (!multiSelection.isEmpty()) src.addAll(multiSelection);
        else if (selected != null) src.add(selected);
        Collections.sort(src, new Comparator<Note>() {
            public int compare(Note a, Note b) { return Double.compare(a.beat, b.beat); }
        });
        for (Note n : src) clipboard.add(n.copy());
        if (clipboard.isEmpty()) { setStatus(Strings.selectNote); return; }
        String msg = Strings.copiedCount(clipboard.size());
        setStatus(msg); AppToast.show(this, msg);
    }
    void pasteClipboard() {
        if (clipboard.isEmpty()) { setStatus(Strings.selectNote); return; }
        List<double[]> clipSpans = new ArrayList<double[]>();
        double minBeat = Double.POSITIVE_INFINITY;
        for (Note n : clipboard) {
            clipSpans.add(new double[]{n.beat, n.len, n.midi});
            minBeat = Math.min(minBeat, n.beat);
        }
        double base = Math.round(playheadBeat * 4) / 4.0;
        if (!ToolMath.pasteValid(noteSpansMidi(), clipSpans, base)) {
            setStatus(Strings.pasteOverlap());
            AppToast.showLong(this, Strings.pasteOverlap());
            return;
        }
        pushHistory();
        multiSelection.clear();
        Note last = null;
        for (Note c : clipboard) {
            Note n = c.copy();
            n.beat = c.beat - minBeat + base;
            notes.add(n);
            multiSelection.add(n);
            last = n;
        }
        selected = last;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        String msg = Strings.pastedCount(clipboard.size());
        setStatus(msg); AppToast.show(this, msg);
    }
    void deleteMultiSelection() {
        if (multiSelection.isEmpty()) { deleteSelected(); return; }
        pushHistory();
        notes.removeAll(multiSelection);
        multiSelection.clear();
        selected = null;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
    }
    void toggleTimeSignature() { showTimeSignatureDialog(); }
    void toggleTimeSignatureOld() {
        pushHistory();
        beatsPerBar = beatsPerBar == 4 ? 3 : 4;
        if (barButton != null) barButton.setText(beatsPerBar + "/4");
        if (roll != null) roll.invalidate();
        updateSongInfo();
        setStatus(Strings.timeSig(beatsPerBar));
    }
    // ---------- ノート重なり判定（単旋律） ----------
    List<double[]> spans() {
        List<double[]> list = new ArrayList<double[]>();
        for (Note n : notes) list.add(new double[]{n.beat, n.len});
        return list;
    }
    boolean overlapsOthers(Note self, double beat, double len) {
        return NoteLayout.overlaps(beat, len, spans(), notes.indexOf(self));
    }
    double clampLenFor(Note n, double desired) {
        return NoteLayout.clampLength(n.beat, desired, spans(), notes.indexOf(n), 0.25);
    }
    void deleteSelected() {
        if (!multiSelection.isEmpty()) { deleteMultiSelection(); return; }
        if (selected != null) {
            pushHistory();
            notes.remove(selected); selected = null;
            syncFields(); roll.invalidate(); bendLane.invalidate();
        }
    }
    void confirmClear(final String title) {
        new AlertDialog.Builder(this).setTitle(title)
            .setMessage(Strings.clearMessage)
            .setPositiveButton(Strings.delete, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    pushHistory();
                    stopPlay(); notes.clear(); selected = null;
                    syncFields(); seekToStart(); roll.invalidate(); bendLane.invalidate();
                    setStatus(Strings.statusEmptyShort);
                }
            })
            .setNegativeButton(Strings.cancel, null).show();
    }
    void showBpmDialog() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(bpmField.getText().toString());
        new AlertDialog.Builder(this).setTitle("BPM")
            .setView(input)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String s = input.getText().toString().trim();
                    if (!s.isEmpty() && !s.equals(lastBpmText)) {
                        history.push(snapshot(lastBpmText));
                        dirty = true;
                        scheduleAutosave(); updateSongInfo();
                        bpmField.setText(s);
                        lastBpmText = s;
                        updateUndoButtons();
                    }
                }
            })
            .setNegativeButton(Strings.cancel, null).show();
    }
    void showMenu(int menuIndex, View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu m = popup.getMenu();
        if (menuIndex == 0) {
            m.add(0, 90, 0, Strings.newProjectBtn);
            m.add(0, 91, 1, Strings.backToStart);
            m.add(0, 5, 2, Strings.saveProject);
            m.add(0, 6, 3, Strings.openProject);
            m.add(0, 1, 4, Strings.loadBank);
            m.add(0, 2, 5, Strings.loadSde);
            m.add(0, 3, 6, Strings.exportWav);
            m.add(0, 4, 7, Strings.exportSde);
            m.add(0, 85, 8, Strings.importUst);
            m.add(0, 84, 9, Strings.exportUst);
            m.add(0, 93, 10, Strings.importMidi);
            m.add(0, 94, 11, Strings.exportMidi);
            m.add(0, 92, 12, Strings.duplicateSave);
            m.add(0, 95, 13, L("テンプレートとして保存…", "Save as Template…"));
            m.add(0, 96, 14, L("テンプレート読み込み…", "Load Template…"));
        } else if (menuIndex == 1) {
            MenuItem undoItem = m.add(0, 15, 0, Strings.undo);
            undoItem.setEnabled(history.canUndo());
            MenuItem redoItem = m.add(0, 16, 1, Strings.redo);
            redoItem.setEnabled(history.canRedo());
            m.add(0, 13, 2, Strings.noteProps);
            m.add(0, 12, 3, Strings.applyLyricFlags);
            m.add(0, 14, 4, Strings.resetBendSel);
            m.add(0, 17, 5, Strings.bulkLyrics);
            m.add(0, 87, 6, Strings.transpose);
            m.add(0, 80, 7, Strings.copySel);
            m.add(0, 81, 8, Strings.pasteSel);
            m.add(0, 82, 9, Strings.deleteSelNotes);
            m.add(0, 10, 10, Strings.deleteSel);
            m.add(0, 11, 11, Strings.deleteAll);
            SubMenu god = m.addSubMenu(0, 0, 12, L("その他機能", "More Tools"));
            god.add(0, 2000, 0, L("全選択", "Select All"));
            god.add(0, 2001, 1, L("選択反転", "Invert Selection"));
            god.add(0, 2002, 2, L("ノート分割", "Split Notes"));
            god.add(0, 2003, 3, L("ノート結合", "Join Notes"));
            god.add(0, 2004, 4, L("クオンタイズ", "Quantize"));
            god.add(0, 2005, 5, L("ヒューマナイズ", "Humanize"));
            god.add(0, 2006, 6, L("レガート", "Legato"));
            god.add(0, 2007, 7, L("スタッカート化", "Staccato"));
            god.add(0, 2008, 8, L("時間反転", "Reverse Time"));
            god.add(0, 2009, 9, L("音程ミラー", "Pitch Mirror"));
            god.add(0, 2010, 10, L("1オクターブ上", "Octave Up"));
            god.add(0, 2011, 11, L("1オクターブ下", "Octave Down"));
            SubMenu scaleSub = god.addSubMenu(L("スケールスナップ", "Scale Snap"));
            String[] scaleNames = {"C Major", "C Minor",
                "C Major Pentatonic", "C Minor Pentatonic"};
            for (int i = 0; i < scaleNames.length; i++)
                scaleSub.add(0, 2050 + i, i, scaleNames[i]);
            god.add(0, 2012, 12, L("小節コピー…", "Copy Bar…"));
            god.add(0, 2013, 13, L("小節削除…", "Delete Bar…"));
            god.add(0, 2014, 14, L("空小節挿入…", "Insert Empty Bar…"));
            god.add(0, 2015, 15, L("歌詞検索置換…", "Find & Replace Lyrics…"));
            god.add(0, 2016, 16, L("歌詞一括クリア", "Clear Lyrics"));
            god.add(0, 2017, 17, L("母音変換", "Vowel Only"));
            god.add(0, 2018, 18, L("休符挿入（再生ヘッドに1拍）", "Insert Rest (1 beat at playhead)"));
            god.add(0, 2019, 19, L("全体gフラグ設定…", "Set Global g Flag…"));
        } else if (menuIndex == 2) {
            m.add(0, 20, 0, Strings.newProjectBtn);
            m.add(0, 22, 1, Strings.projectSettings);
            m.add(0, 21, 2, Strings.bpmSetting);
            m.add(0, 97, 3, L("プロジェクト統計", "Project Statistics"));
            m.add(0, 98, 4, L("バックアップから復元…", "Restore from Backup…"));
            m.add(0, 95, 5, L("テンプレートとして保存…", "Save as Template…"));
            m.add(0, 96, 6, L("テンプレート読み込み…", "Load Template…"));
            m.add(0, 23, 7, Strings.backToStart);
        } else if (menuIndex == 3) {
            SubMenu sub = m.addSubMenu(Strings.engineSelect);
            for (int i = 0; i < engines.size(); i++) {
                Sde s = engines.get(i);
                sub.add(0, 1000 + i, i, s.name
                    + (Sde.BUILTIN_ID.equals(s.id) ? Strings.defaultMark : "")
                    + (s == currentEngine ? " ✓" : ""));
            }
            SubMenu aliasSub = m.addSubMenu(Strings.aliasMode);
            Voicebank.ResolveMode[] modes = Voicebank.ResolveMode.values();
            for (int i = 0; i < modes.length; i++)
                aliasSub.add(0, 1100 + i, i, aliasModeLabel(modes[i])
                    + (modes[i] == aliasMode ? " ✓" : ""));
            SubMenu snapSub = m.addSubMenu(Strings.snapSetting);
            double[] snapValues = {1, 0.5, 0.25, 0};
            String[] snapLabels = {"1/4", "1/8", "1/16", Strings.snapNone};
            for (int i = 0; i < snapValues.length; i++)
                snapSub.add(0, 1200 + i, i, snapLabels[i]
                    + (snapGrid == snapValues[i] ? " ✓" : ""));
            SubMenu lyricConvTool = m.addSubMenu(Strings.lyricConvert);
            lyricConvTool.add(0, 62, 0, "Normal" + (!lyricRomaji ? " ✓" : ""));
            lyricConvTool.add(0, 63, 1, "a→あ" + (lyricRomaji ? " ✓" : ""));
            SubMenu fxMenu = m.addSubMenu(L("再生・エフェクト", "Playback & FX"));
            fxMenu.add(0, 2100, 0, L("ループ範囲指定…", "Loop Range…")
                + (loopEndBar > loopStartBar && loopStartBar > 0
                    ? " (" + loopStartBar + "-" + loopEndBar + ")" : ""));
            MenuItem ci = fxMenu.add(0, 2101, 1, L("カウントイン", "Count-in"));
            ci.setCheckable(true); ci.setChecked(countIn);
            fxMenu.add(0, 2102, 2, L("書き出しフェード…", "Export Fade…"));
            MenuItem nm = fxMenu.add(0, 2103, 3, L("WAV正規化", "Normalize WAV"));
            nm.setCheckable(true); nm.setChecked(fx.normalize);
            fxMenu.add(0, 2104, 4, L("簡易リバーブ…", "Reverb…"));
            fxMenu.add(0, 2105, 5, L("エコー…", "Echo…"));
            fxMenu.add(0, 2106, 6, L("コーラス…", "Chorus…"));
            fxMenu.add(0, 2107, 7, L("簡易EQ…", "EQ…"));
            fxMenu.add(0, 2108, 8, L("パン…", "Pan…"));
            fxMenu.add(0, 2109, 9, L("マスターボリューム…", "Master Volume…"));
            MenuItem br = fxMenu.add(0, 2110, 10,
                L("息継ぎマーカー", "Breath Markers"));
            br.setCheckable(true); br.setChecked(fx.breath);
            m.add(0, 88, 2, L("おまかせ…", "Omakase (Auto-tune)…"));
            m.add(0, 83, 3, Strings.singerMaker);
            // 試験運用機能: フラグONのときだけツールメニューに現れる
            if (AppUi.expEnabled(this, Experimental.FLAG_RANDOM_NOTES))
                m.add(0, 86, 3, Strings.expRandomNotes);
            SubMenu beta = m.addSubMenu(L("追加機能", "More Features"));
            beta.add(0, 3000, 0, L("LineUnU（ベータ機能・ENUNU推論）", "LineUnU (beta feature, ENUNU inference)")
                + (useLineUnu ? " ✓" : ""));
            beta.add(0, 3001, 1, L("コード進行ガイド…", "Chord Progression Guide…"));
            beta.add(0, 3002, 2, L("メロディ自動生成…", "Generate Melody…"));
            beta.add(0, 3003, 3, L("かなクイック入力…", "Kana Quick Input…"));
            beta.add(0, 3004, 4, L("歌詞フレーズ挿入…", "Insert Lyric Phrase…"));
            beta.add(0, 3005, 5, L("タップテンポ…", "Tap Tempo…"));
            beta.add(0, 3006, 6, L("拍子を選ぶ…", "Time Signature…"));
            beta.add(0, 3007, 7, L("ノート色分け…", "Note Coloring…"));
            beta.add(0, 3008, 8, L("WAVを共有…", "Share WAV…"));
            beta.add(0, 3009, 9, L("プロジェクトを共有 (.sdpj)…", "Share Project (.sdpj)…"));
            beta.add(0, 3010, 10, L("ガイド録音…", "Guide Recording…"));
            beta.add(0, 3011, 11, L("シンガー試聴", "Preview Singer"));
            beta.add(0, 3012, 12, L("設定の書き出し/読み込み…", "Export/Import Settings…"));
            beta.add(0, 3013, 13, L("文字サイズ…", "Text Size…"));
            beta.add(0, 3100, 14, L("ハーモニー自動生成…", "Auto Harmony…"));
            beta.add(0, 3101, 15, L("アルペジオ生成…", "Arpeggio…"));
            beta.add(0, 3102, 16, L("リズムパターン…", "Rhythm Pattern…"));
            beta.add(0, 3103, 17, L("フレーズ色分け", "Phrase Coloring"));
            beta.add(0, 3104, 18, L("歌詞変換（漢字/英語）…", "Lyric Convert…"));
            beta.add(0, 3105, 19, L("ブレス自動提案", "Suggest Breaths"));
            beta.add(0, 3106, 20, L("語尾処理プリセット…", "Ending Preset…"));
            beta.add(0, 3107, 21, L("伴奏トラック…", "Accompaniment…"));
            beta.add(0, 3108, 22, L("簡易ミキサー…", "Mixer…"));
            beta.add(0, 3109, 23, L("マスタリング…", "Mastering…"));
            beta.add(0, 3110, 24, L("ステム書き出し…", "Export Stems…"));
            beta.add(0, 3111, 25, L("スペクトラム/波形…", "Spectrum/Waveform…"));
            beta.add(0, 3112, 26, L("シンガーライブラリ…", "Singer Library…"));
            beta.add(0, 3113, 27, L("エンジン聴き比べ…", "Compare Engines…"));
            beta.add(0, 3114, 28, L("プロジェクト一覧…", "Project List…"));
            beta.add(0, 3115, 29, L("USTX読み込み…", "Import USTX…"));
            beta.add(0, 3116, 30, L("プロジェクト情報（作者等）…", "Project Info…"));
            beta.add(0, 3117, 31, L("片手操作モード", "One-hand Mode"));
            beta.add(0, 3118, 32, L("アクセントカラー…", "Accent Color…"));
            beta.add(0, 3119, 33, L("ノート長プリセット…", "Note Length Preset…"));
            beta.add(0, 3120, 34, L("スワイプでタブ切替", "Swipe Tabs"));
            beta.add(0, 3121, 35, L("練習モード…", "Practice Mode…"));
            beta.add(0, 3122, 36, L("音程トレーニング…", "Pitch Training…"));
            beta.add(0, 3123, 37, L("統計（詳細）…", "Detailed Stats…"));
            m.add(0, 2, 4, Strings.loadSde);
            m.add(0, 30, 5, Strings.deleteEngine);
        } else if (menuIndex == 4) {
            m.add(0, 41, 0, Strings.usage);
            m.add(0, 3014, 1, L("チュートリアル", "Tutorial"));
            m.add(0, 3015, 2, L("ヘルプ / よくある質問", "Help / FAQ"));
            m.add(0, 42, 3, Strings.releaseNotes);
            m.add(0, 99, 2, L("キーボードショートカット", "Keyboard Shortcuts"));
            m.add(0, 40, 3, Strings.info);
        } else if (menuIndex == 5) {
            MenuItem loopItem = m.add(0, 50, 0, Strings.loopPlay);
            loopItem.setCheckable(true); loopItem.setChecked(loop);
            MenuItem curveItem = m.add(0, 53, 1, Strings.showPitchCurve);
            curveItem.setCheckable(true); curveItem.setChecked(showPitchCurve);
            MenuItem metroItem = m.add(0, 54, 1, Strings.metronome);
            metroItem.setCheckable(true); metroItem.setChecked(metronomeOn);
            SubMenu speedSub = m.addSubMenu(Strings.playSpeed);
            for (int i = 0; i < Playback.SPEEDS.length; i++)
                speedSub.add(0, 1300 + i, i,
                    Playback.speedLabel(Playback.SPEEDS[i])
                    + (Playback.SPEEDS[i] == playSpeed ? " ✓" : ""));
            m.add(0, 51, 1, Strings.timeSigToggle(beatsPerBar));
            m.add(0, 52, 2, Strings.resetRange);
            SubMenu lang = m.addSubMenu(Strings.language);
            lang.add(0, 60, 0, "日本語" + (!Strings.en ? " ✓" : ""));
            lang.add(0, 61, 1, "English" + (Strings.en ? " ✓" : ""));
            SubMenu lyricConv = m.addSubMenu(Strings.lyricConvert);
            lyricConv.add(0, 62, 0, "Normal" + (!lyricRomaji ? " ✓" : ""));
            lyricConv.add(0, 63, 1, "a→あ" + (lyricRomaji ? " ✓" : ""));
            m.add(0, 42, 3, Strings.releaseNotes);
            SubMenu disp = m.addSubMenu(L("表示", "Display"));
            SubMenu themeSub = disp.addSubMenu(L("テーマ", "Theme"));
            String[] themeNames = {L("OpenUtau風", "OpenUtau style"),
                L("ダーク", "Dark"), L("従来（紫）", "Legacy (Purple)"),
                L("システム追従", "Follow system"),
                L("生成り（青ノート）", "Beige (Blue notes)")};
            for (int i = 0; i < themeNames.length; i++)
                themeSub.add(0, 2200 + i, i, themeNames[i]
                    + (themeIndex == i ? " ✓" : ""));
            SubMenu colorSub = disp.addSubMenu(L("ノート色テーマ", "Note Colors"));
            String[] colorNames = {L("青", "Blue"), L("ピンク/紫", "Pink/Purple"),
                L("緑/オレンジ", "Green/Orange")};
            for (int i = 0; i < colorNames.length; i++)
                colorSub.add(0, 2210 + i, i, colorNames[i]
                    + (noteColorTheme == i ? " ✓" : ""));
            MenuItem bn = disp.add(0, 2220, 2, L("小節番号表示", "Bar Numbers"));
            bn.setCheckable(true); bn.setChecked(showBarNumbers);
            MenuItem nn = disp.add(0, 2221, 3, L("音名ラベル表示", "Note Names"));
            nn.setCheckable(true); nn.setChecked(showNoteNames);
            SubMenu lsSub = disp.addSubMenu(L("歌詞文字サイズ", "Lyric Text Size"));
            double[] lsValues = {0.75, 1.0, 1.25, 1.5};
            for (int i = 0; i < lsValues.length; i++)
                lsSub.add(0, 2230 + i, i, lsValues[i] + "x"
                    + (lyricTextScale == lsValues[i] ? " ✓" : ""));
            MenuItem ll = disp.add(0, 2222, 5, L("横画面固定", "Lock Landscape"));
            ll.setCheckable(true); ll.setChecked(landscapeLock);
            MenuItem ks = disp.add(0, 2223, 6, L("画面常時点灯", "Keep Screen On"));
            ks.setCheckable(true); ks.setChecked(keepScreenOn);
            disp.add(0, 2224, 7, L("ズームリセット", "Reset Zoom"));
            disp.add(0, 2225, 8, L("全体フィット表示", "Fit All"));
            MenuItem hc = disp.add(0, 2226, 9,
                L("再生ヘッド中央固定", "Center Playhead"));
            hc.setCheckable(true); hc.setChecked(headCenter);
            if (AppUi.devMode(this)) {
                SubMenu dev = m.addSubMenu(Strings.dev);
                dev.add(0, 70, 0, Strings.devInfo);
                dev.add(0, 74, 1, Strings.devTestGui);
                dev.add(0, 71, 2, Strings.devEngineTest);
                dev.add(0, 72, 3, Strings.devSineTest);
                dev.add(0, 73, 4, Strings.devClear);
                // 試験運用機能（ON/OFFフラグ。ONでツールメニューに出る）
                SubMenu exp = dev.addSubMenu(Strings.experimental);
                MenuItem randomItem = exp.add(0, 75, 0, Strings.expRandomNotes);
                randomItem.setCheckable(true);
                randomItem.setChecked(getSharedPreferences("syndroid", MODE_PRIVATE)
                    .getBoolean(Experimental.FLAG_RANDOM_NOTES, false));
            }
        }
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                handleMenuId(item.getItemId());
                return true;
            }
        });
        popup.show();
    }
    /** メニュー項目の実行（ポップアップと「その他」タブで共用） */
    void handleMenuId(int id) {
                if (id >= 3000 && id < 3200) { handleBetaMenu(id); return; }
                if (id >= 2000) { handleGodMenu(id); return; }
                if (id >= 1300) {
                    int idx = id - 1300;
                    if (idx < Playback.SPEEDS.length)
                        setPlaySpeed(Playback.SPEEDS[idx]);
                    return;
                }
                if (id >= 1200) {
                    double[] snapValues = {1, 0.5, 0.25, 0};
                    int idx = id - 1200;
                    if (idx < snapValues.length) setSnapGrid(snapValues[idx]);
                    return;
                }
                if (id >= 1100) {
                    int idx = id - 1100;
                    Voicebank.ResolveMode[] modes = Voicebank.ResolveMode.values();
                    if (idx < modes.length) setAliasMode(modes[idx]);
                    return;
                }
                if (id >= 1000) {
                    int idx = id - 1000;
                    if (idx < engines.size()) {
                        Sde prev = currentEngine;
                        currentEngine = engines.get(idx);
                        // .sde選択中にTSURUへ切り替えたら、そのパラメータを
                        // TSURUにも適用する（同項目に対応しているため）
                        boolean applied = false;
                        if ((currentEngine.isTsuru() || currentEngine.isFsyn())
                                && !prev.isBuiltin()) {
                            currentEngine.params = prev.params.copy();
                            applied = true;
                        }
                        saveEnginePref();
                        dirty = true;
                        scheduleAutosave();
                        setStatus(applied ? Strings.sdeParamsApplied
                            : Strings.engineStatus(currentEngine.name,
                                currentEngine.version));
                    }
                    return;
                }
                switch (id) {
                    case 90: showNewProjectDialog(); break;
                    case 91: backToStart(); break;
                    case 42: AppUi.showReleaseNotes(NoteEditActivity.this); break;
                    case 75: {
                        boolean on = !getSharedPreferences("syndroid", MODE_PRIVATE)
                            .getBoolean(Experimental.FLAG_RANDOM_NOTES, false);
                        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                            .putBoolean(Experimental.FLAG_RANDOM_NOTES, on).apply();
                        setStatus(Strings.experimental + ": "
                            + Strings.expRandomNotes + " " + (on ? "ON" : "OFF"));
                        break;
                    }
                    case 86: showRandomNotesDialog(); break;
                    case 87: showTransposeDialog(); break;
                    case 88: showOmakaseDialog(); break;
                    case 5: createDoc(REQ_SDP_OUT, projectName + ".sdpj",
                                "application/octet-stream"); break;
                    case 6:
                        if (dirty) {
                            AlertDialog d = new AlertDialog.Builder(NoteEditActivity.this)
                                .setTitle(Strings.unsavedTitle)
                                .setMessage(Strings.unsavedMessage)
                                .setPositiveButton(Strings.openProjectBtn,
                                    new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface dlg, int w) {
                                            pick(REQ_SDP_IN);
                                        }
                                    })
                                .setNegativeButton(Strings.cancel, null).create();
                            showAnimated(d);
                        } else pick(REQ_SDP_IN);
                        break;
                    case 1: pick(REQ_BANK); break;
                    case 2: pick(REQ_SDE); break;
                    case 3: createDoc(REQ_WAV, "syndroid.wav", "audio/wav"); break;
                    case 4: createDoc(REQ_SDE_OUT, exportSde().id + ".sde", "application/octet-stream"); break;
                    case 80: copySelection(); break;
                    case 81: pasteClipboard(); break;
                    case 82: deleteMultiSelection(); break;
                    case 83: {
                        Intent sm = new Intent(NoteEditActivity.this,
                            SingerMakerActivity.class);
                        startActivity(sm);
                        overridePendingTransition(resId("anim", "slide_in_right"),
                            resId("anim", "slide_out_left"));
                        break;
                    }
                    case 84: createDoc(REQ_UST_OUT, projectName + ".ust",
                                "application/octet-stream"); break;
                    case 92: createDoc(REQ_SDP_DUP,
                                projectName + " copy.sdpj",
                                "application/octet-stream"); break;
                    case 94: createDoc(REQ_MIDI_OUT, projectName + ".mid",
                                "audio/midi"); break;
                    case 93:
                        if (dirty) {
                            AlertDialog d = new AlertDialog.Builder(NoteEditActivity.this)
                                .setTitle(Strings.unsavedTitle)
                                .setMessage(Strings.unsavedMessage)
                                .setPositiveButton(Strings.importMidi,
                                    new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface dlg, int w) {
                                            pick(REQ_MIDI_IN);
                                        }
                                    })
                                .setNegativeButton(Strings.cancel, null).create();
                            showAnimated(d);
                        } else pick(REQ_MIDI_IN);
                        break;
                    case 54: setMetronome(!metronomeOn); break;
                    case 95: showSaveTemplateDialog(); break;
                    case 96: showLoadTemplateDialog(); break;
                    case 97: showStatsDialog(); break;
                    case 98: showBackupDialog(); break;
                    case 99: showShortcutsDialog(); break;
                    case 85:
                        if (dirty) {
                            AlertDialog d = new AlertDialog.Builder(NoteEditActivity.this)
                                .setTitle(Strings.unsavedTitle)
                                .setMessage(Strings.unsavedMessage)
                                .setPositiveButton(Strings.importUst,
                                    new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface dlg, int w) {
                                            pick(REQ_UST_IN);
                                        }
                                    })
                                .setNegativeButton(Strings.cancel, null).create();
                            showAnimated(d);
                        } else pick(REQ_UST_IN);
                        break;
                    case 10: deleteSelected(); break;
                    case 11: confirmClear(Strings.deleteAll); break;
                    case 12: applyFields(); break;
                    case 13: showNoteProperties(); break;
                    case 14: resetBend(); break;
                    case 20: showNewProjectDialog(); break;
                    case 22: showProjectSettings(); break;
                    case 23: backToStart(); break;
                    case 53:
                        showPitchCurve = !showPitchCurve;
                        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                            .putBoolean("showPitchCurve", showPitchCurve).apply();
                        if (roll != null) roll.invalidate();
                        break;
                    case 74: showDevTestGui(); break;
                    case 21: showBpmDialog(); break;
                    case 30: deleteEngine(); break;
                    case 40: showInfo(); break;
                    case 41: showUsage(); break;
                    case 50: loop = !loop; updateLoopButton(); break;
                    case 51: toggleTimeSignature(); break;
                    case 52: roll.topMidi = 72; roll.beatOffset = 0; manualScrollAt = System.currentTimeMillis(); roll.invalidate(); bendLane.invalidate(); break;
                    case 15: doUndo(); break;
                    case 16: doRedo(); break;
                    case 60: if (Strings.en) refreshLanguage(false); break;
                    case 61: if (!Strings.en) refreshLanguage(true); break;
                    case 17: showBulkLyricsDialog(); break;
                    case 62: setLyricRomaji(false); break;
                    case 63: setLyricRomaji(true); break;
                    case 70: showDevInfo(); break;
                    case 71: runEngineTest(); break;
                    case 72: runSineTest(); break;
                    case 73:
                        history.clear();
                        builtinCache.clear(); builtinFrq.clear();
                        updateUndoButtons();
                        setStatus(Strings.devCleared);
                        break;
                }
    }
    /** シンガー選択スピナー付きフォーム部品（プロジェクト設定/新規で共用） */
    static class SingerPicker {
        Spinner spinner; List<Singers.Singer> singers;
        String fallbackId = Singers.BUILTIN_ID; // 選択不能時に維持するID
        String selectedId() {
            int i = spinner.getSelectedItemPosition();
            return i >= 0 && singers != null && i < singers.size()
                ? singers.get(i).id : fallbackId;
        }
    }
    SingerPicker addSingerPicker(LinearLayout form, String selectId,
            final Runnable onImported) {
        final SingerPicker picker = new SingerPicker();
        if (selectId != null) picker.fallbackId = selectId;
        TextView singerLabel = label(Strings.singer);
        singerLabel.setPadding(0, dp(12), 0, 0);
        form.addView(singerLabel);
        picker.spinner = new Spinner(this);
        form.addView(picker.spinner);
        final Runnable refresh = new Runnable() {
            public void run() {
                picker.singers = Singers.list(NoteEditActivity.this);
                List<String> labels = new ArrayList<String>();
                int sel = 0;
                for (int i = 0; i < picker.singers.size(); i++) {
                    labels.add(picker.singers.get(i).label(Strings.en));
                    if (picker.singers.get(i).id.equals(singerId)
                            || picker.singers.get(i).id
                                .equals(picker.fallbackId)) sel = i;
                }
                ArrayAdapter<String> ad = new ArrayAdapter<String>(
                    NoteEditActivity.this,
                    android.R.layout.simple_spinner_item, labels);
                ad.setDropDownViewResource(
                    android.R.layout.simple_spinner_dropdown_item);
                picker.spinner.setAdapter(ad);
                picker.spinner.setSelection(sel);
            }
        };
        refresh.run();
        form.addView(btn(Strings.addSingerZip, new View.OnClickListener() {
            public void onClick(View v) {
                pendingSingerRefresh = refresh;
                pendingSingerImported = onImported;
                pick(REQ_BANK);
            }
        }));
        form.addView(btn(Strings.deleteSinger, new View.OnClickListener() {
            public void onClick(View v) {
                String id = picker.selectedId();
                if (!Singers.BUILTIN_ID.equals(id)) {
                    Singers.delete(NoteEditActivity.this, id);
                    if (id.equals(singerId)) {
                        loadSinger(Singers.BUILTIN_ID, null);
                        AppToast.show(NoteEditActivity.this,
                            Strings.singerDeleted + " / "
                            + Strings.singerSelected(Strings.builtinSinger));
                    }
                    refresh.run();
                    setStatus(Strings.singerDeleted);
                }
            }
        }));
        return picker;
    }
    Runnable pendingSingerRefresh, pendingSingerImported;

    void setLyricRomaji(boolean romaji) {
        lyricRomaji = romaji;
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putBoolean("lyricRomaji", romaji).apply();
        setStatus(Strings.lyricConvert + ": " + (romaji ? "a→あ" : "Normal"));
    }
    /** 歌詞一括変更: テキストを1モーラずつノートへ流し込む */
    void showBulkLyricsDialog() {
        if (notes.isEmpty()) { setStatus(Strings.noNotes); return; }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        final EditText input = new EditText(this);
        input.setHint(Strings.bulkLyricsHint);
        input.setMinLines(3);
        input.setGravity(Gravity.TOP);
        form.addView(input);
        final CheckBox fromSel = new CheckBox(this);
        fromSel.setText(Strings.bulkFromSelected);
        fromSel.setEnabled(selected != null);
        fromSel.setChecked(selected != null);
        form.addView(fromSel);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.bulkLyrics)
            .setView(form)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    applyBulkLyrics(input.getText().toString(),
                        fromSel.isChecked() && selected != null);
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void applyBulkLyrics(String text, boolean fromSelected) {
        List<String> morae = Lyrics.splitMora(text, lyricRomaji);
        if (morae.isEmpty()) { setStatus(Strings.noNotes); return; }
        List<Note> sorted = new ArrayList<Note>(notes);
        Collections.sort(sorted, new Comparator<Note>() {
            public int compare(Note a, Note b) { return Double.compare(a.beat, b.beat); }
        });
        int start = fromSelected ? sorted.indexOf(selected) : 0;
        if (start < 0) start = 0;
        int applied = Math.min(morae.size(), sorted.size() - start);
        if (applied <= 0) { setStatus(Strings.noNotes); return; }
        pushHistory();
        for (int i = 0; i < applied; i++)
            sorted.get(start + i).lyric = morae.get(i);
        int excess = morae.size() - applied;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        String msg = Strings.bulkApplied(applied, excess);
        setStatus(msg);
        AppToast.show(this, msg);
    }
    /** 試験運用機能: ランダム歌詞＆ノート生成ダイアログ */
    void setSnapGrid(double grid) {
        snapGrid = UiMath.normalizeSnap(grid);
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putFloat("snapGrid", (float) snapGrid).apply();
        setStatus(Strings.snapSetting + ": " + snapLabel(snapGrid));
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
    }
    String snapLabel(double grid) {
        if (grid == 1) return "1/4";
        if (grid == 0.5) return "1/8";
        if (grid == 0.25) return "1/16";
        return Strings.snapNone;
    }

    /** 移調対象: 選択中（複数選択優先）があればそれ、無ければ全ノート */
    List<Note> transposeTargets() {
        List<Note> targets = new ArrayList<Note>();
        if (!multiSelection.isEmpty()) targets.addAll(multiSelection);
        else if (selected != null) targets.add(selected);
        else targets.addAll(notes);
        return targets;
    }
    void showTransposeDialog() {
        final List<Note> targets = transposeTargets();
        if (targets.isEmpty()) {
            setStatus(Strings.transposeNoNotes);
            AppToast.show(this, Strings.transposeNoNotes);
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        form.addView(label(Strings.transposeSemis));
        final EditText semisIn = new EditText(this);
        semisIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
            | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        semisIn.setText("0");
        semisIn.setSelectAllOnFocus(true);
        form.addView(semisIn);
        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        final int[] quickValues = {-12, -1, 1, 12};
        for (final int q : quickValues) {
            quick.addView(btn((q > 0 ? "+" : "") + q,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        semisIn.setText(String.valueOf(q));
                    }
                }));
        }
        form.addView(quick);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.transpose)
            .setView(form)
            .setPositiveButton(Strings.apply,
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        int semis = 0;
                        try {
                            semis = Integer.parseInt(
                                semisIn.getText().toString().trim());
                        } catch (Exception ignored) {}
                        semis = Math.max(-24, Math.min(24, semis));
                        applyTranspose(targets, semis);
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void applyTranspose(List<Note> targets, int semis) {
        if (semis == 0 || targets.isEmpty()) return;
        List<Integer> midis = new ArrayList<Integer>();
        for (Note n : targets) midis.add(n.midi);
        // エディター/保存形式の音域は MIDI 24〜108。外れる場合は
        // クランプせず全体を中止する。
        if (!ToolMath.canTranspose(midis, semis, 24, 108)) {
            setStatus(Strings.transposeOutOfRange);
            AppToast.showLong(this, Strings.transposeOutOfRange);
            return;
        }
        pushHistory();   // Undo 1回分（dirty・自動保存も）
        for (Note n : targets) n.midi += semis;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        String msg = Strings.transposed(semis, targets.size());
        setStatus(msg);
        AppToast.show(this, msg);
    }

    void showRandomNotesDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        form.addView(label(Strings.randomNoteCount));
        final EditText countIn = new EditText(this);
        countIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        countIn.setText("8");
        countIn.setSelectAllOnFocus(true);
        form.addView(countIn);
        // 音域スピナー（C3〜C6）
        final List<Integer> rangeMidis = new ArrayList<Integer>();
        List<String> rangeLabels = new ArrayList<String>();
        for (int m = 48; m <= 84; m += 1) {
            if (!RandomNotes.inScale(m)) continue;
            rangeMidis.add(m);
            rangeLabels.add(Voicebank.noteName(m));
        }
        form.addView(label(Strings.randomRangeLow));
        final Spinner lowSpinner = new Spinner(this);
        ArrayAdapter<String> lowAd = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, rangeLabels);
        lowAd.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        lowSpinner.setAdapter(lowAd);
        lowSpinner.setSelection(Math.max(0, rangeMidis.indexOf(60)));
        form.addView(lowSpinner);
        form.addView(label(Strings.randomRangeHigh));
        final Spinner highSpinner = new Spinner(this);
        ArrayAdapter<String> highAd = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, rangeLabels);
        highAd.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        highSpinner.setAdapter(highAd);
        highSpinner.setSelection(Math.max(0, rangeMidis.indexOf(72)));
        form.addView(highSpinner);
        final RadioGroup modeGroup = new RadioGroup(this);
        RadioButton replaceBtn = new RadioButton(this);
        replaceBtn.setText(Strings.randomReplace);
        replaceBtn.setId(1);
        RadioButton appendBtn = new RadioButton(this);
        appendBtn.setText(Strings.randomAppend);
        appendBtn.setId(2);
        modeGroup.addView(replaceBtn);
        modeGroup.addView(appendBtn);
        modeGroup.check(notes.isEmpty() ? 1 : 2);
        form.addView(modeGroup);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.expRandomNotes)
            .setView(form)
            .setPositiveButton(Strings.generate,
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        int count = 8;
                        try {
                            count = Integer.parseInt(
                                countIn.getText().toString().trim());
                        } catch (Exception ignored) {}
                        count = Math.max(1, Math.min(256, count));
                        int low = rangeMidis.get(
                            lowSpinner.getSelectedItemPosition());
                        int high = rangeMidis.get(
                            highSpinner.getSelectedItemPosition());
                        applyRandomNotes(count, low, high,
                            modeGroup.getCheckedRadioButtonId() == 1);
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void applyRandomNotes(int count, int lowMidi, int highMidi, boolean replace) {
        stopPlay();
        pushHistory();   // Undo 1回分（dirtyも立つ）
        double startBeat = 0;
        List<double[]> existing = new ArrayList<double[]>();
        if (replace) {
            notes.clear();
            selected = null;
            multiSelection.clear();
        } else {
            for (Note n : notes) {
                existing.add(new double[]{n.beat, n.len});
                startBeat = Math.max(startBeat, n.beat + n.len);
            }
        }
        List<RandomNotes.GenNote> gen = RandomNotes.generate(
            count, lowMidi, highMidi, startBeat, existing, new Random());
        Note first = null;
        for (RandomNotes.GenNote g : gen) {
            Note n = new Note(g.beat, g.midi, g.lyric);
            n.len = g.len;
            notes.add(n);
            if (first == null) first = n;
        }
        selected = first;
        multiSelection.clear();
        syncFields(); updateUndoButtons();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        String msg = Strings.randomGenerated(gen.size());
        setStatus(msg);
        AppToast.show(this, msg);
    }
    void showProjectSettings() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        form.addView(label(Strings.projectName));
        final EditText nameIn = new EditText(this);
        nameIn.setText(projectName);
        form.addView(nameIn);
        final SingerPicker picker = addSingerPicker(form, singerId, null);
        TextView aliasLabel = label(Strings.aliasMode);
        aliasLabel.setPadding(0, dp(12), 0, 0);
        form.addView(aliasLabel);
        final Spinner aliasSpinner = new Spinner(this);
        List<String> aliasLabels = new ArrayList<String>();
        for (Voicebank.ResolveMode m : Voicebank.ResolveMode.values())
            aliasLabels.add(aliasModeLabel(m));
        ArrayAdapter<String> aliasAd = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, aliasLabels);
        aliasAd.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        aliasSpinner.setAdapter(aliasAd);
        aliasSpinner.setSelection(aliasMode.ordinal());
        form.addView(aliasSpinner);
        final SeekBar portSb = seekRow(form, Strings.portamento, 0, 200,
            (int) Math.round(portamentoMs), "ms");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.projectSettings)
            .setView(scroll)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    String name = nameIn.getText().toString().trim();
                    if (!name.isEmpty()) projectName = name;
                    portamentoMs = seekValue(portSb);
                    Voicebank.ResolveMode newMode = Voicebank.ResolveMode.values()
                        [aliasSpinner.getSelectedItemPosition()];
                    if (newMode != aliasMode) setAliasMode(newMode);
                    dirty = true;
                    scheduleAutosave();
                    String sid = picker.selectedId();
                    if (!sid.equals(singerId)) loadSinger(sid, null);
                    refreshBankLabel();
                    if (roll != null) roll.invalidate();
                    if (bendLane != null) bendLane.invalidate();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showNewProjectDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        form.addView(label(Strings.projectName));
        final EditText nameIn = new EditText(this);
        nameIn.setText(Strings.en ? "Untitled" : "新規プロジェクト");
        nameIn.setSelectAllOnFocus(true);
        form.addView(nameIn);
        final SingerPicker picker = addSingerPicker(form, singerId, null);
        final Runnable create = new Runnable() {
            public void run() {
                stopPlay();
                notes.clear(); selected = null;
                history.clear();
                String name = nameIn.getText().toString().trim();
                projectName = name.isEmpty() ? "Untitled" : name;
                seekToStart();
                syncFields(); updateUndoButtons();
                String sid = picker.selectedId();
                if (!sid.equals(singerId)) loadSinger(sid, null);
                refreshBankLabel();
                if (roll != null) roll.invalidate();
                if (bendLane != null) bendLane.invalidate();
                dirty = false;
                AppUi.clearAutosave(NoteEditActivity.this);
                updateSongInfo();
                setStatus(Strings.statusEmpty);
            }
        };
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.newProjectBtn)
            .setView(form)
            .setPositiveButton(Strings.create, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    if (dirty) {
                        AlertDialog warn = new AlertDialog.Builder(NoteEditActivity.this)
                            .setTitle(Strings.unsavedTitle)
                            .setMessage(Strings.unsavedMessage)
                            .setPositiveButton(Strings.create,
                                new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface dd, int ww) {
                                        create.run();
                                    }
                                })
                            .setNegativeButton(Strings.cancel, null).create();
                        showAnimated(warn);
                    } else create.run();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showUsage() {
        new AlertDialog.Builder(this).setTitle(Strings.usage)
            .setMessage(Strings.usageBody)
            .setPositiveButton(Strings.ok, null).show();
    }
    int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
    static String errMsg(Throwable e) {
        if (e instanceof OutOfMemoryError)
            return L("メモリ不足です。大きい音源や長い曲はメモリを多く"
                + "使います。短いフレーズで試すか、他のアプリを閉じて"
                + "からもう一度お試しください",
                "Out of memory. Large voicebanks and long songs need "
                + "more memory; try a shorter phrase or close other apps");
        return e.getMessage() != null ? e.getMessage()
            : e.getClass().getSimpleName();
    }
    void setStatus(final String s) {
        runOnUiThread(new Runnable() { public void run() { if (status != null) status.setText(s); } });
    }
    /** エラーはステータス行だけでなくトーストでも知らせる（同一文言は抑制） */
    void toastError(final String msg) {
        if (msg == null || msg.isEmpty()) return;
        setStatus(msg);
        AppToast.showError(this, msg);
    }
    void syncFields() {
        if (editScroll != null)
            editScroll.setVisibility(selected != null
                ? View.VISIBLE : View.GONE);
        updateSongInfo();
        refreshPropertyPanel();
        if (roll != null) roll.invalidate();
        if (lyricField == null) return;
        if (selected != null) {
            lyricField.setText(selected.lyric);
            flagsField.setText(selected.flags);
        } else {
            lyricField.setText("");
            flagsField.setText("");
        }
    }
    void applyFields() { applyFields(true); }
    void applyFields(boolean record) {
        if (selected == null) return;
        String l = Lyrics.convertLyric(lyricField.getText().toString(), lyricRomaji);
        String f = flagsField.getText().toString().trim();
        boolean changed = (!l.isEmpty() && !l.equals(selected.lyric))
            || !f.equals(selected.flags);
        if (record && changed) pushHistory();
        if (!l.isEmpty()) selected.lyric = l;
        selected.flags = f;
        if (lyricRomaji && !l.isEmpty()) lyricField.setText(selected.lyric);
        roll.invalidate();
    }
    void showInfo() {
        new AlertDialog.Builder(this)
            .setTitle("SynDroid " + ReleaseNotes.VERSION_NAME)
            .setMessage(Strings.infoBody)
            .setPositiveButton(Strings.ok, null).show();
    }

    // ---------- 開発者モード（隠し機能） ----------
    void showDevInfo() {
        boolean en = Strings.en;
        Params p = currentEngine.params;
        StringBuilder sb = new StringBuilder();
        sb.append(en ? "Version: " : "バージョン: ")
          .append(ReleaseNotes.VERSION_NAME)
          .append(" (").append(ReleaseNotes.VERSION_CODE).append(")\n");
        sb.append(en ? "Engine: " : "エンジン: ")
          .append(currentEngine.name).append(" ").append(currentEngine.version)
          .append(" [").append(currentEngine.id).append("]\n");
        sb.append(String.format(Locale.ROOT,
            "  g=%.0f B=%.0f O=%.0f T=%.0f S=%.0f b=%.0f H=%.0f t=%.0f P=%.0f w=%.0f s=%.0f%n"
            + "  vel=%.0f mod=%.0f formant=%.2f int=%.0f%n",
            p.g, p.B, p.O, p.T, p.S, p.b, p.H, p.t, p.P, p.w, p.s,
            p.velocity, p.modulation, p.formantScale, p.intensity));
        sb.append(en ? "Voicebank: " : "音源: ");
        if (bank != null) sb.append(bank.name).append(" (").append(bank.aliasCount())
            .append(en ? " samples)\n" : "音)\n");
        else sb.append(en ? "Built-in\n" : "内蔵ボイス\n");
        sb.append(en ? "Notes: " : "ノート数: ").append(notes.size()).append("\n");
        sb.append("BPM: ").append(bpmField.getText().toString())
          .append("  ").append(beatsPerBar).append("/4\n");
        sb.append(en ? "Undo history: " : "Undo履歴: ").append(history.undoSize())
          .append(en ? " / cache: " : " / キャッシュ: ").append(builtinCache.size()).append("\n");
        if (selected != null) {
            Note n = selected;
            double freq = 440.0 * Math.pow(2, (n.midi - 69) / 12.0);
            sb.append(en ? "Selected: " : "選択ノート: ")
              .append(n.lyric).append(" ").append(Voicebank.noteName(n.midi))
              .append(" (MIDI ").append(n.midi).append(", ")
              .append(String.format(Locale.ROOT, "%.2fHz", freq)).append(")\n");
            sb.append(String.format(Locale.ROOT, "  beat=%.2f len=%.2f flags=%s%n",
                n.beat, n.len, n.flags.isEmpty() ? "-" : n.flags));
            sb.append(en ? "  bend points: " : "  ベンド点数: ").append(n.bend.size())
              .append(en ? " / vibrato: " : " / ビブラート: ")
              .append(n.vibrato.on
                  ? String.format(Locale.ROOT, "ON %.0fcent %.0fms start%.0f%% fade%.0f/%.0f%%",
                      n.vibrato.depthCents, n.vibrato.periodMs, n.vibrato.startPct,
                      n.vibrato.fadeInPct, n.vibrato.fadeOutPct)
                  : "OFF").append("\n");
            sb.append(String.format(Locale.ROOT, "  int=%s mod=%s vel=%s%n",
                Double.isNaN(n.intensity) ? "-" : String.valueOf((int)n.intensity),
                Double.isNaN(n.modulation) ? "-" : String.valueOf((int)n.modulation),
                Double.isNaN(n.velocity) ? "-" : String.valueOf((int)n.velocity)));
        } else {
            sb.append(en ? "Selected: none\n" : "選択ノート: なし\n");
        }
        new AlertDialog.Builder(this).setTitle(Strings.devInfo)
            .setMessage(sb.toString())
            .setPositiveButton(Strings.ok, null).show();
    }
    void runEngineTest() {
        setStatus(Strings.devTesting);
        final RenderDialog renderDialog = new RenderDialog();
        renderDialog.begin();
        new Thread(new Runnable() { public void run() {
            try {
                renderDialog.onProgress(0, 1);
                double[] seg = builtinVoice("あ");
                FaveEngine.Frq frq = FaveEngine.analyzeYin(seg);
                final double target = 329.63;   // E4
                long t0 = System.nanoTime();
                FaveEngine.F0Curve curve = new FaveEngine.F0Curve() {
                    public double at(double sec) { return target; }
                };
                double[] out = renderWithEngine(currentEngine, seg, frq,
                    currentEngine.params.copy(), 500, 60, 120, curve);
                if (renderDialog.isCancelled()) throw new RenderCancelled();
                renderDialog.onProgress(1, 1);
                renderDialog.finish();
                final long ms = (System.nanoTime() - t0) / 1000000;
                double rms = 0;
                for (double v : out) rms += v * v;
                rms = Math.sqrt(rms / Math.max(1, out.length));
                final double est = FaveEngine.analyzeYin(out).avg;
                final double cents = 1200 * Math.log(est / target) / Math.log(2);
                final String msg = String.format(Locale.ROOT,
                    "%s: %s %s%n%s: %dms%n%s: %d samples (%.2fs)%nRMS: %.3f%n"
                    + "%s: %.1fHz (%s %.2fHz, %+.0fcent)",
                    Strings.en ? "Engine" : "エンジン",
                    currentEngine.name, currentEngine.version,
                    Strings.en ? "Render time" : "レンダリング時間", ms,
                    Strings.en ? "Output" : "出力",
                    out.length, out.length / (double)FaveEngine.SR, rms,
                    Strings.en ? "Estimated pitch" : "推定ピッチ", est,
                    Strings.en ? "target" : "目標", target, cents);
                runOnUiThread(new Runnable() { public void run() {
                    setStatus(Strings.devEngineTest);
                    new AlertDialog.Builder(NoteEditActivity.this)
                        .setTitle(Strings.devEngineTest)
                        .setMessage(msg)
                        .setPositiveButton(Strings.ok, null).show();
                } });
            } catch (RenderCancelled e) {
                renderDialog.finish();
                setStatus(Strings.renderCancelled);
            } catch (final Exception e) {
                renderDialog.finish();
                toastError(Strings.playFail(String.valueOf(e.getMessage())));
            }
        } }).start();
    }
    void runSineTest() {
        if (playing) return;
        for (int i = 0; i <= 12; i++) {
            final int midi = 60 + i;   // C4→C5
            handler.postDelayed(new Runnable() {
                public void run() { previewSine(midi); }
            }, i * 320L);
        }
        setStatus(Strings.devSineTest);
    }


    // ---------- 開発者: エンジン全機能テストGUI ----------
    double[] renderTestNote(Params p, int midi, int lenMs, String lyric,
            double bendStart, double bendEnd, double vibDepth, double vibPeriod,
            double portMs, int prevMidi) throws IOException {
        return renderTestNote(p, midi, lenMs, lyric, bendStart, bendEnd,
            vibDepth, vibPeriod, portMs, prevMidi,
            currentEngine.isTsuru() ? 1 : currentEngine.isFsyn() ? 2 : 0);
    }
    double[] renderTestNote(Params p, int midi, int lenMs, String lyric,
            double bendStart, double bendEnd, double vibDepth, double vibPeriod,
            double portMs, int prevMidi, int engineKind) throws IOException {
        double[] seg; FaveEngine.Frq frq; double fixedMs, preMs = 0;
        Voicebank.Oto oto = bank != null ? bank.resolve(lyric, midi, "", aliasMode) : null;
        if (oto != null) {
            Voicebank.Segment sg = bank.segment(oto);
            seg = sg.samples; frq = sg.frq; fixedMs = sg.fixedMs;
            preMs = Math.max(0, oto.preutterance);
        } else {
            seg = builtinVoice(lyric);
            frq = builtinFrq.get(lyric);
            if (frq == null) { frq = FaveEngine.analyzeYin(seg); builtinFrq.put(lyric, frq); }
            fixedMs = 60;
        }
        List<PitchCurve.BendPoint> bend = new ArrayList<PitchCurve.BendPoint>();
        bend.add(new PitchCurve.BendPoint(0, bendStart));
        bend.add(new PitchCurve.BendPoint(1, bendEnd));
        PitchCurve.Vibrato vib = new PitchCurve.Vibrato();
        vib.on = vibDepth > 0; vib.depthCents = vibDepth; vib.periodMs = vibPeriod;
        vib.startPct = 0; vib.fadeInPct = 0; vib.fadeOutPct = 0;
        double freq = 440.0 * Math.pow(2, (midi - 69) / 12.0);
        double prevFreq = portMs > 0 && prevMidi != midi
            ? 440.0 * Math.pow(2, (prevMidi - 69) / 12.0) : 0;
        FaveEngine.F0Curve curve = PitchCurve.curve(freq, bend, vib,
            lenMs / 1000.0, preMs / 1000.0, prevFreq, portMs);
        return engineKind == 1
            ? TsuruEngine.render(seg, frq, p, lenMs + preMs, fixedMs, 120, curve)
            : engineKind == 2
            ? FSynEngine.render(seg, frq, p, lenMs + preMs, fixedMs, 120, curve)
            : FaveEngine.render(seg, frq, p, lenMs + preMs, fixedMs, 120, curve);
    }
    void playPcm(double[] samples) {
        stopPreview();
        short[] buf = new short[samples.length];
        for (int i = 0; i < samples.length; i++)
            buf[i] = (short) Math.round(
                Math.max(-1, Math.min(1, samples[i])) * 32767);
        int minBuf = AudioTrack.getMinBufferSize(FaveEngine.SR,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        final AudioTrack tr = new AudioTrack(AudioManager.STREAM_MUSIC, FaveEngine.SR,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, buf.length * 2), AudioTrack.MODE_STATIC);
        tr.write(buf, 0, buf.length);
        previewTrack = tr;
        final int gen = ++previewGen;
        tr.play();
        handler.postDelayed(new Runnable() {
            public void run() {
                if (gen == previewGen && previewTrack == tr) stopPreview();
            }
        }, samples.length * 1000L / FaveEngine.SR + 300);
    }
    static double rmsOf(double[] x) {
        double sum = 0; for (double v : x) sum += v * v;
        return Math.sqrt(sum / Math.max(1, x.length));
    }
    String paramsSummary(Params p) {
        return String.format(Locale.ROOT,
            "g=%.0f B=%.0f O=%.0f T=%.0f S=%.0f b=%.0f H=%.0f t=%.0f P=%.0f "
            + "w=%.0f s=%.0f vel=%.0f mod=%.0f formant=%.2f int=%.0f G=%s N=%s",
            p.g, p.B, p.O, p.T, p.S, p.b, p.H, p.t, p.P, p.w, p.s,
            p.velocity, p.modulation, p.formantScale, p.intensity,
            p.forceYin, p.noFormant);
    }
    void showDevTestGui() {
        final boolean en = Strings.en;
        final Params base = currentEngine.params;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView head = label((en ? "Engine: " : "エンジン: ")
            + currentEngine.name + " " + currentEngine.version + "\n"
            + (en ? "Current .sde params: " : "現在の.sdeパラメータ: ")
            + paramsSummary(base));
        head.setTextSize(12);
        form.addView(head);
        // エンジン切替（Faveデフォルト / TSURU / 現在の.sde）
        final int[] devKind = {currentEngine.isTsuru() ? 1
            : currentEngine.isFsyn() ? 2 : 0};
        form.addView(label(Strings.engineCore));
        final Spinner engineSpinner = new Spinner(this);
        List<String> engineLabels = new ArrayList<String>();
        engineLabels.add("LiSyn (Fave)" + Strings.defaultMark);
        engineLabels.add("TSURU (WORLD)");
        engineLabels.add("FSynEngine");
        if (!currentEngine.isBuiltin())
            engineLabels.add(currentEngine.name + " (.sde)");
        ArrayAdapter<String> engineAd = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, engineLabels);
        engineAd.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        engineSpinner.setAdapter(engineAd);
        engineSpinner.setSelection(currentEngine.isBuiltin()
            ? devKind[0] : 3);
        engineSpinner.setOnItemSelectedListener(
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent, View view,
                        int pos, long id) {
                    devKind[0] = pos;
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        form.addView(engineSpinner);

        final Map<String, SeekBar> bars = new LinkedHashMap<String, SeekBar>();
        String[][] flagDefs = {
            {"g", "-100", "100"}, {"B", "0", "100"}, {"O", "-100", "100"},
            {"T", "-100", "100"}, {"S", "-100", "100"}, {"b", "-100", "100"},
            {"H", "0", "100"}, {"t", "-100", "100"}, {"P", "0", "100"},
            {"w", "0", "100"}, {"s", "0", "100"},
            {"Mo (=O)", "-100", "100"}, {"Mt (=T)", "-100", "100"},
            {"MG (=w)", "0", "100"}, {"ME (=S)", "-100", "100"}};
        double[] flagInit = {base.g, base.B, base.O, base.T, base.S, base.b,
            base.H, base.t, base.P, base.w, base.s,
            base.O, base.T, base.w, base.S};
        for (int i = 0; i < flagDefs.length; i++) {
            bars.put(flagDefs[i][0], seekRow(form, flagDefs[i][0],
                Integer.parseInt(flagDefs[i][1]), Integer.parseInt(flagDefs[i][2]),
                (int) Math.round(flagInit[i]), ""));
        }
        final CheckBox gCheck = new CheckBox(this);
        gCheck.setText(en ? "G (force YIN re-estimate)" : "G（YIN再推定）");
        gCheck.setChecked(base.forceYin);
        form.addView(gCheck);
        final CheckBox nCheck = new CheckBox(this);
        nCheck.setText(en ? "N (no formant filter)" : "N（フォルマント無効）");
        nCheck.setChecked(base.noFormant);
        form.addView(nCheck);
        bars.put("velocity", seekRow(form, Strings.velocity, 0, 200,
            (int) Math.round(base.velocity), ""));
        bars.put("modulation", seekRow(form, Strings.modulation, 0, 200,
            (int) Math.round(base.modulation), ""));
        bars.put("intensity", seekRow(form, Strings.intensity, 0, 200,
            (int) Math.round(base.intensity), ""));
        bars.put("formant", seekRow(form, "formantScale x100", 50, 200,
            (int) Math.round(base.formantScale * 100), ""));

        form.addView(label(Strings.lyric));
        final EditText lyricIn = new EditText(this);
        lyricIn.setText(selected != null ? selected.lyric : "あ");
        form.addView(lyricIn);
        final SeekBar midiSb = seekRow(form, "MIDI", 36, 84,
            selected != null ? selected.midi : 64, "");
        final SeekBar lenSb = seekRow(form, en ? "Length" : "長さ", 100, 2000, 600, "ms");
        final SeekBar bendStartSb = seekRow(form,
            en ? "Bend start" : "ベンド開始", -600, 600, 0, "cent");
        final SeekBar bendEndSb = seekRow(form,
            en ? "Bend end" : "ベンド終了", -600, 600, 0, "cent");
        final SeekBar vibDepthSb = seekRow(form,
            Strings.vibrato + " " + Strings.depth, 0, 200, 0, "cent");
        final SeekBar vibPeriodSb = seekRow(form,
            Strings.vibrato + " " + Strings.period, 50, 500, 175, "ms");
        final SeekBar portSb = seekRow(form, Strings.portamento, 0, 300,
            (int) Math.round(portamentoMs), "ms");
        final SeekBar prevMidiSb = seekRow(form,
            en ? "Portamento from MIDI" : "ポルタメント前MIDI", 36, 84, 60, "");

        final TextView result = label("");
        result.setTypeface(Typeface.MONOSPACE);
        result.setTextSize(12);

        final int[] aliasInit = {(int) Math.round(base.O), (int) Math.round(base.T),
            (int) Math.round(base.w), (int) Math.round(base.S)};
        final java.util.concurrent.Callable<Params> collect =
            new java.util.concurrent.Callable<Params>() {
                public Params call() {
                    Params p = base.copy();
                    p.g = seekValue(bars.get("g")); p.B = seekValue(bars.get("B"));
                    p.O = seekValue(bars.get("O")); p.T = seekValue(bars.get("T"));
                    p.S = seekValue(bars.get("S")); p.b = seekValue(bars.get("b"));
                    p.H = seekValue(bars.get("H")); p.t = seekValue(bars.get("t"));
                    p.P = seekValue(bars.get("P")); p.w = seekValue(bars.get("w"));
                    p.s = seekValue(bars.get("s"));
                    // エイリアスを動かしたらそちらを優先（Mo=O, Mt=T, MG=w, ME=S）
                    if (seekValue(bars.get("Mo (=O)")) != aliasInit[0])
                        p.O = seekValue(bars.get("Mo (=O)"));
                    if (seekValue(bars.get("Mt (=T)")) != aliasInit[1])
                        p.T = seekValue(bars.get("Mt (=T)"));
                    if (seekValue(bars.get("MG (=w)")) != aliasInit[2])
                        p.w = seekValue(bars.get("MG (=w)"));
                    if (seekValue(bars.get("ME (=S)")) != aliasInit[3])
                        p.S = seekValue(bars.get("ME (=S)"));
                    p.forceYin = gCheck.isChecked();
                    p.noFormant = nCheck.isChecked();
                    p.velocity = seekValue(bars.get("velocity"));
                    p.modulation = seekValue(bars.get("modulation"));
                    p.intensity = seekValue(bars.get("intensity"));
                    p.formantScale = seekValue(bars.get("formant")) / 100.0;
                    p.clampAll();
                    return p;
                }
            };

        form.addView(btn(en ? "Render & Play" : "レンダリングして再生",
            new View.OnClickListener() {
                public void onClick(View v) {
                    result.setText(Strings.devTesting);
                    final RenderDialog renderDialog = new RenderDialog();
                    renderDialog.begin();
                    new Thread(new Runnable() { public void run() {
                        try {
                            renderDialog.onProgress(0, 1);
                            Params p = collect.call();
                            int midi = seekValue(midiSb);
                            long t0 = System.nanoTime();
                            final double[] out = renderTestNote(p, midi,
                                seekValue(lenSb), lyricIn.getText().toString().trim(),
                                seekValue(bendStartSb), seekValue(bendEndSb),
                                seekValue(vibDepthSb), seekValue(vibPeriodSb),
                                seekValue(portSb), seekValue(prevMidiSb),
                                devKind[0]);
                            if (renderDialog.isCancelled())
                                throw new RenderCancelled();
                            renderDialog.onProgress(1, 1);
                            renderDialog.finish();
                            final long ms = (System.nanoTime() - t0) / 1000000;
                            double target = 440.0 * Math.pow(2, (midi - 69) / 12.0);
                            double est = FaveEngine.analyzeYin(out).avg;
                            final String msg = String.format(Locale.ROOT,
                                "%s %s%n%dms / %d samples (%.2fs)%nRMS %.3f%n"
                                + "%s %.1fHz (%s %.1fHz, %+.0fcent)",
                                Voicebank.noteName(midi), paramsSummary(p), ms,
                                out.length, out.length / (double) FaveEngine.SR,
                                rmsOf(out),
                                en ? "pitch" : "推定ピッチ", est,
                                en ? "target" : "目標", target,
                                1200 * Math.log(est / target) / Math.log(2));
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText((devKind[0] == 1 ? "TSURU\n" : devKind[0] == 2 ? "FSynEngine\n" : "Fave\n") + msg);
                                playPcm(out);
                            } });
                        } catch (RenderCancelled e) {
                            renderDialog.finish();
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText(Strings.renderCancelled);
                            } });
                        } catch (final Exception e) {
                            renderDialog.finish();
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText(Strings.playFail(e.getMessage()));
                            } });
                        }
                    } }).start();
                }
            }));
        form.addView(btn(en ? "Test All Flags" : "全フラグ一括テスト",
            new View.OnClickListener() {
                public void onClick(View v) {
                    result.setText(Strings.devTesting);
                    final RenderDialog renderDialog = new RenderDialog();
                    renderDialog.begin();
                    new Thread(new Runnable() { public void run() {
                        try {
                            Params baseP = collect.call();
                            int midi = seekValue(midiSb);
                            String lyric = lyricIn.getText().toString().trim();
                            String[] tests = {"g-80", "B90", "O80", "T80", "S80",
                                "b80", "H90", "t50", "P20", "w80", "s80",
                                "Mo80", "Mt80", "MG80", "ME80", "G", "N"};
                            renderDialog.onProgress(0, tests.length + 1);
                            double[] baseline = renderTestNote(baseP, midi, 300,
                                lyric, 0, 0, 0, 175, 0, midi, devKind[0]);
                            StringBuilder sb = new StringBuilder();
                            sb.append(String.format(Locale.ROOT,
                                "baseline RMS %.3f pitch %.1fHz%n",
                                rmsOf(baseline), FaveEngine.analyzeYin(baseline).avg));
                            int testIndex = 0;
                            for (String flag : tests) {
                                if (renderDialog.isCancelled())
                                    throw new RenderCancelled();
                                renderDialog.onProgress(++testIndex,
                                    tests.length + 1);
                                Params p = baseP.withFlags(flag);
                                double[] out = renderTestNote(p, midi, 300,
                                    lyric, 0, 0, 0, 175, 0, midi, devKind[0]);
                                double diff = 0;
                                int n = Math.min(out.length, baseline.length);
                                for (int i = 0; i < n; i++)
                                    diff += Math.abs(out[i] - baseline[i]);
                                sb.append(String.format(Locale.ROOT,
                                    "%-5s RMS %.3f pitch %6.1fHz diff %.4f%n",
                                    flag, rmsOf(out),
                                    FaveEngine.analyzeYin(out).avg, diff / n));
                            }
                            renderDialog.onProgress(tests.length + 1,
                                tests.length + 1);
                            renderDialog.finish();
                            final String msg = sb.toString();
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText((devKind[0] == 1 ? "TSURU\n" : devKind[0] == 2 ? "FSynEngine\n" : "Fave\n") + msg);
                            } });
                        } catch (RenderCancelled e) {
                            renderDialog.finish();
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText(Strings.renderCancelled);
                            } });
                        } catch (final Exception e) {
                            renderDialog.finish();
                            runOnUiThread(new Runnable() { public void run() {
                                result.setText(Strings.playFail(e.getMessage()));
                            } });
                        }
                    } }).start();
                }
            }));
        form.addView(btn(en ? "Export These Values as .sde"
                : "この値で.sde書き出し",
            new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        pendingSdeParams = collect.call();
                        createDoc(REQ_SDE_OUT, exportSde().id + ".sde",
                            "application/octet-stream");
                    } catch (Exception e) {
                        result.setText(Strings.sdeExportFail(e.getMessage()));
                    }
                }
            }));
        form.addView(result);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(Strings.devTestGui)
            .setView(scroll)
            .setPositiveButton(Strings.ok, null)
            .create();
        showAnimated(d);
    }

    // ---------- ピアノロール（ルーラー＋再生ヘッド付き） ----------
    class RollView extends View {
        double beatOffset = 0, topMidi = 72;   // 連続オフセット（拍 / MIDI）
        static final int ROWS = 20, BEATS = 12;   // ズーム1倍時の表示範囲
        double zoomX = 1, zoomY = 1;   // ピンチズーム倍率（ZoomMathでクランプ）
        boolean pinching = false, pinchConsumed = false;
        float pinchSpanX, pinchSpanY;
        static final int MODE_NONE = 0, MODE_RULER = 1, MODE_KEYS = 2, MODE_RESIZE = 3,
            MODE_MOVE = 4, MODE_RECT = 5, MODE_GROUP = 6, MODE_PEN = 7, MODE_ERASER = 8;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float downX, downY; long downAt;
        int mode = MODE_NONE;
        boolean dragged = false;
        double startOffset, startTop, startLen;
        Note resizeNote;
        Note moveNote; double moveFromBeat; int moveFromMidi, movePreviewMidi;
        long lastTapAt = 0; Note lastTapNote;
        boolean moveValid = true;
        // ツール状態
        double rectBeatA, rectBeatB, rectMidiA, rectMidiB;
        final Map<Note, double[]> groupOrig = new IdentityHashMap<Note, double[]>();
        boolean groupPushed = false, penPushed = false, eraserPushed = false;
        double lastEraseBeat, lastEraseMidi;
        RollView(Context c) { super(c); }
        float kbW() { return dp(64); }
        float rulerH() { return dp(28); }
        float cellW() { return (getWidth() - kbW()) / BEATS * (float)zoomX; }
        float cellH() { return Math.max(dp(17), (getHeight() - rulerH()) / ROWS) * (float)zoomY; }
        double visibleBeats() { return BEATS / zoomX; }
        double visibleRows() { return Math.max(1, (getHeight() - rulerH()) / cellH()); }
        /** ピンチ中心を固定してズーム（中心下の拍・音程が画面上で動かない） */
        void applyPinch(float focusX, float focusY, double factorX, double factorY) {
            float oldCW = cellW(), oldCH = cellH();
            zoomX = ZoomMath.clampZoom(zoomX * factorX);
            zoomY = ZoomMath.clampZoom(zoomY * factorY);
            beatOffset = ZoomMath.zoomedBeatOffset(beatOffset,
                focusX - kbW(), oldCW, cellW());
            topMidi = ZoomMath.zoomedTopMidi(topMidi,
                focusY - rulerH(), oldCH, cellH(), 36, 112);
            manualScrollAt = System.currentTimeMillis();
            invalidate();
            if (bendLane != null) bendLane.invalidate();
        }
        /**
         * マウスホイール（PC/Waydroid）: Ctrl+ホイールで時間軸ズーム、
         * Alt+ホイールで音程軸ズーム（カーソル位置中心）。
         * 通常ホイールはスクロール（縦=音程、Shift/横ホイール=時間）。
         */
        @Override public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_SCROLL)
                return super.onGenericMotionEvent(e);
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            int meta = e.getMetaState();
            boolean ctrl = (meta & KeyEvent.META_CTRL_MASK) != 0;
            boolean alt = (meta & KeyEvent.META_ALT_MASK) != 0;
            boolean shift = (meta & KeyEvent.META_SHIFT_MASK) != 0;
            double scroll = v != 0 ? v : h;
            if (scroll == 0) return true;
            if (ctrl || alt) {
                double f = ZoomMath.wheelFactor(scroll);
                applyPinch(e.getX(), e.getY(),
                    ctrl ? f : 1.0, alt ? f : 1.0);
                return true;
            }
            manualScrollAt = System.currentTimeMillis();
            if (shift || h != 0) {
                beatOffset = Math.max(0,
                    beatOffset + (h != 0 ? h : v) * 2.0);
            } else {
                topMidi = Math.max(36, Math.min(112, topMidi - v * 2.0));
            }
            invalidate();
            if (bendLane != null) bendLane.invalidate();
            return true;
        }
        /** 2本目が触れたら進行中の1本指操作を安全に中断する */
        void cancelForPinch() {
            if (mode == MODE_MOVE && moveNote != null && dragged) {
                moveNote.beat = moveFromBeat; moveNote.midi = moveFromMidi;
            }
            if (mode == MODE_GROUP) {
                for (Map.Entry<Note, double[]> e : groupOrig.entrySet()) {
                    e.getKey().beat = e.getValue()[0];
                    e.getKey().midi = (int) e.getValue()[1];
                }
                groupOrig.clear();
            }
            if (mode == MODE_RESIZE && resizeNote != null && dragged)
                resizeNote.len = startLen;
            mode = MODE_NONE; moveNote = null; resizeNote = null;
            dragged = false; penPushed = false; eraserPushed = false;
            invalidate();
            if (bendLane != null) bendLane.invalidate();
        }
        float xForBeat(double beat) { return kbW() + (float)(beat - beatOffset) * cellW(); }
        float yForMidi(int midi) {
            return rulerH() + (float)UiMath.midiRowTop(topMidi, midi, cellH());
        }
        double beatAtX(float x) { return beatOffset + (x - kbW()) / cellW(); }
        int midiAtY(float y) { return UiMath.midiAtY(topMidi, y - rulerH(), cellH()); }

        @Override protected void onDraw(Canvas cv) {
            float cw = cellW(), ch = cellH(), rh = rulerH(), kb = kbW();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(darkTheme() ? 0xFF212121
                : themeIndex == 4 ? 0xFFFFFBF2 : 0xFFFFFFFF);
            cv.drawRect(0, 0, getWidth(), getHeight(), paint);
            int mTop = (int)Math.ceil(topMidi);
            // ロール本体の行
            for (int m = mTop; m > topMidi - visibleRows() - 1; m--) {
                float y = yForMidi(m);
                if (y + ch < rh || y > getHeight()) continue;
                // OpenUtau風: 黒鍵行を薄ピンクに色付け
                paint.setColor(darkTheme()
                    ? (UiMath.isBlackKey(m) ? 0xFF3A2A32 : 0xFF424242)
                    : themeIndex == 2
                    ? (UiMath.isBlackKey(m) ? 0xFFE8E8E8 : 0xFFFFFFFF)
                    : (UiMath.isBlackKey(m) ? 0xFFFCE4EC : 0xFFFFFFFF));
                cv.drawRect(kb, Math.max(rh, y), getWidth(), y + ch, paint);
            }
            // 小節ごとの色帯（偶数小節を薄く塗る）
            if (barBands && beatsPerBar > 0) {
                int firstBar = (int) Math.floor(beatOffset / beatsPerBar);
                for (int barIdx = firstBar;
                        barIdx * beatsPerBar <= beatOffset + visibleBeats();
                        barIdx++) {
                    if (((barIdx % 2) + 2) % 2 != 0) continue;
                    float bx = xForBeat(barIdx * (double) beatsPerBar);
                    float bx2 = xForBeat((barIdx + 1) * (double) beatsPerBar);
                    paint.setColor(darkTheme() ? 0x18FFFFFF : 0x12000000);
                    cv.drawRect(Math.max(kb, bx), rh,
                        Math.min(getWidth(), bx2), getHeight(), paint);
                }
            }
            // 縦グリッド（スナップ単位の細線＋拍線＋小節線太め）
            int bStart = (int)Math.floor(beatOffset);
            if (snapGrid > 0 && snapGrid < 1) {
                paint.setColor(0xFFF0F0F0); paint.setStrokeWidth(1);
                double gStart = Math.floor(beatOffset / snapGrid) * snapGrid;
                for (double g = gStart; g <= beatOffset + visibleBeats(); g += snapGrid) {
                    if (Math.abs(g - Math.round(g)) < 1e-9) continue;  // 拍線と重複
                    float x = xForBeat(g);
                    if (x < kb || x > getWidth()) continue;
                    cv.drawLine(x, rh, x, getHeight(), paint);
                }
            }
            for (int b = bStart; b <= beatOffset + visibleBeats(); b++) {
                float x = xForBeat(b);
                if (x < kb || x > getWidth()) continue;
                boolean bar = ((b % beatsPerBar) + beatsPerBar) % beatsPerBar == 0;
                paint.setColor(bar ? 0xFF999999 : 0xFFDDDDDD);
                paint.setStrokeWidth(bar ? 2 : 1);
                cv.drawLine(x, rh, x, getHeight(), paint);
            }
            // 横グリッド
            paint.setColor(0xFFCCCCCC); paint.setStrokeWidth(1);
            for (int m = mTop; m > topMidi - visibleRows() - 1; m--) {
                float y = yForMidi(m) + ch;
                if (y < rh || y > getHeight()) continue;
                cv.drawLine(kb, y, getWidth(), y, paint);
            }
            // ノート＋右端ハンドル
            for (Note n : notes) {
                float x = xForBeat(n.beat), y = yForMidi(n.midi);
                float w = (float)n.len * cw;
                if (x + w < kb || x > getWidth() || y + ch < rh || y > getHeight()) continue;
                int baseColor = noteColorMode == 3
                    ? Beta2.phraseColor(phraseIdOf(n))
                    : noteColorMode == 1
                    ? Beta.noteColor(n.midi, n.len, 0)
                    : noteColorMode == 2
                    ? Beta.noteColor(n.midi, n.len, 1)
                    : noteColorTheme == 1
                    ? (n.midi % 2 == 0 ? 0xFFE91E63 : 0xFF9C27B0)
                    : noteColorTheme == 2
                    ? (n.midi % 2 == 0 ? 0xFF43A047 : 0xFFFB8C00)
                    : 0xFF4A90D9;
                // 再生中、ヘッドが通過しているノートは赤く光らせる
                boolean sounding = playing && !scrubbing
                    && playheadBeat >= n.beat
                    && playheadBeat < n.beat + n.len;
                if (sounding) {
                    float pulse = 0.75f + 0.25f * (float) Math.sin(
                        System.currentTimeMillis() / 90.0);
                    for (int g = 3; g >= 1; g--) {
                        paint.setColor(android.graphics.Color.argb(
                            (int) (46 * pulse) / g, 255, 40, 40));
                        float pad = dp(2 + g * 2);
                        cv.drawRoundRect(new RectF(x + 1 - pad, y + 1 - pad,
                            x + w - 1 + pad, y + ch - 1 + pad),
                            6 + pad, 6 + pad, paint);
                    }
                }
                paint.setColor(n == moveNote && dragged && !moveValid ? 0x88E53935
                    : sounding ? 0xFFFF2222
                    : multiSelection.contains(n) ? 0xFF7B1FA2
                    : n == selected ? 0xFFFF8A3D : baseColor);
                RectF rect = new RectF(x + 1, y + 1, x + w - 1, y + ch - 1);
                cv.drawRoundRect(rect, 6, 6, paint);
                if (sounding) {
                    // 発光っぽい白い芯と赤い縁
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(2));
                    paint.setColor(0xFFFF8A80);
                    cv.drawRoundRect(rect, 6, 6, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0x66FFFFFF);
                    cv.drawRoundRect(new RectF(x + 2, y + 2,
                        x + w - 2, y + Math.max(3, ch * 0.38f)), 5, 5, paint);
                }
                // 歌詞はノートの中に描く（v2.4.0）。短いノートでは
                // ノート幅に収まるよう文字を縮め、はみ出しはクリップ。
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                float lyricSize = (float)(Math.max(dp(11),
                    Math.min(dp(15), ch * 0.85f)) * lyricTextScale);
                paint.setTextSize(lyricSize);
                float lyricW = paint.measureText(n.lyric);
                float availW = Math.max(dp(8), w - dp(14));
                if (lyricW > availW && lyricW > 0) {
                    lyricSize = Math.max(dp(7), lyricSize * availW / lyricW);
                    paint.setTextSize(lyricSize);
                }
                paint.setColor(0xFFFFFFFF);
                paint.setShadowLayer(dp(1), 0, dp(1), 0x88000000);
                cv.save();
                cv.clipRect(x + 1, y + 1, x + w - 1, y + ch - 1);
                cv.drawText(n.lyric, x + dp(5),
                    y + ch / 2f + lyricSize * 0.36f, paint);
                cv.restore();
                paint.clearShadowLayer();
                paint.setTypeface(Typeface.DEFAULT);
                // ハンドル（右端グリップ）
                float hx = x + w - dp(8);
                paint.setColor(n == resizeNote ? 0xFFE91E63 : 0x66000000);
                cv.drawRoundRect(new RectF(hx, y + 2, x + w - 2, y + ch - 2), 4, 4, paint);
                paint.setColor(0xFFFFFFFF); paint.setStrokeWidth(2);
                float gy1 = y + ch * 0.3f, gy2 = y + ch * 0.7f;
                cv.drawLine(hx + dp(2), gy1, hx + dp(2), gy2, paint);
                cv.drawLine(hx + dp(5), gy1, hx + dp(5), gy2, paint);
                if (!n.bend.isEmpty() || n.vibrato.on) {
                    paint.setColor(0xFFE91E63);
                    cv.drawCircle(x + dp(5), y + dp(5), dp(3), paint);
                }
            }
            // 実効ピッチカーブ（音程＋ベンド＋ビブラート＋ポルタメント）を
            // ノートに重ねて、実際の音程の高さに沿う線で描く
            if (showPitchCurve && !notes.isEmpty()) {
                List<Note> sorted = new ArrayList<Note>(notes);
                Collections.sort(sorted, new Comparator<Note>() {
                    public int compare(Note a, Note b) {
                        return Double.compare(a.beat, b.beat);
                    }
                });
                cv.save();
                cv.clipRect(kb, rh, getWidth(), getHeight());
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setStrokeCap(Paint.Cap.ROUND);
                double spb = 60.0 / bpm();
                Note prev = null;
                for (Note n : sorted) {
                    double prevMidi = Double.NaN, portMs = 0;
                    if (prev != null
                            && Math.abs(prev.beat + prev.len - n.beat) < 0.001
                            && prev.midi != n.midi) {
                        prevMidi = prev.midi;
                        portMs = Double.isNaN(n.portamentoMs)
                            ? portamentoMs : n.portamentoMs;
                    }
                    paint.setColor(n == selected ? 0xFFE91E63 : 0xFF1565C0);
                    Path path = new Path();
                    int steps = Math.max(16, (int) (n.len * 48));
                    for (int i = 0; i <= steps; i++) {
                        double ratio = (double) i / steps;
                        double effMidi = PitchCurve.effectiveMidi(n.midi, n.bend,
                            n.vibrato, ratio, n.len * spb, prevMidi, portMs);
                        float x = xForBeat(n.beat + ratio * n.len);
                        float y = rh + (float) ((topMidi - effMidi) * ch) + ch / 2f;
                        if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                    }
                    cv.drawPath(path, paint);
                    prev = n;
                }
                paint.setStyle(Paint.Style.FILL);
                cv.restore();
            }
            // 選択ツール矩形
            if (mode == MODE_RECT && dragged) {
                float rx1 = xForBeat(Math.min(rectBeatA, rectBeatB));
                float rx2 = xForBeat(Math.max(rectBeatA, rectBeatB));
                float ry1 = rh + (float)((topMidi - Math.max(rectMidiA, rectMidiB)) * ch) + ch / 2f;
                float ry2 = rh + (float)((topMidi - Math.min(rectMidiA, rectMidiB)) * ch) + ch / 2f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x336200EE);
                cv.drawRect(rx1, ry1, rx2, ry2, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFF6200EE); paint.setStrokeWidth(2);
                cv.drawRect(rx1, ry1, rx2, ry2, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            // 再生ヘッド縦線（停止中も表示）
            float phx = xForBeat(playheadBeat);
            if (phx >= kb && phx <= getWidth()) {
                paint.setColor(0xFFE91E63); paint.setStrokeWidth(3);
                cv.drawLine(phx, rh, phx, getHeight(), paint);
            }
            // ピアノ鍵盤（左列、OpenUtau風ピンク）
            paint.setColor(darkTheme() ? 0xFF424242
                : themeIndex == 2 ? 0xFFFFFFFF
                : themeIndex == 4 ? 0xFFF7EEDD : 0xFFFFF0F5);
            cv.drawRect(0, rh, kb, getHeight(), paint);
            for (int m = mTop; m > topMidi - visibleRows() - 1; m--) {
                float y = yForMidi(m);
                if (y + ch < rh || y > getHeight()) continue;
                if (UiMath.isBlackKey(m)) {
                    paint.setColor(themeIndex == 2 ? 0xFF333333
                        : themeIndex == 4 ? 0xFF8D7B68 : 0xFFF48FB1);
                    cv.drawRect(0, y, kb * 0.62f, y + ch, paint);
                } else {
                    paint.setColor(0xFFBBBBBB); paint.setStrokeWidth(1);
                    cv.drawLine(0, y + ch, kb, y + ch, paint);
                    if (!showNoteNames) continue;
                    String name = Voicebank.noteName(m);
                    boolean isC = ((m % 12) + 12) % 12 == 0;
                    paint.setColor(isC ? themeAccentColor() : 0xFF888888);
                    paint.setTextSize(Math.min(dp(12), ch * 0.65f));
                    paint.setTypeface(isC ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    float tw = paint.measureText(name);
                    cv.drawText(name, Math.max(dp(2), kb - tw - dp(5)), y + ch * 0.72f, paint);
                    paint.setTypeface(Typeface.DEFAULT);
                }
            }
            paint.setColor(0xFF999999); paint.setStrokeWidth(2);
            cv.drawLine(kb, rh, kb, getHeight(), paint);
            // ルーラー（小節番号、太め帯）
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(themeIndex == 4 ? 0xFFF3E9D8 : 0xFFF3E5F5);
            cv.drawRect(0, 0, getWidth(), rh, paint);
            paint.setColor(themeIndex == 4 ? 0xFFEADFC8 : 0xFFE1BEE7);
            cv.drawRect(0, 0, kb, rh, paint);
            paint.setTextSize(dp(12));
            for (int b = bStart; b <= beatOffset + visibleBeats(); b++) {
                float x = xForBeat(b);
                if (x < kb || x > getWidth()) continue;
                boolean bar = ((b % beatsPerBar) + beatsPerBar) % beatsPerBar == 0;
                paint.setColor(bar ? 0xFF6A1B9A : 0xFFB39DDB);
                paint.setStrokeWidth(bar ? 2 : 1);
                cv.drawLine(x, bar ? rh * 0.35f : rh * 0.65f, x, rh, paint);
                if (bar && showBarNumbers) {
                    paint.setColor(0xFF4A148C);
                    cv.drawText(String.valueOf(b / beatsPerBar + 1), x + dp(4), rh * 0.42f, paint);
                }
            }
            paint.setColor(0xFFCE93D8); paint.setStrokeWidth(1);
            cv.drawLine(0, rh, getWidth(), rh, paint);
            // 再生ヘッド三角マーカー
            if (phx >= kb - dp(8) && phx <= getWidth() + dp(8)) {
                Path tri = new Path();
                tri.moveTo(phx - dp(8), rh - dp(14));
                tri.lineTo(phx + dp(8), rh - dp(14));
                tri.lineTo(phx, rh);
                tri.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFE91E63);
                cv.drawPath(tri, paint);
            }
        }

        Note handleHit(float x, float y) {
            float cw = cellW(), ch = cellH();
            for (int i = notes.size() - 1; i >= 0; i--) {
                Note n = notes.get(i);
                float nx = xForBeat(n.beat), nw = (float)n.len * cw, ny = yForMidi(n.midi);
                if (x >= nx + nw - dp(16) && x <= nx + nw + dp(6)
                        && y >= ny && y < ny + ch) return n;
            }
            return null;
        }

        Note noteHit(float x, float y) {
            float cw = cellW(), ch = cellH();
            for (int i = notes.size() - 1; i >= 0; i--) {
                Note n = notes.get(i);
                float nx = xForBeat(n.beat), nw = (float)n.len * cw, ny = yForMidi(n.midi);
                if (x >= nx && x < nx + nw && y >= ny && y < ny + ch) return n;
            }
            return null;
        }

        double contMidiAt(float y) {
            return ToolMath.continuousMidiAtY(topMidi, y - rulerH(), cellH());
        }
        void penDraw(float x, float y) {
            double beat = beatAtX(x);
            Note target = null;
            for (Note n : notes)
                if (beat >= n.beat && beat <= n.beat + n.len) target = n;
            if (target == null) return;
            if (!penPushed) { pushHistory(); penPushed = true; }
            selected = target;
            double ratio = Math.max(0, Math.min(1, (beat - target.beat) / target.len));
            double cents = ToolMath.penCents(contMidiAt(y), target.midi);
            if (Math.abs(cents) < 6) cents = 0;
            for (Iterator<PitchCurve.BendPoint> it = target.bend.iterator(); it.hasNext();) {
                if (Math.abs(it.next().ratio - ratio) < 0.03) it.remove();
            }
            target.bend.add(new PitchCurve.BendPoint(ratio, Math.round(cents)));
            Collections.sort(target.bend, new Comparator<PitchCurve.BendPoint>() {
                public int compare(PitchCurve.BendPoint a, PitchCurve.BendPoint b) {
                    return Double.compare(a.ratio, b.ratio);
                }
            });
            syncFields(); invalidate();
            if (bendLane != null) bendLane.invalidate();
        }
        void eraseStroke(float x, float y, boolean first) {
            double beat = beatAtX(x), midi = contMidiAt(y);
            List<Note> hit = new ArrayList<Note>();
            for (Note n : notes) {
                boolean h = first
                    ? ToolMath.eraserHits(n.beat, n.len, n.midi, beat, midi)
                    : ToolMath.eraserStrokeHits(n.beat, n.len, n.midi,
                        lastEraseBeat, lastEraseMidi, beat, midi);
                if (h) hit.add(n);
            }
            lastEraseBeat = beat; lastEraseMidi = midi;
            if (hit.isEmpty()) return;
            if (!eraserPushed) { pushHistory(); eraserPushed = true; }
            notes.removeAll(hit);
            multiSelection.removeAll(hit);
            if (hit.contains(selected)) selected = null;
            syncFields(); invalidate();
            if (bendLane != null) bendLane.invalidate();
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            float rh = rulerH(), kb = kbW();
            float x = ev.getX(), y = ev.getY();
            int act = ev.getActionMasked();
            // ---- 2本指ピンチズーム ----
            if (act == MotionEvent.ACTION_POINTER_DOWN && ev.getPointerCount() >= 2) {
                cancelForPinch();
                pinching = true; pinchConsumed = true;
                pinchSpanX = Math.abs(ev.getX(0) - ev.getX(1));
                pinchSpanY = Math.abs(ev.getY(0) - ev.getY(1));
                return true;
            }
            if (pinching) {
                if (act == MotionEvent.ACTION_MOVE && ev.getPointerCount() >= 2) {
                    float spanX = Math.abs(ev.getX(0) - ev.getX(1));
                    float spanY = Math.abs(ev.getY(0) - ev.getY(1));
                    float fx = (ev.getX(0) + ev.getX(1)) / 2f;
                    float fy = (ev.getY(0) + ev.getY(1)) / 2f;
                    double factorX = ZoomMath.axisFactor(pinchSpanX, spanX, dp(24));
                    double factorY = ZoomMath.axisFactor(pinchSpanY, spanY, dp(24));
                    // 中心が鍵盤/ルーラー上でもロール内として扱う
                    applyPinch(Math.max(kb, fx), Math.max(rh, fy), factorX, factorY);
                    pinchSpanX = spanX; pinchSpanY = spanY;
                } else if (act == MotionEvent.ACTION_POINTER_UP
                        || act == MotionEvent.ACTION_UP
                        || act == MotionEvent.ACTION_CANCEL) {
                    pinching = false;   // 残った指のUPまで pinchConsumed で無効化
                }
                return true;
            }
            if (pinchConsumed) {
                if (act == MotionEvent.ACTION_UP
                        || act == MotionEvent.ACTION_CANCEL)
                    pinchConsumed = false;
                return true;
            }
            switch (act) {
                case MotionEvent.ACTION_DOWN:
                    downX = x; downY = y; downAt = System.currentTimeMillis();
                    dragged = false;
                    if (y < rh && x >= kb) {
                        mode = MODE_RULER; startOffset = beatOffset;
                    } else if (x < kb && y >= rh) {
                        mode = MODE_KEYS; startTop = topMidi;
                    } else if (y >= rh && x >= kb && currentTool == TOOL_SELECT) {
                        Note body = noteHit(x, y);
                        if (body != null && (multiSelection.contains(body)
                                || multiSelection.isEmpty())) {
                            if (multiSelection.isEmpty()) multiSelection.add(body);
                            selected = body; syncFields();
                            mode = MODE_GROUP; groupPushed = false;
                            groupOrig.clear();
                            for (Note n : multiSelection)
                                groupOrig.put(n, new double[]{n.beat, n.midi});
                            invalidate();
                        } else {
                            mode = MODE_RECT;
                            rectBeatA = rectBeatB = beatAtX(x);
                            rectMidiA = rectMidiB = contMidiAt(y);
                        }
                    } else if (y >= rh && x >= kb && currentTool == TOOL_PEN) {
                        mode = MODE_PEN; penPushed = false;
                        penDraw(x, y);
                    } else if (y >= rh && x >= kb && currentTool == TOOL_ERASER) {
                        mode = MODE_ERASER; eraserPushed = false;
                        eraseStroke(x, y, true);
                    } else if (y >= rh && x >= kb) {
                        Note hit = handleHit(x, y);
                        if (hit != null) {
                            mode = MODE_RESIZE; resizeNote = hit; startLen = hit.len;
                            selected = hit; syncFields(); invalidate();
                            if (bendLane != null) bendLane.invalidate();
                        } else {
                            Note body = noteHit(x, y);
                            if (body != null) {
                                mode = MODE_MOVE; moveNote = body;
                                moveFromBeat = body.beat; moveFromMidi = body.midi;
                                movePreviewMidi = body.midi; moveValid = true;
                                selected = body; syncFields(); invalidate();
                                if (bendLane != null) bendLane.invalidate();
                            } else mode = MODE_NONE;
                        }
                    } else mode = MODE_NONE;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (mode == MODE_RECT) {
                        if (Math.abs(x - downX) > dp(6) || Math.abs(y - downY) > dp(6))
                            dragged = true;
                        rectBeatB = beatAtX(x);
                        rectMidiB = contMidiAt(y);
                        invalidate();
                    } else if (mode == MODE_GROUP) {
                        if (!dragged && (Math.abs(x - downX) > dp(8)
                                || Math.abs(y - downY) > dp(8))) dragged = true;
                        if (dragged) {
                            double rawDBeat = (x - downX) / cellW();
                            double dBeat = snapGrid > 0
                                ? Math.round(rawDBeat / snapGrid) * snapGrid
                                : Math.round(rawDBeat * 100) / 100.0;
                            int dMidi = -(int) Math.round((y - downY) / cellH());
                            Set<Integer> moving = new HashSet<Integer>();
                            for (Note n : groupOrig.keySet()) moving.add(notes.indexOf(n));
                            // 判定は元の位置基準: 一旦戻してから検証
                            Map<Note, double[]> cur = new IdentityHashMap<Note, double[]>();
                            for (Note n : groupOrig.keySet()) {
                                cur.put(n, new double[]{n.beat, n.midi});
                                double[] o = groupOrig.get(n);
                                n.beat = o[0]; n.midi = (int) o[1];
                            }
                            boolean valid = ToolMath.groupMoveValid(
                                noteSpansMidi(), moving, dBeat, dMidi);
                            if (valid) {
                                if (!groupPushed && (dBeat != 0 || dMidi != 0)) {
                                    pushHistory(); groupPushed = true;
                                }
                                for (Note n : groupOrig.keySet()) {
                                    double[] o = groupOrig.get(n);
                                    n.beat = o[0] + dBeat;
                                    n.midi = (int) o[1] + dMidi;
                                }
                                moveValid = true;
                            } else {
                                for (Note n : groupOrig.keySet()) {
                                    double[] c = cur.get(n);
                                    n.beat = c[0]; n.midi = (int) c[1];
                                }
                                moveValid = false;
                            }
                            invalidate();
                            if (bendLane != null) bendLane.invalidate();
                        }
                    } else if (mode == MODE_PEN) {
                        penDraw(x, y);
                    } else if (mode == MODE_ERASER) {
                        eraseStroke(x, y, false);
                    } else if (mode == MODE_RULER) {
                        if (Math.abs(x - downX) > dp(8)) dragged = true;
                        if (dragged) {
                            beatOffset = UiMath.scrollOffset(startOffset, x - downX, cellW());
                            manualScrollAt = System.currentTimeMillis();
                            invalidate();
                            if (bendLane != null) bendLane.invalidate();
                        }
                    } else if (mode == MODE_KEYS) {
                        if (Math.abs(y - downY) > dp(6)) dragged = true;
                        if (dragged) {
                            topMidi = UiMath.rangeTop(startTop, y - downY, cellH(), 36, 112);
                            invalidate();
                        }
                    } else if (mode == MODE_MOVE && moveNote != null) {
                        if (!dragged && (Math.abs(x - downX) > dp(8)
                                || Math.abs(y - downY) > dp(8))) dragged = true;
                        if (dragged) {
                            moveNote.beat = UiMath.movedBeat(
                                moveFromBeat, x - downX, cellW(), snapGrid);
                            moveNote.midi = UiMath.movedMidi(
                                moveFromMidi, y - downY, cellH(), 24, 108);
                            moveValid = !overlapsOthers(moveNote, moveNote.beat, moveNote.len);
                            if (moveNote.midi != movePreviewMidi) {
                                movePreviewMidi = moveNote.midi;
                                previewSine(moveNote.midi);
                            }
                            invalidate();
                            if (bendLane != null) bendLane.invalidate();
                        }
                    } else if (mode == MODE_RESIZE && resizeNote != null) {
                        double newLen = clampLenFor(resizeNote, UiMath.resizedLength(
                            startLen, x - downX, cellW(), snapGrid, 0.25));
                        if (!dragged && newLen != resizeNote.len) {
                            pushHistory();   // 1ドラッグ=1回分
                            dragged = true;
                        }
                        resizeNote.len = newLen;
                        invalidate();
                        if (bendLane != null) bendLane.invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (mode == MODE_RECT) {
                        if (dragged) {
                            List<Integer> idx = ToolMath.rectSelect(noteSpansMidi(),
                                rectBeatA, rectBeatB, rectMidiA, rectMidiB);
                            multiSelection.clear();
                            for (int i : idx) multiSelection.add(notes.get(i));
                            selected = idx.isEmpty() ? null : notes.get(idx.get(0));
                            syncFields();
                            setStatus(Strings.selectedCount(multiSelection.size()));
                        } else {
                            Note body = noteHit(x, y);
                            multiSelection.clear();
                            selected = body;
                            if (body != null) multiSelection.add(body);
                            syncFields();
                        }
                        mode = MODE_NONE; invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        return true;
                    }
                    if (mode == MODE_GROUP) {
                        if (!dragged) {
                            Note body = noteHit(x, y);
                            if (body != null) {
                                multiSelection.clear();
                                multiSelection.add(body);
                                selected = body; syncFields();
                            }
                        } else if (!moveValid) {
                            setStatus(Strings.overlapReverted);
                        } else {
                            setStatus(Strings.selectedCount(multiSelection.size()));
                        }
                        groupOrig.clear();
                        mode = MODE_NONE; invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        return true;
                    }
                    if (mode == MODE_PEN || mode == MODE_ERASER) {
                        mode = MODE_NONE; penPushed = false; eraserPushed = false;
                        invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        return true;
                    }
                    if (mode == MODE_RULER) {
                        if (!dragged) seekToBeat(Math.max(0, beatAtX(x)));
                        mode = MODE_NONE;
                        return true;
                    }
                    if (mode == MODE_KEYS) {
                        if (!dragged) previewSine(midiAtY(y));
                        mode = MODE_NONE;
                        return true;
                    }
                    if (mode == MODE_RESIZE) {
                        resizeNote = null; mode = MODE_NONE;
                        invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        return true;
                    }
                    if (mode == MODE_MOVE && moveNote != null) {
                        Note n = moveNote;
                        mode = MODE_NONE; moveNote = null;
                        if (!dragged) {
                            long now = System.currentTimeMillis();
                            if (now - downAt > 500) {
                                // 長押しはプロパティ（ダブルタップとは競合させない）
                                lastTapNote = null;
                                showNoteProperties();
                            } else if (lastTapNote == n && now - lastTapAt < 350) {
                                // ダブルタップで歌詞選択
                                lastTapNote = null;
                                showLyricPicker(n);
                            } else {
                                lastTapAt = now; lastTapNote = n;
                            }
                        } else if (!moveValid) {
                            n.beat = moveFromBeat; n.midi = moveFromMidi;
                            setStatus(Strings.overlapReverted);
                        } else if (n.beat != moveFromBeat || n.midi != moveFromMidi) {
                            // 1ドラッグ=履歴1回分（元の状態を積んでから確定位置へ）
                            double fb = n.beat; int fm = n.midi;
                            n.beat = moveFromBeat; n.midi = moveFromMidi;
                            pushHistory();
                            n.beat = fb; n.midi = fm;
                        }
                        invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        return true;
                    }
                    if (x < kb || y < rh) return true;
                    if (Math.abs(x - downX) > dp(24) || Math.abs(y - downY) > dp(24))
                        return true;
                    double beatF = beatAtX(x);
                    int midi = midiAtY(y);
                    if (beatF < 0 || midi < 24 || midi > 108) return true;
                    boolean longPress = System.currentTimeMillis() - downAt > 500;
                    if (!longPress) {
                        double beat = UiMath.snapBeat(beatF, snapGrid);
                        if (NoteLayout.overlaps(beat, 1, spans(), -1)) {
                            setStatus(Strings.overlapBlocked);
                            return true;
                        }
                        pushHistory();
                        String lyric = Lyrics.convertLyric(
                            lyricField.getText().toString(), lyricRomaji);
                        Note n = new Note(beat, midi,
                            lyric.isEmpty() ? "あ" : lyric);
                        n.flags = flagsField.getText().toString().trim();
                        notes.add(n); selected = n;
                        syncFields(); invalidate();
                        if (bendLane != null) bendLane.invalidate();
                        previewSine(midi);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (mode == MODE_GROUP) {
                        for (Map.Entry<Note, double[]> e : groupOrig.entrySet()) {
                            e.getKey().beat = e.getValue()[0];
                            e.getKey().midi = (int) e.getValue()[1];
                        }
                        groupOrig.clear();
                    }
                    if (mode == MODE_MOVE && moveNote != null && dragged) {
                        moveNote.beat = moveFromBeat; moveNote.midi = moveFromMidi;
                    }
                    mode = MODE_NONE; resizeNote = null; moveNote = null;
                    invalidate();
                    if (bendLane != null) bendLane.invalidate();
                    return true;
            }
            return true;
        }
    }

    // ---------- ピッチベンドレーン ----------
    void resetBend() {
        if (selected == null) { setStatus(Strings.selectNote); return; }
        if (!selected.bend.isEmpty()) pushHistory();
        selected.bend.clear();
        if (bendLane != null) bendLane.invalidate();
        if (roll != null) roll.invalidate();
        setStatus(Strings.bendResetDone);
    }
    /** 隣接する前ノートとの音程差（cent）。無ければ0。 */
    double portFromCents(Note n) {
        Note prev = null;
        for (Note o : notes) {
            if (o == n) continue;
            if (o.beat + o.len <= n.beat + 0.001
                    && (prev == null || o.beat > prev.beat)) prev = o;
        }
        if (prev == null || Math.abs(prev.beat + prev.len - n.beat) >= 0.001)
            return 0;
        return (prev.midi - n.midi) * 100.0;
    }
    double portMsFor(Note n) {
        return Double.isNaN(n.portamentoMs) ? portamentoMs : n.portamentoMs;
    }
    class BendLaneView extends View {
        int rangeCents = 200;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        BendLaneView(Context c) { super(c); }
        float xForBeat(double beat) { return roll.kbW() + (float)(beat - roll.beatOffset) * roll.cellW(); }
        boolean strokePushed = false;
        boolean pinching = false, pinchConsumed = false;
        float pinchSpanX;
        Note strokeTarget;
        java.util.List<PitchCurve.BendPoint> strokeBackup;
        float yForCents(double cents) {
            return getHeight() / 2f - (float)(cents / rangeCents) * (getHeight() / 2f - dp(4));
        }
        /** ベンドレーンでもCtrl+ホイールで時間軸ズーム（カーソル中心） */
        @Override public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_SCROLL)
                return super.onGenericMotionEvent(e);
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            double scroll = v != 0 ? v : h;
            if (scroll == 0) return true;
            int meta = e.getMetaState();
            if ((meta & KeyEvent.META_CTRL_MASK) != 0) {
                roll.applyPinch(e.getX(), roll.rulerH(),
                    ZoomMath.wheelFactor(scroll), 1.0);
            } else {
                manualScrollAt = System.currentTimeMillis();
                roll.beatOffset = Math.max(0,
                    roll.beatOffset + scroll * 2.0);
                roll.invalidate();
                invalidate();
            }
            return true;
        }
        @Override protected void onDraw(Canvas cv) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(darkTheme() ? 0xFF303030 : 0xFFFAFAFA);
            cv.drawRect(0, 0, getWidth(), getHeight(), paint);
            if (laneMode != 1) { drawValueLane(cv); return; }
            for (int b = (int)Math.floor(roll.beatOffset); b <= roll.beatOffset + roll.visibleBeats(); b++) {
                float x = xForBeat(b);
                if (x < roll.kbW() || x > getWidth()) continue;
                boolean bar = ((b % beatsPerBar) + beatsPerBar) % beatsPerBar == 0;
                paint.setColor(bar ? 0xFFCCCCCC : 0xFFEEEEEE);
                paint.setStrokeWidth(1);
                cv.drawLine(x, 0, x, getHeight(), paint);
            }
            // ±range / 0 ライン
            paint.setTextSize(dp(10));
            double[] lines = {rangeCents, rangeCents / 2.0, 0, -rangeCents / 2.0, -rangeCents};
            for (double c : lines) {
                float y = yForCents(c);
                paint.setColor(c == 0 ? 0xFF9E9E9E : 0xFFE0E0E0);
                paint.setStrokeWidth(c == 0 ? 2 : 1);
                cv.drawLine(roll.kbW(), y, getWidth(), y, paint);
                paint.setColor(0xFF666666);
                String lab = (c > 0 ? "+" : "") + (int)c;
                float ly = Math.max(dp(11),
                    Math.min(getHeight() - dp(3), y + dp(3)));
                cv.drawText(lab, roll.kbW() - paint.measureText(lab) - dp(5),
                    ly, paint);
            }
            // ノート区間
            for (Note n : notes) {
                float x1 = xForBeat(n.beat), x2 = xForBeat(n.beat + n.len);
                if (x2 < 0 || x1 > getWidth()) continue;
                paint.setColor(n == selected ? 0x33FF8A3D : 0x224A90D9);
                cv.drawRect(x1, 0, x2, getHeight(), paint);
            }
            // 選択ノートのベンドカーブ（ビブラート合成込みの実効カーブは点線風に薄く）
            if (selected != null) {
                Note n = selected;
                double noteSec = n.len * 60.0 / bpm();
                Path curve = new Path();
                Path eff = new Path();
                int steps = Math.max(16, (int)(n.len * 32));
                for (int i = 0; i <= steps; i++) {
                    double ratio = (double)i / steps;
                    float x = xForBeat(n.beat + ratio * n.len);
                    float y = yForCents(PitchCurve.bendCentsAt(n.bend, ratio));
                    if (i == 0) curve.moveTo(x, y); else curve.lineTo(x, y);
                    float ye = yForCents(PitchCurve.centsAt(n.bend, n.vibrato, ratio,
                        noteSec, portFromCents(n), portMsFor(n)));
                    if (i == 0) eff.moveTo(x, ye); else eff.lineTo(x, ye);
                }
                // 実効カーブ（ベンド＋ビブラート＋ポルタメント）は常に薄ピンク
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0x99E91E63); paint.setStrokeWidth(2);
                cv.drawPath(eff, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFF6200EE); paint.setStrokeWidth(3);
                cv.drawPath(curve, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF6200EE);
                for (PitchCurve.BendPoint p : n.bend) {
                    cv.drawCircle(xForBeat(n.beat + p.ratio * n.len), yForCents(p.cents), dp(4), paint);
                }
            } else {
                paint.setColor(0xFFAAAAAA); paint.setTextSize(dp(12));
                cv.drawText(Strings.bendLaneHint, roll.kbW() + dp(8), getHeight() / 2f, paint);
            }
            // 再生ヘッド
            float hx = xForBeat(playheadBeat);
            if (hx >= 0 && hx <= getWidth()) {
                paint.setColor(0xFFE91E63); paint.setStrokeWidth(2);
                cv.drawLine(hx, 0, hx, getHeight(), paint);
            }
        }
        void drawValueLane(Canvas cv) {
            double max = laneMode == 0 ? Playback.DYN_MAX : Playback.VEL_MAX;
            double def = 100;
            for (int b = (int)Math.floor(roll.beatOffset);
                    b <= roll.beatOffset + roll.visibleBeats(); b++) {
                float x = xForBeat(b);
                if (x < roll.kbW() || x > getWidth()) continue;
                boolean bar = ((b % beatsPerBar) + beatsPerBar) % beatsPerBar == 0;
                paint.setColor(bar ? 0xFFCCCCCC : 0xFFEEEEEE);
                paint.setStrokeWidth(1);
                cv.drawLine(x, 0, x, getHeight(), paint);
            }
            float defY = (float) Playback.laneYFromValue(def, getHeight(), max);
            paint.setColor(0xFF9E9E9E); paint.setStrokeWidth(1);
            cv.drawLine(roll.kbW(), defY, getWidth(), defY, paint);
            paint.setColor(0xFF888888); paint.setTextSize(dp(10));
            String laneLab = laneMode == 0 ? "DYN" : "VEL";
            cv.drawText(laneLab, roll.kbW() - paint.measureText(laneLab) - dp(5),
                dp(13), paint);
            for (Note n : notes) {
                float x1 = xForBeat(n.beat), x2 = xForBeat(n.beat + n.len);
                if (x2 < roll.kbW() || x1 > getWidth()) continue;
                double value = laneMode == 0
                    ? (Double.isNaN(n.intensity) ? def : n.intensity)
                    : (Double.isNaN(n.velocity) ? def : n.velocity);
                float y = (float) Playback.laneYFromValue(value, getHeight(), max);
                paint.setColor(n == selected ? 0xFFE91E63 : 0xFF4A90D9);
                cv.drawRect(x1 + 1, y, x2 - 1, getHeight(), paint);
                paint.setColor(0xFFFFFFFF);
                cv.drawCircle((x1 + x2) / 2, y, dp(4), paint);
            }
            float hx = xForBeat(playheadBeat);
            if (hx >= 0 && hx <= getWidth()) {
                paint.setColor(0xFFE91E63); paint.setStrokeWidth(2);
                cv.drawLine(hx, 0, hx, getHeight(), paint);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            // ---- 2本指ピンチで横ズーム（描きかけのベンドは戻す） ----
            if (act == MotionEvent.ACTION_POINTER_DOWN && ev.getPointerCount() >= 2) {
                if (strokeTarget != null && strokeBackup != null) {
                    strokeTarget.bend.clear();
                    strokeTarget.bend.addAll(strokeBackup);
                }
                strokePushed = false; strokeTarget = null; strokeBackup = null;
                pinching = true; pinchConsumed = true;
                pinchSpanX = Math.abs(ev.getX(0) - ev.getX(1));
                invalidate(); roll.invalidate();
                return true;
            }
            if (pinching) {
                if (act == MotionEvent.ACTION_MOVE && ev.getPointerCount() >= 2) {
                    float spanX = Math.abs(ev.getX(0) - ev.getX(1));
                    float fx = (ev.getX(0) + ev.getX(1)) / 2f;
                    double factorX = ZoomMath.axisFactor(pinchSpanX, spanX, dp(24));
                    roll.applyPinch(Math.max(roll.kbW(), fx),
                        roll.rulerH() + roll.getHeight() / 2f, factorX, 1.0);
                    pinchSpanX = spanX;
                } else if (act == MotionEvent.ACTION_POINTER_UP
                        || act == MotionEvent.ACTION_UP
                        || act == MotionEvent.ACTION_CANCEL) {
                    pinching = false;
                }
                return true;
            }
            if (pinchConsumed) {
                if (act == MotionEvent.ACTION_UP
                        || act == MotionEvent.ACTION_CANCEL)
                    pinchConsumed = false;
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                strokePushed = false; strokeTarget = null; strokeBackup = null;
                return true;
            }
            if (act != MotionEvent.ACTION_DOWN
                    && act != MotionEvent.ACTION_MOVE) return true;
            if (act == MotionEvent.ACTION_DOWN) {
                strokeTarget = null; strokeBackup = null;
            }
            double beat = roll.beatOffset + (ev.getX() - roll.kbW()) / roll.cellW();
            Note target = selected;
            if (target == null || beat < target.beat || beat > target.beat + target.len) {
                Note found = null;
                for (Note n : notes) if (beat >= n.beat && beat <= n.beat + n.len) found = n;
                if (found != null) { target = found; selected = found; syncFields(); roll.invalidate(); }
            }
            if (target == null) { setStatus(Strings.placeFirst); return true; }
            if (!strokePushed) { pushHistory(); strokePushed = true; }  // 1ストローク=1回分
            if (strokeTarget == null) {
                strokeTarget = target;
                strokeBackup = new ArrayList<PitchCurve.BendPoint>(target.bend);
            }
            if (laneMode != 1) {
                double max = laneMode == 0 ? Playback.DYN_MAX : Playback.VEL_MAX;
                double value = Math.round(
                    Playback.laneValueFromY(ev.getY(), getHeight(), max));
                if (laneMode == 0) target.intensity = value;
                else target.velocity = value;
                refreshPropertyPanel();
                invalidate(); roll.invalidate();
                return true;
            }
            double ratio = Math.max(0, Math.min(1, (beat - target.beat) / target.len));
            double cents = (getHeight() / 2f - ev.getY()) / (getHeight() / 2f - dp(4)) * rangeCents;
            cents = Math.max(-rangeCents, Math.min(rangeCents, cents));
            if (Math.abs(cents) < 6) cents = 0;
            // 近い既存点を置き換えながら描く
            for (Iterator<PitchCurve.BendPoint> it = target.bend.iterator(); it.hasNext();) {
                if (Math.abs(it.next().ratio - ratio) < 0.04) it.remove();
            }
            target.bend.add(new PitchCurve.BendPoint(ratio, Math.round(cents)));
            Collections.sort(target.bend, new Comparator<PitchCurve.BendPoint>() {
                public int compare(PitchCurve.BendPoint a, PitchCurve.BendPoint b) {
                    return Double.compare(a.ratio, b.ratio);
                }
            });
            invalidate(); roll.invalidate();
            return true;
        }
    }

    // ---------- 歌詞選択（ダブルタップ） ----------
    static final String[] KANA = {
        "あ","い","う","え","お","か","き","く","け","こ","さ","し","す","せ","そ",
        "た","ち","つ","て","と","な","に","ぬ","ね","の","は","ひ","ふ","へ","ほ",
        "ま","み","む","め","も","や","ゆ","よ","ら","り","る","れ","ろ","わ","を","ん",
        "が","ぎ","ぐ","げ","ご","ざ","じ","ず","ぜ","ぞ","だ","ぢ","づ","で","ど",
        "ば","び","ぶ","べ","ぼ","ぱ","ぴ","ぷ","ぺ","ぽ",
        "きゃ","きゅ","きょ","しゃ","しゅ","しょ","ちゃ","ちゅ","ちょ",
        "にゃ","にゅ","にょ","ひゃ","ひゅ","ひょ","みゃ","みゅ","みょ",
        "りゃ","りゅ","りょ","ぎゃ","ぎゅ","ぎょ","じゃ","じゅ","じょ",
        "びゃ","びゅ","びょ","ぴゃ","ぴゅ","ぴょ",
        "ふぁ","ふぃ","ふぇ","ふぉ","てぃ","でぃ","とぅ",
        "ゔぁ","ゔぃ","ゔ","ゔぇ","ゔぉ","っ","ぁ","ぃ","ぅ","ぇ","ぉ","ゃ","ゅ","ょ"};
    void applyLyric(Note n, String lyric) {
        if (lyric == null || lyric.trim().isEmpty()) return;
        lyric = lyric.trim();
        if (!lyric.equals(n.lyric)) {
            pushHistory();
            n.lyric = lyric;
        }
        selected = n;
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        previewSine(n.midi);
    }
    void showLyricPicker(final Note n) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        final EditText input = new EditText(this);
        input.setHint(Strings.lyricInputHint);
        input.setText(n.lyric);
        input.setSelectAllOnFocus(true);
        form.addView(input);

        final List<String> candidates = bank != null
            ? bank.lyricCandidates() : Arrays.asList(KANA);
        final List<String> shown = new ArrayList<String>(candidates);
        final ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
            android.R.layout.simple_list_item_1, shown);
        if (bank != null) {
            final EditText search = new EditText(this);
            search.setHint(Strings.lyricSearchHint);
            search.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                    shown.clear();
                    String q = Lyrics.convertLyric(s.toString(), lyricRomaji);
                    for (String cand : candidates)
                        if (q.isEmpty() || cand.contains(q)) shown.add(cand);
                    adapter.notifyDataSetChanged();
                }
                public void afterTextChanged(android.text.Editable s) {}
            });
            form.addView(search);
        }
        final AlertDialog[] holder = new AlertDialog[1];
        AdapterView.OnItemClickListener pickListener =
            new AdapterView.OnItemClickListener() {
                public void onItemClick(AdapterView<?> parent, View v,
                        int pos, long id) {
                    applyLyric(n, shown.get(pos));
                    if (holder[0] != null) holder[0].dismiss();
                }
            };
        if (bank != null) {
            ListView list = new ListView(this);
            list.setAdapter(adapter);
            list.setOnItemClickListener(pickListener);
            form.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        } else {
            GridView grid = new GridView(this);
            grid.setNumColumns(5);
            grid.setAdapter(adapter);
            grid.setOnItemClickListener(pickListener);
            form.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        }
        holder[0] = new AlertDialog.Builder(this)
            .setTitle(Strings.lyricSelect + " (" + Voicebank.noteName(n.midi) + ")")
            .setView(form)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    applyLyric(n, Lyrics.convertLyric(
                        input.getText().toString(), lyricRomaji));
                }
            })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(holder[0]);
    }

    // ---------- ノートプロパティ ----------
    SeekBar seekRow(LinearLayout parent, String name, int min, int max, int value,
            String unit) {
        return seekRow(parent, name, min, max, value, unit, null);
    }
    SeekBar seekRow(LinearLayout parent, final String name, int min, int max, int value,
            final String unit, final Runnable onChange) {
        final TextView tv = label(name + ": " + value + unit);
        parent.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max - min, value - min)));
        sb.setTag(min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                tv.setText(name + ": " + (p + (Integer)s.getTag()) + unit);
                if (onChange != null) onChange.run();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(sb);
        return sb;
    }
    int seekValue(SeekBar sb) { return sb.getProgress() + (Integer)sb.getTag(); }
    /** エンベロープ曲線のミニグラフ */
    class EnvGraphView extends View {
        Envelope.Env env = new Envelope.Env();
        double noteLenMs = 500;
        EnvGraphView() { super(NoteEditActivity.this); }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0xFFF3E5F5);
            cv.drawRect(0, 0, getWidth(), getHeight(), paint);
            double dispMs = Math.max(Math.max(noteLenMs, 300),
                env.attackMs + env.decayMs + env.releaseMs + 100);
            paint.setColor(0xFFCE93D8); paint.setStrokeWidth(1);
            cv.drawLine(0, getHeight() - dp(4), getWidth(), getHeight() - dp(4), paint);
            Path path = new Path();
            int steps = 64;
            for (int i = 0; i <= steps; i++) {
                double tMs = dispMs * i / steps;
                double g = Envelope.gainAt(env, tMs, dispMs, true);
                float x = (float)(getWidth() * i / steps);
                float y = (float)(getHeight() - dp(4)
                    - g * (getHeight() - dp(10)));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFF6200EE); paint.setStrokeWidth(dp(2));
            cv.drawPath(path, paint);
        }
    }
    void showNoteProperties() { showPropertyDialog(); }

    @SuppressWarnings("unused")
    void showNotePropertiesLegacy() {
        if (selected == null) { setStatus(Strings.selectNote); return; }
        final Note n = selected;
        final int[] midi = {n.midi};
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));

        form.addView(label(Strings.lyric));
        final EditText lyricIn = new EditText(this); lyricIn.setText(n.lyric);
        form.addView(lyricIn);

        final TextView midiLabel = label(Strings.pitchLabel(Voicebank.noteName(midi[0]), midi[0]));
        form.addView(midiLabel);
        LinearLayout midiRow = row(
            btn("-12", new View.OnClickListener() { public void onClick(View v) {
                midi[0] = Math.max(24, midi[0] - 12);
                midiLabel.setText(Strings.pitchLabel(Voicebank.noteName(midi[0]), midi[0])); } }),
            btn("-1", new View.OnClickListener() { public void onClick(View v) {
                midi[0] = Math.max(24, midi[0] - 1);
                midiLabel.setText(Strings.pitchLabel(Voicebank.noteName(midi[0]), midi[0])); } }),
            btn("+1", new View.OnClickListener() { public void onClick(View v) {
                midi[0] = Math.min(108, midi[0] + 1);
                midiLabel.setText(Strings.pitchLabel(Voicebank.noteName(midi[0]), midi[0])); } }),
            btn("+12", new View.OnClickListener() { public void onClick(View v) {
                midi[0] = Math.min(108, midi[0] + 12);
                midiLabel.setText(Strings.pitchLabel(Voicebank.noteName(midi[0]), midi[0])); } }));
        form.addView(midiRow);

        form.addView(label(Strings.lengthBeats));
        final EditText lenIn = new EditText(this);
        lenIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
            | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        lenIn.setText(String.valueOf(n.len));
        form.addView(lenIn);

        form.addView(label(Strings.flags));
        final EditText flagsIn = new EditText(this); flagsIn.setText(n.flags);
        flagsIn.setHint(Strings.flagsHint2);
        form.addView(flagsIn);

        form.addView(label(Strings.portamento + " (ms)"));
        final EditText portIn = new EditText(this);
        portIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        portIn.setHint(Strings.portamentoNoteHint);
        if (!Double.isNaN(n.portamentoMs))
            portIn.setText(String.valueOf((int) Math.round(n.portamentoMs)));
        form.addView(portIn);

        Params eff = currentEngine.params;
        final SeekBar volSb = seekRow(form, Strings.intensity, 0, 200,
            (int)Math.round(Double.isNaN(n.intensity) ? eff.intensity : n.intensity), "");
        final SeekBar modSb = seekRow(form, Strings.modulation, 0, 200,
            (int)Math.round(Double.isNaN(n.modulation) ? eff.modulation : n.modulation), "");
        final SeekBar velSb = seekRow(form, Strings.velocity, 0, 200,
            (int)Math.round(Double.isNaN(n.velocity) ? eff.velocity : n.velocity), "");

        final CheckBox vibCheck = new CheckBox(this);
        vibCheck.setText(Strings.vibrato);
        vibCheck.setChecked(n.vibrato.on);
        form.addView(vibCheck);
        final SeekBar vibDepth = seekRow(form, Strings.depth, 0, 200,
            (int)Math.round(n.vibrato.depthCents), "cent");
        final SeekBar vibPeriod = seekRow(form, Strings.period, 50, 500,
            (int)Math.round(n.vibrato.periodMs), "ms");
        final SeekBar vibStart = seekRow(form, Strings.startPos, 0, 90,
            (int)Math.round(n.vibrato.startPct), "%");
        final SeekBar vibFadeIn = seekRow(form, Strings.fadeIn, 0, 50,
            (int)Math.round(n.vibrato.fadeInPct), "%");
        final SeekBar vibFadeOut = seekRow(form, Strings.fadeOut, 0, 50,
            (int)Math.round(n.vibrato.fadeOutPct), "%");
        form.addView(btn(Strings.vibPreset, new View.OnClickListener() {
            public void onClick(View v) {
                vibCheck.setChecked(true);
                setSeek(vibDepth, 35); setSeek(vibPeriod, 175);
                setSeek(vibStart, 25); setSeek(vibFadeIn, 10); setSeek(vibFadeOut, 10);
            }
        }));
        TextView envLabel = label(Strings.envelope);
        envLabel.setTypeface(Typeface.DEFAULT_BOLD);
        envLabel.setPadding(0, dp(12), 0, 0);
        form.addView(envLabel);
        final EnvGraphView envGraph = new EnvGraphView();
        envGraph.env = n.env.copy();
        envGraph.noteLenMs = n.len * 60.0 / bpm() * 1000;
        form.addView(envGraph, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        final SeekBar[] envSbs = new SeekBar[4];
        final Runnable envChanged = new Runnable() {
            public void run() {
                envGraph.env.attackMs = seekValue(envSbs[0]);
                envGraph.env.decayMs = seekValue(envSbs[1]);
                envGraph.env.sustainPct = seekValue(envSbs[2]);
                envGraph.env.releaseMs = seekValue(envSbs[3]);
                envGraph.invalidate();
            }
        };
        envSbs[0] = seekRow(form, Strings.attack, 0, 500,
            (int)Math.round(n.env.attackMs), "ms", envChanged);
        envSbs[1] = seekRow(form, Strings.decay, 0, 1000,
            (int)Math.round(n.env.decayMs), "ms", envChanged);
        envSbs[2] = seekRow(form, Strings.sustain, 0, 100,
            (int)Math.round(n.env.sustainPct), "%", envChanged);
        envSbs[3] = seekRow(form, Strings.release, 0, 1000,
            (int)Math.round(n.env.releaseMs), "ms", envChanged);
        final CheckBox envAllCheck = new CheckBox(this);
        envAllCheck.setText(Strings.envApplyAll);
        form.addView(envAllCheck);
        form.addView(btn(Strings.bendReset, new View.OnClickListener() {
            public void onClick(View v) {
                if (!n.bend.isEmpty()) pushHistory();
                n.bend.clear(); bendLane.invalidate(); roll.invalidate();
                setStatus(Strings.bendResetDone);
            }
        }));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        new AlertDialog.Builder(this)
            .setTitle(Strings.propsTitle)
            .setView(scroll)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    pushHistory();
                    String l = Lyrics.convertLyric(lyricIn.getText().toString(),
                        lyricRomaji);
                    if (!l.isEmpty()) n.lyric = l;
                    n.midi = midi[0];
                    boolean lenWasClamped = false;
                    try {
                        double len = Double.parseDouble(lenIn.getText().toString());
                        if (len >= 0.25) {
                            double clamped = clampLenFor(n, len);
                            lenWasClamped = clamped < len - 1e-9;
                            n.len = clamped;
                        }
                    } catch (Exception ignored) {}
                    n.flags = flagsIn.getText().toString().trim();
                    String portText = portIn.getText().toString().trim();
                    if (portText.isEmpty()) n.portamentoMs = Double.NaN;
                    else {
                        try {
                            n.portamentoMs = Math.max(0, Math.min(500,
                                Double.parseDouble(portText)));
                        } catch (Exception ignored) {}
                    }
                    Params e = currentEngine.params;
                    n.intensity = seekValue(volSb) == Math.round(e.intensity)
                        ? Double.NaN : seekValue(volSb);
                    n.modulation = seekValue(modSb) == Math.round(e.modulation)
                        ? Double.NaN : seekValue(modSb);
                    n.velocity = seekValue(velSb) == Math.round(e.velocity)
                        ? Double.NaN : seekValue(velSb);
                    n.vibrato.on = vibCheck.isChecked();
                    n.vibrato.depthCents = seekValue(vibDepth);
                    n.vibrato.periodMs = seekValue(vibPeriod);
                    n.vibrato.startPct = seekValue(vibStart);
                    n.vibrato.fadeInPct = seekValue(vibFadeIn);
                    n.vibrato.fadeOutPct = seekValue(vibFadeOut);
                    Envelope.Env newEnv = new Envelope.Env();
                    newEnv.attackMs = seekValue(envSbs[0]);
                    newEnv.decayMs = seekValue(envSbs[1]);
                    newEnv.sustainPct = seekValue(envSbs[2]);
                    newEnv.releaseMs = seekValue(envSbs[3]);
                    if (envAllCheck.isChecked()) {
                        for (Note m : notes) {
                            m.env.attackMs = newEnv.attackMs;
                            m.env.decayMs = newEnv.decayMs;
                            m.env.sustainPct = newEnv.sustainPct;
                            m.env.releaseMs = newEnv.releaseMs;
                        }
                    } else {
                        n.env.attackMs = newEnv.attackMs;
                        n.env.decayMs = newEnv.decayMs;
                        n.env.sustainPct = newEnv.sustainPct;
                        n.env.releaseMs = newEnv.releaseMs;
                    }
                    syncFields(); roll.invalidate(); bendLane.invalidate();
                    setStatus(lenWasClamped ? Strings.lenClamped : Strings.propsApplied);
                }
            })
            .setNegativeButton(Strings.cancel, null)
            .show();
    }
    void setSeek(SeekBar sb, int value) {
        sb.setProgress(Math.max(0, Math.min(sb.getMax(), value - (Integer)sb.getTag())));
    }

    // ---------- v1.3 神機能 ----------
    interface NoteOpRunner { int run(List<Sdp.NoteData> data, Set<Integer> sel); }
    interface DoubleSetter { void set(double v); }

    /** 編集ノートをNoteDataへ変換して操作し、戻す（Undo 1回分） */
    void runNoteOp(String label, NoteOpRunner runner) {
        if (notes.isEmpty()) { setStatus(Strings.noNotes); return; }
        List<Sdp.NoteData> data = toProjectData().notes;
        Set<Integer> sel = new HashSet<Integer>();
        if (!multiSelection.isEmpty()) {
            for (Note n : multiSelection) sel.add(notes.indexOf(n));
        } else if (selected != null) {
            sel.add(notes.indexOf(selected));
        }
        pushHistory();
        int result = runner.run(data, sel);
        if (result < 0) {
            // 中止: 履歴を戻して変更なし
            Snapshot sn = history.undo(snapshot());
            if (sn != null) restore(sn);
            setStatus(label + ": " + L("音域外になるため中止しました",
                "cancelled (out of range)"));
            return;
        }
        notes.clear();
        for (Sdp.NoteData nd : data) notes.add(noteFromData(nd));
        selected = null;
        multiSelection.clear();
        syncFields(); updateSongInfo();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(label + ": " + result
            + L("ノートに適用しました", " note(s) applied"));
    }
    Note noteFromData(Sdp.NoteData nd) {
        Note n = new Note(nd.beat, nd.midi, nd.lyric);
        n.len = nd.len; n.flags = nd.flags;
        n.intensity = nd.intensity; n.modulation = nd.modulation;
        n.velocity = nd.velocity; n.portamentoMs = nd.portamentoMs;
        n.preutteranceMs = nd.preutteranceMs; n.overlapMs = nd.overlapMs;
        for (PitchCurve.BendPoint b : nd.bend)
            n.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        n.vibrato.on = nd.vibrato.on;
        n.vibrato.depthCents = nd.vibrato.depthCents;
        n.vibrato.periodMs = nd.vibrato.periodMs;
        n.vibrato.startPct = nd.vibrato.startPct;
        n.vibrato.fadeInPct = nd.vibrato.fadeInPct;
        n.vibrato.fadeOutPct = nd.vibrato.fadeOutPct;
        n.env.attackMs = nd.env.attackMs; n.env.decayMs = nd.env.decayMs;
        n.env.sustainPct = nd.env.sustainPct; n.env.releaseMs = nd.env.releaseMs;
        return n;
    }

    void handleGodMenu(int id) {
        switch (id) {
            case 2000: // 全選択
                multiSelection.clear();
                multiSelection.addAll(notes);
                selected = notes.isEmpty() ? null : notes.get(0);
                syncFields();
                if (roll != null) roll.invalidate();
                setStatus(Strings.selectedCount(multiSelection.size()));
                break;
            case 2001: { // 選択反転
                Set<Note> inv = Collections.newSetFromMap(
                    new IdentityHashMap<Note, Boolean>());
                for (Note n : notes)
                    if (!multiSelection.contains(n) && n != selected) inv.add(n);
                multiSelection.clear();
                multiSelection.addAll(inv);
                selected = inv.isEmpty() ? null : inv.iterator().next();
                syncFields();
                if (roll != null) roll.invalidate();
                setStatus(Strings.selectedCount(multiSelection.size()));
                break;
            }
            case 2002: runNoteOp(L("ノート分割", "Split Notes"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.split(d, s); } }); break;
            case 2003: runNoteOp(L("ノート結合", "Join Notes"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.join(d); } }); break;
            case 2004: runNoteOp(L("クオンタイズ", "Quantize"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.quantize(d, s, snapGrid > 0 ? snapGrid : 0.25); } }); break;
            case 2005: runNoteOp(L("ヒューマナイズ", "Humanize"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.humanize(d, s, new Random()); } }); break;
            case 2006: runNoteOp(L("レガート", "Legato"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.legato(d, s); } }); break;
            case 2007: runNoteOp(L("スタッカート化", "Staccato"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.staccato(d, s); } }); break;
            case 2008: runNoteOp(L("時間反転", "Reverse Time"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.reverseTime(d, s); } }); break;
            case 2009: runNoteOp(L("音程ミラー", "Pitch Mirror"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.mirror(d, s); } }); break;
            case 2010: runNoteOp(L("1オクターブ上", "Octave Up"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.octave(d, s, 12); } }); break;
            case 2011: runNoteOp(L("1オクターブ下", "Octave Down"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.octave(d, s, -12); } }); break;
            case 2012: showBarDialog(L("小節コピー", "Copy Bar"), 0); break;
            case 2013: showBarDialog(L("小節削除", "Delete Bar"), 1); break;
            case 2014: showBarDialog(L("空小節挿入", "Insert Empty Bar"), 2); break;
            case 2015: showLyricReplaceDialog(); break;
            case 2016: runNoteOp(L("歌詞一括クリア", "Clear Lyrics"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.lyricClear(d, s); } }); break;
            case 2017: runNoteOp(L("母音変換", "Vowel Only"),
                new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                    return NoteOps.vowelOnly(d, s); } }); break;
            case 2018: {
                final double at = Math.floor(playheadBeat);
                runNoteOp(L("休符挿入", "Insert Rest"),
                    new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                        return NoteOps.insertRest(d, at, 1); } });
                break;
            }
            case 2019: showGFlagDialog(); break;
            case 2100: showLoopRangeDialog(); break;
            case 2101:
                countIn = !countIn; saveGodSettings();
                setStatus(L("カウントイン", "Count-in") + ": "
                    + (countIn ? "ON" : "OFF"));
                break;
            case 2102: showFadeDialog(); break;
            case 2103:
                fx.normalize = !fx.normalize; saveGodSettings();
                setStatus(L("WAV正規化", "Normalize WAV") + ": "
                    + (fx.normalize ? "ON" : "OFF"));
                break;
            case 2104: showFxSlider(L("簡易リバーブ", "Reverb"), 0, 1, fx.reverb,
                new DoubleSetter() { public void set(double v) { fx.reverb = v; } }); break;
            case 2105: showFxSlider(L("エコー", "Echo"), 0, 1, fx.echo,
                new DoubleSetter() { public void set(double v) { fx.echo = v; } }); break;
            case 2106: showFxSlider(L("コーラス", "Chorus"), 0, 1, fx.chorus,
                new DoubleSetter() { public void set(double v) { fx.chorus = v; } }); break;
            case 2107: showEqDialog(); break;
            case 2108: showFxSlider(L("パン（左-1〜右1）", "Pan (L-1 to R1)"),
                -1, 1, fx.pan,
                new DoubleSetter() { public void set(double v) { fx.pan = v; } }); break;
            case 2109: showFxSlider(L("マスターボリューム", "Master Volume"),
                0, 1.5, fx.master,
                new DoubleSetter() { public void set(double v) { fx.master = v; } }); break;
            case 2110:
                fx.breath = !fx.breath; saveGodSettings();
                setStatus(L("息継ぎマーカー", "Breath Markers") + ": "
                    + (fx.breath ? "ON" : "OFF"));
                break;
            case 2220: showBarNumbers = !showBarNumbers; saveGodSettings();
                if (roll != null) roll.invalidate(); break;
            case 2221: showNoteNames = !showNoteNames; saveGodSettings();
                if (roll != null) roll.invalidate(); break;
            case 2222: landscapeLock = !landscapeLock; saveGodSettings();
                applyDisplaySettings(); break;
            case 2223: keepScreenOn = !keepScreenOn; saveGodSettings();
                applyDisplaySettings(); break;
            case 2224: // ズームリセット
                if (roll != null) {
                    roll.zoomX = 1; roll.zoomY = 1;
                    roll.invalidate(); bendLane.invalidate();
                }
                break;
            case 2225: fitAll(); break;
            case 2226: headCenter = !headCenter; saveGodSettings();
                setStatus(L("再生ヘッド中央固定", "Center Playhead") + ": "
                    + (headCenter ? "ON" : "OFF"));
                break;
            default:
                if (id >= 2050 && id < 2054) {
                    final int scale = id - 2050;
                    runNoteOp(L("スケールスナップ", "Scale Snap"),
                        new NoteOpRunner() { public int run(List<Sdp.NoteData> d, Set<Integer> s) {
                            return NoteOps.scaleSnap(d, s, scale); } });
                } else if (id >= 2200 && id < 2204) {
                    themeIndex = id - 2200; saveGodSettings();
                    rebuildUiPreserving();
                } else if (id >= 2210 && id < 2213) {
                    noteColorTheme = id - 2210; saveGodSettings();
                    if (roll != null) roll.invalidate();
                } else if (id >= 2230 && id < 2234) {
                    lyricTextScale = new double[]{0.75, 1.0, 1.25, 1.5}[id - 2230];
                    saveGodSettings();
                    if (roll != null) roll.invalidate();
                }
                break;
        }
    }

    void fitAll() {
        if (roll == null || notes.isEmpty()) return;
        double totalBeat = 0;
        int minMidi = Integer.MAX_VALUE, maxMidi = Integer.MIN_VALUE;
        for (Note n : notes) {
            totalBeat = Math.max(totalBeat, n.beat + n.len);
            minMidi = Math.min(minMidi, n.midi);
            maxMidi = Math.max(maxMidi, n.midi);
        }
        roll.zoomX = ZoomMath.clampZoom(RollView.BEATS / Math.max(1, totalBeat));
        roll.zoomY = ZoomMath.clampZoom(
            RollView.ROWS / (double) Math.max(12, maxMidi - minMidi + 4));
        roll.beatOffset = 0;
        roll.topMidi = Math.min(112, maxMidi + 3);
        manualScrollAt = System.currentTimeMillis();
        roll.invalidate(); bendLane.invalidate();
    }

    LinearLayout dialogForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(24), dp(16), dp(24), dp(8));
        return form;
    }
    EditText dialogInput(LinearLayout form, String hint, String value,
            boolean number) {
        TextView label = label(hint);
        form.addView(label);
        EditText input = new EditText(this);
        input.setText(value);
        if (number) input.setInputType(
            android.text.InputType.TYPE_CLASS_NUMBER
            | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        form.addView(input);
        return input;
    }
    double parseDouble(String s, double fallback) {
        try { return Double.parseDouble(s.trim()); }
        catch (Exception e) { return fallback; }
    }

    void showBarDialog(final String title, final int mode) {
        LinearLayout form = dialogForm();
        final EditText input = dialogInput(form,
            L("小節番号（1から）", "Bar number (from 1)"), "1", true);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(title).setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    final int bar = Math.max(0,
                        (int) parseDouble(input.getText().toString(), 1) - 1);
                    runNoteOp(title, new NoteOpRunner() {
                        public int run(List<Sdp.NoteData> data, Set<Integer> s) {
                            if (mode == 0) return NoteOps.copyBar(data, bar, beatsPerBar);
                            if (mode == 1) return NoteOps.deleteBar(data, bar, beatsPerBar);
                            return NoteOps.insertEmptyBar(data, bar, beatsPerBar);
                        } });
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showLyricReplaceDialog() {
        LinearLayout form = dialogForm();
        final EditText from = dialogInput(form,
            L("検索する歌詞", "Find"), "", false);
        final EditText to = dialogInput(form,
            L("置換後の歌詞", "Replace with"), "", false);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("歌詞検索置換", "Find & Replace Lyrics"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    final String f = from.getText().toString();
                    final String t = to.getText().toString();
                    runNoteOp(L("歌詞検索置換", "Find & Replace Lyrics"),
                        new NoteOpRunner() {
                            public int run(List<Sdp.NoteData> data, Set<Integer> s) {
                                return NoteOps.lyricSearchReplace(data, f, t);
                            } });
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showGFlagDialog() {
        LinearLayout form = dialogForm();
        final EditText input = dialogInput(form,
            L("g値（空欄で除去）", "g value (empty to remove)"), "0", true);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("全体gフラグ設定", "Set Global g Flag"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    String text = input.getText().toString().trim();
                    final Integer g = text.isEmpty() ? null
                        : Integer.valueOf((int) parseDouble(text, 0));
                    runNoteOp(L("全体gフラグ設定", "Set Global g Flag"),
                        new NoteOpRunner() {
                            public int run(List<Sdp.NoteData> data, Set<Integer> s) {
                                return NoteOps.setGlobalGFlag(data, g);
                            } });
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showLoopRangeDialog() {
        LinearLayout form = dialogForm();
        final EditText start = dialogInput(form,
            L("開始小節（0で無効）", "Start bar (0 = off)"),
            String.valueOf(loopStartBar), true);
        final EditText end = dialogInput(form,
            L("終了小節", "End bar"), String.valueOf(loopEndBar), true);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ループ範囲指定", "Loop Range")).setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    loopStartBar = Math.max(0,
                        (int) parseDouble(start.getText().toString(), 0));
                    loopEndBar = Math.max(0,
                        (int) parseDouble(end.getText().toString(), 0));
                    saveGodSettings();
                    setStatus(L("ループ範囲", "Loop Range") + ": "
                        + (loopEndBar > loopStartBar && loopStartBar > 0
                            ? loopStartBar + "-" + loopEndBar
                            : L("無効", "off")));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showFadeDialog() {
        LinearLayout form = dialogForm();
        final EditText fi = dialogInput(form,
            L("フェードイン（秒）", "Fade in (sec)"),
            String.valueOf(fx.fadeInSec), true);
        final EditText fo = dialogInput(form,
            L("フェードアウト（秒）", "Fade out (sec)"),
            String.valueOf(fx.fadeOutSec), true);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("書き出しフェード", "Export Fade")).setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    fx.fadeInSec = Math.max(0, parseDouble(fi.getText().toString(), 0));
                    fx.fadeOutSec = Math.max(0, parseDouble(fo.getText().toString(), 0));
                    saveGodSettings();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showEqDialog() {
        LinearLayout form = dialogForm();
        final EditText low = dialogInput(form,
            L("低音ゲイン（1.0=標準）", "Low gain (1.0 = flat)"),
            String.valueOf(fx.eqLow), true);
        final EditText high = dialogInput(form,
            L("高音ゲイン（1.0=標準）", "High gain (1.0 = flat)"),
            String.valueOf(fx.eqHigh), true);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("簡易EQ", "EQ")).setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    fx.eqLow = Math.max(0, Math.min(2,
                        parseDouble(low.getText().toString(), 1)));
                    fx.eqHigh = Math.max(0, Math.min(2,
                        parseDouble(high.getText().toString(), 1)));
                    saveGodSettings();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showFxSlider(final String title, final double min, final double max,
            double value, final DoubleSetter setter) {
        LinearLayout form = dialogForm();
        final TextView valueLabel = label(String.format(Locale.ROOT, "%.2f", value));
        form.addView(valueLabel);
        final SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress((int) Math.round((value - min) / (max - min) * 100));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                double v = min + (max - min) * progress / 100.0;
                valueLabel.setText(String.format(Locale.ROOT, "%.2f", v));
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        form.addView(bar);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(title).setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    setter.set(min + (max - min) * bar.getProgress() / 100.0);
                    saveGodSettings();
                    setStatus(title + ": " + valueLabel.getText());
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    void showStatsDialog() {
        NoteOps.Stats st = NoteOps.stats(toProjectData().notes);
        double bars = beatsPerBar > 0 ? st.totalBeat / beatsPerBar : 0;
        String body = L("ノート数: ", "Notes: ") + st.noteCount + "\n"
            + L("音域: ", "Range: ")
            + (st.noteCount > 0
                ? Voicebank.noteName(st.minMidi) + " - "
                    + Voicebank.noteName(st.maxMidi) : "-") + "\n"
            + L("使用歌詞の種類: ", "Lyric kinds: ") + st.lyricKinds + "\n"
            + "BPM: " + bpm() + "\n"
            + L("小節数: ", "Bars: ")
            + String.format(Locale.ROOT, "%.1f", bars) + "\n"
            + L("平均ノート長: ", "Avg note length: ")
            + String.format(Locale.ROOT, "%.2f", st.avgNoteLen)
            + L("拍", " beats") + "\n"
            + L("長さ: ", "Duration: ")
            + String.format(Locale.ROOT, "%.1f", st.totalBeat * 60.0 / bpm())
            + L("秒", "s");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("プロジェクト統計", "Project Statistics"))
            .setMessage(body)
            .setPositiveButton(Strings.ok, null).create();
        showAnimated(d);
    }

    // 48. 自動バックアップ世代保存（.sdpj保存時に内部へ5世代）
    File backupDir() { return new File(getFilesDir(), "backups"); }
    void writeBackupGeneration() {
        try {
            File dir = backupDir(); dir.mkdirs();
            String safe = projectName.replaceAll("[^A-Za-z0-9_\\-]", "_");
            File f = new File(dir, safe + "-"
                + System.currentTimeMillis() + ".sdpj");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(Sdp.toZip(toProjectData()));
            fos.close();
            File[] fs = dir.listFiles();
            if (fs != null && fs.length > 5) {
                Arrays.sort(fs, new Comparator<File>() {
                    public int compare(File a, File b) {
                        return Long.compare(a.lastModified(), b.lastModified());
                    }
                });
                for (int i = 0; i < fs.length - 5; i++) fs[i].delete();
            }
        } catch (Exception ignored) {}
    }
    void showBackupDialog() {
        File[] fs = backupDir().listFiles();
        if (fs == null || fs.length == 0) {
            setStatus(L("バックアップがありません", "No backups yet"));
            return;
        }
        Arrays.sort(fs, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "保存のたびに自動で残る世代バックアップです（最大5世代）。",
            "Generation backups kept on each save (up to 5).")));
        java.text.SimpleDateFormat fmt =
            new java.text.SimpleDateFormat("MM/dd HH:mm:ss", Locale.ROOT);
        final AlertDialog[] holder = new AlertDialog[1];
        for (final File f : fs) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(6), dp(6), dp(6), dp(6));
            MiniRollView mini = new MiniRollView();
            mini.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                mini.data = Sdp.parse(bos.toByteArray()).notes;
            } catch (Exception ignored) {}
            item.addView(mini);
            item.addView(label(f.getName() + "\n"
                + fmt.format(new java.util.Date(f.lastModified()))
                + " / " + Beta2.formatBytes(f.length())));
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.addView(btn(L("復元", "Restore"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        loadSdpFile(f);
                        dirty = true;
                    }
                }));
            btns.addView(btn(L("共有", "Share"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            FileInputStream in = new FileInputStream(f);
                            ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                            byte[] buf = new byte[65536]; int n;
                            while ((n = in.read(buf)) > 0)
                                bos.write(buf, 0, n);
                            in.close();
                            BetaUi.shareBytes(NoteEditActivity.this,
                                f.getName(), bos.toByteArray(),
                                "application/octet-stream");
                        } catch (Exception e) {
                            toastError(Strings.projectSaveFail(
                                e.getMessage()));
                        }
                    }
                }));
            btns.addView(btn(L("削除", "Delete"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        f.delete();
                        if (holder[0] != null) holder[0].dismiss();
                        showBackupDialog();
                    }
                }));
            item.addView(btns);
            form.addView(item);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("自動バックアップ世代管理",
                "Auto Backup Generations"))
            .setView(scroll)
            .setPositiveButton(L("閉じる", "Close"), null).create();
        holder[0] = d;
        showAnimated(d);
    }

    // 49. テンプレート
    File templateDir() { return new File(getFilesDir(), "templates"); }
    void showSaveTemplateDialog() {
        LinearLayout form = dialogForm();
        final EditText input = dialogInput(form,
            L("テンプレート名", "Template name"), projectName, false);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("テンプレートとして保存", "Save as Template"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    try {
                        File dir = templateDir(); dir.mkdirs();
                        String name = input.getText().toString().trim();
                        if (name.isEmpty()) name = projectName;
                        String safe = name.replaceAll("[/\\\\]", "_");
                        FileOutputStream fos = new FileOutputStream(
                            new File(dir, safe + ".sdpj"));
                        fos.write(Sdp.toZip(toProjectData()));
                        fos.close();
                        setStatus(L("テンプレートを保存しました: ",
                            "Template saved: ") + name);
                    } catch (Exception e) {
                        toastError(Strings.projectSaveFail(e.getMessage()));
                    }
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showLoadTemplateDialog() {
        File[] fs = templateDir().listFiles();
        if (fs == null || fs.length == 0) {
            setStatus(L("テンプレートがありません", "No templates yet"));
            return;
        }
        Arrays.sort(fs);
        final File[] files = fs;
        String[] labels = new String[files.length];
        for (int i = 0; i < files.length; i++)
            labels[i] = files[i].getName().replaceAll("(?i)\\.sdpjj?$", "");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("テンプレート読み込み", "Load Template"))
            .setItems(labels, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, final int which) {
                    if (dirty) {
                        AlertDialog warn = new AlertDialog.Builder(
                                NoteEditActivity.this)
                            .setTitle(Strings.unsavedTitle)
                            .setMessage(Strings.unsavedMessage)
                            .setPositiveButton(Strings.openProjectBtn,
                                new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d2, int w) {
                                        loadSdpFile(files[which]);
                                    }
                                })
                            .setNegativeButton(Strings.cancel, null).create();
                        showAnimated(warn);
                    } else loadSdpFile(files[which]);
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    // 50. キーボードショートカット
    void showShortcutsDialog() {
        String body = L(
            "Space: 再生/停止\nCtrl+Z: 元に戻す\nCtrl+Y / Ctrl+Shift+Z: やり直し\n"
            + "Delete: 選択ノート削除\nCtrl+A: 全選択\nCtrl+S: プロジェクト保存\n"
            + "Ctrl+C / Ctrl+V: コピー/貼り付け\n←/→: 再生ヘッド移動\n"
            + "Home: 最初へ\nEnd: 最後へ",
            "Space: Play/Stop\nCtrl+Z: Undo\nCtrl+Y / Ctrl+Shift+Z: Redo\n"
            + "Delete: Delete selected\nCtrl+A: Select all\nCtrl+S: Save project\n"
            + "Ctrl+C / Ctrl+V: Copy/Paste\nLeft/Right: Move playhead\n"
            + "Home: To start\nEnd: To end");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("キーボードショートカット", "Keyboard Shortcuts"))
            .setMessage(body)
            .setPositiveButton(Strings.ok, null).create();
        showAnimated(d);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            View focus = getCurrentFocus();
            boolean editingText = focus instanceof EditText;
            boolean ctrl = event.isCtrlPressed();
            int code = event.getKeyCode();
            if (ctrl && code == KeyEvent.KEYCODE_Z) {
                if (event.isShiftPressed()) doRedo(); else doUndo();
                return true;
            }
            if (ctrl && code == KeyEvent.KEYCODE_Y) { doRedo(); return true; }
            if (ctrl && code == KeyEvent.KEYCODE_A && !editingText) {
                handleGodMenu(2000); return true;
            }
            if (ctrl && code == KeyEvent.KEYCODE_S) {
                createDoc(REQ_SDP_OUT, projectName + ".sdpj",
                    "application/octet-stream");
                return true;
            }
            if (ctrl && code == KeyEvent.KEYCODE_C && !editingText) {
                copySelection(); return true;
            }
            if (ctrl && code == KeyEvent.KEYCODE_V && !editingText) {
                pasteClipboard(); return true;
            }
            if (!editingText && code == KeyEvent.KEYCODE_SPACE) {
                if (playing) stopPlay(); else startPlay();
                return true;
            }
            if (!editingText && (code == KeyEvent.KEYCODE_DEL
                    || code == KeyEvent.KEYCODE_FORWARD_DEL)) {
                if (!multiSelection.isEmpty()) deleteMultiSelection();
                else deleteSelected();
                return true;
            }
            if (!editingText && code == KeyEvent.KEYCODE_DPAD_LEFT) {
                seekToBeat(Math.max(0, playheadBeat - 1)); return true;
            }
            if (!editingText && code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                seekToBeat(playheadBeat + 1); return true;
            }
            if (!editingText && (code == KeyEvent.KEYCODE_HOME
                    || code == KeyEvent.KEYCODE_MOVE_HOME)) {
                seekToStart(); return true;
            }
            if (!editingText && code == KeyEvent.KEYCODE_MOVE_END) {
                seekToEnd(); return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---------- おまかせ自動調整 ----------
    Omakase.Settings loadOmakaseSettings() {
        Omakase.Settings s = new Omakase.Settings();
        SharedPreferences p = getSharedPreferences("syndroid", MODE_PRIVATE);
        if (!p.contains("omakaseSaved")) return s;
        s.convertCv = p.getBoolean("omConvertCv", s.convertCv);
        s.vowelSmooth = p.getBoolean("omVowelSmooth", s.vowelSmooth);
        s.headDash = p.getBoolean("omHeadDash", s.headDash);
        s.vowelVolume = p.getBoolean("omVowelVolume", s.vowelVolume);
        s.woToO = p.getBoolean("omWoToO", s.woToO);
        s.writePrefix = p.getBoolean("omWritePrefix", s.writePrefix);
        s.pitchSpeedMs = p.getInt("omPitchSpeed", s.pitchSpeedMs);
        s.pitchTimingMs = p.getInt("omPitchTiming", s.pitchTimingMs);
        s.shortPitch = p.getBoolean("omShortPitch", s.shortPitch);
        s.envelopeReset = p.getBoolean("omEnvReset", s.envelopeReset);
        s.trimAttack = p.getBoolean("omTrimAttack", s.trimAttack);
        s.setVelocity = p.getBoolean("omSetVelocity", s.setVelocity);
        s.velocity = p.getInt("omVelocity", s.velocity);
        s.setVolume = p.getBoolean("omSetVolume", s.setVolume);
        s.volume = p.getInt("omVolume", s.volume);
        s.setModulation = p.getBoolean("omSetMod", s.setModulation);
        s.modulation = p.getInt("omModulation", s.modulation);
        s.setFlags = p.getBoolean("omSetFlags", s.setFlags);
        s.flags = p.getString("omFlags", s.flags);
        s.endingNote = p.getBoolean("omEnding", s.endingNote);
        s.endingLyric = p.getString("omEndingLyric", s.endingLyric);
        s.endingLenBeats = p.getFloat("omEndingLen", (float) s.endingLenBeats);
        s.vibLightAll = p.getBoolean("omVibLight", s.vibLightAll);
        s.vibLong = p.getBoolean("omVibLong", s.vibLong);
        s.vibLastDeep = p.getBoolean("omVibLast", s.vibLastDeep);
        s.vibClear = p.getBoolean("omVibClear", s.vibClear);
        s.targetSelection = p.getBoolean("omTargetSel", s.targetSelection);
        return s;
    }
    void saveOmakaseSettings(Omakase.Settings s) {
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putBoolean("omakaseSaved", true)
            .putBoolean("omConvertCv", s.convertCv)
            .putBoolean("omVowelSmooth", s.vowelSmooth)
            .putBoolean("omHeadDash", s.headDash)
            .putBoolean("omVowelVolume", s.vowelVolume)
            .putBoolean("omWoToO", s.woToO)
            .putBoolean("omWritePrefix", s.writePrefix)
            .putInt("omPitchSpeed", s.pitchSpeedMs)
            .putInt("omPitchTiming", s.pitchTimingMs)
            .putBoolean("omShortPitch", s.shortPitch)
            .putBoolean("omEnvReset", s.envelopeReset)
            .putBoolean("omTrimAttack", s.trimAttack)
            .putBoolean("omSetVelocity", s.setVelocity)
            .putInt("omVelocity", s.velocity)
            .putBoolean("omSetVolume", s.setVolume)
            .putInt("omVolume", s.volume)
            .putBoolean("omSetMod", s.setModulation)
            .putInt("omModulation", s.modulation)
            .putBoolean("omSetFlags", s.setFlags)
            .putString("omFlags", s.flags)
            .putBoolean("omEnding", s.endingNote)
            .putString("omEndingLyric", s.endingLyric)
            .putFloat("omEndingLen", (float) s.endingLenBeats)
            .putBoolean("omVibLight", s.vibLightAll)
            .putBoolean("omVibLong", s.vibLong)
            .putBoolean("omVibLast", s.vibLastDeep)
            .putBoolean("omVibClear", s.vibClear)
            .putBoolean("omTargetSel", s.targetSelection)
            .apply();
    }

    CheckBox omCheck(LinearLayout form, String text, boolean checked) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setChecked(checked);
        form.addView(cb);
        return cb;
    }
    TextView omHeader(LinearLayout form, String text) {
        TextView tv = label(text);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(0xFF6A1B9A);
        tv.setPadding(0, dp(10), 0, dp(2));
        form.addView(tv);
        return tv;
    }
    Spinner omSpinner(LinearLayout form, String labelText, String[] items,
            int selectedIndex) {
        form.addView(label(labelText));
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_dropdown_item, items));
        sp.setSelection(Math.max(0, Math.min(items.length - 1, selectedIndex)));
        form.addView(sp);
        return sp;
    }

    void showOmakaseDialog() { showOmakaseDialog(loadOmakaseSettings()); }
    void showOmakaseDialog(final Omakase.Settings s) {
        LinearLayout form = dialogForm();
        // 対象
        final RadioGroup targetGroup = new RadioGroup(this);
        targetGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton allBtn = new RadioButton(this);
        allBtn.setText(L("全ノート", "All notes"));
        allBtn.setId(1);
        RadioButton selBtn = new RadioButton(this);
        selBtn.setText(L("選択範囲", "Selection"));
        selBtn.setId(2);
        targetGroup.addView(allBtn);
        targetGroup.addView(selBtn);
        targetGroup.check(s.targetSelection ? 2 : 1);
        form.addView(targetGroup);

        omHeader(form, L("歌詞", "Lyrics"));
        final CheckBox cbCv = omCheck(form,
            L("単独音に変換する", "Convert to CV"), s.convertCv);
        final CheckBox cbSmooth = omCheck(form,
            L("「あいうえおん」をなめらかに繋ぐ（母音結合）",
              "Smooth vowel connections"), s.vowelSmooth);
        final CheckBox cbHead = omCheck(form,
            L("先頭は「- あ」系があれば使う", "Use '- a' style at phrase heads"),
            s.headDash);
        final CheckBox cbVowelVol = omCheck(form,
            L("母音ごとに音量を変える", "Volume per vowel"), s.vowelVolume);
        final CheckBox cbWo = omCheck(form,
            L("「を」などを置換する（を→お）", "Replace wo with o"), s.woToO);
        final CheckBox cbPrefix = omCheck(form,
            L("歌詞にprefix.mapの音階を書き込む",
              "Write prefix.map pitch into lyrics"), s.writePrefix);
        CheckBox cbOther = omCheck(form,
            L("床フォルダ以外の音源を使用する（未対応）",
              "Use samples outside root folder (unsupported)"), false);
        cbOther.setEnabled(false);

        omHeader(form, L("ピッチ点", "Pitch points"));
        final int[] speedValues = {50, 100, 150};
        final Spinner spSpeed = omSpinner(form,
            L("音程が変わる速さ", "Pitch change speed"),
            new String[]{L("はやい（50ms）", "Fast (50ms)"),
                L("ふつう（100ms）", "Normal (100ms)"),
                L("おそい（150ms）", "Slow (150ms)")},
            s.pitchSpeedMs <= 50 ? 0 : s.pitchSpeedMs >= 150 ? 2 : 1);
        final int[] timingValues = {0, 50, 100};
        final Spinner spTiming = omSpinner(form,
            L("音程が変わるタイミング", "Pitch change timing"),
            new String[]{L("境界（0ms前）", "At boundary (0ms before)"),
                L("まんなか（50ms前）", "Middle (50ms before)"),
                L("はやめ（100ms前）", "Early (100ms before)")},
            s.pitchTimingMs <= 0 ? 0 : s.pitchTimingMs >= 100 ? 2 : 1);
        final CheckBox cbShortPitch = omCheck(form,
            L("短い音符に短いピッチ点を設定する",
              "Short pitch points for short notes"), s.shortPitch);

        omHeader(form, L("その他の設定", "Other settings"));
        final CheckBox cbEnv = omCheck(form,
            L("エンベロープをリセットする（連続音だけクロスフェード）",
              "Reset envelope (VCV crossfade only)"), s.envelopeReset);
        final CheckBox cbTrim = omCheck(form,
            L("余計なアタックを削る", "Trim excess attack"), s.trimAttack);
        final CheckBox cbVel = omCheck(form,
            L("子音速度を設定する", "Set consonant velocity"), s.setVelocity);
        final EditText inVel = dialogInput(form, "",
            String.valueOf(s.velocity), true);
        final CheckBox cbVol = omCheck(form,
            L("音量を設定する", "Set volume"), s.setVolume);
        final EditText inVol = dialogInput(form, "",
            String.valueOf(s.volume), true);
        final CheckBox cbMod = omCheck(form,
            L("モジュレーションを設定する", "Set modulation"),
            s.setModulation);
        final EditText inMod = dialogInput(form, "",
            String.valueOf(s.modulation), true);
        final CheckBox cbFlags = omCheck(form,
            L("フラグを設定する", "Set flags"), s.setFlags);
        final EditText inFlags = dialogInput(form, "", s.flags, false);
        final CheckBox cbEnding = omCheck(form,
            L("語尾ノートを入力（リセット）する", "Add ending notes"),
            s.endingNote);
        final EditText inEndingLyric = dialogInput(form,
            L("語尾の表記", "Ending lyric"), s.endingLyric, false);
        final double[] endingLens = {0.25, 0.5, 1.0};
        final Spinner spEndingLen = omSpinner(form,
            L("語尾の長さ", "Ending length"),
            new String[]{L("16分音符", "16th note"),
                L("8分音符", "8th note"), L("4分音符", "Quarter note")},
            s.endingLenBeats <= 0.25 ? 0 : s.endingLenBeats >= 1 ? 2 : 1);

        omHeader(form, L("ビブラート", "Vibrato"));
        final CheckBox cbVibLight = omCheck(form,
            L("すべての音符に軽くかける", "Light vibrato on all notes"),
            s.vibLightAll);
        final CheckBox cbVibLong = omCheck(form,
            L("長い音符にかける", "Vibrato on long notes"), s.vibLong);
        final CheckBox cbVibLast = omCheck(form,
            L("最後の音符（休符の前）に深くかける",
              "Deep vibrato on phrase-final notes"), s.vibLastDeep);
        final CheckBox cbVibClear = omCheck(form,
            L("すでにあるビブラートを消去する", "Clear existing vibrato"),
            s.vibClear);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("おまかせ", "Omakase (Auto-tune)"))
            .setView(scroll)
            .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    Omakase.Settings out = new Omakase.Settings();
                    out.targetSelection = targetGroup.getCheckedRadioButtonId() == 2;
                    out.convertCv = cbCv.isChecked();
                    out.vowelSmooth = cbSmooth.isChecked();
                    out.headDash = cbHead.isChecked();
                    out.vowelVolume = cbVowelVol.isChecked();
                    out.woToO = cbWo.isChecked();
                    out.writePrefix = cbPrefix.isChecked();
                    out.pitchSpeedMs = speedValues[spSpeed.getSelectedItemPosition()];
                    out.pitchTimingMs = timingValues[spTiming.getSelectedItemPosition()];
                    out.shortPitch = cbShortPitch.isChecked();
                    out.envelopeReset = cbEnv.isChecked();
                    out.trimAttack = cbTrim.isChecked();
                    out.setVelocity = cbVel.isChecked();
                    out.velocity = (int) parseDouble(inVel.getText().toString(), 130);
                    out.setVolume = cbVol.isChecked();
                    out.volume = (int) parseDouble(inVol.getText().toString(), 100);
                    out.setModulation = cbMod.isChecked();
                    out.modulation = (int) parseDouble(inMod.getText().toString(), 0);
                    out.setFlags = cbFlags.isChecked();
                    out.flags = inFlags.getText().toString();
                    out.endingNote = cbEnding.isChecked();
                    out.endingLyric = inEndingLyric.getText().toString().trim();
                    if (out.endingLyric.isEmpty()) out.endingLyric = "a R";
                    out.endingLenBeats = endingLens[spEndingLen.getSelectedItemPosition()];
                    out.vibLightAll = cbVibLight.isChecked();
                    out.vibLong = cbVibLong.isChecked();
                    out.vibLastDeep = cbVibLast.isChecked();
                    out.vibClear = cbVibClear.isChecked();
                    saveOmakaseSettings(out);
                    applyOmakase(out);
                }
            })
            .setNeutralButton("Reset", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    showOmakaseDialog(new Omakase.Settings());
                }
            })
            .setNegativeButton("Cancel", null)
            .create();
        showAnimated(d);
    }

    void applyOmakase(final Omakase.Settings s) {
        if (notes.isEmpty()) { setStatus(Strings.noNotes); return; }
        List<Sdp.NoteData> data = toProjectData().notes;
        Set<Integer> sel = new HashSet<Integer>();
        if (s.targetSelection) {
            if (!multiSelection.isEmpty()) {
                for (Note n : multiSelection) sel.add(notes.indexOf(n));
            } else if (selected != null) {
                sel.add(notes.indexOf(selected));
            }
            if (sel.isEmpty()) {
                setStatus(L("選択範囲がありません", "Nothing selected"));
                return;
            }
        }
        pushHistory();
        Omakase.PrefixProvider provider = bank == null ? null
            : new Omakase.PrefixProvider() {
                public String[] prefixSuffix(int midi) {
                    return bank.prefixSuffix(midi);
                }
            };
        Omakase.Result result = Omakase.apply(data, sel, s, bpm(), provider);
        notes.clear();
        for (Sdp.NoteData nd : data) notes.add(noteFromData(nd));
        selected = null;
        multiSelection.clear();
        if (result.suggestCvFirst && aliasMode != Voicebank.ResolveMode.CV_ONLY)
            setAliasMode(Voicebank.ResolveMode.CV_FIRST);
        syncFields(); updateSongInfo();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        String msg = L("おまかせ適用: ", "Omakase applied: ")
            + result.applied + L("ノート", " note(s)")
            + (result.endingAdded > 0
                ? L("、語尾+", ", endings +") + result.endingAdded : "");
        setStatus(msg);
        AppToast.show(this, msg);
    }

    // ---------- OpenUtau風UI: パート帯 / プロパティパネル / 表現レーン ----------
    void setLaneMode(int mode) {
        laneMode = mode;
        saveGodSettings();
        updateLaneButtons();
        if (bendLane != null) bendLane.invalidate();
    }
    void updateLaneButtons() {
        for (int i = 0; i < laneButtons.length; i++) {
            if (laneButtons[i] == null) continue;
            boolean active = i == laneMode;
            laneButtons[i].setBackground(roundBg(
                active ? themeAccentColor() : 0xFFEEEEEE, 12));
            laneButtons[i].setTextColor(active ? 0xFFFFFFFF : themeTextColor());
        }
    }

    void setPropertyPanelOpen(boolean open) {
        if (open) showNoteProperties();
    }

    /** ノートプロパティをダイアログで開く（旧プロパティタブの項目一式） */
    void showPropertyDialog() {
        if (propertyPanel == null) propertyPanel = buildPropertyPanel();
        refreshPropertyPanel();
        if (propertyPanel.getParent() instanceof ViewGroup)
            ((ViewGroup) propertyPanel.getParent()).removeView(propertyPanel);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        propertyPanel.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            Math.min(dp(540), (int)(screenH * 0.82f))));
        final String before = propertyFieldsSnapshot();
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ノートプロパティ", "Note Properties"))
            .setView(propertyPanel)
            .setPositiveButton(L("閉じる", "Close"),
                new android.content.DialogInterface.OnClickListener() {
                    public void onClick(
                            android.content.DialogInterface dialog, int w) {
                        // 変更があれば閉じるときに反映（Undo1回分）
                        if (selected != null
                                && !before.equals(propertyFieldsSnapshot()))
                            applyPropertyPanel();
                    }
                })
            .create();
        showAnimated(d);
    }
    String propertyFieldsSnapshot() {
        if (propLyric == null) return "";
        return propLyric.getText() + "|" + propMidi.getText() + "|"
            + propDetune.getText() + "|" + propIntensity.getText() + "|"
            + propVelocity.getText() + "|" + propModulation.getText() + "|"
            + propPortamento.getText() + "|" + propVibOn.isChecked() + "|"
            + propVibDepth.getProgress() + "|" + propVibPeriod.getProgress()
            + "|" + propVibStart.getProgress() + "|"
            + propVibFadeIn.getProgress() + "|"
            + propVibFadeOut.getProgress();
    }

    /** 下部タブ切替（ノート編集 / その他）。編集状態は保持 */
    void selectTab(int tab) {
        currentTab = tab;
        if (editPage != null)
            editPage.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        if (morePage != null)
            morePage.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 2; i++) {
            if (tabButtons[i] == null) continue;
            boolean active = i == tab;
            tabButtons[i].setBackground(roundBg(
                active ? themeAccentColor() : 0xFFEEEEEE, 12));
            tabButtons[i].setTextColor(active ? 0xFFFFFFFF : themeTextColor());
        }
        if (tab == 0 && roll != null) roll.invalidate();
    }

    /** 「その他」タブ: ツール・書き出し・表示/設定への入口 */
    LinearLayout buildMorePage() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(12), dp(8), dp(12), dp(16));
        form.setBackgroundColor(themeBarColor());
        // おまかせは一番目立つ位置に大きなボタンで
        Button omakaseBtn = btn(L("✨ おまかせ自動調整…", "✨ Omakase (Auto-tune)…"),
            new View.OnClickListener() {
                public void onClick(View v) { handleMenuId(88); }
            });
        omakaseBtn.setBackground(roundBg(themeAccentColor(), 16));
        omakaseBtn.setTextColor(0xFFFFFFFF);
        omakaseBtn.setTextSize(16);
        omakaseBtn.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams omLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        omLp.setMargins(0, dp(4), 0, dp(4));
        form.addView(omakaseBtn, omLp);
        omHeader(form, L("編集ツール", "Edit Tools"));
        moreButton(form, L("移調…", "Transpose…"), 87);
        moreButton(form, L("歌詞一括入力…", "Bulk Lyrics…"), 17);
        moreButton(form, L("全選択", "Select All"), 2000);
        moreButton(form, L("クオンタイズ", "Quantize"), 2004);
        moreButton(form, L("ヒューマナイズ", "Humanize"), 2005);
        moreButton(form, L("レガート", "Legato"), 2006);
        moreButton(form, L("スケールスナップ", "Scale Snap"), 2050);
        omHeader(form, L("再生設定", "Playback"));
        // 拍子・メトロノーム・速度・先頭へ（編集画面から移設）
        LinearLayout playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        playRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView barLabel = label(L("拍子", "Time sig."));
        barLabel.setPadding(0, 0, dp(4), 0);
        playRow.addView(barLabel);
        if (barButton.getParent() != null)
            ((android.view.ViewGroup) barButton.getParent()).removeView(barButton);
        playRow.addView(barButton);
        if (metronomeButton.getParent() != null)
            ((android.view.ViewGroup) metronomeButton.getParent())
                .removeView(metronomeButton);
        playRow.addView(metronomeButton);
        TextView speedLabel = label(L("速度", "Speed"));
        speedLabel.setPadding(dp(6), 0, dp(4), 0);
        playRow.addView(speedLabel);
        if (speedButton.getParent() != null)
            ((android.view.ViewGroup) speedButton.getParent())
                .removeView(speedButton);
        playRow.addView(speedButton);
        playRow.addView(btn(L("⏮ 先頭へ", "⏮ Start"),
            new View.OnClickListener() {
                public void onClick(View v) { seekToStart(); }
            }));
        HorizontalScrollView playScroll = new HorizontalScrollView(this);
        playScroll.setHorizontalScrollBarEnabled(false);
        playScroll.addView(playRow);
        form.addView(playScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        omHeader(form, L("シンガー・トラック", "Singer / Track"));
        if (trackRowView != null) {
            if (trackRowView.getParent() != null)
                ((android.view.ViewGroup) trackRowView.getParent())
                    .removeView(trackRowView);
            form.addView(trackRowView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        }
        omHeader(form, L("書き出し・保存", "Export / Save"));
        moreButton(form, Strings.exportWav, 3);
        moreButton(form, L("MIDI書き出し", "Export MIDI"), 94);
        moreButton(form, L("UST書き出し", "Export UST"), 84);
        moreButton(form, L("プロジェクト保存 (.sdpj)", "Save Project (.sdpj)"), 5);
        moreButton(form, L("プロジェクト複製", "Duplicate Project"), 92);
        moreButton(form, L("テンプレート保存", "Save Template"), 95);
        moreButton(form, L("テンプレート読み込み", "Load Template"), 96);
        moreButton(form, L("自動バックアップ", "Auto Backups"), 98);
        omHeader(form, L("AI", "AI"));
        moreButton(form, L("🤖 Gemini作曲（対話式）…",
            "🤖 Gemini Compose (chat)…"), 3126);
        moreButton(form, L("🎤 AI Pitch（オフライン）…",
            "🎤 AI Pitch (offline)…"), 3127);
        omHeader(form, "SynSpace");
        moreButton(form, L("🌐 SynSpaceに投稿…", "🌐 Post to SynSpace…"), 3124);
        moreButton(form, L("🌐 SynSpaceを開く（みんなの曲）",
            "🌐 Open SynSpace (shared songs)"), 3125);
        omHeader(form, L("表示", "Display"));
        Button themeBtn = btn(L("テーマ切替", "Switch Theme"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    handleMenuId(2200 + (themeIndex + 1) % 5);
                }
            });
        themeBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        themeBtn.setPadding(dp(14), 0, dp(14), 0);
        form.addView(themeBtn, moreLp());
        moreButton(form, L("ズームリセット", "Reset Zoom"), 2224);
        moreButton(form, L("全体フィット表示", "Fit All"), 2225);
        moreButton(form, L("ピッチカーブ表示切替", "Toggle Pitch Curve"), 53);
        omHeader(form, L("追加機能", "More Features"));
        moreButton(form, L("LineUnU（ベータ機能・ENUNU推論）", "LineUnU (beta feature, ENUNU inference)"), 3000);
        moreButton(form, L("コード進行ガイド…", "Chord Progression Guide…"), 3001);
        moreButton(form, L("メロディ自動生成…", "Generate Melody…"), 3002);
        moreButton(form, L("かなクイック入力…", "Kana Quick Input…"), 3003);
        moreButton(form, L("歌詞フレーズ挿入…", "Insert Lyric Phrase…"), 3004);
        moreButton(form, L("タップテンポ…", "Tap Tempo…"), 3005);
        moreButton(form, L("拍子を選ぶ…", "Time Signature…"), 3006);
        moreButton(form, L("ノート色分け…", "Note Coloring…"), 3007);
        moreButton(form, L("WAVを共有…", "Share WAV…"), 3008);
        moreButton(form, L("プロジェクトを共有 (.sdpj)…", "Share Project (.sdpj)…"), 3009);
        moreButton(form, L("ガイド録音…", "Guide Recording…"), 3010);
        moreButton(form, L("シンガー試聴", "Preview Singer"), 3011);
        moreButton(form, L("設定の書き出し/読み込み…", "Export/Import Settings…"), 3012);
        moreButton(form, L("文字サイズ…", "Text Size…"), 3013);
        omHeader(form, L("追加機能2", "More Features 2"));
        moreButton(form, L("ハーモニー自動生成…", "Auto Harmony…"), 3100);
        moreButton(form, L("アルペジオ生成…", "Arpeggio…"), 3101);
        moreButton(form, L("リズムパターン…", "Rhythm Pattern…"), 3102);
        moreButton(form, L("フレーズ色分け", "Phrase Coloring"), 3103);
        moreButton(form, L("歌詞変換（漢字/英語）…", "Lyric Convert…"), 3104);
        moreButton(form, L("ブレス自動提案", "Suggest Breaths"), 3105);
        moreButton(form, L("語尾処理プリセット…", "Ending Preset…"), 3106);
        moreButton(form, L("伴奏トラック…", "Accompaniment…"), 3107);
        moreButton(form, L("簡易ミキサー…", "Mixer…"), 3108);
        moreButton(form, L("マスタリング…", "Mastering…"), 3109);
        moreButton(form, L("ステム書き出し…", "Export Stems…"), 3110);
        moreButton(form, L("スペクトラム/波形…", "Spectrum/Waveform…"), 3111);
        moreButton(form, L("シンガーライブラリ…", "Singer Library…"), 3112);
        moreButton(form, L("エンジン聴き比べ…", "Compare Engines…"), 3113);
        moreButton(form, L("プロジェクト一覧…", "Project List…"), 3114);
        moreButton(form, L("USTX読み込み…", "Import USTX…"), 3115);
        moreButton(form, L("プロジェクト情報（作者等）…", "Project Info…"), 3116);
        moreButton(form, L("片手操作モード", "One-hand Mode"), 3117);
        moreButton(form, L("アクセントカラー…", "Accent Color…"), 3118);
        moreButton(form, L("ノート長プリセット…", "Note Length Preset…"), 3119);
        moreButton(form, L("スワイプでタブ切替", "Swipe Tabs"), 3120);
        moreButton(form, L("練習モード…", "Practice Mode…"), 3121);
        moreButton(form, L("音程トレーニング…", "Pitch Training…"), 3122);
        moreButton(form, L("統計（詳細）…", "Detailed Stats…"), 3123);
        omHeader(form, L("設定・ヘルプ", "Settings / Help"));
        moreButton(form, L("チュートリアル", "Tutorial"), 3014);
        moreButton(form, L("ヘルプ / よくある質問", "Help / FAQ"), 3015);
        moreButton(form, L("プロジェクト設定", "Project Settings"), 22);
        moreButton(form, L("プロジェクト統計", "Project Statistics"), 97);
        moreButton(form, L("キーボードショートカット", "Keyboard Shortcuts"), 99);
        moreButton(form, Strings.info, 40);
        Button updateBtn = btn(L("アップデートを確認", "Check for Updates"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    UpdateUi.check(NoteEditActivity.this, true);
                }
            });
        updateBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        updateBtn.setTextSize(15);
        updateBtn.setPadding(dp(14), 0, dp(14), 0);
        form.addView(updateBtn, moreLp());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        return page;
    }
    LinearLayout.LayoutParams moreLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.setMargins(0, dp(2), 0, dp(2));
        return lp;
    }
    void moreButton(LinearLayout form, String text, final int menuId) {
        Button b = btn(text, new View.OnClickListener() {
            public void onClick(View v) { handleMenuId(menuId); }
        });
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextSize(15);
        b.setPadding(dp(14), 0, dp(14), 0);
        form.addView(b, moreLp());
    }

    EditText panelInput(LinearLayout form, String labelText, String hint) {
        LinearLayout rowL = new LinearLayout(this);
        rowL.setOrientation(LinearLayout.HORIZONTAL);
        rowL.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = label(labelText);
        tv.setTextSize(14);
        rowL.addView(tv, new LinearLayout.LayoutParams(dp(116),
            ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText input = new EditText(this);
        styleInput(input);
        input.setHint(hint);
        rowL.addView(input, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        form.addView(rowL, lp);
        return input;
    }
    SeekBar panelSeek(LinearLayout form, String labelText, int max) {
        LinearLayout rowL = new LinearLayout(this);
        rowL.setOrientation(LinearLayout.HORIZONTAL);
        rowL.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = label(labelText);
        tv.setTextSize(14);
        rowL.addView(tv, new LinearLayout.LayoutParams(dp(116),
            ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setMinHeight(dp(48));
        android.content.res.ColorStateList tint =
            android.content.res.ColorStateList.valueOf(themeAccentColor());
        bar.setProgressTintList(tint);
        bar.setThumbTintList(tint);
        rowL.addView(bar, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        form.addView(rowL);
        return bar;
    }

    LinearLayout buildPropertyPanel() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(10), dp(8), dp(10), dp(12));
        form.setBackgroundColor(themeBarColor());
        TextView title = label(L("ノートプロパティ", "Note Properties"));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(15);
        form.addView(title);
        propEmptyLabel = label(L("ノート未選択（ノートを選ぶと編集できます）",
            "No note selected"));
        propEmptyLabel.setTextSize(12);
        propEmptyLabel.setTextColor(darkTheme() ? 0xFFBDBDBD : 0xFF757575);
        propEmptyLabel.setPadding(0, dp(2), 0, 0);
        form.addView(propEmptyLabel);
        omHeader(form, L("基本", "Basic"));
        propLyric = panelInput(form, L("歌詞", "Lyric"), L("あ", "a"));
        propMidi = panelInput(form, L("音程（MIDI）", "Pitch (MIDI)"), "60");
        propMidi.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        propIntensity = panelInput(form, L("強さ DYN", "Dynamics"), "100");
        propIntensity.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        // ピッチパターン（開始5種・終了5種、ワンタップ適用）
        omHeader(form, L("ピッチパターン", "Pitch Patterns"));
        final Button[] targetBtns = new Button[2];
        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] targetNames = {L("選択中のノート", "Selected"),
            L("全ノート", "All notes")};
        for (int i = 0; i < 2; i++) {
            final boolean all = i == 1;
            targetBtns[i] = btn(targetNames[i], new View.OnClickListener() {
                public void onClick(View v) {
                    pitchPatternAll = all;
                    for (int j = 0; j < 2; j++) {
                        boolean active = (j == 1) == pitchPatternAll;
                        targetBtns[j].setBackground(roundBg(
                            active ? themeAccentColor() : 0xFFEEEEEE, 12));
                        targetBtns[j].setTextColor(
                            active ? 0xFFFFFFFF : themeTextColor());
                    }
                }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, dp(48), 1f);
            tlp.setMargins(dp(2), dp(2), dp(2), dp(2));
            targetRow.addView(targetBtns[i], tlp);
        }
        targetBtns[0].setBackground(roundBg(themeAccentColor(), 12));
        targetBtns[0].setTextColor(0xFFFFFFFF);
        form.addView(targetRow);
        addPitchPatternButtons(form, true);
        addPitchPatternButtons(form, false);
        // 詳細は折りたたみ（デフォルト閉じ）
        final LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setVisibility(propDetailOpen ? View.VISIBLE : View.GONE);
        final Button detailToggle = btn("", null);
        detailToggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        detailToggle.setText(propDetailOpen
            ? L("詳細設定 ▲", "Advanced ▲") : L("詳細設定 ▼", "Advanced ▼"));
        detailToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                propDetailOpen = !propDetailOpen;
                detail.setVisibility(propDetailOpen
                    ? View.VISIBLE : View.GONE);
                detailToggle.setText(propDetailOpen
                    ? L("詳細設定 ▲", "Advanced ▲")
                    : L("詳細設定 ▼", "Advanced ▼"));
            }
        });
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        dtLp.setMargins(0, dp(6), 0, dp(2));
        form.addView(detailToggle, dtLp);
        form.addView(detail);
        propDetune = panelInput(detail, L("微分音（cent）", "Detune (cents)"), "0");
        propDetune.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
            | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        propVelocity = panelInput(detail, L("子音速度 VEL", "Velocity"), "100");
        propVelocity.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        propModulation = panelInput(detail, L("モジュレーション", "Modulation"), "0");
        propModulation.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        omHeader(detail, L("ポルタメント", "Portamento"));
        propPortamento = panelInput(detail, L("長さ（ms）", "Length (ms)"), "50");
        propPortamento.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        omHeader(detail, L("ビブラート", "Vibrato"));
        propVibOn = new CheckBox(this);
        propVibOn.setText(L("ビブラート", "Vibrato"));
        propVibOn.setTextColor(darkTheme() ? 0xFFEEEEEE : 0xFF333333);
        propVibOn.setMinHeight(dp(48));
        detail.addView(propVibOn);
        propVibDepth = panelSeek(detail, L("深さ（cent）", "Depth (cents)"), 100);
        propVibPeriod = panelSeek(detail, L("周期（ms）", "Period (ms)"), 400);
        propVibStart = panelSeek(detail, L("開始位置（%）", "Start (%)"), 100);
        propVibFadeIn = panelSeek(detail, L("フェードイン（%）", "Fade in (%)"), 100);
        propVibFadeOut = panelSeek(detail, L("フェードアウト（%）", "Fade out (%)"), 100);
        Button apply = btn(L("適用", "Apply"), new View.OnClickListener() {
            public void onClick(View v) { applyPropertyPanel(); }
        });
        apply.setBackground(roundBg(themeAccentColor(), 16));
        apply.setTextColor(0xFFFFFFFF);
        apply.setTextSize(16);
        apply.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        apLp.setMargins(0, dp(8), 0, 0);
        form.addView(apply, apLp);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        return panel;
    }


    /** 開始/終了ピッチパターンのボタン列（名前付き、2列） */
    void addPitchPatternButtons(LinearLayout form, final boolean start) {
        TextView sub = label(start
            ? L("開始パターン（しゃくり）", "Start patterns")
            : L("終了パターン（フォール）", "End patterns"));
        sub.setTextSize(13);
        sub.setTypeface(Typeface.DEFAULT_BOLD);
        sub.setPadding(0, dp(6), 0, dp(2));
        form.addView(sub);
        String[] names = start
            ? new String[]{L("下からしゃくり上げ", "Scoop up"),
                L("上から落とし込み", "Drop in"),
                L("深いしゃくり", "Deep scoop"),
                L("軽いしゃくり", "Light scoop"),
                L("沈んでから上がる", "Dip then rise")}
            : new String[]{L("下へフォール", "Fall down"),
                L("上へ跳ね上げ", "Jump up"),
                L("深いフォール", "Deep fall"),
                L("軽いフォール", "Light fall"),
                L("上がってから落とす", "Rise then fall")};
        LinearLayout rowL = null;
        for (int i = 0; i < names.length; i++) {
            if (i % 2 == 0) {
                rowL = new LinearLayout(this);
                rowL.setOrientation(LinearLayout.HORIZONTAL);
                form.addView(rowL);
            }
            final int index = i;
            Button b = btn(names[i], new View.OnClickListener() {
                public void onClick(View v) {
                    applyPitchPattern(start, index);
                }
            });
            b.setTextSize(13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, dp(52), 1f);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            rowL.addView(b, lp);
        }
    }

    /** ピッチパターンを選択中（複数選択含む）または全ノートへ適用。Undo1回分。 */
    void applyPitchPattern(boolean start, int index) {
        List<Note> targets = new ArrayList<Note>();
        if (pitchPatternAll) targets.addAll(notes);
        else if (!multiSelection.isEmpty()) targets.addAll(multiSelection);
        else if (selected != null) targets.add(selected);
        if (targets.isEmpty()) { setStatus(Strings.noNotes); return; }
        pushHistory();
        for (Note n : targets) {
            List<PitchCurve.BendPoint> next = start
                ? PitchPatterns.applyStart(n.bend, index, n.len)
                : PitchPatterns.applyEnd(n.bend, index, n.len);
            n.bend.clear();
            n.bend.addAll(next);
        }
        dirty = true;
        scheduleAutosave();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(L("ピッチパターンを適用しました（", "Pitch pattern applied (")
            + targets.size() + L("ノート）", " notes)"));
    }

    void refreshPropertyPanel() {
        if (propLyric == null) return;
        boolean has = selected != null;
        View[] views = {propLyric, propMidi, propDetune, propIntensity,
            propVelocity, propModulation, propPortamento, propVibOn,
            propVibDepth, propVibPeriod, propVibStart, propVibFadeIn,
            propVibFadeOut};
        for (View v : views) {
            v.setEnabled(has);
            v.setAlpha(has ? 1f : 0.55f);
        }
        if (propEmptyLabel != null)
            propEmptyLabel.setVisibility(has ? View.GONE : View.VISIBLE);
        if (!has) {
            propLyric.setText(""); propMidi.setText("");
            propDetune.setText(""); propIntensity.setText("");
            propVelocity.setText(""); propModulation.setText("");
            propPortamento.setText("");
            propVibOn.setChecked(false);
            return;
        }
        Note n = selected;
        propLyric.setText(n.lyric);
        propMidi.setText(String.valueOf(n.midi));
        double detune = 0;
        for (PitchCurve.BendPoint b : n.bend)
            if (b.ratio == 0) detune = b.cents;
        propDetune.setText(String.valueOf((int) detune));
        propIntensity.setText(String.valueOf(
            Double.isNaN(n.intensity) ? 100 : (int) n.intensity));
        propVelocity.setText(String.valueOf(
            Double.isNaN(n.velocity) ? 100 : (int) n.velocity));
        propModulation.setText(String.valueOf(
            Double.isNaN(n.modulation) ? 0 : (int) n.modulation));
        propPortamento.setText(String.valueOf(
            Double.isNaN(n.portamentoMs) ? (int) portamentoMs
                : (int) n.portamentoMs));
        propVibOn.setChecked(n.vibrato.on);
        propVibDepth.setProgress((int) n.vibrato.depthCents);
        propVibPeriod.setProgress((int) n.vibrato.periodMs);
        propVibStart.setProgress((int) n.vibrato.startPct);
        propVibFadeIn.setProgress((int) n.vibrato.fadeInPct);
        propVibFadeOut.setProgress((int) n.vibrato.fadeOutPct);
    }

    void applyPropertyPanel() {
        if (selected == null) return;
        pushHistory();
        Note n = selected;
        String lyric = propLyric.getText().toString().trim();
        if (!lyric.isEmpty()) n.lyric = lyric;
        int midi = (int) parseDouble(propMidi.getText().toString(), n.midi);
        n.midi = Math.max(NoteOps.MIN_MIDI, Math.min(NoteOps.MAX_MIDI, midi));
        double detune = parseDouble(propDetune.getText().toString(), 0);
        boolean found = false;
        for (PitchCurve.BendPoint b : n.bend)
            if (b.ratio == 0) { b.cents = detune; found = true; }
        if (!found && detune != 0)
            n.bend.add(0, new PitchCurve.BendPoint(0, detune));
        n.intensity = parseDouble(propIntensity.getText().toString(), 100);
        n.velocity = parseDouble(propVelocity.getText().toString(), 100);
        n.modulation = parseDouble(propModulation.getText().toString(), 0);
        n.portamentoMs = parseDouble(propPortamento.getText().toString(),
            portamentoMs);
        n.vibrato.on = propVibOn.isChecked();
        n.vibrato.depthCents = propVibDepth.getProgress();
        n.vibrato.periodMs = Math.max(50, propVibPeriod.getProgress());
        n.vibrato.startPct = propVibStart.getProgress();
        n.vibrato.fadeInPct = propVibFadeIn.getProgress();
        n.vibrato.fadeOutPct = propVibFadeOut.getProgress();
        syncFields();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(Strings.propsApplied);
    }

    // ---------- ファイル ----------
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
    void createDoc(int req, String name, String mime) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, name);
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
    void writeAll(Uri uri, byte[] data) throws IOException {
        OutputStream out = getContentResolver().openOutputStream(uri);
        out.write(data); out.close();
    }
    String displayName(Uri uri, String fallback) {
        try {
            android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && !c.isNull(0)) {
                        String name = c.getString(0);
                        if (name != null && !name.isEmpty()) return name;
                    }
                } finally { c.close(); }
            }
        } catch (Exception ignored) {}
        return fallback;
    }
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (req == REQ_BANK) {
            setStatus(Strings.loadingBank);
            new Thread(new Runnable() { public void run() {
                try {
                    final Singers.Singer singer = Singers.importZip(
                        NoteEditActivity.this,
                        getContentResolver().openInputStream(uri));
                    runOnUiThread(new Runnable() { public void run() {
                        dirty = true;
                        scheduleAutosave();
                        loadSinger(singer.id, null);
                        if (pendingSingerRefresh != null) pendingSingerRefresh.run();
                        if (pendingSingerImported != null) pendingSingerImported.run();
                        pendingSingerRefresh = null; pendingSingerImported = null;
                        setStatus(Strings.singerAdded(singer.name));
                    } });
                } catch (final Throwable e) { // OOM含め落とさない
                    toastError(Strings.bankLoadFail(errMsg(e)));
                }
            } }).start();
        } else if (req == REQ_SDP_OUT) {
            try {
                writeAll(uri, Sdp.toZip(toProjectData()));
                writeBackupGeneration();
                dirty = false;
                AppUi.clearAutosave(this);   // 明示保存済みなので自動保存は不要
                AppUi.recordRecent(this, uri, data.getFlags(), projectName,
                    bank != null ? bank.name : singerName);
                setStatus(Strings.projectSaved(projectName));
            } catch (Exception e) {
                toastError(Strings.projectSaveFail(e.getMessage()));
            }
        } else if (req == REQ_SDP_DUP) {
            // 複製保存: 元の保存先・未保存状態・自動保存は変えない
            try {
                writeAll(uri, Sdp.toZip(toProjectData()));
                setStatus(Strings.projectDuplicated + ": " + projectName);
                AppToast.show(this, Strings.projectDuplicated);
            } catch (Exception e) {
                toastError(Strings.projectSaveFail(e.getMessage()));
            }
        } else if (req == REQ_MIDI_OUT) {
            try {
                writeAll(uri, Midi.export(toProjectData()));
                setStatus(Strings.midiExported());
                AppToast.show(this, Strings.midiExported());
            } catch (Exception e) {
                toastError(Strings.projectSaveFail(e.getMessage()));
            }
        } else if (req == REQ_MIDI_IN) {
            new Thread(new Runnable() { public void run() {
                try {
                    byte[] bytes = readAll(uri);
                    String name = displayName(uri, "MIDI")
                        .replaceAll("(?i)\\.(mid|midi)$", "");
                    final Sdp.ProjectData proj = Midi.parse(bytes, name);
                    runOnUiThread(new Runnable() { public void run() {
                        applyProjectData(proj);
                        setStatus(Strings.midiImported(proj.notes.size())
                            + " / " + proj.name);
                    } });
                } catch (final Throwable e) { // 壊れたMIDIでも落とさない
                    runOnUiThread(new Runnable() { public void run() {
                        toastError(Strings.midiImportFail(errMsg(e)));
                    } });
                }
            } }).start();
        } else if (req == REQ_UST_OUT) {
            try {
                writeAll(uri, Ust.export(toProjectData()));
                setStatus(Strings.ustExported());
                AppToast.show(this, Strings.ustExported());
            } catch (Exception e) {
                toastError(Strings.projectSaveFail(e.getMessage()));
            }
        } else if (req == REQ_SDP_IN || req == REQ_UST_IN) {
            final int grantFlags = data.getFlags();
            new Thread(new Runnable() { public void run() {
                try {
                    byte[] bytes = readAll(uri);
                    boolean isUst = Ust.looksLikeUst(bytes);
                    boolean isUstx = Ustx.looksLikeUstx(bytes);
                    final Sdp.ProjectData proj = isUstx
                        ? Ustx.parse(bytes, projectName)
                        : isUst
                        ? Ust.parse(bytes, projectName)
                        : Sdp.parse(bytes);
                    if (!isUst)
                        AppUi.recordRecent(NoteEditActivity.this, uri,
                            grantFlags, proj.name, proj.singerName);
                    runOnUiThread(new Runnable() { public void run() {
                        applyProjectData(proj);
                        setStatus(Strings.projectOpened(proj.name)
                            + " (" + proj.notes.size() + ")");
                    } });
                } catch (final Exception e) {
                    toastError(Strings.projectOpenFail(e.getMessage()));
                }
            } }).start();
        } else if (req == REQ_SDE) {
            try {
                Sde s = Sde.parse(readAll(uri));
                File dir = engineDir(); dir.mkdirs();
                String fn = s.id + ".sde";
                FileOutputStream fos = new FileOutputStream(new File(dir, fn));
                fos.write(s.rawZip); fos.close();
                s.fileName = fn;
                loadEngines();
                int idx = 0;
                for (int i = 0; i < engines.size(); i++)
                    if (engines.get(i).id.equals(s.id)) idx = i;
                currentEngine = engines.get(idx);
                saveEnginePref();
                setStatus(Strings.engineAdded(s.name, s.version));
            } catch (Exception e) {
                toastError(Strings.sdeLoadFail(e.getMessage()));
            }
        } else if (req == REQ_WAV) {
            setStatus(Strings.exportingWav);
            final RenderDialog renderDialog = new RenderDialog();
            renderDialog.begin();
            new Thread(new Runnable() { public void run() {
                try {
                    double[] mono = renderSong(renderDialog);
                    for (int i = 0; i < mono.length; i++)
                        mono[i] *= mixer.vocalVol;
                    double[][] stereo = Fx.process(mono, FaveEngine.SR, fx);
                    stereo = applyAccompAndMaster(stereo);
                    writeAll(uri, Voicebank.encodeWavStereo(
                        stereo[0], stereo[1]));
                    renderDialog.finish();
                    if (lastMissingCount > 0) toastError(Strings.aliasMissing(lastMissingCount));
                    setStatus(lastMissingCount > 0
                        ? Strings.aliasMissing(lastMissingCount)
                        : Strings.wavExported);
                } catch (RenderCancelled e) {
                    renderDialog.finish();
                    setStatus(Strings.renderCancelled);
                } catch (Exception e) {
                    renderDialog.finish();
                    toastError(Strings.wavExportFail(e.getMessage()));
                }
            } }).start();
        } else if (req == REQ_ACCOMP) {
            final String name = displayName(uri, "accomp");
            setStatus(L("伴奏を読み込んでいます…", "Loading accompaniment…"));
            new Thread(new Runnable() { public void run() {
                try {
                    byte[] bytes = readAll(uri, 256L * 1024 * 1024);
                    double[][] decoded = decodeAudioBytes(bytes, name);
                    accompL = decoded[0]; accompR = decoded[1];
                    accompName = name;
                    saveAccompFile(bytes, name);
                    saveGodSettings();
                    setStatus(L("伴奏を読み込みました: ",
                        "Accompaniment loaded: ") + name);
                } catch (final Throwable e) {
                    toastError(L("伴奏を読めませんでした（WAV/MP3対応）: ",
                        "Could not load accompaniment (WAV/MP3): ")
                        + errMsg(e));
                }
            } }).start();
        } else if (req == REQ_USTX_IN) {
            new Thread(new Runnable() { public void run() {
                try {
                    byte[] bytes = readAll(uri);
                    String name = displayName(uri, "USTX")
                        .replaceAll("(?i)\\.ustx$", "");
                    final Sdp.ProjectData proj = Ustx.parse(bytes, name);
                    runOnUiThread(new Runnable() { public void run() {
                        applyProjectData(proj);
                        setStatus(L("USTXを読み込みました: ",
                            "USTX imported: ") + proj.name
                            + " (" + proj.notes.size() + ")");
                    } });
                } catch (final Throwable e) {
                    runOnUiThread(new Runnable() { public void run() {
                        toastError(L("USTXを読めませんでした: ",
                            "Could not import USTX: ") + errMsg(e));
                    } });
                }
            } }).start();
        } else if (req == REQ_STEM_VOCAL) {
            setStatus(Strings.exportingWav);
            final RenderDialog renderDialog = new RenderDialog();
            renderDialog.begin();
            new Thread(new Runnable() { public void run() {
                try {
                    double[] mono = renderSong(renderDialog);
                    for (int i = 0; i < mono.length; i++)
                        mono[i] *= mixer.vocalVol;
                    double[][] stereo = Fx.process(mono, FaveEngine.SR, fx);
                    Mixer.master(stereo[0], stereo[1], FaveEngine.SR, mixer);
                    writeAll(uri, Voicebank.encodeWavStereo(
                        stereo[0], stereo[1]));
                    renderDialog.finish();
                    setStatus(L("ボーカルステムを書き出しました",
                        "Vocal stem exported"));
                } catch (Exception e) {
                    renderDialog.finish();
                    toastError(Strings.wavExportFail(e.getMessage()));
                }
            } }).start();
        } else if (req == REQ_STEM_ACCOMP) {
            new Thread(new Runnable() { public void run() {
                try {
                    if (accompL == null) loadAccompFile();
                    if (accompL == null) {
                        setStatus(L("伴奏が読み込まれていません",
                            "No accompaniment loaded"));
                        return;
                    }
                    int len = Mixer.mixLength(0, accompL.length,
                        FaveEngine.SR, mixer.accompOffsetSec);
                    double[][] stem = Mixer.accompStem(accompL, accompR,
                        Math.max(len, 1), FaveEngine.SR, mixer.accompVol,
                        mixer.accompOffsetSec);
                    writeAll(uri, Voicebank.encodeWavStereo(stem[0], stem[1]));
                    setStatus(L("伴奏ステムを書き出しました",
                        "Accompaniment stem exported"));
                } catch (Exception e) {
                    toastError(Strings.wavExportFail(e.getMessage()));
                }
            } }).start();
        } else if (req == REQ_SDE_OUT) {
            try {
                writeAll(uri, exportSde().toZip());
                pendingSdeParams = null;
                setStatus(Strings.sdeExported);
            } catch (Exception e) { toastError(Strings.sdeExportFail(e.getMessage())); }
        }
    }

    // ---------- エンジン管理 ----------
    File engineDir() { return new File(getFilesDir(), "engines"); }
    void loadEngines() {
        engines.clear();
        engines.add(Sde.builtin());
        engines.add(Sde.builtinTsuru());
        engines.add(Sde.builtinFsyn());
        File[] fs = engineDir().listFiles();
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
                    Sde s = Sde.parse(bos.toByteArray());
                    s.fileName = f.getName();
                    engines.add(s);
                } catch (Exception ignored) {}
            }
        }
        String prefId = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getString("engineId", Sde.BUILTIN_ID);
        currentEngine = engines.get(0);
        for (Sde s : engines) if (s.id.equals(prefId)) currentEngine = s;
    }
    void saveEnginePref() {
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putString("engineId", currentEngine.id)
            .putString("engineName", currentEngine.name)
            .apply();
    }
    void deleteEngine() {
        if (currentEngine.isBuiltin()) {
            setStatus(Strings.builtinCantDelete); return;
        }
        new File(engineDir(), currentEngine.fileName).delete();
        loadEngines(); saveEnginePref();
        setStatus(Strings.engineDeleted);
    }
    Sde exportSde() {
        Sde s = new Sde();
        boolean builtin = currentEngine.isBuiltin();
        s.id = builtin ? "lisyn" : currentEngine.id;
        s.name = currentEngine.name; s.version = currentEngine.version;
        s.author = currentEngine.author; s.type = "lisyn";
        s.description = currentEngine.description;
        s.params = pendingSdeParams != null
            ? pendingSdeParams.copy() : currentEngine.params.copy();
        return s;
    }

    // ---------- レンダリング進捗ダイアログ ----------
    interface RenderProgress {
        void onProgress(int done, int total);
        boolean isCancelled();
    }
    static class RenderCancelled extends RuntimeException {}

    /**
     * レンダリング中ダイアログ。300ms以上かかる場合のみ表示し
     * （短いレンダリングでチカチカしない）、キャンセルボタンで中断できる。
     */
    class RenderDialog implements RenderProgress {
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean finished =
            new java.util.concurrent.atomic.AtomicBoolean(false);
        AlertDialog dialog;
        ProgressBar bar;
        TextView label;
        long shownAt = 0;
        final Runnable showTask = new Runnable() {
            public void run() {
                if (finished.get() || isFinishing()) return;
                LinearLayout form = new LinearLayout(NoteEditActivity.this);
                form.setOrientation(LinearLayout.VERTICAL);
                form.setPadding(dp(24), dp(16), dp(24), dp(8));
                label = new TextView(NoteEditActivity.this);
                label.setText(Strings.renderingProgress(0, 0));
                form.addView(label);
                bar = new ProgressBar(NoteEditActivity.this, null,
                    android.R.attr.progressBarStyleHorizontal);
                bar.setIndeterminate(true);
                form.addView(bar);
                dialog = new AlertDialog.Builder(NoteEditActivity.this)
                    .setTitle(Strings.renderingTitle)
                    .setView(form)
                    .setCancelable(false)
                    .setNegativeButton(Strings.cancel,
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                cancelled.set(true);
                            }
                        })
                    .create();
                shownAt = System.currentTimeMillis();
                dialog.show();
            }
        };
        void begin() { handler.postDelayed(showTask, 300); }
        public boolean isCancelled() { return cancelled.get(); }
        public void onProgress(final int done, final int total) {
            runOnUiThread(new Runnable() { public void run() {
                if (dialog != null && dialog.isShowing()) {
                    if (label != null)
                        label.setText(Strings.renderingProgress(done, total));
                    if (bar != null && total > 0) {
                        bar.setIndeterminate(false);
                        bar.setMax(total);
                        bar.setProgress(done);
                    }
                }
            } });
        }
        void finish() {
            finished.set(true);
            handler.removeCallbacks(showTask);
            runOnUiThread(new Runnable() { public void run() {
                if (dialog != null && dialog.isShowing()) {
                    long wait = shownAt + 500 - System.currentTimeMillis();
                    if (wait > 0) {
                        handler.postDelayed(new Runnable() {
                            public void run() {
                                if (dialog != null) dialog.dismiss();
                            }
                        }, wait);
                    } else {
                        dialog.dismiss();
                    }
                }
            } });
        }
    }

    // ---------- 合成 ----------
    double bpm() {
        try {
            double v = Double.parseDouble(bpmField.getText().toString());
            if (Double.isNaN(v) || Double.isInfinite(v) || v <= 0)
                return 120;
            return Math.max(20, Math.min(400, v));
        } catch (Exception e) { return 120; }
    }
    double[] renderSong() throws IOException { return renderSong(null); }
    double[] renderSong(RenderProgress progress) throws IOException {
        return renderSong(progress, bpm());
    }
    /** bpmOverride は再生速度適用後の実効BPM（WAV書き出しは通常BPM） */
    double[] renderSong(RenderProgress progress, double bpmOverride)
            throws IOException {
        // レンダリング開始時点のスナップショットで合成する。
        // UIスレッドの編集と競合せず、編集中の変更を消さない。
        List<Note> snapshot = new ArrayList<Note>();
        for (Note n : notes) snapshot.add(n.copy());
        double[] mono = renderSongInternal(progress, bpmOverride, snapshot,
            currentEngine);
        if (harmonyOn && !snapshot.isEmpty()) {
            // ハーモニー: 音高だけ変えたコピーを同じ経路でレンダリングし混ぜる
            {
                List<Sdp.NoteData> src = new ArrayList<Sdp.NoteData>();
                for (Note n : snapshot) {
                    Sdp.NoteData nd = new Sdp.NoteData();
                    nd.beat = n.beat; nd.len = n.len; nd.midi = n.midi;
                    nd.lyric = n.lyric; nd.flags = n.flags;
                    src.add(nd);
                }
                List<Sdp.NoteData> harm = Beta2.harmony(src,
                    harmonyInterval, true);
                List<Note> harmNotes = new ArrayList<Note>();
                for (int i = 0; i < harm.size(); i++) {
                    Note hn = snapshot.get(i).copy();
                    hn.midi = harm.get(i).midi;
                    harmNotes.add(hn);
                }
                double[] harmMono = renderSongInternal(progress,
                    bpmOverride, harmNotes, currentEngine);
                int len = Math.max(mono.length, harmMono.length);
                double[] mixed = new double[len];
                System.arraycopy(mono, 0, mixed, 0, mono.length);
                for (int i = 0; i < harmMono.length; i++)
                    mixed[i] += harmMono[i] * harmonyVol;
                double peak = 0;
                for (double v : mixed) peak = Math.max(peak, Math.abs(v));
                if (peak > 0.95)
                    for (int i = 0; i < mixed.length; i++)
                        mixed[i] *= 0.95 / peak;
                mono = mixed;
            }
        }
        lastRenderMono = mono;
        return mono;
    }
    /** エンジン種別で1ノート合成を振り分ける（FSyn/TSURU/Fave） */
    static double[] renderWithEngine(Sde engine, double[] seg,
            FaveEngine.Frq frq, Params p, double targetMs, double fixedMs,
            double bpm, FaveEngine.F0Curve curve) {
        if (engine != null && engine.isFsyn())
            return FSynEngine.render(seg, frq, p, targetMs, fixedMs, bpm, curve);
        if (engine != null && engine.isTsuru())
            return TsuruEngine.render(seg, frq, p, targetMs, fixedMs, bpm, curve);
        return FaveEngine.render(seg, frq, p, targetMs, fixedMs, bpm, curve);
    }
    double[] renderSongInternal(RenderProgress progress, double bpmOverride,
                                List<Note> renderNotes, Sde engine)
            throws IOException {
        applyFieldsSilent();
        // 内蔵ボイス以外が選択中なのに音源が使えない場合は、
        // 内蔵ボイスで誤魔化さずエラーにする（呼び出し側がトースト表示）
        String guard = Notice.renderGuard(singerId, Singers.BUILTIN_ID,
            bank != null,
            useLineUnu && lineUnuEngine != null && lineUnuEngine.ready());
        if (guard != null)
            throw new IOException(L("シンガー「", "Singer \"")
                + singerName + L("」を使えません",
                    "\" is not available")
                + (singerLoadError.isEmpty() ? ""
                    : ": " + singerLoadError));
        if (useLineUnu && lineUnuEngine != null && lineUnuEngine.ready()) {
            Sdp.ProjectData proj = toProjectData(renderNotes);
            proj.engineId = engine.id;
            proj.bpm = bpmOverride > 0 ? bpmOverride : bpm();
            lastMissingCount = 0;
            double totalBeat = 0;
            for (Note n : renderNotes)
                totalBeat = Math.max(totalBeat, n.beat + n.len);
            checkRenderDuration(totalBeat, proj.bpm);
            lastTotalBeat = totalBeat;
            final RenderProgress rp = progress;
            return LineUnu.synthesize(lineUnuEngine, proj,
                rp == null ? null : new LineUnu.Progress() {
                    public void onProgress(double ratio, String stage)
                            throws IOException {
                        if (rp.isCancelled()) throw new RenderCancelled();
                        rp.onProgress((int) (ratio * 100), 100);
                    }
                });
        }
        List<Note> sorted = new ArrayList<Note>(renderNotes);
        Collections.sort(sorted, new Comparator<Note>() {
            public int compare(Note a, Note b) { return Double.compare(a.beat, b.beat); }
        });
        double bpm = bpmOverride > 0 ? bpmOverride : bpm(), spb = 60.0 / bpm;
        double totalBeat = 0;
        for (Note n : sorted) totalBeat = Math.max(totalBeat, n.beat + n.len);
        checkRenderDuration(totalBeat, bpm);
        lastTotalBeat = totalBeat;
        int total = (int)((totalBeat * spb + 0.5) * FaveEngine.SR);
        int mixLen = Math.max(total, FaveEngine.SR / 2);
        lastMissingCount = 0;
        List<Envelope.Clip> clips = new ArrayList<Envelope.Clip>();
        String prevVowel = "";
        Note prevNote = null;
        Envelope.Clip prevClip = null;
        int noteIndex = 0;
        for (Note n : sorted) {
            if (progress != null) {
                if (progress.isCancelled()) throw new RenderCancelled();
                progress.onProgress(noteIndex, sorted.size());
            }
            noteIndex++;
            boolean adjacentPrev = prevNote != null
                && Math.abs(prevNote.beat + prevNote.len - n.beat) < 0.001;
            double[] seg; FaveEngine.Frq frq; double fixedMs, preMs = 0, overlapMs = 0;
            Voicebank.Oto oto = bank != null
                ? bank.resolve(n.lyric, n.midi, prevVowel, aliasMode) : null;
            if (bank != null && oto == null && aliasMode.isOnly()) {
                // 「のみ」モードで該当エイリアスが無いノートは無音（通知は呼び出し側）
                lastMissingCount++;
                prevVowel = Voicebank.vowelOf(n.lyric);
                prevNote = n; prevClip = null;
                continue;
            }
            if (oto != null) {
                Voicebank.Segment s = bank.segment(oto);
                seg = s.samples; frq = s.frq; fixedMs = s.fixedMs;
                preMs = Math.max(0, Double.isNaN(n.preutteranceMs)
                    ? oto.preutterance : n.preutteranceMs);
                overlapMs = Math.max(0, Double.isNaN(n.overlapMs)
                    ? oto.overlap : n.overlapMs);
            } else {
                seg = builtinVoice(n.lyric);
                frq = builtinFrq.get(n.lyric);
                if (frq == null) { frq = FaveEngine.analyzeYin(seg); builtinFrq.put(n.lyric, frq); }
                fixedMs = 60;
                preMs = 60; overlapMs = 0;  // 内蔵ボイス: 子音60msが拍の手前に来る
            }
            final double freq = 440.0 * Math.pow(2, (n.midi - 69) / 12.0);
            Params p = engine.params.withFlags(n.flags);
            if (!Double.isNaN(n.intensity)) p.intensity = n.intensity;
            if (!Double.isNaN(n.modulation)) p.modulation = n.modulation;
            if (!Double.isNaN(n.velocity)) p.velocity = n.velocity;
            double targetMs = n.len * spb * 1000 + preMs;
            // ポルタメント: 隣接する前ノートから滑らかに遷移
            double prevFreq = 0, portMs = 0;
            if (adjacentPrev && prevNote.midi != n.midi) {
                prevFreq = 440.0 * Math.pow(2, (prevNote.midi - 69) / 12.0);
                portMs = Double.isNaN(n.portamentoMs) ? portamentoMs : n.portamentoMs;
            }
            FaveEngine.F0Curve curve = PitchCurve.curve(freq, n.bend, n.vibrato,
                n.len * spb, preMs / 1000.0, prevFreq, portMs);
            double[] rendered = renderWithEngine(engine, seg, frq, p,
                targetMs, fixedMs, bpm, curve);
            Envelope.Clip clip = new Envelope.Clip();
            clip.samples = rendered;
            clip.beatSample = (int)Math.round(n.beat * spb * FaveEngine.SR);
            clip.startSample = (int)Math.round(
                (n.beat * spb - preMs / 1000) * FaveEngine.SR);
            clip.overlapMs = overlapMs;
            clip.env = n.env.copy();
            clip.adjacentPrev = adjacentPrev && prevClip != null;
            if (clip.adjacentPrev) {
                prevClip.adjacentNext = true;
                prevClip.nextOverlapMs = overlapMs;
                prevClip.nextPreMs = preMs;
                clip.prevLenMs = prevNote.len * spb * 1000;
            }
            clips.add(clip);
            prevVowel = Voicebank.vowelOf(n.lyric);
            prevNote = n; prevClip = clip;
        }
        if (progress != null) {
            if (progress.isCancelled()) throw new RenderCancelled();
            progress.onProgress(sorted.size(), sorted.size());
        }
        // 隣接ノート間は等パワークロスフェード（Envelope.mix）
        double[] mix = Envelope.mix(clips, mixLen, FaveEngine.SR);
        if (fx.breath) {
            List<Sdp.NoteData> ndList = new ArrayList<Sdp.NoteData>();
            for (Note n : sorted) {
                Sdp.NoteData nd = new Sdp.NoteData();
                nd.beat = n.beat; nd.len = n.len; nd.midi = n.midi;
                nd.lyric = n.lyric;
                ndList.add(nd);
            }
            Fx.addBreathMarkers(mix, FaveEngine.SR, ndList, bpm);
        }
        double peak = 0;
        for (double v : mix) peak = Math.max(peak, Math.abs(v));
        if (peak > 0.89) for (int i = 0; i < mix.length; i++) mix[i] *= 0.89 / peak;
        return mix;
    }
    void applyFieldsSilent() {
        // レンダリングスレッドからUIを触らないための空実装（反映はボタンで行う）
    }

    /** 内蔵フォルマントボイス（C4収録想定の合成サンプル） */
    double[] builtinVoice(String lyric) {
        double[] cached = builtinCache.get(lyric);
        if (cached != null) return cached;
        String v = Voicebank.vowelOf(lyric);
        double[][] formants = {
            {800,1200,2500}, {300,2300,3000}, {350,800,2400}, {500,1800,2600}, {450,900,2400}};
        int vi = "aiueo".indexOf(v); if (vi < 0) vi = 0;
        double[] f = formants[vi];
        int len = (int)(0.7 * FaveEngine.SR);
        double[] out = new double[len];
        double f0 = 261.63;
        boolean consonant = lyric.length() > 0 && !"あいうえおん".contains(lyric);
        Random rnd = new Random(lyric.hashCode());
        double noiseSm = 0;
        for (int i = 0; i < len; i++) {
            double t = (double)i / FaveEngine.SR;
            double env = Math.min(1, i / (0.02 * FaveEngine.SR))
                       * Math.min(1, (len - i) / (0.08 * FaveEngine.SR));
            double s = 0;
            for (int h = 1; h <= 40; h++) {
                double freq = f0 * h;
                if (freq > 8000) break;
                double gain = 0.15;
                for (double fm : f) {
                    double d = (freq - fm) / 300;
                    gain += Math.exp(-d * d);
                }
                s += Math.sin(2 * Math.PI * freq * t) * gain / h;
            }
            s *= 0.35 * env;
            if (consonant && i < 0.06 * FaveEngine.SR) {
                noiseSm = noiseSm * 0.7 + (rnd.nextDouble() * 2 - 1) * 0.3;
                double w = i / (0.06 * FaveEngine.SR);
                s = s * w + noiseSm * 0.25 * (1 - w);
            }
            out[i] = s;
        }
        builtinCache.put(lyric, out);
        return out;
    }

    // ---------- 再生 ----------
    static String formatTime(double sec) {
        if (sec < 0) sec = 0;
        int ms = (int)Math.round(sec * 1000);
        return String.format(Locale.ROOT, "%02d:%02d.%03d",
            ms / 60000, (ms / 1000) % 60, ms % 1000);
    }
    void seekToStart() {
        manualScrollAt = System.currentTimeMillis();
        if (roll != null) roll.beatOffset = 0;
        seekToBeat(0);
    }
    /** 最後のノートの終わりへ（ノートが無ければ曲頭）。再生中でもシーク可。 */
    void seekToEnd() {
        double end = 0;
        for (Note n : notes) end = Math.max(end, n.beat + n.len);
        manualScrollAt = System.currentTimeMillis();
        if (roll != null) {
            double vb = roll.visibleBeats();
            roll.beatOffset = Math.max(0, end - vb * 0.75);
        }
        seekToBeat(end);
    }
    void startPlay() {
        if (notes.isEmpty()) { setStatus(Strings.noNotes); return; }
        applyFields(false);
        stopPreview();
        playing = true;
        seekRequested = false;
        activeBpm = bpm() * playSpeed;   // 表示BPMは元のまま、実効テンポだけ変更
        double totalBeat = 0;
        for (Note n : notes) totalBeat = Math.max(totalBeat, n.beat + n.len);
        if (playheadBeat >= totalBeat) playheadBeat = 0;
        final double startBeat = playheadBeat;
        playSamplePos = (int)Math.round(startBeat * 60.0 / activeBpm * FaveEngine.SR);
        playButton.setText(Strings.stop);
        setStatus(Strings.rendering);
        handler.removeCallbacks(timeUpdater);
        handler.post(timeUpdater);
        startFrameLoop();
        final RenderDialog renderDialog = new RenderDialog();
        renderDialog.begin();
        new Thread(new Runnable() { public void run() {
            AudioTrack tr = null;
            try {
                double[] mono = renderSong(renderDialog, activeBpm);
                if (metronomeOn) {
                    double[] clicks = new double[mono.length];
                    Playback.addMetronomeClicks(clicks, FaveEngine.SR,
                        activeBpm, beatsPerBar, lastTotalBeat);
                    for (int i = 0; i < mono.length; i++)
                        mono[i] += clicks[i] * mixer.metroVol;
                }
                if (guideOn && guideSamples != null) {
                    for (int i = 0; i < Math.min(mono.length, guideSamples.length); i++)
                        mono[i] += guideSamples[i] * mixer.guideVol;
                }
                for (int i = 0; i < mono.length; i++) mono[i] *= mixer.vocalVol;
                double[][] stereo = Fx.process(mono, FaveEngine.SR, fx);
                stereo = applyAccompAndMaster(stereo);
                double trackGain = trackMuted ? 0 : trackVolume;
                for (int i = 0; i < stereo[0].length; i++) {
                    stereo[0][i] *= trackGain;
                    stereo[1][i] *= trackGain;
                }
                double[] songL = stereo[0], songR = stereo[1];
                renderDialog.finish();
                if (!playing) return;
                int loopEnd = songL.length;
                if (lastTotalBeat > 0) {
                    int beatEnd = (int)Math.round(lastTotalBeat * 60.0 / activeBpm * FaveEngine.SR);
                    if (beatEnd > 0) loopEnd = Math.min(songL.length, beatEnd);
                }
                // ループ範囲指定（小節）
                int rangeStart = 0, rangeEnd = loopEnd;
                if (loopEndBar > loopStartBar && loopStartBar > 0) {
                    rangeStart = (int) Math.round((loopStartBar - 1)
                        * (double) beatsPerBar * 60.0 / activeBpm
                        * FaveEngine.SR);
                    rangeEnd = Math.min(loopEnd, (int) Math.round(
                        loopEndBar * (double) beatsPerBar * 60.0 / activeBpm
                        * FaveEngine.SR));
                    if (rangeEnd <= rangeStart) {
                        rangeStart = 0; rangeEnd = loopEnd;
                    }
                }
                // 注意: minBufferSizeはステレオ構成で取得する。モノラル用の
                // 値をステレオに使うと環境（Waydroid等）で最小値を下回り、
                // AudioTrackが未初期化のまま無音になる（v1.3の不具合）。
                int minBuf = AudioTrack.getMinBufferSize(FaveEngine.SR,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                tr = new AudioTrack(AudioManager.STREAM_MUSIC, FaveEngine.SR,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    Playback.streamBufferBytes(minBuf), AudioTrack.MODE_STREAM);
                track = tr;
                if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
                    // ストリーミングが使えない環境ではモノラル静的再生へ
                    int pos0 = (int)Math.round(startBeat * 60.0 / activeBpm
                        * FaveEngine.SR);
                    playMonoStaticFallback(songL, songR, pos0, rangeEnd);
                    return;
                }
                tr.play();
                if (lastMissingCount > 0) toastError(Strings.aliasMissing(lastMissingCount));
                    setStatus(lastMissingCount > 0
                    ? Strings.aliasMissing(lastMissingCount)
                    : Strings.playingStatus(currentEngine.name));
                // カウントイン: 再生前に1小節クリック
                if (countIn && playing) {
                    int barSamples = (int) Math.round(beatsPerBar * 60.0
                        / activeBpm * FaveEngine.SR);
                    double[] clicks = new double[barSamples];
                    Playback.addMetronomeClicks(clicks, FaveEngine.SR,
                        activeBpm, beatsPerBar, beatsPerBar);
                    short[] clickChunk = new short[8192];
                    int cpos = 0;
                    while (playing && cpos < barSamples) {
                        int n = Math.min(4096, barSamples - cpos);
                        for (int i = 0; i < n; i++) {
                            short v = (short) Math.round(Math.max(-1,
                                Math.min(1, clicks[cpos + i])) * 32767);
                            clickChunk[i * 2] = v;
                            clickChunk[i * 2 + 1] = v;
                        }
                        if (tr.write(clickChunk, 0, n * 2) < 0) break;
                        cpos += n;
                    }
                }
                short[] chunk = new short[8192];
                int pos = (int)Math.round(startBeat * 60.0 / activeBpm * FaveEngine.SR);
                if (pos >= rangeEnd || pos < rangeStart) pos = rangeStart;
                playSamplePos = pos;
                while (playing) {
                    if (seekRequested) {
                        seekRequested = false;
                        pos = Math.max(0, Math.min(rangeEnd, seekSamplePos));
                        playSamplePos = pos;
                        try { tr.flush(); } catch (Exception ignored) {}
                    }
                    if (pos >= rangeEnd) {
                        if (practiceOn && practiceRepeat + 1 < practiceTotal) {
                            practiceRepeat++;
                            final double sp = Beta2.practiceSpeed(
                                practiceStartSpeed, practiceTargetSpeed,
                                practiceRepeat, practiceTotal);
                            // 新しい速度で再レンダリングして区間頭から再生
                            practiceRestartBeat = rangeStart
                                / (double) FaveEngine.SR * activeBpm / 60.0;
                            playSamplePos = rangeStart;
                            runOnUiThread(new Runnable() { public void run() {
                                setPlaySpeed(sp);
                                setStatus(L("練習モード ", "Practice ")
                                    + (practiceRepeat + 1) + "/"
                                    + practiceTotal + " "
                                    + Playback.speedLabel(sp));
                            } });
                            break;
                        }
                        if (practiceOn) practiceOn = false;
                        if (loop) { pos = rangeStart; playSamplePos = pos; continue; }
                        break;
                    }
                    int n = Math.min(4096, rangeEnd - pos);
                    for (int i = 0; i < n; i++) {
                        chunk[i * 2] = (short)Math.round(Math.max(-1,
                            Math.min(1, songL[pos + i])) * 32767);
                        chunk[i * 2 + 1] = (short)Math.round(Math.max(-1,
                            Math.min(1, songR[pos + i])) * 32767);
                    }
                    int wrote = tr.write(chunk, 0, n * 2);
                    if (wrote < 0) {
                        // 書き込み失敗（未初期化等）: 無音のまま進めず
                        // モノラル静的再生へフォールバック
                        playMonoStaticFallback(songL, songR, pos, rangeEnd);
                        return;
                    }
                    pos += n;
                    playSamplePos = pos;
                }
            } catch (RenderCancelled e) {
                renderDialog.finish();
                playing = false;
                setStatus(Strings.renderCancelled);
            } catch (Exception e) {
                renderDialog.finish();
                if (playing) toastError(Strings.playFail(e.getMessage()));
            } finally {
                if (tr != null) {
                    try { tr.stop(); } catch (Exception ignored) {}
                    tr.release();
                    if (track == tr) track = null;
                }
                playing = false;
                runOnUiThread(new Runnable() { public void run() {
                    playButton.setText(Strings.play);
                    if (!scrubbing)
                        playheadBeat = playSamplePos / (double)FaveEngine.SR * activeBpm / 60.0;
                    updateTimeLabel();
                    if (roll != null) roll.invalidate();
                    if (bendLane != null) bendLane.invalidate();
                    if (practiceOn && practiceRestartBeat >= 0) {
                        playheadBeat = practiceRestartBeat;
                        practiceRestartBeat = -1;
                        startPlay();
                    }
                } });
            }
        } }).start();
    }
    /**
     * ステレオ・ストリーミング再生が使えない環境向けフォールバック。
     * L/Rをミックスしたモノラルを MODE_STATIC で再生する
     * （v1.2.1まで音が出ていた方式）。再生スレッドから呼ぶこと。
     */
    void playMonoStaticFallback(double[] songL, double[] songR,
            int startPos, int rangeEnd) {
        int from = Math.max(0, Math.min(startPos, rangeEnd));
        int len = Math.max(0, rangeEnd - from);
        if (len <= 0) return;
        short[] buf = new short[len];
        for (int i = 0; i < len; i++) {
            double v = (songL[from + i] + songR[from + i]) / 2;
            buf[i] = (short) Math.round(
                Math.max(-1, Math.min(1, v)) * 32767);
        }
        int minBuf = AudioTrack.getMinBufferSize(FaveEngine.SR,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack tr = new AudioTrack(AudioManager.STREAM_MUSIC,
            FaveEngine.SR, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            Math.max(minBuf, buf.length * 2), AudioTrack.MODE_STATIC);
        if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
            tr.release();
            toastError(Strings.playFail("AudioTrack"));
            return;
        }
        tr.write(buf, 0, buf.length);
        track = tr;
        tr.play();
        long startMs = System.currentTimeMillis();
        try {
            while (playing) {
                long elapsed = System.currentTimeMillis() - startMs;
                int pos = from + (int) (elapsed * FaveEngine.SR / 1000);
                playSamplePos = Math.min(pos, rangeEnd);
                if (pos >= rangeEnd) break;
                Thread.sleep(50);
            }
        } catch (InterruptedException ignored) {
        } finally {
            try { tr.stop(); } catch (Exception ignored) {}
            tr.release();
            if (track == tr) track = null;
        }
    }
    void stopPlay() {
        playing = false;
        AudioTrack tr = track;
        if (tr != null) { try { tr.pause(); tr.flush(); } catch (Exception ignored) {} }
        if (playButton != null) playButton.setText(Strings.play);
        // 発光を消して通常表示に戻す
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
    }
    // ---------- ベータ機能（v1.4.0-beta.1） ----------
    void handleBetaMenu(int id) {
        switch (id) {
            case 3000: showLineUnuDialog(); break;
            case 3001: showChordDialog(); break;
            case 3002: showMelodyDialog(); break;
            case 3003: showKanaDialog(); break;
            case 3004: showPhraseDialog(); break;
            case 3005: showTapTempoDialog(); break;
            case 3006: showTimeSignatureDialog(); break;
            case 3007: showNoteColorDialog(); break;
            case 3008: shareWav(); break;
            case 3009:
                BetaUi.shareBytes(this, projectName + ".sdpj",
                    safeSdpBytes(), "application/octet-stream");
                break;
            case 3010: showGuideDialog(); break;
            case 3011: BetaUi.previewSinger(this, singerId); break;
            case 3012: showSettingsIoDialog(); break;
            case 3013: showTextSizeDialog(); break;
            case 3014: BetaUi.showTutorial(this, null); break;
            case 3015: BetaUi.showFaq(this); break;
            case 3100: showHarmonyDialog(); break;
            case 3101: showArpeggioDialog(); break;
            case 3102: showRhythmDialog(); break;
            case 3103:
                noteColorMode = noteColorMode == 3 ? 0 : 3;
                saveGodSettings();
                if (roll != null) roll.invalidate();
                setStatus(L("フレーズ色分け: ", "Phrase coloring: ")
                    + (noteColorMode == 3 ? "ON" : "OFF"));
                break;
            case 3104: showLyricConvertDialog(); break;
            case 3105: suggestBreaths(); break;
            case 3106: showEndingDialog(); break;
            case 3107: showAccompDialog(); break;
            case 3108: showMixerDialog(); break;
            case 3109: showMasteringDialog(); break;
            case 3110: showStemDialog(); break;
            case 3111: showSpectrumDialog(); break;
            case 3112: showSingerLibraryDialog(); break;
            case 3113: showEngineCompareDialog(); break;
            case 3114: showProjectListDialog(); break;
            case 3115: pick(REQ_USTX_IN); break;
            case 3116: showProjectInfoDialog(); break;
            case 3117:
                oneHandMode = !oneHandMode;
                saveGodSettings();
                rebuildUiPreserving();
                setStatus(L("片手操作モード: ", "One-hand mode: ")
                    + (oneHandMode ? "ON" : "OFF"));
                break;
            case 3118: showAccentDialog(); break;
            case 3119: showLengthPresetDialog(); break;
            case 3120:
                swipeTab = !swipeTab;
                saveGodSettings();
                setStatus(L("スワイプでタブ切替: ", "Swipe tabs: ")
                    + (swipeTab ? "ON" : "OFF"));
                break;
            case 3121: showPracticeDialog(); break;
            case 3122: showPitchTrainingDialog(); break;
            case 3123: showDetailedStats(); break;
            case 3124: showSynSpacePostDialog(); break;
            case 3126: showGeminiComposeDialog(); break;
            case 3127: showAiPitchDialog(); break;
            case 3125: {
                Intent i = new Intent(this, SynSpaceActivity.class);
                startActivity(i);
                overridePendingTransition(resId("anim", "slide_in_right"),
                    resId("anim", "slide_out_left"));
                break;
            }
        }
    }
    byte[] safeSdpBytes() {
        try { return Sdp.toZip(toProjectData()); }
        catch (Exception e) { return new byte[0]; }
    }
    void betaInfo(String title, String msg) {
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(title).setMessage(msg)
            .setPositiveButton(L("わかった", "OK"), null).create();
        showAnimated(d);
    }
    void showLineUnuDialog() {
        Singers.Singer info = Singers.findById(this, singerId);
        boolean enunuSinger = info != null && info.enunu;
        StringBuilder sb = new StringBuilder();
        sb.append(L("LineUnU（ベータ機能）は、ENUNU音源形式（ONNXモデル／"
            + "SimpleEnunu形式の.pthモデル）に対応するスマホ単体推論エンジンです。"
            + "PCやサーバーは不要で、通信も行いません。ENUNU音源を選んだときだけ"
            + "使われ、通常のUTAU音源や内蔵ボイスはデフォルトエンジン"
            + "LiSyn (Fave) で歌います。\n\n",
            "LineUnU (beta feature) is an on-device inference engine for "
            + "ENUNU voicebanks (ONNX models / SimpleEnunu .pth models). "
            + "No PC, server or network needed. It is only used when an "
            + "ENUNU voicebank is selected; UTAU voicebanks and the "
            + "built-in voice use the default LiSyn (Fave) engine.\n\n"));
        if (enunuSinger && lineUnuEngine != null) {
            sb.append(L("現在の音源: ", "Current voicebank: "))
                .append(info.name).append("\n");
            sb.append(L("状態: ", "Status: "))
                .append(useLineUnu
                    ? L("LineUnUで歌います", "Singing with LineUnU")
                    : L("通常エンジンで歌います", "Singing with the normal engine"))
                .append("\n");
            if (!lineUnuEngine.warnings.isEmpty())
                sb.append(L("注意: ", "Note: "))
                    .append(lineUnuEngine.warnings.toString()).append("\n");
        } else if (enunuSinger) {
            sb.append(L("ENUNU音源が選ばれていますが、モデルを読み込めませんでした。"
                + "音源を選び直すか、通常エンジンでお使いください。",
                "An ENUNU voicebank is selected but its models could not be "
                + "loaded. Re-select it or use the normal engine."));
        } else {
            sb.append(L("今の音源はENUNU形式ではありません。スタート画面や新規プロジェクトで"
                + "ENUNU音源ZIP（enuconfig.yaml入り）を追加すると、自動でLineUnUが有効になります。\n"
                + "ENUNU音源が無くても、内蔵ボイスやUTAU音源で今までどおり使えます。",
                "The current voicebank is not in ENUNU format. Add an ENUNU "
                + "voicebank ZIP (with enuconfig.yaml) and LineUnU turns on "
                + "automatically.\nWithout one, the built-in voice and UTAU "
                + "voicebanks work as before."));
        }
        sb.append(L("\n\nベータ機能の制限: 音質は本家ENUNU/SimpleEnunuと"
            + "異なる場合があり、推論は重く数秒のフレーズで数十秒かかることが"
            + "あります。対応音源・モデル構成にも制限があり、未対応の構成では"
            + "エラーを表示します（無音にはなりません）。",
            "\n\nBeta feature limits: quality may differ from the original "
            + "ENUNU/SimpleEnunu, inference is heavy (a few seconds of "
            + "singing can take tens of seconds), and only some voicebank/"
            + "model layouts are supported; unsupported layouts show an "
            + "error instead of silence."));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle(L("LineUnU（ベータ機能）", "LineUnU (beta feature)"))
            .setMessage(sb.toString())
            .setPositiveButton(L("閉じる", "Close"), null);
        if (enunuSinger && lineUnuEngine != null) {
            b.setNeutralButton(useLineUnu
                    ? L("通常エンジンに戻す", "Use normal engine")
                    : L("LineUnUで歌わせる", "Sing with LineUnU"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        useLineUnu = !useLineUnu;
                        setStatus(useLineUnu
                            ? L("LineUnUで歌います", "Singing with LineUnU")
                            : L("通常エンジンで歌います", "Normal engine"));
                    }
                });
        }
        showAnimated(b.create());
    }
    void insertGeneratedNotes(List<Sdp.NoteData> gen, String doneMsg) {
        if (gen == null || gen.isEmpty()) return;
        pushHistory();
        double offset = 0;
        for (Note n : notes) offset = Math.max(offset, n.beat + n.len);
        // 既存ノートと重ならないよう、曲の終わり（小節頭）から置く
        if (offset > 0 && beatsPerBar > 0)
            offset = Math.ceil(offset / beatsPerBar) * beatsPerBar;
        for (Sdp.NoteData nd : gen) {
            Note n = new Note(nd.beat + offset, nd.midi, nd.lyric);
            n.len = nd.len;
            notes.add(n);
        }
        dirty = true;
        scheduleAutosave(); updateSongInfo();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(doneMsg);
    }
    void showChordDialog() {
        final String[] names = Strings.en
            ? Beta.PROGRESSION_NAMES_EN : Beta.PROGRESSION_NAMES_JA;
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("コード進行ガイド", "Chord Progression Guide"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    List<Sdp.NoteData> gen = Beta.chordGuideNotes(
                        which, 4, beatsPerBar);
                    insertGeneratedNotes(gen,
                        L("コードガイドを置きました（低い長音＋コード名）",
                            "Chord guide placed (low long notes + chord names)"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showMelodyDialog() {
        final String[] names = Strings.en
            ? Beta.PROGRESSION_NAMES_EN : Beta.PROGRESSION_NAMES_JA;
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("メロディ自動生成（コード進行に沿う）",
                "Generate Melody (over chords)"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    List<Sdp.NoteData> gen = Beta.melodyOverChords(
                        which, 4, beatsPerBar,
                        System.currentTimeMillis(), null);
                    insertGeneratedNotes(gen,
                        L("メロディを生成しました。再生して聞いてみてください",
                            "Melody generated. Press play to hear it"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void applyLyricToSelected(String lyric) {
        if (selected == null) {
            setStatus(L("先にノートを選んでください",
                "Select a note first"));
            return;
        }
        pushHistory();
        selected.lyric = lyric;
        dirty = true;
        scheduleAutosave(); syncFields();
        if (roll != null) roll.invalidate();
        setStatus(L("歌詞を「", "Lyric set to \"") + lyric
            + L("」にしました", "\""));
    }
    void showKanaDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(12), dp(8), dp(12), dp(8));
        TextView hint = label(L("選んでいるノートの歌詞になります",
            "Sets the selected note's lyric"));
        form.addView(hint);
        final AlertDialog[] holder = new AlertDialog[1];
        for (String[] rowArr : Beta.KANA_ROWS) {
            LinearLayout rowL = new LinearLayout(this);
            rowL.setOrientation(LinearLayout.HORIZONTAL);
            for (final String kana : rowArr) {
                Button b = btn(kana, new View.OnClickListener() {
                    public void onClick(View v) {
                        applyLyricToSelected(kana);
                        if (holder[0] != null) holder[0].dismiss();
                    }
                });
                b.setMinHeight(dp(48));
                rowL.addView(b, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            form.addView(rowL);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("かなクイック入力", "Kana Quick Input"))
            .setView(scroll)
            .setNegativeButton(Strings.cancel, null).create();
        holder[0] = d;
        showAnimated(d);
    }
    void showPhraseDialog() {
        final String[] phrases = Strings.en ? Beta.PHRASES_EN : Beta.PHRASES_JA;
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("歌詞フレーズ挿入", "Insert Lyric Phrase"))
            .setItems(phrases, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    String phrase = phrases[which];
                    // 1文字ずつノートに割り当てる（無ければ新規に並べる）
                    List<String> mora = new ArrayList<String>();
                    for (int i = 0; i < phrase.length(); i++) {
                        char c = phrase.charAt(i);
                        if (c == ' ' || c == '　') continue;
                        if ((c == 'ゃ' || c == 'ゅ' || c == 'ょ'
                                || c == 'ぁ' || c == 'ぃ' || c == 'ぅ'
                                || c == 'ぇ' || c == 'ぉ')
                                && !mora.isEmpty()) {
                            mora.set(mora.size() - 1,
                                mora.get(mora.size() - 1) + c);
                        } else mora.add(String.valueOf(c));
                    }
                    if (notes.isEmpty()) {
                        List<Sdp.NoteData> gen = new ArrayList<Sdp.NoteData>();
                        for (int i = 0; i < mora.size(); i++) {
                            Sdp.NoteData nd = new Sdp.NoteData();
                            nd.beat = i; nd.len = 1; nd.midi = 60;
                            nd.lyric = mora.get(i);
                            gen.add(nd);
                        }
                        insertGeneratedNotes(gen,
                            L("フレーズをノートにしました",
                                "Phrase placed as notes"));
                    } else {
                        pushHistory();
                        List<Note> sorted = new ArrayList<Note>(notes);
                        Collections.sort(sorted, new Comparator<Note>() {
                            public int compare(Note a, Note b) {
                                return Double.compare(a.beat, b.beat);
                            }
                        });
                        int start = selected != null
                            ? sorted.indexOf(selected) : 0;
                        for (int i = 0; i < mora.size()
                                && start + i < sorted.size(); i++)
                            sorted.get(start + i).lyric = mora.get(i);
                        dirty = true;
                        scheduleAutosave(); syncFields();
                        if (roll != null) roll.invalidate();
                        setStatus(L("フレーズを入れました",
                            "Phrase inserted"));
                    }
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showTapTempoDialog() {
        final List<Long> taps = new ArrayList<Long>();
        final TextView view = new TextView(this);
        view.setTextSize(18);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        view.setText(L("リズムに合わせてタップしてください",
            "Tap along with the rhythm"));
        Button tap = btn(L("タップ！", "Tap!"), new View.OnClickListener() {
            public void onClick(View v) {
                taps.add(System.currentTimeMillis());
                if (taps.size() > 16) taps.remove(0);
                long[] arr = new long[taps.size()];
                for (int i = 0; i < arr.length; i++) arr[i] = taps.get(i);
                double bpm = Beta.tapTempo(arr);
                view.setText(Double.isNaN(bpm)
                    ? L("もう少しタップしてください", "Keep tapping")
                    : "BPM " + Math.round(bpm));
            }
        });
        tap.setMinHeight(dp(72));
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.addView(view);
        form.addView(tap);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("タップテンポ", "Tap Tempo"))
            .setView(form)
            .setPositiveButton(L("このBPMにする", "Use this BPM"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        long[] arr = new long[taps.size()];
                        for (int i = 0; i < arr.length; i++) arr[i] = taps.get(i);
                        double bpm = Beta.tapTempo(arr);
                        if (!Double.isNaN(bpm) && bpmField != null) {
                            pushHistory();
                            bpmField.setText(String.valueOf(Math.round(bpm)));
                            lastBpmText = bpmField.getText().toString();
                            dirty = true;
                            scheduleAutosave(); updateSongInfo();
                            setStatus("BPM " + Math.round(bpm));
                        }
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showTimeSignatureDialog() {
        final String[] labels = new String[Beta.TIME_SIGNATURES.length];
        for (int i = 0; i < labels.length; i++)
            labels[i] = Beta.TIME_SIGNATURES[i][0] + "/"
                + Beta.TIME_SIGNATURES[i][1];
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("拍子を選ぶ", "Time Signature"))
            .setItems(labels, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    int num = Beta.TIME_SIGNATURES[which][0];
                    int den = Beta.TIME_SIGNATURES[which][1];
                    pushHistory();
                    beatsPerBar = Math.max(1,
                        (int) Math.round(Beta.beatsPerBar(num, den)));
                    timeSigLabel = labels[which];
                    if (barButton != null) barButton.setText(timeSigLabel);
                    dirty = true;
                    saveGodSettings();
                    scheduleAutosave(); updateSongInfo();
                    if (roll != null) roll.invalidate();
                    if (bendLane != null) bendLane.invalidate();
                    setStatus(L("拍子を ", "Time signature ")
                        + timeSigLabel + L(" にしました", ""));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showNoteColorDialog() {
        String[] items = {
            L("テーマの色", "Theme colors")
                + (noteColorMode == 0 ? " ✓" : ""),
            L("音階で色分け", "Color by pitch")
                + (noteColorMode == 1 ? " ✓" : ""),
            L("長さで色分け", "Color by length")
                + (noteColorMode == 2 ? " ✓" : ""),
            L("小節ごとの色帯", "Bar color bands")
                + (barBands ? " ✓" : ""),
            L("フレーズで色分け", "Color by phrase")
                + (noteColorMode == 3 ? " ✓" : ""),
        };
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ノート色分け", "Note Coloring"))
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    if (which < 3) noteColorMode = which;
                    else if (which == 3) barBands = !barBands;
                    else noteColorMode = noteColorMode == 3 ? 0 : 3;
                    saveGodSettings();
                    if (roll != null) roll.invalidate();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    // ---------- Gemini作曲（対話式、SynSpaceサーバー経由） ----------
    void showGeminiComposeDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView note = new TextView(this);
        note.setTextSize(12);
        note.setText(L(
            "指示を送ると、Geminiがメロディ＋歌詞を作ってピアノロールに"
                + "置きます。会話は引き継がれるので「もっと明るく」"
                + "「サビだけ変えて」のような続き指示もできます。"
                + "指示文と現在のノートがSynSpaceサーバー（"
                + SynSpaceUi.baseUrl(this) + "）経由でGeminiへ送られます。"
                + "置き換えはUndoで戻せます。",
            "Describe what you want and Gemini will compose a melody with "
                + "lyrics into the piano roll. The conversation continues, "
                + "so follow-ups like \"brighter\" work. Your instruction "
                + "and current notes are sent via the SynSpace server ("
                + SynSpaceUi.baseUrl(this) + ") to Gemini. "
                + "You can undo the replacement."));
        form.addView(note);
        final TextView log = new TextView(this);
        log.setTextSize(13);
        log.setPadding(dp(8), dp(8), dp(8), dp(8));
        final ScrollView logScroll = new ScrollView(this);
        logScroll.addView(log);
        form.addView(logScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));
        final EditText input = new EditText(this);
        styleInput(input);
        input.setHint(L("例: 明るいサビを8小節作って",
            "e.g. Make a bright 8-bar chorus"));
        form.addView(input);
        final CheckBox appendBox = new CheckBox(this);
        appendBox.setText(L("末尾に追加する（オフ＝全体を置き換え）",
            "Append at the end (off = replace all)"));
        form.addView(appendBox);
        final Button sendBtn = btn(L("送信", "Send"), null);
        form.addView(sendBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        final StringBuilder logText = new StringBuilder();
        for (GeminiCompose.Message m : geminiHistory)
            logText.append("user".equals(m.role)
                ? L("あなた: ", "You: ") : "Gemini: ")
                .append(m.text).append("\n\n");
        log.setText(logText.toString());
        sendBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String instruction =
                    input.getText().toString().trim();
                if (instruction.isEmpty()) return;
                input.setText("");
                sendBtn.setEnabled(false);
                logText.append(L("あなた: ", "You: "))
                    .append(instruction).append("\n")
                    .append(L("（作曲中…）", "(composing…)")).append("\n\n");
                log.setText(logText.toString());
                logScroll.post(new Runnable() { public void run() {
                    logScroll.fullScroll(View.FOCUS_DOWN);
                } });
                geminiHistory.add(
                    new GeminiCompose.Message("user", instruction));
                final List<GeminiCompose.Message> historyCopy =
                    new ArrayList<GeminiCompose.Message>(geminiHistory);
                final List<GeminiCompose.GenNote> current =
                    new ArrayList<GeminiCompose.GenNote>();
                List<Note> sorted = new ArrayList<Note>(notes);
                Collections.sort(sorted, new Comparator<Note>() {
                    public int compare(Note a, Note b) {
                        return Double.compare(a.beat, b.beat);
                    }
                });
                for (Note n : sorted)
                    current.add(new GeminiCompose.GenNote(
                        n.beat, n.len, n.midi, n.lyric));
                final double bpmNow = bpm();
                final int bpbNow = beatsPerBar;
                final boolean append = appendBox.isChecked();
                new Thread(new Runnable() { public void run() {
                    try {
                        String json = GeminiCompose.buildRequestJson(
                            historyCopy, bpmNow, bpbNow, current);
                        final GeminiCompose.Result result =
                            SynSpaceUi.compose(NoteEditActivity.this, json);
                        runOnUiThread(new Runnable() { public void run() {
                            sendBtn.setEnabled(true);
                            String reply = result.reply.isEmpty()
                                ? L("できました", "Done") : result.reply;
                            geminiHistory.add(new GeminiCompose.Message(
                                "model", reply));
                            logText.append("Gemini: ").append(reply)
                                .append("\n\n");
                            log.setText(logText.toString());
                            logScroll.post(new Runnable() {
                                public void run() {
                                    logScroll.fullScroll(View.FOCUS_DOWN);
                                }
                            });
                            applyGeminiNotes(result, append);
                        } });
                    } catch (final Exception e) {
                        runOnUiThread(new Runnable() { public void run() {
                            sendBtn.setEnabled(true);
                            logText.append(L("エラー: ", "Error: "))
                                .append(errMsg(e)).append("\n\n");
                            log.setText(logText.toString());
                            toastError(L("Gemini作曲に失敗しました: ",
                                "Gemini compose failed: ") + errMsg(e));
                        } });
                    }
                } }).start();
            }
        });
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("🤖 Gemini作曲", "🤖 Gemini Compose"))
            .setView(form)
            .setNegativeButton(L("閉じる", "Close"), null)
            .create();
        showAnimated(d);
    }

    void applyGeminiNotes(GeminiCompose.Result result, boolean append) {
        pushHistory();
        double offset = 0;
        if (append) {
            for (Note n : notes)
                offset = Math.max(offset, n.beat + n.len);
        } else {
            notes.clear();
            selected = null;
            multiSelection.clear();
        }
        for (GeminiCompose.GenNote g : result.notes) {
            Note n = new Note(g.beat + offset, g.midi,
                Lyrics.convertLyric(g.lyric, false));
            n.len = g.len;
            notes.add(n);
        }
        dirty = true;
        scheduleAutosave();
        updateSongInfo();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(L("Gemini作曲を配置しました（", "Gemini melody placed (")
            + result.notes.size() + L("ノート、Undoで戻せます）",
                " notes, undo to revert)"));
    }

    // ---------- AI Pitch（小型学習モデル、オフライン） ----------
    void showAiPitchDialog() {
        if (notes.isEmpty()) {
            toastError(Strings.noNotes);
            return;
        }
        final List<Note> targets = new ArrayList<Note>();
        if (!multiSelection.isEmpty()) targets.addAll(multiSelection);
        else if (selected != null) targets.add(selected);
        else targets.addAll(notes);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView note = new TextView(this);
        note.setTextSize(12);
        note.setText(L(
            "端末内の小型学習モデルで、しゃくり・ビブラート・フォール等の"
                + "ピッチカーブを自動で付けます（通信なし）。"
                + "対象: " + targets.size() + "ノート"
                + (targets.size() == notes.size() ? "（全ノート）"
                    : "（選択中）")
                + "。生成カーブは手描きピッチとして編集でき、"
                + "Undoで戻せます。",
            "An on-device small learned model adds pitch curves "
                + "(scoops, vibrato, falls) with no network. Target: "
                + targets.size() + " notes"
                + (targets.size() == notes.size() ? " (all)" : " (selected)")
                + ". The curve stays editable; undo to revert."));
        form.addView(note);
        final Spinner presetSpin = new Spinner(this);
        String[] names = Strings.en ? AiPitch.PRESET_NAMES_EN
                                    : AiPitch.PRESET_NAMES_JA;
        presetSpin.setAdapter(new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_dropdown_item, names));
        form.addView(presetSpin);
        final TextView strengthLabel = label(L("強さ: 100%", "Strength: 100%"));
        form.addView(strengthLabel);
        final SeekBar strengthBar = new SeekBar(this);
        strengthBar.setMax(150);
        strengthBar.setProgress(100);
        strengthBar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int p, boolean u) {
                    strengthLabel.setText(L("強さ: ", "Strength: ") + p + "%");
                }
                public void onStartTrackingTouch(SeekBar s) {}
                public void onStopTrackingTouch(SeekBar s) {}
            });
        form.addView(strengthBar);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("🎤 AI Pitch", "🎤 AI Pitch"))
            .setView(form)
            .setPositiveButton(L("適用", "Apply"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        applyAiPitch(presetSpin.getSelectedItemPosition(),
                            strengthBar.getProgress() / 100.0, targets);
                    }
                })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(d);
    }

    void applyAiPitch(int preset, double strength, List<Note> targets) {
        List<Note> sorted = new ArrayList<Note>(notes);
        Collections.sort(sorted, new Comparator<Note>() {
            public int compare(Note a, Note b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        // フレーズ（間隔1拍未満でつながる塊）内の位置を求める
        Map<Note, Double> phrasePos = new IdentityHashMap<Note, Double>();
        int i = 0;
        while (i < sorted.size()) {
            int j = i;
            while (j + 1 < sorted.size()
                    && sorted.get(j + 1).beat
                        - (sorted.get(j).beat + sorted.get(j).len) < 1.0)
                j++;
            for (int k = i; k <= j; k++)
                phrasePos.put(sorted.get(k),
                    j == i ? 0.0 : (double) (k - i) / (j - i));
            i = j + 1;
        }
        pushHistory();
        for (Note n : targets) {
            int idx = sorted.indexOf(n);
            Note prev = idx > 0 ? sorted.get(idx - 1) : null;
            Note next = idx + 1 < sorted.size() ? sorted.get(idx + 1) : null;
            int intervalPrev = prev == null ? 0 : n.midi - prev.midi;
            int intervalNext = next == null ? 0 : next.midi - n.midi;
            double gapPrev = prev == null ? 4
                : Math.max(0, n.beat - (prev.beat + prev.len));
            double gapNext = next == null ? 4
                : Math.max(0, next.beat - (n.beat + n.len));
            Double pp = phrasePos.get(n);
            AiPitch.Result r = AiPitch.predict(preset, strength, bpm(),
                n.len, n.midi, intervalPrev, intervalNext,
                gapPrev, gapNext, pp == null ? 0 : pp.doubleValue());
            n.bend.clear();
            n.bend.addAll(r.bend);
            n.vibrato.on = r.vibrato.on;
            n.vibrato.depthCents = r.vibrato.depthCents;
            n.vibrato.periodMs = r.vibrato.periodMs;
            n.vibrato.startPct = r.vibrato.startPct;
            n.vibrato.fadeInPct = r.vibrato.fadeInPct;
            n.vibrato.fadeOutPct = r.vibrato.fadeOutPct;
        }
        dirty = true;
        scheduleAutosave();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(L("AI Pitchを適用しました（", "AI Pitch applied (")
            + targets.size() + L("ノート、Undoで戻せます）",
                " notes, undo to revert)"));
    }

    /** SynSpaceへ現在のプロジェクトを投稿（タイトル・作者名入力→WAV書き出し→送信） */
    void showSynSpacePostDialog() {
        if (notes.isEmpty()) {
            toastError(L("ノートがありません。先に曲を作ってください",
                "No notes yet. Make a song first"));
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView titleLabel = label(L("タイトル", "Title"));
        form.addView(titleLabel);
        final EditText titleIn = new EditText(this);
        styleInput(titleIn);
        titleIn.setText(projectName);
        titleIn.setSelectAllOnFocus(true);
        form.addView(titleIn);
        TextView authorLabel = label(L("作者名", "Author"));
        authorLabel.setPadding(0, dp(12), 0, 0);
        form.addView(authorLabel);
        final EditText authorIn = new EditText(this);
        styleInput(authorIn);
        String author0 = metaAuthor != null && !metaAuthor.isEmpty()
            ? metaAuthor : SynSpaceUi.savedAuthor(this);
        authorIn.setText(author0);
        authorIn.setHint(L("名前（空欄でもOK）", "Your name (optional)"));
        form.addView(authorIn);
        final CheckBox includeSdp = new CheckBox(this);
        includeSdp.setText(L("プロジェクト（.sdpj）も付ける"
                + "（聞いた人が開いて編集できます）",
            "Include the project (.sdpj) so listeners can open it"));
        includeSdp.setChecked(true);
        includeSdp.setPadding(0, dp(12), 0, 0);
        form.addView(includeSdp);
        TextView note = new TextView(this);
        note.setTextSize(12);
        note.setPadding(0, dp(8), 0, 0);
        note.setText(L("タイトル・作者名・WAV"
                + "（と付けた場合は.sdpj。プロジェクト内の作者・"
                + "コメント等の情報も含みます）がSynSpaceサーバー（"
                + SynSpaceUi.baseUrl(this) + "）へ送られます。"
                + (SynSpaceUi.plaintextRouteLikely(this)
                    ? "現在は同一PC内アドレス（平文http）経由で"
                        + "接続する見込みです。"
                    : ""),
            "The title, author name and WAV (plus the .sdpj if included, "
                + "which also contains project info such as author and "
                + "comment) will be sent to the SynSpace server ("
                + SynSpaceUi.baseUrl(this) + ")."
                + (SynSpaceUi.plaintextRouteLikely(this)
                    ? " It will likely connect via the same-PC "
                        + "plain-http address."
                    : "")));
        form.addView(note);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("🌐 SynSpaceに投稿", "🌐 Post to SynSpace"))
            .setView(form)
            .setPositiveButton(L("投稿する", "Post"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        String title = titleIn.getText().toString().trim();
                        if (title.isEmpty()) title = projectName;
                        String author = authorIn.getText().toString().trim();
                        postToSynSpace(title, author,
                            includeSdp.isChecked());
                    }
                })
            .setNegativeButton(Strings.cancel, null)
            .create();
        showAnimated(d);
    }
    void postToSynSpace(final String title, final String author,
                         final boolean includeSdp) {
        setStatus(L("投稿用にWAVを書き出しています…",
            "Rendering WAV for posting…"));
        final RenderDialog renderDialog = new RenderDialog();
        renderDialog.begin();
        // レンダリング中に編集されても投稿内容がぶれないよう先に確定
        final byte[] sdpBytes = includeSdp ? safeSdpBytes() : null;
        // 使っている歌声（音源名）も投稿に付ける
        final String singer = bank != null ? bank.name
            : Singers.BUILTIN_ID.equals(singerId)
                ? Strings.builtinSinger : singerName;
        new Thread(new Runnable() { public void run() {
            try {
                double[] mono = renderSong(renderDialog);
                for (int i = 0; i < mono.length; i++)
                    mono[i] *= mixer.vocalVol;
                double[][] stereo = Fx.process(mono, FaveEngine.SR, fx);
                stereo = applyAccompAndMaster(stereo);
                final byte[] wav =
                    Voicebank.encodeWavStereo(stereo[0], stereo[1]);
                renderDialog.finish();
                if (wav.length > 100L * 1024 * 1024) {
                    toastError(L("曲が長すぎて投稿できません（WAV 100MB超）",
                        "Song too long to post (WAV over 100 MB)"));
                    return;
                }
                runOnUiThread(new Runnable() { public void run() {
                    SynSpaceUi.postWithProgress(NoteEditActivity.this,
                        title, author, singer, wav,
                        sdpBytes != null && sdpBytes.length > 0
                            ? sdpBytes : null,
                        new Runnable() { public void run() {
                            setStatus(L("SynSpaceに投稿しました: ",
                                "Posted to SynSpace: ") + title);
                        } });
                } });
            } catch (RenderCancelled e) {
                renderDialog.finish();
                setStatus(Strings.renderCancelled);
            } catch (final Exception e) {
                renderDialog.finish();
                toastError(L("投稿用のWAVを作れませんでした: ",
                    "Could not render WAV for posting: ") + errMsg(e));
            }
        } }).start();
    }
    void shareWav() {
        setStatus(Strings.exportingWav);
        final RenderDialog renderDialog = new RenderDialog();
        renderDialog.begin();
        new Thread(new Runnable() { public void run() {
            try {
                double[] mono = renderSong(renderDialog);
                for (int i = 0; i < mono.length; i++)
                    mono[i] *= mixer.vocalVol;
                double[][] stereo = Fx.process(mono, FaveEngine.SR, fx);
                stereo = applyAccompAndMaster(stereo);
                byte[] wav = Voicebank.encodeWavStereo(stereo[0], stereo[1]);
                renderDialog.finish();
                final byte[] data = wav;
                runOnUiThread(new Runnable() { public void run() {
                    BetaUi.shareBytes(NoteEditActivity.this,
                        projectName + ".wav", data, "audio/wav");
                } });
            } catch (final Exception e) {
                renderDialog.finish();
                toastError(L("WAVを作れませんでした: ", "Could not render WAV: ")
                    + errMsg(e));
            }
        } }).start();
    }
    // ガイド録音
    volatile boolean guideRecording = false;
    void showGuideDialog() {
        final boolean hasGuide = guideSamples != null
            || new File(getFilesDir(), "guide.wav").exists();
        String[] items = {
            L("録音する（最大60秒）", "Record (up to 60s)"),
            L("再生に重ねる", "Mix into playback") + (guideOn ? " ✓" : ""),
            L("ガイドを消す", "Delete guide"),
        };
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ガイド録音", "Guide Recording"))
            .setMessage(hasGuide
                ? L("自分の歌声などを録音して、再生時に重ねて聞けます。",
                    "Record your voice and hear it mixed with playback.")
                : L("まだガイド録音がありません。マイクで録音すると、"
                    + "再生時に重ねて聞けます。",
                    "No guide recording yet. Record with the mic to hear "
                    + "it mixed with playback."))
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    if (which == 0) recordGuide();
                    else if (which == 1) {
                        guideOn = !guideOn;
                        if (guideOn && guideSamples == null) loadGuide();
                        saveGodSettings();
                        setStatus(guideOn
                            ? L("ガイドを重ねます", "Guide mixing on")
                            : L("ガイドを重ねません", "Guide mixing off"));
                    } else {
                        guideSamples = null;
                        guideOn = false;
                        new File(getFilesDir(), "guide.wav").delete();
                        saveGodSettings();
                        setStatus(L("ガイドを消しました", "Guide deleted"));
                    }
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void loadGuide() {
        try {
            File f = new File(getFilesDir(), "guide.wav");
            if (!f.exists()) return;
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            guideSamples = Voicebank.decodeWav(bos.toByteArray());
        } catch (Exception e) {
            toastError(L("ガイド録音を読めませんでした: ",
                "Could not load guide recording: ") + errMsg(e));
        }
    }
    void recordGuide() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                android.Manifest.permission.RECORD_AUDIO}, 99);
            toastError(L("マイクの許可をしてから、もう一度押してください",
                "Allow microphone access, then tap again"));
            return;
        }
        final TextView view = new TextView(this);
        view.setText(L("録音中…「止める」で終わります",
            "Recording… tap Stop to finish"));
        view.setPadding(dp(20), dp(16), dp(20), dp(16));
        guideRecording = true;
        final List<Short> collected = new ArrayList<Short>();
        new Thread(new Runnable() { public void run() {
            int sr = FaveEngine.SR;
            int minBuf = AudioRecord.getMinBufferSize(sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord rec = new AudioRecord(
                MediaRecorder.AudioSource.MIC, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, sr * 2));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                guideRecording = false;
                setStatus(L("マイクを使えませんでした",
                    "Microphone unavailable"));
                return;
            }
            rec.startRecording();
            short[] buf = new short[4096];
            long start = System.currentTimeMillis();
            while (guideRecording
                    && System.currentTimeMillis() - start < 60000) {
                int n = rec.read(buf, 0, buf.length);
                for (int i = 0; i < n; i++) collected.add(buf[i]);
            }
            try { rec.stop(); } catch (Exception ignored) {}
            rec.release();
            double[] samples = new double[collected.size()];
            for (int i = 0; i < samples.length; i++)
                samples[i] = collected.get(i) / 32768.0;
            guideSamples = samples;
            guideOn = true;
            saveGodSettings();
            try {
                FileOutputStream out = new FileOutputStream(
                    new File(getFilesDir(), "guide.wav"));
                out.write(Voicebank.encodeWav(samples));
                out.close();
            } catch (Exception ignored) {}
            setStatus(L("ガイドを録音しました（再生に重ねます）",
                "Guide recorded (mixed into playback)"));
        } }).start();
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ガイド録音", "Guide Recording"))
            .setView(view)
            .setPositiveButton(L("止める", "Stop"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        guideRecording = false;
                    }
                })
            .setCancelable(false).create();
        showAnimated(d);
    }
    void showSettingsIoDialog() {
        final EditText input = new EditText(this);
        styleInput(input);
        input.setSingleLine(false);
        input.setMinLines(6);
        SharedPreferences p = getSharedPreferences("syndroid", MODE_PRIVATE);
        Map<String, String> map = new TreeMap<String, String>();
        for (Map.Entry<String, ?> e : p.getAll().entrySet())
            map.put(e.getKey(), String.valueOf(e.getValue()));
        input.setText(Beta.exportSettings(map));
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        form.addView(label(L("設定テキスト（コピーして保存／貼り付けて読み込み）",
            "Settings text (copy to save / paste to import)")));
        form.addView(input);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("設定の書き出し/読み込み", "Export/Import Settings"))
            .setView(form)
            .setPositiveButton(L("読み込む", "Import"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        Map<String, String> in = Beta.importSettings(
                            input.getText().toString());
                        SharedPreferences.Editor ed = getSharedPreferences(
                            "syndroid", MODE_PRIVATE).edit();
                        for (Map.Entry<String, String> e : in.entrySet()) {
                            String v = e.getValue();
                            if ("true".equals(v) || "false".equals(v))
                                ed.putBoolean(e.getKey(), Boolean.parseBoolean(v));
                            else {
                                try {
                                    ed.putFloat(e.getKey(), Float.parseFloat(v));
                                } catch (NumberFormatException ex) {
                                    ed.putString(e.getKey(), v);
                                }
                            }
                        }
                        ed.apply();
                        loadGodSettings();
                        buildUi();
                        setStatus(L("設定を読み込みました",
                            "Settings imported"));
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showTextSizeDialog() {
        final float[] scales = {0.85f, 1.0f, 1.15f, 1.3f};
        String[] labels = {L("小さめ", "Small"), L("標準", "Normal"),
            L("大きめ", "Large"), L("特大", "Extra large")};
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("文字サイズ", "Text Size"))
            .setItems(labels, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putFloat("uiTextScale", scales[which]).apply();
                    buildUi();
                    setStatus(L("文字サイズを変更しました",
                        "Text size changed"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }

    // ---------- ベータ機能2（v1.4.0-beta.2） ----------
    int phraseIdOf(Note target) {
        List<Sdp.NoteData> data = new ArrayList<Sdp.NoteData>();
        int idx = -1;
        for (Note n : notes) {
            if (n == target) idx = data.size();
            Sdp.NoteData nd = new Sdp.NoteData();
            nd.beat = n.beat; nd.len = n.len; nd.midi = n.midi;
            nd.lyric = n.lyric;
            data.add(nd);
        }
        if (idx < 0) return 0;
        return Beta2.phraseIds(data, 1.0)[idx];
    }
    /** 対象ノート（複数選択＞選択中＞全ノート）のNoteData列と元ノート列 */
    List<Note> targetNotes() {
        List<Note> out = new ArrayList<Note>();
        if (!multiSelection.isEmpty()) out.addAll(multiSelection);
        else if (selected != null) out.add(selected);
        else out.addAll(notes);
        Collections.sort(out, new Comparator<Note>() {
            public int compare(Note a, Note b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        return out;
    }
    List<Sdp.NoteData> toDataList(List<Note> src) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        for (Note n : src) {
            Sdp.NoteData nd = new Sdp.NoteData();
            nd.beat = n.beat; nd.len = n.len; nd.midi = n.midi;
            nd.lyric = n.lyric; nd.flags = n.flags;
            nd.intensity = n.intensity; nd.modulation = n.modulation;
            nd.velocity = n.velocity; nd.portamentoMs = n.portamentoMs;
            nd.preutteranceMs = n.preutteranceMs;
            nd.overlapMs = n.overlapMs;
            for (PitchCurve.BendPoint b : n.bend)
                nd.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
            nd.vibrato.on = n.vibrato.on;
            nd.vibrato.depthCents = n.vibrato.depthCents;
            nd.vibrato.periodMs = n.vibrato.periodMs;
            nd.vibrato.startPct = n.vibrato.startPct;
            nd.vibrato.fadeInPct = n.vibrato.fadeInPct;
            nd.vibrato.fadeOutPct = n.vibrato.fadeOutPct;
            nd.env.attackMs = n.env.attackMs;
            nd.env.decayMs = n.env.decayMs;
            nd.env.sustainPct = n.env.sustainPct;
            nd.env.releaseMs = n.env.releaseMs;
            out.add(nd);
        }
        return out;
    }
    Note fromData(Sdp.NoteData nd) {
        Note n = new Note(nd.beat, nd.midi, nd.lyric);
        n.len = nd.len; n.flags = nd.flags;
        n.intensity = nd.intensity; n.modulation = nd.modulation;
        n.velocity = nd.velocity; n.portamentoMs = nd.portamentoMs;
        n.preutteranceMs = nd.preutteranceMs; n.overlapMs = nd.overlapMs;
        for (PitchCurve.BendPoint b : nd.bend)
            n.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        n.vibrato.on = nd.vibrato.on;
        n.vibrato.depthCents = nd.vibrato.depthCents;
        n.vibrato.periodMs = nd.vibrato.periodMs;
        n.vibrato.startPct = nd.vibrato.startPct;
        n.vibrato.fadeInPct = nd.vibrato.fadeInPct;
        n.vibrato.fadeOutPct = nd.vibrato.fadeOutPct;
        n.env.attackMs = nd.env.attackMs; n.env.decayMs = nd.env.decayMs;
        n.env.sustainPct = nd.env.sustainPct;
        n.env.releaseMs = nd.env.releaseMs;
        return n;
    }
    /** 対象ノートを変換結果で置き換える（Undo1回分） */
    void replaceTargetNotes(List<Note> targets,
            List<Sdp.NoteData> result, String doneMsg) {
        pushHistory();
        notes.removeAll(targets);
        for (Sdp.NoteData nd : result) notes.add(fromData(nd));
        Collections.sort(notes, new Comparator<Note>() {
            public int compare(Note a, Note b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        selected = null;
        multiSelection.clear();
        dirty = true;
        scheduleAutosave(); syncFields(); updateSongInfo();
        if (roll != null) roll.invalidate();
        if (bendLane != null) bendLane.invalidate();
        setStatus(doneMsg);
    }
    boolean requireNotes() {
        if (notes.isEmpty()) {
            setStatus(L("先にノートを置いてください",
                "Place some notes first"));
            return false;
        }
        return true;
    }
    void showHarmonyDialog() {
        if (!requireNotes()) return;
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "再生・書き出しにハーモニーを重ねます（元のノートはそのまま）。",
            "Adds harmony to playback/export (original notes unchanged).")));
        final CheckBox onBox = new CheckBox(this);
        onBox.setText(L("ハーモニーを重ねる", "Enable harmony"));
        onBox.setChecked(harmonyOn);
        form.addView(onBox);
        final String[] names = {
            L("3度下", "Third below"), L("3度上", "Third above"),
            L("5度下", "Fifth below"), L("5度上", "Fifth above"),
            L("オクターブ下", "Octave below"),
            L("オクターブ上", "Octave above")};
        final int[] intervals = {-3, 4, -7, 7, -12, 12};
        final Spinner spinner = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(ad);
        for (int i = 0; i < intervals.length; i++)
            if (intervals[i] == harmonyInterval) spinner.setSelection(i);
        form.addView(spinner);
        final SeekBar vol = seekRow(form, L("ハーモニー音量", "Harmony volume"),
            0, 100, (int) Math.round(harmonyVol * 100), "%");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ハーモニー自動生成", "Auto Harmony"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    harmonyOn = onBox.isChecked();
                    harmonyInterval = intervals[spinner
                        .getSelectedItemPosition()];
                    harmonyVol = seekValue(vol) / 100.0;
                    saveGodSettings();
                    setStatus(L("ハーモニー: ", "Harmony: ")
                        + (harmonyOn ? names[spinner
                            .getSelectedItemPosition()] : "OFF"));
                }
            })
            .setNeutralButton(L("プロジェクト複製に適用",
                    "Apply to a copy"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        // ハーモニーノート列を曲の後ろに並べた複製を保存
                        List<Sdp.NoteData> src = toDataList(notes);
                        List<Sdp.NoteData> harm = Beta2.harmony(src,
                            intervals[spinner.getSelectedItemPosition()],
                            true);
                        double offset = 0;
                        for (Sdp.NoteData nd : src)
                            offset = Math.max(offset, nd.beat + nd.len);
                        if (beatsPerBar > 0)
                            offset = Math.ceil(offset / beatsPerBar)
                                * beatsPerBar;
                        Sdp.ProjectData proj = toProjectData();
                        proj.name = projectName + " (harmony)";
                        for (Sdp.NoteData nd : harm) {
                            nd.beat += offset;
                            proj.notes.add(nd);
                        }
                        try {
                            File dir = new File(getFilesDir(), "projects");
                            dir.mkdirs();
                            File f = new File(dir, proj.name + ".sdpj");
                            FileOutputStream fos = new FileOutputStream(f);
                            fos.write(Sdp.toZip(proj));
                            fos.close();
                            setStatus(L("ハーモニー複製を保存しました: ",
                                "Harmony copy saved: ") + f.getName());
                        } catch (Exception e) {
                            toastError(Strings.projectSaveFail(
                                e.getMessage()));
                        }
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showArpeggioDialog() {
        if (!requireNotes()) return;
        final String[] names = {
            L("上昇（ドミソド）", "Up"), L("下降", "Down"),
            L("上下", "Up-down"), L("オクターブ", "Octave")};
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("アルペジオ生成（対象ノートを置き換え）",
                "Arpeggio (replaces target notes)"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    List<Note> targets = targetNotes();
                    replaceTargetNotes(targets,
                        Beta2.arpeggio(toDataList(targets), which, 0.25),
                        L("アルペジオを生成しました", "Arpeggio generated"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showRhythmDialog() {
        if (!requireNotes()) return;
        final String[] names = {
            L("8分刻みに分割", "Split into 8ths"),
            L("16分刻みに分割", "Split into 16ths"),
            L("シャッフル化", "Shuffle"),
            L("三連符化", "Triplets")};
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("リズムパターン（対象ノート）",
                "Rhythm Pattern (target notes)"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    List<Note> targets = targetNotes();
                    replaceTargetNotes(targets,
                        Beta2.rhythm(toDataList(targets), which),
                        L("リズムを変換しました", "Rhythm transformed"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showLyricConvertDialog() {
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "文章を入れると、変換してノートへ順番に割り当てます。",
            "Convert text and assign it to notes in order.")));
        final EditText input = new EditText(this);
        styleInput(input);
        input.setSingleLine(false);
        input.setMinLines(3);
        input.setHint(L("例: 今日は良い天気 / I love you",
            "e.g. I love you"));
        form.addView(input);
        final TextView preview = label("");
        form.addView(preview);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        final int[] mode = {0};
        btnRow.addView(btn(L("漢字→ひらがな", "Kanji→Hiragana"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    mode[0] = 0;
                    String out = LyricsConvert.kanjiToHiragana(
                        input.getText().toString());
                    int rest = LyricsConvert.remainingKanji(out);
                    preview.setText(out + (rest > 0
                        ? L("\n（辞書に無い漢字が" + rest
                            + "字残っています）",
                            "\n(" + rest + " kanji not in dictionary)")
                        : ""));
                }
            }));
        btnRow.addView(btn(L("英語→カタカナ", "English→Katakana"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    mode[0] = 1;
                    preview.setText(LyricsConvert.englishToKatakana(
                        input.getText().toString()));
                }
            }));
        form.addView(btnRow);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("歌詞変換", "Lyric Convert"))
            .setView(form)
            .setPositiveButton(L("ノートに割り当て", "Assign to notes"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        String text = input.getText().toString();
                        String converted = mode[0] == 0
                            ? LyricsConvert.kanjiToHiragana(text)
                            : LyricsConvert.katakanaToHiragana(
                                LyricsConvert.englishToKatakana(text));
                        assignLyricsText(converted);
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void assignLyricsText(String text) {
        List<String> mora = new ArrayList<String>();
        String clean = text.replaceAll("[\\s　、。！？!?.,]", "");
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if ("ゃゅょぁぃぅぇぉ".indexOf(c) >= 0 && !mora.isEmpty())
                mora.set(mora.size() - 1, mora.get(mora.size() - 1) + c);
            else mora.add(String.valueOf(c));
        }
        if (mora.isEmpty()) return;
        if (notes.isEmpty()) {
            List<Sdp.NoteData> gen = new ArrayList<Sdp.NoteData>();
            for (int i = 0; i < mora.size(); i++) {
                Sdp.NoteData nd = new Sdp.NoteData();
                nd.beat = i; nd.len = 1; nd.midi = 60;
                nd.lyric = mora.get(i);
                gen.add(nd);
            }
            insertGeneratedNotes(gen,
                L("変換した歌詞をノートにしました",
                    "Converted lyrics placed as notes"));
            return;
        }
        pushHistory();
        List<Note> sorted = new ArrayList<Note>(notes);
        Collections.sort(sorted, new Comparator<Note>() {
            public int compare(Note a, Note b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        int start = selected != null ? sorted.indexOf(selected) : 0;
        if (start < 0) start = 0;
        for (int i = 0; i < mora.size() && start + i < sorted.size(); i++)
            sorted.get(start + i).lyric = mora.get(i);
        dirty = true;
        scheduleAutosave(); syncFields();
        if (roll != null) roll.invalidate();
        setStatus(L("歌詞を割り当てました", "Lyrics assigned"));
    }
    void suggestBreaths() {
        if (!requireNotes()) return;
        List<Sdp.NoteData> data = toDataList(notes);
        List<Double> pos = Beta2.breathProposals(data, beatsPerBar);
        if (pos.isEmpty()) {
            setStatus(L("ブレス候補が見つかりませんでした",
                "No breath spots found"));
            return;
        }
        List<Sdp.NoteData> result = Beta2.insertBreaths(data, pos);
        int added = result.size() - data.size();
        replaceTargetNotes(new ArrayList<Note>(notes), result,
            L("ブレスを" + added + "か所に入れました",
                "Inserted " + added + " breaths"));
    }
    void showEndingDialog() {
        if (!requireNotes()) return;
        final String[] names = {
            L("やわらかく消える", "Soft fade"),
            L("はっきり切る", "Clean cut"),
            L("余韻長め（ビブラート付き）", "Long tail + vibrato"),
            L("しゃくり下げて終わる", "Fall at the end")};
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("語尾処理プリセット（対象ノート）",
                "Ending Preset (target notes)"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    List<Note> targets = targetNotes();
                    List<Sdp.NoteData> data = toDataList(targets);
                    Beta2.applyEndingPreset(data, which);
                    replaceTargetNotes(targets, data,
                        L("語尾処理を適用しました", "Ending preset applied"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    // ---------- 伴奏・ミキサー・マスタリング ----------
    double[][] applyAccompAndMaster(double[][] stereo) {
        double[] left = stereo[0], right = stereo[1];
        if (mixer.accompOn && accompL != null) {
            int len = Mixer.mixLength(left.length, accompL.length,
                FaveEngine.SR, mixer.accompOffsetSec);
            if (len > left.length) {
                left = Arrays.copyOf(left, len);
                right = Arrays.copyOf(right, len);
            }
            Mixer.mixAccompStereo(left, right, accompL, accompR,
                FaveEngine.SR, mixer.accompVol, mixer.accompOffsetSec);
        }
        Mixer.master(left, right, FaveEngine.SR, mixer);
        return new double[][]{left, right};
    }
    File accompFile() { return new File(getFilesDir(), "accomp.bin"); }
    void saveAccompFile(byte[] bytes, String name) {
        try {
            FileOutputStream fos = new FileOutputStream(accompFile());
            fos.write(bytes);
            fos.close();
            getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                .putString("accompName", name).apply();
        } catch (Exception ignored) {}
    }
    boolean loadAccompFile() {
        try {
            File f = accompFile();
            if (!f.exists()) return false;
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            double[][] decoded = decodeAudioBytes(bos.toByteArray(),
                accompName);
            accompL = decoded[0]; accompR = decoded[1];
            return true;
        } catch (Exception e) {
            return false;
        }
    }
    /** WAV/MP3等をステレオ44100Hzへデコード */
    double[][] decodeAudioBytes(byte[] bytes, String name) throws IOException {
        if (bytes.length >= 4 && bytes[0] == 'R' && bytes[1] == 'I'
                && bytes[2] == 'F' && bytes[3] == 'F')
            return Voicebank.decodeWavStereo(bytes);
        // MP3等: MediaExtractor + MediaCodec
        File tmp = new File(getCacheDir(), "accomp_decode.tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        fos.write(bytes);
        fos.close();
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        android.media.MediaCodec codec = null;
        try {
            ex.setDataSource(tmp.getAbsolutePath());
            int trackIdx = -1;
            android.media.MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                android.media.MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIdx = i; format = f; break;
                }
            }
            if (trackIdx < 0 || format == null)
                throw new IOException("audio track not found");
            ex.selectTrack(trackIdx);
            String mime = format.getString(
                android.media.MediaFormat.KEY_MIME);
            int sampleRate = format.getInteger(
                android.media.MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.containsKey(
                android.media.MediaFormat.KEY_CHANNEL_COUNT)
                ? format.getInteger(
                    android.media.MediaFormat.KEY_CHANNEL_COUNT) : 2;
            codec = android.media.MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            List<Double> leftList = new ArrayList<Double>();
            List<Double> rightList = new ArrayList<Double>();
            android.media.MediaCodec.BufferInfo info =
                new android.media.MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            long deadline = System.currentTimeMillis() + 120000;
            while (!outputDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        java.nio.ByteBuffer inBuf =
                            codec.getInputBuffer(inIdx);
                        int size = ex.readSampleData(inBuf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                android.media.MediaCodec
                                    .BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size,
                                ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    java.nio.ByteBuffer outBuf =
                        codec.getOutputBuffer(outIdx);
                    outBuf.position(info.offset);
                    outBuf.limit(info.offset + info.size);
                    java.nio.ShortBuffer shorts =
                        outBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer();
                    int frames = shorts.remaining()
                        / Math.max(1, channels);
                    for (int i = 0; i < frames; i++) {
                        double l = shorts.get() / 32768.0;
                        double r = channels > 1
                            ? shorts.get() / 32768.0 : l;
                        for (int ch = 2; ch < channels; ch++) shorts.get();
                        leftList.add(l);
                        rightList.add(r);
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & android.media.MediaCodec
                            .BUFFER_FLAG_END_OF_STREAM) != 0)
                        outputDone = true;
                } else if (outIdx == android.media.MediaCodec
                        .INFO_OUTPUT_FORMAT_CHANGED) {
                    android.media.MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(
                            android.media.MediaFormat.KEY_SAMPLE_RATE))
                        sampleRate = of.getInteger(
                            android.media.MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(
                            android.media.MediaFormat.KEY_CHANNEL_COUNT))
                        channels = of.getInteger(
                            android.media.MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            if (leftList.isEmpty())
                throw new IOException("decode produced no audio");
            double[] left = new double[leftList.size()];
            double[] right = new double[rightList.size()];
            for (int i = 0; i < left.length; i++) {
                left[i] = leftList.get(i);
                right[i] = rightList.get(i);
            }
            return new double[][]{
                FaveEngine.resampleCubic(left, sampleRate, FaveEngine.SR),
                FaveEngine.resampleCubic(right, sampleRate, FaveEngine.SR)};
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                codec.release();
            }
            ex.release();
            tmp.delete();
        }
    }
    void showAccompDialog() {
        if (accompL == null && !accompName.isEmpty()) loadAccompFile();
        LinearLayout form = dialogForm();
        form.addView(label(accompL != null
            ? L("伴奏: ", "Accompaniment: ") + accompName
                + " (" + String.format(Locale.ROOT, "%.1f",
                    accompL.length / (double) FaveEngine.SR)
                + L("秒)", "s)")
            : L("伴奏が読み込まれていません（WAV/MP3対応）。\n"
                + "読み込むと再生・書き出しにミックスされます。",
                "No accompaniment loaded (WAV/MP3).\n"
                + "It will be mixed into playback and export.")));
        final CheckBox onBox = new CheckBox(this);
        onBox.setText(L("伴奏をミックスする", "Mix accompaniment"));
        onBox.setChecked(mixer.accompOn);
        form.addView(onBox);
        final SeekBar vol = seekRow(form, L("伴奏音量", "Accomp volume"),
            0, 150, (int) Math.round(mixer.accompVol * 100), "%");
        final SeekBar offset = seekRow(form,
            L("開始位置ずれ（ms、正で遅らせる）", "Offset (ms)"),
            -2000, 2000, (int) Math.round(mixer.accompOffsetSec * 1000),
            "ms");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("伴奏トラック", "Accompaniment"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    mixer.accompOn = onBox.isChecked();
                    mixer.accompVol = seekValue(vol) / 100.0;
                    mixer.accompOffsetSec = seekValue(offset) / 1000.0;
                    mixer.sanitize();
                    saveGodSettings();
                }
            })
            .setNeutralButton(L("ファイルを選ぶ", "Choose file"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        pick(REQ_ACCOMP);
                    }
                })
            .setNegativeButton(L("伴奏を消す", "Remove"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        accompL = null; accompR = null; accompName = "";
                        accompFile().delete();
                        saveGodSettings();
                        setStatus(L("伴奏を消しました",
                            "Accompaniment removed"));
                    }
                }).create();
        showAnimated(d);
    }
    void showMixerDialog() {
        LinearLayout form = dialogForm();
        final SeekBar vocal = seekRow(form, L("ボーカル", "Vocal"),
            0, 150, (int) Math.round(mixer.vocalVol * 100), "%");
        final SeekBar accomp = seekRow(form, L("伴奏", "Accompaniment"),
            0, 150, (int) Math.round(mixer.accompVol * 100), "%");
        final SeekBar guide = seekRow(form, L("ガイド録音", "Guide"),
            0, 150, (int) Math.round(mixer.guideVol * 100), "%");
        final SeekBar metro = seekRow(form, L("メトロノーム", "Metronome"),
            0, 150, (int) Math.round(mixer.metroVol * 100), "%");
        final SeekBar harm = seekRow(form, L("ハーモニー", "Harmony"),
            0, 100, (int) Math.round(harmonyVol * 100), "%");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("簡易ミキサー", "Mixer"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    mixer.vocalVol = seekValue(vocal) / 100.0;
                    mixer.accompVol = seekValue(accomp) / 100.0;
                    mixer.guideVol = seekValue(guide) / 100.0;
                    mixer.metroVol = seekValue(metro) / 100.0;
                    harmonyVol = seekValue(harm) / 100.0;
                    mixer.sanitize();
                    saveGodSettings();
                    setStatus(L("ミキサーを更新しました", "Mixer updated"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showMasteringDialog() {
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "再生・書き出しの最後に適用されます。",
            "Applied at the end of playback/export.")));
        final SeekBar comp = seekRow(form,
            L("コンプレッサー", "Compressor"),
            0, 100, (int) Math.round(mixer.compressor * 100), "%");
        final SeekBar deess = seekRow(form,
            L("ディエッサー（サ行の刺さり軽減）", "De-esser"),
            0, 100, (int) Math.round(mixer.deesser * 100), "%");
        final CheckBox limiter = new CheckBox(this);
        limiter.setText(L("リミッター（音割れ防止）", "Limiter"));
        limiter.setChecked(mixer.limiterOn);
        form.addView(limiter);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("マスタリング", "Mastering"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    mixer.compressor = seekValue(comp) / 100.0;
                    mixer.deesser = seekValue(deess) / 100.0;
                    mixer.limiterOn = limiter.isChecked();
                    mixer.sanitize();
                    saveGodSettings();
                    setStatus(L("マスタリングを更新しました",
                        "Mastering updated"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showStemDialog() {
        String[] items = {
            L("ボーカルのみ書き出し", "Export vocal stem"),
            L("伴奏のみ書き出し", "Export accompaniment stem"),
            L("ミックス書き出し（通常のWAV）", "Export mix (normal WAV)"),
        };
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ステム書き出し", "Export Stems"))
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    if (which == 0)
                        createDoc(REQ_STEM_VOCAL,
                            projectName + "_vocal.wav", "audio/wav");
                    else if (which == 1)
                        createDoc(REQ_STEM_ACCOMP,
                            projectName + "_accomp.wav", "audio/wav");
                    else
                        createDoc(REQ_WAV, projectName + "_mix.wav",
                            "audio/wav");
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    class SpectrumView extends View {
        double[] samples;
        SpectrumView() { super(NoteEditActivity.this); }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(darkTheme() ? 0xFF222222 : 0xFFFBF7EE);
            cv.drawRect(0, 0, getWidth(), getHeight(), paint);
            if (samples == null || samples.length == 0) {
                paint.setColor(themeTextColor());
                paint.setTextSize(dp(14));
                cv.drawText(L("再生すると表示されます",
                    "Play to see the spectrum"), dp(16), dp(32), paint);
                return;
            }
            int pos = playing ? playSamplePos
                : (int) (playheadBeat * 60.0 / bpm() * FaveEngine.SR);
            double[] spec = Beta2.spectrum(samples, pos, 48);
            float bw = getWidth() / 48f;
            paint.setColor(themeAccentColor());
            for (int i = 0; i < spec.length; i++) {
                float h = (float) (spec[i] * (getHeight() * 0.55));
                cv.drawRect(i * bw + 1, getHeight() * 0.6f - h,
                    (i + 1) * bw - 1, getHeight() * 0.6f, paint);
            }
            // 波形（下段）
            double[] peaks = Beta2.waveformPeaks(samples, 96);
            paint.setColor(0xFF888888);
            float midY = getHeight() * 0.82f;
            float pw = getWidth() / 96f;
            for (int i = 0; i < peaks.length; i++) {
                float h = (float) (peaks[i] * getHeight() * 0.16);
                cv.drawRect(i * pw, midY - h, (i + 1) * pw - 1,
                    midY + h, paint);
            }
            // 再生位置
            if (samples.length > 0) {
                float x = getWidth() * Math.min(1f,
                    (float) pos / samples.length);
                paint.setColor(0xFFD64545);
                cv.drawRect(x, getHeight() * 0.62f, x + dp(2),
                    getHeight(), paint);
            }
        }
    }
    void showSpectrumDialog() {
        final SpectrumView view = new SpectrumView();
        view.samples = lastRenderMono;
        view.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));
        final android.os.Handler h = new android.os.Handler(
            android.os.Looper.getMainLooper());
        final Runnable[] ticker = new Runnable[1];
        ticker[0] = new Runnable() {
            public void run() {
                view.samples = lastRenderMono;
                view.invalidate();
                h.postDelayed(ticker[0], 100);
            }
        };
        h.post(ticker[0]);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("スペクトラム/波形", "Spectrum / Waveform"))
            .setView(view)
            .setPositiveButton(L("閉じる", "Close"), null).create();
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface dlg) {
                h.removeCallbacks(ticker[0]);
            }
        });
        showAnimated(d);
    }
    // ---------- シンガーライブラリ・エンジン比較 ----------
    void playSamples(final double[] samples) {
        new Thread(new Runnable() { public void run() {
            int minBuf = AudioTrack.getMinBufferSize(FaveEngine.SR,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack tr = new AudioTrack(AudioManager.STREAM_MUSIC,
                FaveEngine.SR, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, samples.length * 2),
                AudioTrack.MODE_STATIC);
            if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
                tr.release();
                return;
            }
            short[] buf = new short[samples.length];
            for (int i = 0; i < samples.length; i++)
                buf[i] = (short) Math.round(Math.max(-1,
                    Math.min(1, samples[i])) * 32767);
            tr.write(buf, 0, buf.length);
            tr.play();
            try {
                Thread.sleep(samples.length * 1000L / FaveEngine.SR + 200);
            } catch (InterruptedException ignored) {}
            try { tr.stop(); } catch (Exception ignored) {}
            tr.release();
        } }).start();
    }
    Set<String> singerFavorites() {
        String s = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getString("singerFavorites", "");
        Set<String> out = new HashSet<String>();
        if (s != null && !s.isEmpty())
            for (String id : s.split(",")) out.add(id);
        return out;
    }
    void saveSingerFavorites(Set<String> favs) {
        StringBuilder sb = new StringBuilder();
        for (String id : favs) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        getSharedPreferences("syndroid", MODE_PRIVATE).edit()
            .putString("singerFavorites", sb.toString()).apply();
    }
    void recordSingerUse(String id) {
        SharedPreferences p = getSharedPreferences("syndroid", MODE_PRIVATE);
        String hist = p.getString("singerHistory", "");
        List<String> list = new ArrayList<String>();
        list.add(id);
        if (hist != null)
            for (String h : hist.split(","))
                if (!h.isEmpty() && !h.equals(id) && list.size() < 10)
                    list.add(h);
        StringBuilder sb = new StringBuilder();
        for (String h : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(h);
        }
        p.edit().putString("singerHistory", sb.toString()).apply();
    }
    void showSingerLibraryDialog() {
        final LinearLayout form = dialogForm();
        final EditText search = new EditText(this);
        styleInput(search);
        search.setHint(L("音源名で検索", "Search singers"));
        form.addView(search);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        form.addView(listBox);
        final AlertDialog[] holder = new AlertDialog[1];
        final Runnable[] refresh = new Runnable[1];
        refresh[0] = new Runnable() {
            public void run() {
                listBox.removeAllViews();
                Set<String> favs = singerFavorites();
                String hist = getSharedPreferences("syndroid",
                    MODE_PRIVATE).getString("singerHistory", "");
                List<String> history = hist == null || hist.isEmpty()
                    ? new ArrayList<String>()
                    : Arrays.asList(hist.split(","));
                List<Singers.Singer> singers = Singers.list(
                    NoteEditActivity.this);
                // お気に入り→使用履歴→名前順
                Collections.sort(singers, new Comparator<Singers.Singer>() {
                    public int compare(Singers.Singer a, Singers.Singer b) {
                        int fa = favs.contains(a.id) ? 0 : 1;
                        int fb = favs.contains(b.id) ? 0 : 1;
                        if (fa != fb) return fa - fb;
                        int ha = history.indexOf(a.id);
                        int hb = history.indexOf(b.id);
                        if (ha < 0) ha = 99;
                        if (hb < 0) hb = 99;
                        if (ha != hb) return ha - hb;
                        return a.label(Strings.en)
                            .compareTo(b.label(Strings.en));
                    }
                });
                String query = search.getText().toString();
                Map<String, String> flagMap = Beta2.parseFlagMap(
                    getSharedPreferences("syndroid", MODE_PRIVATE)
                        .getString("singerFlags", ""));
                for (final Singers.Singer singer : singers) {
                    String name = singer.builtin
                        ? Strings.builtinSinger : singer.name;
                    if (!Beta2.singerMatches(name, query)) continue;
                    LinearLayout rowL = new LinearLayout(
                        NoteEditActivity.this);
                    rowL.setOrientation(LinearLayout.VERTICAL);
                    rowL.setPadding(dp(6), dp(6), dp(6), dp(6));
                    String info = (favs.contains(singer.id) ? "★ " : "")
                        + singer.label(Strings.en)
                        + (singer.sizeBytes > 0
                            ? " / " + Beta2.formatBytes(singer.sizeBytes)
                            : "")
                        + (singer.id.equals(singerId)
                            ? L("（使用中）", " (current)") : "");
                    TextView tv = label(info);
                    tv.setTypeface(Typeface.DEFAULT_BOLD);
                    rowL.addView(tv);
                    String rec = flagMap.get(singer.id);
                    if (rec != null && !rec.isEmpty())
                        rowL.addView(label(L("推奨フラグ: ",
                            "Recommended flags: ") + rec));
                    LinearLayout btns = new LinearLayout(
                        NoteEditActivity.this);
                    btns.setOrientation(LinearLayout.HORIZONTAL);
                    btns.addView(btn(L("使う", "Use"),
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                recordSingerUse(singer.id);
                                String recFlags = Beta2.parseFlagMap(
                                    getSharedPreferences("syndroid",
                                        MODE_PRIVATE)
                                        .getString("singerFlags", ""))
                                    .get(singer.id);
                                loadSinger(singer.id, null);
                                if (recFlags != null
                                        && !recFlags.isEmpty()
                                        && selected != null) {
                                    pushHistory();
                                    selected.flags = recFlags;
                                    syncFields();
                                }
                                if (holder[0] != null) holder[0].dismiss();
                            }
                        }));
                    btns.addView(btn(favs.contains(singer.id)
                            ? L("★外す", "Unfavorite")
                            : L("☆お気に入り", "Favorite"),
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                Set<String> f = singerFavorites();
                                if (f.contains(singer.id)) f.remove(singer.id);
                                else f.add(singer.id);
                                saveSingerFavorites(f);
                                refresh[0].run();
                            }
                        }));
                    btns.addView(btn(L("推奨フラグ", "Flags"),
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                showSingerFlagsDialog(singer, refresh[0]);
                            }
                        }));
                    if (!singer.builtin)
                        btns.addView(btn(L("削除", "Delete"),
                            new View.OnClickListener() {
                                public void onClick(View v) {
                                    Singers.delete(
                                        NoteEditActivity.this, singer.id);
                                    if (singer.id.equals(singerId)) {
                                        loadSinger(Singers.BUILTIN_ID, null);
                                        AppToast.show(NoteEditActivity.this,
                                            Strings.singerDeleted + " / "
                                            + Strings.singerSelected(
                                                Strings.builtinSinger));
                                    }
                                    refresh[0].run();
                                }
                            }));
                    HorizontalScrollView hs = new HorizontalScrollView(
                        NoteEditActivity.this);
                    hs.setHorizontalScrollBarEnabled(false);
                    hs.addView(btns);
                    rowL.addView(hs);
                    listBox.addView(rowL);
                }
                if (listBox.getChildCount() == 0)
                    listBox.addView(label(L("見つかりませんでした",
                        "No singers found")));
            }
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b,
                    int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                refresh[0].run();
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        refresh[0].run();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("シンガーライブラリ", "Singer Library"))
            .setView(scroll)
            .setPositiveButton(L("閉じる", "Close"), null).create();
        holder[0] = d;
        showAnimated(d);
    }
    void showSingerFlagsDialog(final Singers.Singer singer,
            final Runnable refresh) {
        Map<String, String> flagMap = Beta2.parseFlagMap(
            getSharedPreferences("syndroid", MODE_PRIVATE)
                .getString("singerFlags", ""));
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "この音源を選んだとき、選択中ノートへ入れる推奨フラグです。",
            "Flags applied to the selected note when choosing this singer.")));
        final EditText input = new EditText(this);
        styleInput(input);
        input.setHint("g-10 B30");
        String cur = flagMap.get(singer.id);
        input.setText(cur != null ? cur : "");
        form.addView(input);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("推奨フラグ: ", "Recommended flags: ")
                + (singer.builtin ? Strings.builtinSinger : singer.name))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    Map<String, String> map = Beta2.parseFlagMap(
                        getSharedPreferences("syndroid", MODE_PRIVATE)
                            .getString("singerFlags", ""));
                    String v = input.getText().toString().trim()
                        .replace(";", " ").replace("=", " ");
                    if (v.isEmpty()) map.remove(singer.id);
                    else map.put(singer.id, v);
                    getSharedPreferences("syndroid", MODE_PRIVATE).edit()
                        .putString("singerFlags",
                            Beta2.formatFlagMap(map)).apply();
                    if (refresh != null) refresh.run();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showEngineCompareDialog() {
        if (!requireNotes()) return;
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "同じフレーズ（先頭8拍）をLiSyn・TSURU・FSynEngineで聴き比べます。",
            "Compare LiSyn, TSURU and FSynEngine on the first 8 beats.")));
        final TextView result = label("");
        form.addView(result);
        form.addView(btn(L("LiSynで聞く", "Play with LiSyn"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    compareEngine(0, result);
                }
            }));
        form.addView(btn(L("TSURUで聞く", "Play with TSURU"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    compareEngine(1, result);
                }
            }));
        form.addView(btn(L("FSynEngineで聞く", "Play with FSynEngine"),
            new View.OnClickListener() {
                public void onClick(View v) {
                    compareEngine(2, result);
                }
            }));
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("エンジン聴き比べ", "Compare Engines"))
            .setView(form)
            .setPositiveButton(L("閉じる", "Close"), null).create();
        showAnimated(d);
    }
    void compareEngine(final int kind, final TextView result) {
        result.setText(L("レンダリング中…", "Rendering…"));
        new Thread(new Runnable() { public void run() {
            try {
                // 先頭8拍だけ。共有フィールドは差し替えず引数で渡す
                List<Note> head = new ArrayList<Note>();
                for (Note n : notes)
                    if (n.beat < 8) head.add(n.copy());
                double[] mono = renderSongInternal(null, bpm(), head,
                    kind == 1 ? Sde.builtinTsuru()
                        : kind == 2 ? Sde.builtinFsyn() : Sde.builtin());
                final double rms = Mixer.rms(mono);
                runOnUiThread(new Runnable() { public void run() {
                    result.setText((kind == 1 ? "TSURU"
                        : kind == 2 ? "FSynEngine" : "LiSyn")
                        + " RMS " + String.format(Locale.ROOT, "%.3f", rms));
                } });
                playSamples(mono);
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    result.setText(L("失敗: ", "Failed: ") + errMsg(e));
                } });
            }
        } }).start();
    }
    // ---------- プロジェクト一覧・情報 ----------
    class MiniRollView extends View {
        List<Sdp.NoteData> data;
        MiniRollView() { super(NoteEditActivity.this); }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(darkTheme() ? 0xFF333333 : 0xFFF3E9D8);
            cv.drawRect(0, 0, getWidth(), getHeight(), paint);
            if (data == null || data.isEmpty()) return;
            double maxBeat = 1;
            int minMidi = 127, maxMidi = 0;
            for (Sdp.NoteData n : data) {
                maxBeat = Math.max(maxBeat, n.beat + n.len);
                minMidi = Math.min(minMidi, n.midi);
                maxMidi = Math.max(maxMidi, n.midi);
            }
            if (maxMidi - minMidi < 12) {
                int mid = (minMidi + maxMidi) / 2;
                minMidi = mid - 6; maxMidi = mid + 6;
            }
            paint.setColor(themeAccentColor());
            for (Sdp.NoteData n : data) {
                float x = (float) (n.beat / maxBeat * getWidth());
                float w = Math.max(2f,
                    (float) (n.len / maxBeat * getWidth()));
                float y = getHeight() - (float) ((n.midi - minMidi + 1)
                    / (double) (maxMidi - minMidi + 2) * getHeight());
                cv.drawRect(x, y - dp(3), x + w, y, paint);
            }
        }
    }
    void showProjectListDialog() {
        LinearLayout form = dialogForm();
        // 自動保存・バックアップ・テンプレート・複製プロジェクト
        List<File> files = new ArrayList<File>();
        List<String> kinds = new ArrayList<String>();
        File autosave = AppUi.autosaveFile(this);
        if (autosave.exists()) {
            files.add(autosave);
            kinds.add(L("自動保存", "Autosave"));
        }
        File[] dirs = {backupDir(), templateDir(),
            new File(getFilesDir(), "projects")};
        String[] dirNames = {L("バックアップ", "Backup"),
            L("テンプレート", "Template"), L("保存済み", "Saved")};
        for (int di = 0; di < dirs.length; di++) {
            File[] fs = dirs[di].listFiles();
            if (fs == null) continue;
            Arrays.sort(fs, new Comparator<File>() {
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (File f : fs) {
                if (!(f.getName().toLowerCase(Locale.ROOT).endsWith(".sdpjj")
                        || f.getName().toLowerCase(Locale.ROOT).endsWith(".sdpj")))
                    continue;
                files.add(f);
                kinds.add(dirNames[di]);
            }
        }
        // 最近のプロジェクト（URI）
        List<RecentProjects.Entry> recent = AppUi.loadRecent(this);
        if (files.isEmpty() && recent.isEmpty()) {
            form.addView(label(L(
                "プロジェクトがまだありません。保存するとここに出ます。",
                "No projects yet. Saved projects appear here.")));
        }
        java.text.SimpleDateFormat fmt =
            new java.text.SimpleDateFormat("MM/dd HH:mm", Locale.ROOT);
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < files.size(); i++) {
            final File f = files.get(i);
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(6), dp(6), dp(6), dp(6));
            MiniRollView mini = new MiniRollView();
            mini.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                mini.data = Sdp.parse(bos.toByteArray()).notes;
            } catch (Exception ignored) {}
            item.addView(mini);
            item.addView(label(kinds.get(i) + ": " + f.getName() + "\n"
                + fmt.format(new java.util.Date(f.lastModified()))
                + " / " + Beta2.formatBytes(f.length())));
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.addView(btn(L("開く", "Open"), new View.OnClickListener() {
                public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    loadSdpFile(f);
                    dirty = true;
                }
            }));
            btns.addView(btn(L("複製", "Duplicate"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            File dir = new File(getFilesDir(), "projects");
                            dir.mkdirs();
                            String base = f.getName().replaceAll(
                                "(?i)\\.sdpjj?$", "");
                            File dest = new File(dir,
                                base + " copy-" + System.currentTimeMillis()
                                    + ".sdpj");
                            FileInputStream in = new FileInputStream(f);
                            FileOutputStream out = new FileOutputStream(dest);
                            byte[] buf = new byte[65536]; int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                            in.close(); out.close();
                            setStatus(L("複製しました: ", "Duplicated: ")
                                + dest.getName());
                        } catch (Exception e) {
                            toastError(Strings.projectSaveFail(
                                e.getMessage()));
                        }
                    }
                }));
            btns.addView(btn(L("削除", "Delete"),
                new View.OnClickListener() {
                    public void onClick(View v) {
                        f.delete();
                        if (holder[0] != null) holder[0].dismiss();
                        showProjectListDialog();
                    }
                }));
            item.addView(btns);
            form.addView(item);
        }
        for (final RecentProjects.Entry e : recent) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(6), dp(6), dp(6), dp(6));
            item.addView(label(L("最近: ", "Recent: ") + e.name
                + (e.singerName.isEmpty() ? "" : " / " + e.singerName)
                + "\n" + fmt.format(new java.util.Date(e.updatedAt))));
            item.addView(btn(L("開く", "Open"), new View.OnClickListener() {
                public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    try {
                        byte[] bytes = readAll(Uri.parse(e.uri));
                        Sdp.ProjectData proj = Ustx.looksLikeUstx(bytes)
                            ? Ustx.parse(bytes, e.name)
                            : Ust.looksLikeUst(bytes)
                            ? Ust.parse(bytes, e.name)
                            : Sdp.parse(bytes);
                        applyProjectData(proj);
                    } catch (Exception ex) {
                        toastError(Strings.projectOpenFail(errMsg(ex)));
                    }
                }
            }));
            form.addView(item);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("プロジェクト一覧", "Project List"))
            .setView(scroll)
            .setPositiveButton(L("閉じる", "Close"), null).create();
        holder[0] = d;
        showAnimated(d);
    }
    void showProjectInfoDialog() {
        LinearLayout form = dialogForm();
        final EditText nameIn = dialogInput(form,
            L("プロジェクト名", "Project name"), projectName, false);
        final EditText authorIn = dialogInput(form,
            L("作者", "Author"), metaAuthor, false);
        final EditText genreIn = dialogInput(form,
            L("ジャンル", "Genre"), metaGenre, false);
        final EditText commentIn = dialogInput(form,
            L("コメント", "Comment"), metaComment, false);
        commentIn.setSingleLine(false);
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("プロジェクト情報", "Project Info"))
            .setView(form)
            .setPositiveButton(Strings.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int w) {
                    String name = nameIn.getText().toString().trim();
                    if (!name.isEmpty()) projectName = name;
                    metaAuthor = authorIn.getText().toString().trim();
                    metaGenre = genreIn.getText().toString().trim();
                    metaComment = commentIn.getText().toString().trim();
                    dirty = true;
                    scheduleAutosave();
                    refreshBankLabel();
                    setStatus(L("プロジェクト情報を保存しました",
                        "Project info saved"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showAccentDialog() {
        String[] names = new String[Beta2.ACCENT_COLORS.length + 1];
        names[0] = L("テーマ標準", "Theme default")
            + (accentIndex < 0 ? " ✓" : "");
        String[] colorNames = Strings.en
            ? Beta2.ACCENT_NAMES_EN : Beta2.ACCENT_NAMES_JA;
        for (int i = 0; i < colorNames.length; i++)
            names[i + 1] = colorNames[i] + (accentIndex == i ? " ✓" : "");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("アクセントカラー", "Accent Color"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    accentIndex = which - 1;
                    saveGodSettings();
                    rebuildUiPreserving();
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showLengthPresetDialog() {
        if (selected == null && multiSelection.isEmpty()) {
            setStatus(L("先にノートを選んでください",
                "Select a note first"));
            return;
        }
        String[] names = Strings.en
            ? Beta2.LENGTH_NAMES_EN : Beta2.LENGTH_NAMES_JA;
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("ノート長プリセット", "Note Length Preset"))
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dlg, int which) {
                    double len = Beta2.LENGTH_PRESETS[which];
                    pushHistory();
                    for (Note n : targetNotes())
                        n.len = clampLenFor(n, len);
                    dirty = true;
                    scheduleAutosave();
                    if (roll != null) roll.invalidate();
                    if (bendLane != null) bendLane.invalidate();
                    setStatus(L("ノート長を変更しました",
                        "Note length changed"));
                }
            })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    void showPracticeDialog() {
        LinearLayout form = dialogForm();
        form.addView(label(L(
            "区間を繰り返しながら、再生速度を少しずつ上げます。"
            + "ループ範囲と組み合わせると区間練習になります。",
            "Repeats while gradually raising playback speed. "
            + "Combine with loop range for section practice.")));
        final SeekBar start = seekRow(form,
            L("開始速度（%）", "Start speed (%)"),
            30, 100, (int) Math.round(practiceStartSpeed * 100), "%");
        final SeekBar target = seekRow(form,
            L("目標速度（%）", "Target speed (%)"),
            50, 150, (int) Math.round(practiceTargetSpeed * 100), "%");
        final SeekBar repeats = seekRow(form, L("繰り返し回数", "Repeats"),
            2, 20, practiceTotal, "");
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("練習モード", "Practice Mode"))
            .setView(form)
            .setPositiveButton(L("練習開始", "Start practice"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        practiceStartSpeed = seekValue(start) / 100.0;
                        practiceTargetSpeed = seekValue(target) / 100.0;
                        practiceTotal = seekValue(repeats);
                        practiceRepeat = 0;
                        practiceOn = true;
                        loop = true;
                        updateLoopButton();
                        setPlaySpeed(Beta2.practiceSpeed(
                            practiceStartSpeed, practiceTargetSpeed,
                            0, practiceTotal));
                        setStatus(L("練習モード開始 1/", "Practice 1/")
                            + practiceTotal);
                        if (!playing) startPlay();
                    }
                })
            .setNeutralButton(L("練習を止める", "Stop practice"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        practiceOn = false;
                        setStatus(L("練習モードを止めました",
                            "Practice stopped"));
                    }
                })
            .setNegativeButton(Strings.cancel, null).create();
        showAnimated(d);
    }
    volatile boolean pitchTraining = false;
    void showPitchTrainingDialog() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                android.Manifest.permission.RECORD_AUDIO}, 99);
            setStatus(L("マイクの許可をしてから、もう一度押してください",
                "Allow microphone access, then tap again"));
            return;
        }
        final TextView view = new TextView(this);
        view.setTextSize(20);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(20), dp(20), dp(20), dp(20));
        view.setText(L("歌ってみてください…", "Sing something…"));
        final int targetMidi = selected != null ? selected.midi : -1;
        pitchTraining = true;
        new Thread(new Runnable() { public void run() {
            int sr = FaveEngine.SR;
            int minBuf = AudioRecord.getMinBufferSize(sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord rec = new AudioRecord(
                MediaRecorder.AudioSource.MIC, sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, sr));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                pitchTraining = false;
                runOnUiThread(new Runnable() { public void run() {
                    view.setText(L("マイクを使えませんでした",
                        "Microphone unavailable"));
                } });
                return;
            }
            rec.startRecording();
            short[] buf = new short[4096];
            while (pitchTraining) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double[] samples = new double[n];
                for (int i = 0; i < n; i++)
                    samples[i] = buf[i] / 32768.0;
                final double hz = Beta2.detectPitchHz(samples, sr);
                runOnUiThread(new Runnable() { public void run() {
                    if (hz < 0) {
                        view.setText(L("歌ってみてください…",
                            "Sing something…"));
                        return;
                    }
                    double midi = Beta2.hzToMidi(hz);
                    int nearest = (int) Math.round(midi);
                    int cents = (int) Math.round((midi - nearest) * 100);
                    String text = Voicebank.noteName(nearest)
                        + "  " + String.format(Locale.ROOT, "%.1f", hz)
                        + "Hz  " + (cents >= 0 ? "+" : "") + cents
                        + "cent";
                    if (targetMidi >= 0) {
                        int diff = (int) Math.round(
                            (midi - targetMidi) * 100);
                        text += "\n" + L("目標 ", "Target ")
                            + Voicebank.noteName(targetMidi)
                            + " : " + (diff >= 0 ? "+" : "") + diff
                            + "cent"
                            + (Math.abs(diff) <= 30
                                ? L("  ぴったり！", "  Spot on!") : "");
                    }
                    view.setText(text);
                } });
            }
            try { rec.stop(); } catch (Exception ignored) {}
            rec.release();
        } }).start();
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("音程トレーニング", "Pitch Training"))
            .setView(view)
            .setPositiveButton(L("終わる", "Done"),
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        pitchTraining = false;
                    }
                }).create();
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface dlg) {
                pitchTraining = false;
            }
        });
        showAnimated(d);
    }
    void showDetailedStats() {
        Beta2.Stats2 st = Beta2.stats2(toDataList(notes), beatsPerBar);
        long editMin = getSharedPreferences("syndroid", MODE_PRIVATE)
            .getLong("totalEditMinutes", 0)
            + (System.currentTimeMillis() - editStartMs) / 60000;
        StringBuilder hist = new StringBuilder();
        String[] pcNames = {"C", "C#", "D", "D#", "E", "F",
            "F#", "G", "G#", "A", "A#", "B"};
        int maxHist = 1;
        for (int v : st.pitchClassHist) maxHist = Math.max(maxHist, v);
        for (int i = 0; i < 12; i++) {
            if (st.pitchClassHist[i] == 0) continue;
            hist.append(pcNames[i]).append(": ");
            int bars = (int) Math.round(
                st.pitchClassHist[i] * 10.0 / maxHist);
            for (int b = 0; b < bars; b++) hist.append("■");
            hist.append(" ").append(st.pitchClassHist[i]).append("\n");
        }
        String body = L("ノート数: ", "Notes: ") + st.noteCount + "\n"
            + L("フレーズ数: ", "Phrases: ") + st.phraseCount + "\n"
            + L("音域: ", "Range: ")
            + (st.noteCount > 0
                ? Voicebank.noteName(st.minMidi) + " - "
                    + Voicebank.noteName(st.maxMidi) : "-") + "\n"
            + L("よく使う音: ", "Most used pitch: ")
            + (st.noteCount > 0 ? Voicebank.noteName(st.modeMidi) : "-")
            + "\n"
            + L("よく使う歌詞: ", "Most used lyric: ") + st.topLyric + "\n"
            + L("平均ノート長: ", "Avg length: ")
            + String.format(Locale.ROOT, "%.2f", st.avgLen)
            + L("拍", " beats") + "\n"
            + L("小節あたりノート数: ", "Notes per bar: ")
            + String.format(Locale.ROOT, "%.1f", st.densityPerBar) + "\n"
            + L("ブレス数: ", "Breaths: ") + st.breathCount + "\n"
            + L("制作時間（累計）: 約", "Total editing time: ~")
            + editMin + L("分", " min") + "\n\n"
            + L("音階ヒストグラム\n", "Pitch-class histogram\n") + hist;
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(L("統計（詳細）", "Detailed Stats"))
            .setMessage(body)
            .setPositiveButton(Strings.ok, null).create();
        showAnimated(d);
    }

    @Override protected void onDestroy() { stopPlay(); stopPreview(); super.onDestroy(); }
}
