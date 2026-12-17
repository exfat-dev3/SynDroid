package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.List;

/**
 * リリースノート（変更履歴）データ。Android依存なし、テスト対象。
 * 新しいバージョンが先頭。アプリのバージョン定数もここで一元管理する。
 */
public class ReleaseNotes {
    public static final int VERSION_CODE = 17;
    public static final String VERSION_NAME = "1.2.1";

    public static class Entry {
        public final String version;
        public final String ja;
        public final String en;
        Entry(String version, String ja, String en) {
            this.version = version; this.ja = ja; this.en = en;
        }
        public String body(boolean english) { return english ? en : ja; }
    }

    public static List<Entry> all() {
        List<Entry> list = new ArrayList<Entry>();
        list.add(new Entry("1.2.1",
            "・連続音（VCV）で前の母音が二重に聞こえる不具合を修正: クロスフェードをUTAU標準のオーバーラップ点〜先行発声点にし、それより前の前母音部は鳴らさないようにした（単独音の接続も同様に自然化）",
            "• Fixed doubled previous vowel with VCV voicebanks: the crossfade now runs from the overlap point to the preutterance point (UTAU standard) and the previous-vowel head before it is silent"));
        list.add(new Entry("1.2",
            "・ピアノロールのピンチズーム対応: 2本指で横に広げると時間軸、縦に広げると音程軸を拡大縮小（ピンチ中心は固定）。ベンドレーン上でも横ズーム可能\n"
            + "・アプリアイコンをスタート画面のロゴ（白い音符＋ピンクの波形）に変更\n"
            + "・自動保存と復元: 編集中に自動保存し、スタート画面から「前回の編集を復元」できる\n"
            + "・移調: 編集メニューから±半音で全ノート／選択範囲を移調（音域外は中止）\n"
            + "・スナップ設定: 配置／移動／リサイズのグリッドを 1/4・1/8・1/16・なし から選択\n"
            + "・曲情報表示: ノート数・小節数・秒数をエディター下部に表示",
            "• Pinch zoom in the piano roll: spread two fingers horizontally "
            + "for time, vertically for pitch (focus stays fixed). "
            + "Horizontal zoom also works on the bend lane\n"
            + "• New app icon matching the start-screen logo (white note + pink wave)\n"
            + "• Autosave & restore: edits are saved automatically and can be "
            + "restored from the start screen\n"
            + "• Transpose all notes or the selection by semitones (Edit menu)\n"
            + "• Snap setting: 1/4, 1/8, 1/16 or off for placing/moving/resizing\n"
            + "• Song info: note count, bars and seconds shown in the editor"));
        list.add(new Entry("1.1-pre",
            "・アプリアイコンをスタート画面のロゴ（白い音符＋ピンクの波形）に変更\n"
            + "・自動保存と復元: 編集中に自動保存し、スタート画面から「前回の編集を復元」できる\n"
            + "・移調: 編集メニューから±半音で全ノート／選択範囲を移調（音域外は中止）\n"
            + "・スナップ設定: 配置／移動／リサイズのグリッドを 1/4・1/8・1/16・なし から選択\n"
            + "・曲情報表示: ノート数・小節数・秒数をエディター下部に表示",
            "• New app icon matching the start-screen logo (white note + pink wave)\n"
            + "• Autosave & restore: edits are saved automatically and can be "
            + "restored from the start screen\n"
            + "• Transpose all notes or the selection by semitones (Edit menu)\n"
            + "• Snap setting: 1/4, 1/8, 1/16 or off for placing/moving/resizing\n"
            + "• Song info: note count, bars and seconds shown in the editor"));
        list.add(new Entry("1.0",
            "・初版リリース\n"
            + "・UTAU音源ZIP（単独音／連続音、Shift_JISファイル名・大容量音源対応）で歌うピアノロール\n"
            + "・内蔵エンジン LiSyn (Fave) と TSURU (WORLD)、.sdeエンジンファイル対応（デフォルトはFave）\n"
            + "・音源なしでも鳴る内蔵フォルマントボイス\n"
            + "・ピッチベンド／ビブラート／ポルタメントと、ノート上の実効ピッチカーブ表示\n"
            + "・選択／ピッチペン／消しゴムツール、再生ヘッド、Undo/Redo\n"
            + "・歌詞一括変更、歌詞変換モード「Normal / a→あ」、ダブルタップで歌詞選択\n"
            + "・連続音／単独音の優先モード切替、ノートのエンベロープ調整\n"
            + "・プロジェクト保存形式 .sdp、UST読み込み・書き出し、最近使ったプロジェクト\n"
            + "・シンガーライブラリとシンガーメーカーβ（マイク録音で音源作成、oto.ini自動生成）\n"
            + "・日本語／English切替、レンダリング中の進捗ダイアログ",
            "• First release\n"
            + "• Piano roll singing with UTAU voicebanks (CV/VCV, Shift_JIS file names, large banks)\n"
            + "• Built-in LiSyn (Fave) and TSURU (WORLD) engines, .sde engine files (Fave is the default)\n"
            + "• Built-in formant voice when no voicebank is loaded\n"
            + "• Pitch bend / vibrato / portamento with the effective pitch curve drawn on notes\n"
            + "• Select / Pitch Pen / Eraser tools, playhead, Undo/Redo\n"
            + "• Bulk lyrics, lyric conversion modes (Normal / romaji to hiragana), double-tap lyric picker\n"
            + "• VCV/CV alias priority modes and note envelope editing\n"
            + "• .sdp project format, UST import/export, recent projects\n"
            + "• Singer library and Singer Maker β (record a voicebank, auto oto.ini)\n"
            + "• Japanese / English switching and a rendering progress dialog"));
        return list;
    }

    /** ダイアログ表示用テキスト（全バージョン分） */
    public static String text(boolean english) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : all()) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("v").append(e.version).append("\n").append(e.body(english));
        }
        return sb.toString();
    }
}
