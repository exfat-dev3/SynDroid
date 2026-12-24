package jp.kurowa.syndroid;

import android.content.Context;
import android.content.SharedPreferences;

/** UI文字列（日本語 / English）。setLang() で全フィールドが切り替わる。 */
public class Strings {
    public static boolean en = false;

    public static void load(Context c) {
        SharedPreferences p = c.getSharedPreferences("syndroid", Context.MODE_PRIVATE);
        setLang("en".equals(p.getString("lang", "ja")));
    }
    public static void save(Context c, boolean english) {
        c.getSharedPreferences("syndroid", Context.MODE_PRIVATE).edit()
            .putString("lang", english ? "en" : "ja").apply();
        setLang(english);
    }

    // メニュー
    public static String file, edit, project, tools, help, settings;
    // トランスポート
    public static String play, stop, loop;
    // ベンド / 編集行
    public static String pitchBend, bendReset, properties, lyricHint, flagsHint,
        lyric, flags, apply, lenMinus, lenPlus, deleteNote, rangeUp, rangeDown;
    // 情報行・ステータス
    public static String bankBuiltin, statusEmpty, statusEmptyShort, noNotes,
        selectNote, bendResetDone, bendLaneHint, placeFirst, rendering,
        builtinCantDelete, engineDeleted, propsApplied,
        overlapBlocked, overlapReverted, lenClamped;
    // メニュー項目
    public static String loadBank, loadSde, exportWav, exportSde, noteProps,
        applyLyricFlags, resetBendSel, deleteSel, deleteAll, newProject,
        bpmSetting, engineSelect, deleteEngine, usage, info, loopPlay,
        resetRange, language;
    // ダイアログ
    public static String clearMessage, delete, cancel, ok, usageBody, infoBody;
    // プロパティ
    public static String propsTitle, pitch, lengthBeats, flagsHint2, intensity,
        modulation, velocity, vibrato, depth, period, startPos, fadeIn, fadeOut,
        vibPreset;
    // ファイル処理ステータス
    public static String loadingBank, exportingWav, wavExported, sdeExported;
    // スタートページ
    public static String subtitle, currentEngine, undo, redo, newProjectTitle;
    // 開発者モード（隠し機能）
    public static String dev, devInfo, devEngineTest, devSineTest, devClear,
        devModeOn, devModeOff, devCleared, devTesting, devTestGui;
    // プロジェクト/シンガー/保存
    public static String saveProject, openProject, projectSettings, backToStart,
        projectName, singer, addSingerZip, deleteSinger, portamento,
        unsavedTitle, unsavedMessage, discardAndBack, showPitchCurve,
        newProjectBtn, openProjectBtn, create, singerDeleted,
        builtinSinger, lyricSelect, lyricSearchHint, lyricInputHint,
        portamentoNoteHint, settingsBtn, defaultEngine, singerLibrary,
        credits, devModeStatus;
    // 連続音/単独音・歌詞一括・歌詞変換・エンベロープ
    public static String aliasMode, aliasVcvFirst, aliasCvFirst,
        aliasVcvOnly, aliasCvOnly, bulkLyrics, bulkLyricsHint,
        bulkFromSelected, lyricConvert, envelope, attack, decay,
        sustain, release, envApplyAll;
    // ツール/UST/シンガーメーカーβ
    public static String toolNote, toolSelect, toolPitchPen, toolEraser,
        copySel, pasteSel, deleteSelNotes, singerMaker, exportUst,
        importUst, record, stopRec, playRec, rerecord, finishSinger,
        exportSingerZip, singerNameHint, recList, micDenied, micUnavailable,
        recordingNow, notRecorded, recordedMark;
    // レンダリングダイアログ/TSURU
    public static String renderingTitle, renderCancelled, defaultMark,
        sdeParamsApplied, engineCore;
    // 最近使ったプロジェクト/リリースノート/試験運用機能
    public static String recentProjects, recentEmpty, releaseNotes,
        whatsNew, experimental, expRandomNotes, expRandomNotesDesc,
        randomNoteCount, randomRangeLow, randomRangeHigh,
        randomReplace, randomAppend, generate, recentRemoved,
        recentOpenFail, deleteFromHistory;
    // 自動保存/移調/スナップ/曲情報 (v1.1-pre)
    public static String restoreAutosave, discardAutosave, autosaveRestored,
        transpose, transposeSemis, transposeOutOfRange, transposeNoNotes,
        snapSetting, snapNone;
    // MIDI/メトロノーム/再生速度/複製 (v1.3)
    public static String exportMidi, importMidi, metronome, playSpeed,
        duplicateSave, projectDuplicated;
    public static String randomGenerated(int n) {
        return en ? "Generated " + n + " random note(s)"
                  : "ランダムノートを" + n + "個生成しました";
    }
    public static String transposed(int semis, int n) {
        String sign = semis > 0 ? "+" : "";
        return en ? "Transposed " + n + " note(s) by " + sign + semis + " semitone(s)"
                  : n + "個のノートを" + sign + semis + "半音移調しました";
    }
    /** 曲情報: ノート数・小節数・秒数 */
    public static String songInfo(int noteCount, double bars, double seconds) {
        String barText = bars == Math.floor(bars)
            ? String.valueOf((long) bars)
            : String.format(java.util.Locale.ROOT, "%.1f", bars);
        String secText = String.format(java.util.Locale.ROOT, "%.1f", seconds);
        return en ? noteCount + " note(s) · " + barText + " bar(s) · " + secText + "s"
                  : "ノート" + noteCount + "個 · " + barText + "小節 · " + secText + "秒";
    }
    public static String renderingProgress(int done, int total) {
        return en ? "Rendering… " + done + "/" + total + " notes"
                  : "レンダリング中… " + done + "/" + total + "ノート";
    }
    public static String selectedCount(int n) {
        return en ? n + " note(s) selected" : n + "ノート選択中";
    }
    public static String copiedCount(int n) {
        return en ? "Copied " + n + " note(s)" : n + "ノートをコピーしました";
    }
    public static String pastedCount(int n) {
        return en ? "Pasted " + n + " note(s)" : n + "ノートを貼り付けました";
    }
    public static String pasteOverlap() {
        return en ? "Cannot paste: overlaps existing notes"
                  : "貼り付けできません（既存ノートと重なります）";
    }
    public static String ustImported(int n) {
        return en ? "UST imported (" + n + " notes)" : "USTを読み込みました（" + n + "ノート）";
    }
    public static String ustExported() {
        return en ? "UST exported" : "USTを書き出しました";
    }
    public static String midiImported(int n) {
        return en ? "MIDI imported (" + n + " notes)"
                  : "MIDIを読み込みました（" + n + "ノート）";
    }
    public static String midiExported() {
        return en ? "MIDI exported" : "MIDIを書き出しました";
    }
    public static String midiImportFail(String msg) {
        return en ? "Failed to import MIDI: " + msg
                  : "MIDIを読み込めません: " + msg;
    }
    public static String recProgress(int done, int total) {
        return en ? "Recorded " + done + " / " + total
                  : "録音済み " + done + " / " + total + "音";
    }
    public static String singerFinished(String name, int n) {
        return en ? "Singer finished: " + name + " (" + n + " samples)"
                  : "シンガーを完成しました: " + name + "（" + n + "音）";
    }
    public static String aliasModeStatus(String modeLabel) {
        return en ? "Alias mode: " + modeLabel : "エイリアス: " + modeLabel;
    }
    public static String bulkApplied(int applied, int excess) {
        if (en) return "Lyrics applied to " + applied + " note(s)"
            + (excess > 0 ? " (" + excess + " extra ignored)" : "");
        return applied + "ノートに歌詞を流し込みました"
            + (excess > 0 ? "（余り" + excess + "モーラは無視）" : "");
    }
    public static String aliasMissing(int count) {
        return en ? count + " note(s) had no matching sample (silent)"
                  : count + "ノートは該当エイリアスが無く無音です";
    }
    public static String projectSaved(String name) {
        return en ? "Project saved: " + name : "プロジェクトを保存しました: " + name;
    }
    public static String projectOpened(String name) {
        return en ? "Project opened: " + name : "プロジェクトを開きました: " + name;
    }
    public static String projectSaveFail(String msg) {
        return en ? "Failed to save project: " + msg : "プロジェクト保存失敗: " + msg;
    }
    public static String projectOpenFail(String msg) {
        return en ? "Failed to open project: " + msg : "プロジェクトを開けません: " + msg;
    }
    public static String singerNotFound(String name) {
        return en ? "Singer not found (" + name + "); opened with built-in voice"
                  : "シンガーが見つかりません（" + name + "）。内蔵ボイスで開きました";
    }
    public static String singerSelected(String name) {
        return en ? "Singer: " + name : "シンガー: " + name;
    }
    public static String singerAdded(String name) {
        return en ? "Singer added: " + name : "シンガーを追加しました: " + name;
    }

    public static String bankLoaded(String name, int count) {
        return en ? "Voicebank: " + name + " (" + count + " samples)"
                  : "音源: " + name + "（" + count + "音）";
    }
    public static String timeSig(int n) {
        return en ? "Time signature: " + n + "/4" : "拍子: " + n + "/4";
    }
    public static String timeSigToggle(int n) {
        return en ? "Toggle time signature (now " + n + "/4)"
                  : "拍子切替（現在 " + n + "/4）";
    }
    public static String engineStatus(String name, String version) {
        return en ? "Engine: " + name + " " + version
                  : "エンジン: " + name + " " + version;
    }
    public static String engineAdded(String name, String version) {
        return en ? "Engine added: " + name + " " + version
                  : "エンジンを追加: " + name + " " + version;
    }
    public static String bankLoadedStatus(String name) {
        return en ? "Voicebank loaded: " + name : "音源を読み込みました: " + name;
    }
    public static String bankLoadFail(String msg) {
        if (msg == null || msg.isEmpty())
            msg = en ? "unsupported or corrupted file" : "対応していないか壊れたファイルです";
        // MALFORMED[1] のような生例外メッセージは原因の分かる文言に置き換える
        String up = msg.toUpperCase(java.util.Locale.ROOT);
        if (up.startsWith("MALFORMED") || up.contains("INVALID CEN")
                || up.contains("BAD ZIP") || up.contains("ZIP END HEADER")
                || up.contains("ONLY DEFLATED"))
            msg = en ? "unsupported ZIP encoding or corrupted file"
                     : "ZIPの文字コード等に対応できないか、壊れたファイルです";
        return en ? "Failed to load voicebank: " + msg : "音源の読み込み失敗: " + msg;
    }
    public static String sdeLoadFail(String msg) {
        return en ? "Failed to load .sde: " + msg : ".sde の読み込み失敗: " + msg;
    }
    public static String wavExportFail(String msg) {
        return en ? "Failed to export WAV: " + msg : "WAV書き出し失敗: " + msg;
    }
    public static String sdeExportFail(String msg) {
        return en ? "Failed to export .sde: " + msg : ".sde 書き出し失敗: " + msg;
    }
    public static String playingStatus(String engine) {
        return en ? "Playing (" + engine + ")" : "再生中（" + engine + "）";
    }
    public static String playFail(String msg) {
        return en ? "Playback failed: " + msg : "再生失敗: " + msg;
    }
    public static String devCountdown(int remain) {
        return en ? remain + " more tap(s) to toggle developer mode"
                  : "あと" + remain + "回で開発者モード切替";
    }
    public static String pitchLabel(String name, int midi) {
        return (en ? "Pitch: " : "音程: ") + name + " (" + midi + ")";
    }

    public static void setLang(boolean english) {
        en = english;
        if (!en) {
            file = "ファイル"; edit = "編集"; project = "プロジェクト";
            tools = "ツール"; help = "ヘルプ"; settings = "設定";
            play = "▶ 再生"; stop = "■ 停止"; loop = "↻ ループ";
            pitchBend = "ピッチベンド"; bendReset = "ベンドリセット";
            properties = "プロパティ"; lyricHint = "歌詞（ひらがな）";
            flagsHint = "フラグ例 g-20"; lyric = "歌詞"; flags = " フラグ";
            apply = "反映"; lenMinus = "長さ-"; lenPlus = "長さ+";
            deleteNote = "ノート削除"; rangeUp = "▲音域"; rangeDown = "▼音域";
            bankBuiltin = "音源: 内蔵ボイス";
            statusEmpty = "空のプロジェクトです。ピアノロールをタップしてノートを置いてください。";
            statusEmptyShort = "空のプロジェクトです";
            noNotes = "ノートがありません。ピアノロールをタップして置いてください。";
            selectNote = "ノートを選択してください";
            bendResetDone = "ベンドをリセットしました";
            bendLaneHint = "ノートを選択してここをなぞるとベンドを描けます";
            placeFirst = "先にノートを置いて選択してください";
            rendering = "合成中…";
            builtinCantDelete = "内蔵エンジンは削除できません";
            engineDeleted = "エンジンを削除しました";
            propsApplied = "プロパティを反映しました";
            overlapBlocked = "その位置は他のノートと重なるため置けません";
            overlapReverted = "他のノートと重なるため元の位置に戻しました";
            lenClamped = "次のノートと重なるため長さを制限しました";
            loadBank = "音源ZIP読み込み"; loadSde = ".sde読み込み";
            exportWav = "WAV書き出し"; exportSde = ".sde書き出し";
            noteProps = "選択ノートのプロパティ…";
            applyLyricFlags = "歌詞・フラグを反映";
            resetBendSel = "選択ノートのベンドをリセット";
            deleteSel = "選択ノート削除"; deleteAll = "全ノート削除";
            newProject = "新規プロジェクト（空にする）";
            bpmSetting = "BPM設定…"; engineSelect = "エンジン選択";
            deleteEngine = "現在のエンジンを削除";
            usage = "使い方"; info = "情報・クレジット";
            loopPlay = "ループ再生"; resetRange = "音域を初期位置に戻す";
            language = "言語 / Language";
            clearMessage = "ノートをすべて消します。よろしいですか？";
            delete = "消す"; cancel = "やめる"; ok = "OK";
            usageBody = "ピアノロールをタップしてノート追加（サイン波プレビュー付き）、"
                + "ノートタップで選択、ノートをドラッグで移動、右端ハンドルのドラッグで長さ変更、長押しでプロパティ。"
                + "ノート同士は時間的に重ねられません（単旋律）。\n"
                + "歌詞欄にひらがな、必要ならフラグを入れて「反映」。\n"
                + "ルーラーのタップでシーク、左右ドラッグでスクロール。\n"
                + "左のピアノ鍵盤を上下にスライドすると音域が動き、タップでプレビューが鳴ります。\n"
                + "下のピッチベンドレーンをなぞると選択ノートのベンドを描けます。\n"
                + "ファイルメニューから音源ZIPや .sde エンジンを読み込めます。\n"
                + "設定メニューで日本語 / English を切り替えられます。\n"
                + "ノートをダブルタップすると歌詞候補から選べます。" + "\n"
                + "プロジェクトはファイルメニューから .sdpj 形式で保存・読込できます。" + "\n"
                + "隣り合うノート間はポルタメントで滑らかにつながり、実効ピッチカーブがロール上に線で表示されます。\n"
                + "連続音/単独音の優先はツールメニューやプロジェクト設定で切り替えられます。"
                + "編集メニューの「歌詞一括変更」で歌詞をまとめて流し込めます。"
                + "設定の歌詞変換を「a→あ」にするとローマ字入力がひらがなになります。"
                + "ノートプロパティでエンベロープ（アタック/ディケイ/サステイン/リリース）も調整できます。" + "\n"
                + "ツールバーでノート/選択（矩形選択・コピペ）/ピッチペン（ロール上をなぞってベンド描画）/消しゴムを切り替えられます。" + "\n"
                + "USTファイルの読み込み・書き出しに対応しています。" + "\n"
                + "シンガーメーカーβではマイク録音から音源（oto.ini自動生成）を作れます。" + "\n"
                + "保存／読み込みした .sdpj はスタート画面の「最近使ったプロジェクト」から開けます。"
                + "変更履歴はヘルプの「リリースノート」で見られます。";
            infoBody = "UTAU音源で歌うAndroidアプリ。\n"
                + "内蔵エンジン LiSyn は tsuru の Fave (MIT License, delta-kimigatame) の移植です（デフォルト）。\n"
                + "第二の内蔵エンジン TSURU は、tsuru の標準エンジン構成に基づくWORLD方式"
                + "（F0・スペクトル包絡・非周期性指標によるボコーダ合成、WORLD: Masanori Morise）の純Java実装です。\n"
                + "第三の内蔵エンジン FSynEngine は速さ優先（解析キャッシュ＋軽量合成、フォルマント保持）です。\n"
                + "エンジンは .sde ファイルで追加できます（type: lisyn、パラメータはTSURU/FSynEngineにも適用可）。\n"
                + "AI Pitchのモデルは VOICEVOX:波音リツ の歌唱教師ピッチカーブを教師データとして学習しました。";
            propsTitle = "ノートプロパティ"; pitch = "音程";
            lengthBeats = "長さ（拍）"; flagsHint2 = "例 g-20B70";
            intensity = "音量/強さ"; modulation = "モジュレーション";
            velocity = "子音速度"; vibrato = "ビブラート";
            depth = "深さ"; period = "周期"; startPos = "開始位置";
            fadeIn = "フェードイン"; fadeOut = "フェードアウト";
            vibPreset = "ビブラートを付ける（プリセット）";
            loadingBank = "音源を読み込み中…"; exportingWav = "WAVを書き出し中…";
            wavExported = "WAVを書き出しました"; sdeExported = ".sde を書き出しました";
            subtitle = "UTAU音源で歌うアプリ"; currentEngine = "現在のエンジン: ";
            undo = "元に戻す"; redo = "やり直し"; newProjectTitle = "新規プロジェクト";
            dev = "開発者"; devInfo = "デバッグ情報";
            devEngineTest = "エンジンテスト実行"; devSineTest = "サイン波テスト（C4→C5）";
            devClear = "履歴/キャッシュをクリア";
            devModeOn = "開発者モードON"; devModeOff = "開発者モードOFF";
            devCleared = "Undo履歴とキャッシュをクリアしました";
            devTesting = "エンジンテスト中…";
            devTestGui = "エンジンテストGUI";
            saveProject = "プロジェクトを保存（.sdpj）";
            openProject = "プロジェクトを開く（.sdpj）";
            projectSettings = "プロジェクト設定…";
            backToStart = "スタート画面へ戻る";
            projectName = "プロジェクト名"; singer = "シンガー";
            addSingerZip = "音源ZIPを追加"; deleteSinger = "選択中シンガーを削除";
            portamento = "ポルタメント遷移";
            unsavedTitle = "未保存の変更";
            unsavedMessage = "保存されていない変更があります。戻りますか？";
            discardAndBack = "戻る";
            showPitchCurve = "ピッチカーブ表示（ロール上）";
            newProjectBtn = "新規プロジェクト"; openProjectBtn = "プロジェクトを開く";
            create = "作成"; singerDeleted = "シンガーを削除しました";
            builtinSinger = "内蔵ボイス";
            lyricSelect = "歌詞を選択"; lyricSearchHint = "候補を検索";
            lyricInputHint = "歌詞を直接入力";
            portamentoNoteHint = "空欄=プロジェクト設定、0=OFF";
            settingsBtn = "設定"; defaultEngine = "デフォルトエンジン";
            singerLibrary = "シンガーライブラリ"; credits = "クレジット";
            devModeStatus = "開発者モード: ON";
            aliasMode = "連続音/単独音";
            aliasVcvFirst = "連続音優先"; aliasCvFirst = "単独音優先";
            aliasVcvOnly = "連続音のみ"; aliasCvOnly = "単独音のみ";
            bulkLyrics = "歌詞一括変更…";
            bulkLyricsHint = "歌詞を入力（空白・読点・改行で区切り可。拗音は1モーラ）";
            bulkFromSelected = "選択ノート以降に流し込む";
            lyricConvert = "歌詞変換";
            envelope = "エンベロープ"; attack = "アタック"; decay = "ディケイ";
            sustain = "サステイン"; release = "リリース";
            envApplyAll = "エンベロープを全ノートに適用";
            toolNote = "ノート"; toolSelect = "選択";
            toolPitchPen = "ピッチペン"; toolEraser = "消しゴム";
            copySel = "選択ノートをコピー"; pasteSel = "貼り付け";
            deleteSelNotes = "選択ノートを削除";
            singerMaker = "シンガーメーカーβ";
            exportUst = "UST書き出し"; importUst = "UST読み込み";
            exportMidi = "MIDI書き出し"; importMidi = "MIDI読み込み";
            metronome = "メトロノーム"; playSpeed = "再生速度";
            duplicateSave = "複製して保存…";
            projectDuplicated = "複製を保存しました";
            record = "録音"; stopRec = "停止"; playRec = "試聴";
            rerecord = "録り直し"; finishSinger = "このまま完成";
            exportSingerZip = "ZIP書き出し";
            singerNameHint = "シンガー名";
            recList = "録音リスト";
            micDenied = "マイク権限が許可されていないため録音できません";
            micUnavailable = "マイクが使えない環境のため録音できません";
            recordingNow = "録音中…";
            notRecorded = "未録音"; recordedMark = "録音済み";
            renderingTitle = "レンダリング中";
            renderCancelled = "レンダリングをキャンセルしました";
            defaultMark = "（デフォルト）";
            sdeParamsApplied = ".sdeのパラメータをTSURUに適用しました";
            engineCore = "エンジン";
            recentProjects = "最近使ったプロジェクト";
            recentEmpty = "まだありません。.sdpj を保存／読み込みするとここに出ます。";
            releaseNotes = "リリースノート";
            whatsNew = "新機能";
            experimental = "試験運用機能";
            expRandomNotes = "ランダム歌詞＆ノート";
            expRandomNotesDesc = "ONにするとツールメニューに項目が出ます";
            randomNoteCount = "ノート数";
            randomRangeLow = "音域（低）";
            randomRangeHigh = "音域（高）";
            randomReplace = "置き換え（今のノートを消す）";
            randomAppend = "追加（曲の末尾に足す）";
            generate = "生成";
            recentRemoved = "履歴から削除しました";
            recentOpenFail = "このプロジェクトを開けませんでした。履歴から削除しますか？";
            deleteFromHistory = "履歴から削除";
            restoreAutosave = "前回の編集を復元";
            discardAutosave = "自動保存を破棄";
            autosaveRestored = "前回の編集を復元しました（未保存）";
            transpose = "移調…";
            transposeSemis = "半音数（-24〜+24、選択中があれば選択範囲のみ）";
            transposeOutOfRange = "音域外になるため移調を中止しました";
            transposeNoNotes = "移調するノートがありません";
            snapSetting = "スナップ（グリッド）";
            snapNone = "なし";
        } else {
            file = "File"; edit = "Edit"; project = "Project";
            tools = "Tools"; help = "Help"; settings = "Settings";
            play = "▶ Play"; stop = "■ Stop"; loop = "↻ Loop";
            pitchBend = "Pitch Bend"; bendReset = "Reset Bend";
            properties = "Properties"; lyricHint = "Lyric (hiragana)";
            flagsHint = "Flags e.g. g-20"; lyric = "Lyric"; flags = " Flags";
            apply = "Apply"; lenMinus = "Len-"; lenPlus = "Len+";
            deleteNote = "Delete Note"; rangeUp = "▲Range"; rangeDown = "▼Range";
            bankBuiltin = "Voicebank: Built-in";
            statusEmpty = "Empty project. Tap the piano roll to place notes.";
            statusEmptyShort = "Empty project";
            noNotes = "No notes. Tap the piano roll to place one.";
            selectNote = "Select a note first";
            bendResetDone = "Bend reset";
            bendLaneHint = "Select a note and drag here to draw pitch bend";
            placeFirst = "Place and select a note first";
            rendering = "Rendering…";
            builtinCantDelete = "The built-in engine cannot be deleted";
            engineDeleted = "Engine deleted";
            propsApplied = "Properties applied";
            overlapBlocked = "Cannot place there: it overlaps another note";
            overlapReverted = "Moved back: it would overlap another note";
            lenClamped = "Length limited to avoid overlapping the next note";
            loadBank = "Load Voicebank ZIP"; loadSde = "Load .sde";
            exportWav = "Export WAV"; exportSde = "Export .sde";
            noteProps = "Selected Note Properties…";
            applyLyricFlags = "Apply Lyric/Flags";
            resetBendSel = "Reset Selected Note Bend";
            deleteSel = "Delete Selected Note"; deleteAll = "Delete All Notes";
            newProject = "New Project (clear)";
            bpmSetting = "BPM…"; engineSelect = "Select Engine";
            deleteEngine = "Delete Current Engine";
            usage = "How to Use"; info = "About / Credits";
            loopPlay = "Loop Playback"; resetRange = "Reset View Range";
            language = "言語 / Language";
            clearMessage = "Delete all notes. Are you sure?";
            delete = "Delete"; cancel = "Cancel"; ok = "OK";
            usageBody = "Tap the piano roll to add a note (with a sine preview), "
                + "tap a note to select it, drag a note to move it, drag its right-edge handle to resize, "
                + "long-press for properties. Notes cannot overlap in time (monophonic).\n"
                + "Enter hiragana lyrics (and flags if needed), then tap Apply.\n"
                + "Tap the ruler to seek, drag it sideways to scroll.\n"
                + "Slide the piano keyboard on the left to move the pitch range; "
                + "tap a key to hear a preview.\n"
                + "Drag in the pitch bend lane below to draw bend for the selected note.\n"
                + "Load a voicebank ZIP or .sde engine from the File menu.\n"
                + "Switch 日本語 / English from the Settings menu.\n"
                + "Double-tap a note to pick its lyric from candidates.\n"
                + "Save/load projects as .sdpj from the File menu.\n"
                + "Adjacent notes connect with portamento; the effective pitch curve is drawn on the roll.\n"
                + "Switch VCV/CV alias priority from the Tools menu or Project Settings. "
                + "Use Edit > Bulk Lyrics to pour lyrics into notes. "
                + "Set lyric conversion to a→あ to type lyrics in romaji. "
                + "Note properties also include an envelope (attack/decay/sustain/release).\n"
                + "Switch tools (Note / Select with copy-paste / Pitch Pen / Eraser) in the toolbar.\n"
                + "UST import/export is supported.\n"
                + "Singer Maker β records a voicebank with the microphone (auto oto.ini).\n"
                + "Saved/opened .sdpj files appear under Recent Projects on the start page. "
                + "See Help > Release Notes for the changelog.";
            infoBody = "An Android app that sings with UTAU voicebanks.\n"
                + "The built-in LiSyn engine is a port of tsuru's Fave "
                + "(MIT License, delta-kimigatame) and is the default.\n"
                + "The second built-in engine, TSURU, is a pure-Java WORLD-style "
                + "vocoder (F0 / spectral envelope / aperiodicity; WORLD by "
                + "Masanori Morise) based on tsuru's standard engine.\n"
                + "The third built-in engine, FSynEngine, is speed-first "
                + "(analysis cache + lightweight synthesis, formant-preserving).\n"
                + "Engines can be added as .sde files (type: lisyn; "
                + "their parameters can also be applied to TSURU/FSynEngine).\n"
                + "The AI Pitch model was trained on VOICEVOX:Namine Ritsu singing-teacher pitch curves.";
            propsTitle = "Note Properties"; pitch = "Pitch";
            lengthBeats = "Length (beats)"; flagsHint2 = "e.g. g-20B70";
            intensity = "Intensity"; modulation = "Modulation";
            velocity = "Consonant Velocity"; vibrato = "Vibrato";
            depth = "Depth"; period = "Period"; startPos = "Start Position";
            fadeIn = "Fade In"; fadeOut = "Fade Out";
            vibPreset = "Add Vibrato (preset)";
            loadingBank = "Loading voicebank…"; exportingWav = "Exporting WAV…";
            wavExported = "WAV exported"; sdeExported = ".sde exported";
            subtitle = "Sing with UTAU voicebanks"; currentEngine = "Current engine: ";
            undo = "Undo"; redo = "Redo"; newProjectTitle = "New Project";
            dev = "Developer"; devInfo = "Debug Info";
            devEngineTest = "Run Engine Test"; devSineTest = "Sine Test (C4-C5)";
            devClear = "Clear History/Cache";
            devModeOn = "Developer mode ON"; devModeOff = "Developer mode OFF";
            devCleared = "Undo history and cache cleared";
            devTesting = "Running engine test…";
            devTestGui = "Engine Test GUI";
            saveProject = "Save Project (.sdpj)";
            openProject = "Open Project (.sdpj)";
            projectSettings = "Project Settings…";
            backToStart = "Back to Start Page";
            projectName = "Project Name"; singer = "Singer";
            addSingerZip = "Add Voicebank ZIP"; deleteSinger = "Delete Selected Singer";
            portamento = "Portamento Time";
            unsavedTitle = "Unsaved Changes";
            unsavedMessage = "You have unsaved changes. Go back anyway?";
            discardAndBack = "Go Back";
            showPitchCurve = "Show Pitch Curve (on roll)";
            newProjectBtn = "New Project"; openProjectBtn = "Open Project";
            create = "Create"; singerDeleted = "Singer deleted";
            builtinSinger = "Built-in Voice";
            lyricSelect = "Select Lyric"; lyricSearchHint = "Search candidates";
            lyricInputHint = "Type lyric directly";
            portamentoNoteHint = "Blank = project setting, 0 = OFF";
            settingsBtn = "Settings"; defaultEngine = "Default Engine";
            singerLibrary = "Singer Library"; credits = "Credits";
            devModeStatus = "Developer mode: ON";
            aliasMode = "VCV/CV Aliases";
            aliasVcvFirst = "VCV First"; aliasCvFirst = "CV First";
            aliasVcvOnly = "VCV Only"; aliasCvOnly = "CV Only";
            bulkLyrics = "Bulk Lyrics…";
            bulkLyricsHint = "Enter lyrics (separate with spaces/commas/newlines)";
            bulkFromSelected = "Apply from selected note";
            lyricConvert = "Lyric Conversion";
            envelope = "Envelope"; attack = "Attack"; decay = "Decay";
            sustain = "Sustain"; release = "Release";
            envApplyAll = "Apply envelope to all notes";
            toolNote = "Note"; toolSelect = "Select";
            toolPitchPen = "Pitch Pen"; toolEraser = "Eraser";
            copySel = "Copy Selected Notes"; pasteSel = "Paste";
            deleteSelNotes = "Delete Selected Notes";
            singerMaker = "Singer Maker β";
            exportUst = "Export UST"; importUst = "Import UST";
            exportMidi = "Export MIDI"; importMidi = "Import MIDI";
            metronome = "Metronome"; playSpeed = "Playback Speed";
            duplicateSave = "Save a Copy…";
            projectDuplicated = "Copy saved";
            record = "Record"; stopRec = "Stop"; playRec = "Play";
            rerecord = "Re-record"; finishSinger = "Finish as-is";
            exportSingerZip = "Export ZIP";
            singerNameHint = "Singer name";
            recList = "Recording list";
            micDenied = "Microphone permission denied; cannot record";
            micUnavailable = "No microphone available in this environment";
            recordingNow = "Recording…";
            notRecorded = "Not recorded"; recordedMark = "Recorded";
            renderingTitle = "Rendering";
            renderCancelled = "Rendering cancelled";
            defaultMark = " (default)";
            sdeParamsApplied = "Applied .sde parameters to TSURU";
            engineCore = "Engine";
            recentProjects = "Recent Projects";
            recentEmpty = "Nothing here yet. Save or open a .sdpj and it will show up.";
            releaseNotes = "Release Notes";
            whatsNew = "What's New";
            experimental = "Experimental Features";
            expRandomNotes = "Random Lyrics & Notes";
            expRandomNotesDesc = "Adds an item to the Tools menu when ON";
            randomNoteCount = "Note count";
            randomRangeLow = "Range (low)";
            randomRangeHigh = "Range (high)";
            randomReplace = "Replace (clear current notes)";
            randomAppend = "Append (add at the end)";
            generate = "Generate";
            recentRemoved = "Removed from history";
            recentOpenFail = "Could not open this project. Remove it from history?";
            deleteFromHistory = "Remove from history";
            restoreAutosave = "Restore last session";
            discardAutosave = "Discard autosave";
            autosaveRestored = "Restored last session (unsaved)";
            transpose = "Transpose…";
            transposeSemis = "Semitones (-24 to +24; selection only if selected)";
            transposeOutOfRange = "Transpose cancelled: notes would leave the pitch range";
            transposeNoNotes = "No notes to transpose";
            snapSetting = "Snap (grid)";
            snapNone = "Off";
        }
    }
}
