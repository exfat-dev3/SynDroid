package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * ベータ版の補助機能データ・生成ロジック（純Java、Android依存なし）。
 *
 * コード進行／ガイドノート／メロディ生成、サンプル曲、歌詞支援、
 * タップテンポ、拍子、ノート色、設定入出力、チュートリアル／FAQ。
 * 生成ノートはすべて単音で重ならない（SynDroidは単音前提）。
 */
public class Beta {

    // ---- コード進行 ----

    /** コード1つ。root は絶対MIDI音（例: C=60）。 */
    public static class Chord {
        public String name;
        public int root;
        public boolean minor;

        public Chord(String name, int root, boolean minor) {
            this.name = name;
            this.root = root;
            this.minor = minor;
        }

        /** コードトーンの絶対MIDI音（ルート・3度・5度）。 */
        public int[] tones() {
            return new int[] { root, root + (minor ? 3 : 4), root + 7 };
        }
    }

    public static final String[] PROGRESSION_NAMES_JA = {
        "王道進行（C-G-Am-F）",
        "カノン進行（C-G-Am-Em）",
        "切ない進行（Am-F-C-G）",
        "明るい進行（C-Am-F-G）"
    };
    public static final String[] PROGRESSION_NAMES_EN = {
        "Royal progression (C-G-Am-F)",
        "Canon progression (C-G-Am-Em)",
        "Wistful progression (Am-F-C-G)",
        "Bright progression (C-Am-F-G)"
    };

    private static Chord c(String name, int root, boolean minor) {
        return new Chord(name, root, minor);
    }

    /**
     * コード進行（4コード、各1小節想定）。index は範囲外でも
     * 剰余で丸めるので例外にならない。毎回新しいリストを返す。
     */
    public static List<Chord> progression(int index) {
        int i = ((index % 4) + 4) % 4;
        List<Chord> out = new ArrayList<Chord>();
        switch (i) {
            case 0: // 王道進行 C-G-Am-F
                out.add(c("C", 60, false));
                out.add(c("G", 55, false));
                out.add(c("Am", 57, true));
                out.add(c("F", 53, false));
                break;
            case 1: // カノン進行の前半 C-G-Am-Em
                out.add(c("C", 60, false));
                out.add(c("G", 55, false));
                out.add(c("Am", 57, true));
                out.add(c("Em", 52, true));
                break;
            case 2: // 切ない進行 Am-F-C-G
                out.add(c("Am", 57, true));
                out.add(c("F", 53, false));
                out.add(c("C", 60, false));
                out.add(c("G", 55, false));
                break;
            default: // 明るい進行 C-Am-F-G
                out.add(c("C", 60, false));
                out.add(c("Am", 57, true));
                out.add(c("F", 53, false));
                out.add(c("G", 55, false));
                break;
        }
        return out;
    }

    /**
     * コードガイドノート。SynDroidは単音前提で和音を重ねられないため、
     * 各小節に低い音域（ルート-12、48付近）のルート長音を1つ置き、
     * 歌詞にコード名（例「C」）を入れる形にした。単音で重ならない。
     */
    public static List<Sdp.NoteData> chordGuideNotes(int progIndex, int bars,
                                                     int beatsPerBar) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        if (bars <= 0) return out;
        int bpb = beatsPerBar > 0 ? beatsPerBar : 4;
        List<Chord> chords = progression(progIndex);
        for (int bar = 0; bar < bars; bar++) {
            Chord ch = chords.get(bar % chords.size());
            Sdp.NoteData n = new Sdp.NoteData();
            n.beat = bar * (double) bpb;
            n.len = bpb;
            n.midi = ch.root - 12; // 40〜48付近の低いガイド音
            n.lyric = ch.name;
            out.add(n);
        }
        return out;
    }

    // ---- メロディ生成 ----

    private static final int[] C_MAJOR = {0, 2, 4, 5, 7, 9, 11};
    private static final String[] DEFAULT_LYRICS = {
        "あ", "い", "う", "え", "お", "か", "き", "く", "け", "こ",
        "さ", "し", "す", "せ", "そ", "た", "ち", "つ", "て", "と"
    };

    /**
     * コード進行に沿ったメロディ生成。強拍（拍頭）はコードトーン、
     * 弱拍はCメジャースケール音も可。音域60〜79、単音で重ならず、
     * 歌詞は lyricPool から順に割り当てる（null/空なら既定のひらがな）。
     * seed固定で再現可能。
     */
    public static List<Sdp.NoteData> melodyOverChords(int progIndex, int bars,
            int beatsPerBar, long seed, String[] lyricPool) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        if (bars <= 0) return out;
        int bpb = beatsPerBar > 0 ? beatsPerBar : 4;
        String[] pool = (lyricPool == null || lyricPool.length == 0)
            ? DEFAULT_LYRICS : lyricPool;
        List<Chord> chords = progression(progIndex);
        Random rnd = new Random(seed);
        double[] lenChoices = {0.5, 1, 1, 1, 1.5, 2};
        int prevMidi = 67;
        int lyricIdx = 0;

        for (int bar = 0; bar < bars; bar++) {
            Chord ch = chords.get(bar % chords.size());
            double beatInBar = 0;
            while (beatInBar < bpb - 1e-9) {
                double remain = bpb - beatInBar;
                double len = lenChoices[rnd.nextInt(lenChoices.length)];
                if (len > remain) len = remain;
                // 小節末に0.5拍だけ残る形を避ける
                if (remain - len > 1e-9 && remain - len < 0.5) len = remain;

                boolean strong = Math.abs(beatInBar - Math.rint(beatInBar)) < 1e-9;
                boolean lastNote = (bar == bars - 1)
                    && (beatInBar + len >= bpb - 1e-9);
                int midi;
                if (lastNote) {
                    // 締めはその小節のコードのルート（音域内）で終わる
                    midi = nearestInRange(ch.root, prevMidi, 60, 79);
                } else if (strong) {
                    midi = pickChordTone(ch, prevMidi, rnd);
                } else {
                    midi = pickScaleTone(prevMidi, rnd);
                }

                Sdp.NoteData n = new Sdp.NoteData();
                n.beat = bar * (double) bpb + beatInBar;
                n.len = len;
                n.midi = midi;
                String lyric = pool[lyricIdx % pool.length];
                n.lyric = (lyric == null || lyric.isEmpty()) ? "あ" : lyric;
                lyricIdx++;
                out.add(n);

                prevMidi = midi;
                beatInBar += len;
            }
        }
        return out;
    }

    /** コードトーンを音域60〜79へ移調した候補から、前音に近いものを選ぶ。 */
    private static int pickChordTone(Chord ch, int prevMidi, Random rnd) {
        List<Integer> cand = new ArrayList<Integer>();
        for (int t : ch.tones()) {
            for (int m = t - 12; m <= t + 24; m += 12) {
                if (m >= 60 && m <= 79 && !cand.contains(m)) cand.add(m);
            }
        }
        return pickNear(cand, prevMidi, rnd);
    }

    /** Cメジャースケール音を前音の近く（±5半音程度）から選ぶ。 */
    private static int pickScaleTone(int prevMidi, Random rnd) {
        List<Integer> cand = new ArrayList<Integer>();
        for (int m = 60; m <= 79; m++) {
            int pc = ((m % 12) + 12) % 12;
            for (int s : C_MAJOR) {
                if (pc == s && Math.abs(m - prevMidi) <= 5) cand.add(m);
            }
        }
        if (cand.isEmpty()) return Math.max(60, Math.min(79, prevMidi));
        return pickNear(cand, prevMidi, rnd);
    }

    /** 候補のうち前音に近い側を重み付けして選ぶ（跳躍しすぎ防止）。 */
    private static int pickNear(List<Integer> cand, int prevMidi, Random rnd) {
        if (cand.isEmpty()) return Math.max(60, Math.min(79, prevMidi));
        Collections.sort(cand, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) { return a - b; }
        });
        // 前音から7半音以内を優先し、無ければ全候補
        List<Integer> near = new ArrayList<Integer>();
        for (int m : cand) if (Math.abs(m - prevMidi) <= 7) near.add(m);
        List<Integer> use = near.isEmpty() ? cand : near;
        // 同音連打は少し避ける: 候補が2つ以上あれば同音を除くことがある
        if (use.size() > 1 && rnd.nextInt(3) != 0) {
            List<Integer> diff = new ArrayList<Integer>();
            for (int m : use) if (m != prevMidi) diff.add(m);
            if (!diff.isEmpty()) use = diff;
        }
        return use.get(rnd.nextInt(use.size()));
    }

    private static int nearestInRange(int midi, int near, int lo, int hi) {
        int best = Math.max(lo, Math.min(hi, midi));
        int bestDist = Integer.MAX_VALUE;
        for (int m = midi - 24; m <= midi + 24; m += 12) {
            if (m < lo || m > hi) continue;
            int d = Math.abs(m - near);
            if (d < bestDist) { bestDist = d; best = m; }
        }
        return best;
    }

    // ---- サンプル曲 ----

    /**
     * 内蔵ボイスで鳴る短いデモ曲（8小節・4/4・BPM120・ひらがな歌詞）。
     * singerId は "builtin"。
     */
    public static Sdp.ProjectData sampleSong(boolean en) {
        Sdp.ProjectData p = new Sdp.ProjectData();
        p.name = en ? "Sample Song" : "サンプル曲";
        p.bpm = 120;
        p.beatsPerBar = 4;
        p.singerId = "builtin";
        p.singerName = "";

        // {midi, len} と歌詞。合計32拍 = 8小節。
        int[][] notes = {
            {64, 1}, {67, 1}, {69, 1}, {67, 1},   // あ さ ひ の
            {64, 1}, {62, 1}, {60, 2},            // ぼ る そー
            {64, 1}, {67, 1}, {69, 1}, {72, 1},   // ら あ お く
            {69, 2}, {67, 1}, {64, 1},            // ひー か る
            {65, 1}, {67, 1}, {69, 1}, {67, 1},   // と り が う
            {64, 1}, {62, 1}, {64, 2},            // た う よー
            {67, 1}, {69, 1}, {72, 1}, {69, 1},   // あ し た へ
            {67, 1}, {64, 1}, {60, 2}             // あ る こー（締め）
        };
        String[] lyrics = {
            "あ", "さ", "ひ", "の",
            "ぼ", "る", "そ",
            "ら", "あ", "お", "く",
            "ひ", "か", "る",
            "と", "り", "が", "う",
            "た", "う", "よ",
            "あ", "し", "た", "へ",
            "あ", "る", "こ"
        };
        double beat = 0;
        for (int i = 0; i < notes.length; i++) {
            Sdp.NoteData n = new Sdp.NoteData();
            n.beat = beat;
            n.len = notes[i][1];
            n.midi = notes[i][0];
            n.lyric = lyrics[i];
            p.notes.add(n);
            beat += n.len;
        }
        return p;
    }

    // ---- 歌詞支援 ----

    /** ひらがな入力パレット用（あ行〜わ行＋ん・っ・ー）。 */
    public static final String[][] KANA_ROWS = {
        {"あ", "い", "う", "え", "お"},
        {"か", "き", "く", "け", "こ"},
        {"さ", "し", "す", "せ", "そ"},
        {"た", "ち", "つ", "て", "と"},
        {"な", "に", "ぬ", "ね", "の"},
        {"は", "ひ", "ふ", "へ", "ほ"},
        {"ま", "み", "む", "め", "も"},
        {"や", "ゆ", "よ"},
        {"ら", "り", "る", "れ", "ろ"},
        {"わ", "を"},
        {"ん", "っ", "ー"}
    };

    public static final String[] PHRASES_JA = {
        "あいしてる", "ありがとう", "ゆめのなか", "そらをとぶ",
        "きみのこえ", "あしたへ", "ひかりのなか", "わすれない"
    };
    public static final String[] PHRASES_EN = {
        "I love you", "thank you", "in a dream", "fly to the sky",
        "your voice", "to tomorrow", "in the light", "I won't forget"
    };

    // ---- タップテンポ ----

    /**
     * タップ時刻列（ms）からBPMを推定する。直近最大8タップの間隔の平均を
     * 使い、40〜240にクランプ。計算不能（2回未満・間隔が不正）なら NaN。
     */
    public static double tapTempo(long[] tapTimesMs) {
        if (tapTimesMs == null || tapTimesMs.length < 2) return Double.NaN;
        int from = Math.max(0, tapTimesMs.length - 8);
        long sum = 0;
        int count = 0;
        for (int i = from + 1; i < tapTimesMs.length; i++) {
            long interval = tapTimesMs[i] - tapTimesMs[i - 1];
            if (interval <= 0) continue;
            sum += interval;
            count++;
        }
        if (count == 0) return Double.NaN;
        double bpm = 60000.0 / (sum / (double) count);
        if (bpm < 40) bpm = 40;
        if (bpm > 240) bpm = 240;
        return bpm;
    }

    // ---- 拍子 ----

    public static final int[][] TIME_SIGNATURES = {
        {4, 4}, {3, 4}, {6, 8}, {2, 4}, {5, 4}
    };

    /**
     * 1小節の拍数（4分音符=1拍換算）。例: 6/8 は 3拍。
     * 不正な値（0以下）では 4 を返す。
     */
    public static double beatsPerBar(int num, int den) {
        if (num <= 0 || den <= 0) return 4.0;
        return num * 4.0 / den;
    }

    // ---- ノート色 ----

    /** 音階（ピッチクラス）ごとの12色パレット（ARGB）。Cから順。 */
    private static final int[] PITCH_CLASS_COLORS = {
        0xFFE53935, 0xFFD81B60, 0xFF8E24AA, 0xFF5E35B1,
        0xFF3949AB, 0xFF1E88E5, 0xFF00ACC1, 0xFF00897B,
        0xFF43A047, 0xFF7CB342, 0xFFF9A825, 0xFFFB8C00
    };
    /** 従来の青（mode=2、および未知モードのフォールバック）。 */
    public static final int NOTE_COLOR_BLUE = 0xFF3B82F6;

    /**
     * ノート表示色（ARGB int）。
     * mode 0=音階（12色パレット）、1=長さ、2=従来青。
     */
    public static int noteColor(int midi, double lenBeats, int mode) {
        switch (mode) {
            case 0: {
                int pc = ((midi % 12) + 12) % 12;
                return PITCH_CLASS_COLORS[pc];
            }
            case 1:
                if (lenBeats <= 0.5) return 0xFFE53935;       // 短い: 赤
                if (lenBeats <= 1.0) return 0xFFFB8C00;       // 1拍: 橙
                if (lenBeats <= 2.0) return 0xFF43A047;       // 2拍: 緑
                if (lenBeats <= 4.0) return 0xFF1E88E5;       // 4拍: 青
                return 0xFF8E24AA;                            // それ以上: 紫
            case 2:
            default:
                return NOTE_COLOR_BLUE;
        }
    }

    // ---- 設定入出力 ----

    /**
     * 設定マップを key=value 行形式のテキストにする（キー順ソート）。
     * 値・キー中の改行やバックスラッシュはエスケープする。
     */
    public static String exportSettings(Map<String, String> map) {
        if (map == null || map.isEmpty()) return "";
        List<String> keys = new ArrayList<String>();
        for (String k : map.keySet()) if (k != null) keys.add(k);
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            String v = map.get(k);
            sb.append(escape(k, true)).append('=')
              .append(escape(v == null ? "" : v, false)).append('\n');
        }
        return sb.toString();
    }

    /**
     * key=value 行形式を読み戻す。壊れた行（=なし・キー空）と
     * コメント行（#始まり）・空行は無視する。同名キーは後勝ち。
     */
    public static Map<String, String> importSettings(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (text == null) return out;
        String[] lines = text.split("\r\n|\r|\n", -1);
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = indexOfUnescapedEquals(line);
            if (eq <= 0) continue; // 壊れた行・キー空は無視
            String key = unescape(line.substring(0, eq).trim());
            if (key.isEmpty()) continue;
            out.put(key, unescape(line.substring(eq + 1).trim()));
        }
        return out;
    }

    private static int indexOfUnescapedEquals(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\') { i++; continue; }
            if (ch == '=') return i;
        }
        return -1;
    }

    private static String escape(String s, boolean isKey) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '=':
                    if (isKey) sb.append("\\="); else sb.append('=');
                    break;
                default: sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                switch (next) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case '\\': sb.append('\\'); break;
                    case '=': sb.append('='); break;
                    default: sb.append(next); break;
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    // ---- チュートリアル / FAQ ----

    /** {タイトル, 本文} × 5。en=true で英語。 */
    public static String[][] tutorial(boolean en) {
        if (en) {
            return new String[][] {
                {"1. Make a note",
                 "Tap an empty spot on the piano roll to place a note. "
                 + "Drag to move it, and drag its right edge to change its length."},
                {"2. Enter lyrics",
                 "Select a note and type its lyric in hiragana, "
                 + "for example \"あ\" or \"か\". One note sings one syllable."},
                {"3. Choose a singer",
                 "The built-in voice works right away. You can also import "
                 + "a UTAU voicebank ZIP to sing with that voice."},
                {"4. Play it back",
                 "Press the play button to hear your song. "
                 + "Adjust the tempo (BPM) to make it faster or slower."},
                {"5. Save and export",
                 "Save your project so you can continue later, "
                 + "and export a WAV file when you want to share the song."}
            };
        }
        return new String[][] {
            {"1. ノートを置く",
             "ピアノロールの空いている場所をタップするとノートが置けます。"
             + "ドラッグで移動、右端をドラッグで長さを変更できます。"},
            {"2. 歌詞を入れる",
             "ノートを選んで、歌詞をひらがなで入力します（例:「あ」「か」）。"
             + "1つのノートで1音節を歌います。"},
            {"3. 音源を選ぶ",
             "内蔵ボイスはそのまま使えます。UTAU音源のZIPを取り込むと、"
             + "その声で歌わせることもできます。"},
            {"4. 再生する",
             "再生ボタンを押すと曲が鳴ります。"
             + "テンポ（BPM）を変えると速さが変わります。"},
            {"5. 保存・書き出し",
             "プロジェクトを保存しておくと続きから編集できます。"
             + "曲を共有したいときはWAVファイルに書き出しましょう。"}
        };
    }

    /** {質問, 答え} × 7。en=true で英語。 */
    public static String[][] faq(boolean en) {
        if (en) {
            return new String[][] {
                {"How do I add a voicebank?",
                 "Import the voicebank ZIP file from the singer selection. "
                 + "UTAU voicebanks (with oto.ini) and ENUNU voicebanks "
                 + "(with enuconfig.yaml) can be recognized."},
                {"No sound comes out. What should I check?",
                 "Check the device volume and silent mode first. Then make sure "
                 + "notes are placed, lyrics are in hiragana, and the selected "
                 + "singer finished importing. Try the built-in voice to see "
                 + "whether the problem is the voicebank."},
                {"How do I export my song?",
                 "Use the export menu to write a WAV file. "
                 + "Save the project separately if you want to edit it later."},
                {"What is ENUNU support (LineUnU)?",
                 "LineUnU is a beta feature: ENUNU voicebanks are AI "
                 + "singing models, and SynDroid runs inference on the "
                 + "phone itself (ONNX and SimpleEnunu .pth packages). "
                 + "It is only used when an ENUNU voicebank is selected. "
                 + "Quality may differ from the PC version, inference is "
                 + "slow (tens of seconds for a few seconds of singing), "
                 + "and only some voicebank/model layouts are supported. "
                 + "Large models need free storage and memory."},
                {"My lyrics are not sung correctly.",
                 "Enter lyrics in hiragana, one syllable per note. "
                 + "Katakana or romaji may not match the voicebank's aliases."},
                {"The app is slow or closes while singing.",
                 "Long songs and large voicebanks use a lot of memory. "
                 + "Try a shorter section, close other apps, and make sure "
                 + "the device has free storage space."},
                {"Is this a stable version?",
                 "Yes, v2.0.0 is a stable release. Only ENUNU support "
                 + "(LineUnU) is a beta feature. Still, keep backups of "
                 + "important songs (exported WAV files and saved "
                 + "projects)."},
                {"How do updates work? Does the app use the network?",
                 "SynDroid checks GitHub Releases for a new version at "
                 + "startup (once a day; can be turned off in Settings) "
                 + "and from the Check for Updates button. If a new "
                 + "version exists, it can download the APK and install "
                 + "it. Network use is that check/download, SynSpace, "
                 + "and Gemini Compose (below); no personal information "
                 + "is sent, and singing/editing works fully offline."},
                {"What are Gemini Compose and AI Pitch?",
                 "Gemini Compose (More tab > AI) sends your instruction "
                 + "and current notes via the SynSpace server to Gemini "
                 + "and places the generated melody with lyrics. The "
                 + "chat continues, so follow-ups work. If the server "
                 + "has no API key configured, it shows an error. "
                 + "AI Pitch is an on-device small learned model that "
                 + "adds pitch curves offline; it was trained on "
                 + "VOICEVOX singing-teacher (Namine Ritsu) pitch "
                 + "curves as teacher data."}
            };
        }
        return new String[][] {
            {"音源はどうやって入れますか？",
             "音源選択から音源のZIPファイルを取り込んでください。"
             + "UTAU音源（oto.ini入り）とENUNU音源（enuconfig.yaml入り）を"
             + "認識できます。"},
            {"音が出ません。何を確認すればいいですか？",
             "まず端末の音量とマナーモードを確認してください。次に、ノートが"
             + "置かれているか、歌詞がひらがなか、選んだ音源の取り込みが"
             + "終わっているかを見てください。内蔵ボイスで鳴るかどうかで、"
             + "音源側の問題か切り分けられます。"},
            {"曲はどうやって書き出しますか？",
             "書き出しメニューからWAVファイルに書き出せます。"
             + "あとで編集し直したい場合は、プロジェクトの保存も別途"
             + "行ってください。"},
            {"ENUNU対応（LineUnU）とは何ですか？",
             "LineUnUはベータ機能です。ENUNU音源はAI歌唱モデルで、"
             + "SynDroidはスマホ単体で推論します（ONNX形式とSimpleEnunu形式"
             + "の.pthモデルに対応）。ENUNU音源を選んだときだけ使われます。"
             + "音質はPC版と異なる場合があり、推論は重く数秒のフレーズで"
             + "数十秒かかることがあります。対応音源・モデル構成にも制限が"
             + "あり、大きいモデルでは空き容量とメモリが必要です。"},
            {"歌詞どおりに歌ってくれません。",
             "歌詞はひらがなで、1ノートに1音節入れてください。"
             + "カタカナやローマ字だと音源のエイリアスと合わないことが"
             + "あります。"},
            {"歌わせると重い・アプリが落ちます。",
             "長い曲や大きい音源はメモリを多く使います。短い範囲で試す、"
             + "他のアプリを閉じる、端末の空き容量を確保する、などを"
             + "試してください。"},
            {"正式版（Stable）ですか？",
             "はい、v2.0.0は正式版です。ベータ機能なのはENUNU対応"
             + "（LineUnU）だけです。大事な曲は書き出したWAVと保存した"
             + "プロジェクトの両方でバックアップしておくと安心です。"},
            {"アップデートはどうなりますか？通信しますか？",
             "起動時（1日1回まで、設定でOFF可）と「アップデートを確認」"
             + "ボタンでGitHub Releasesの最新版を確認し、新版があればAPKを"
             + "ダウンロードしてインストールできます。通信はその確認と"
             + "ダウンロード、SynSpace、Gemini作曲（下記）だけで、"
             + "個人情報は送信しません。歌唱・編集はオフラインで動きます。"},
            {"Gemini作曲とAI Pitchとは何ですか？",
             "Gemini作曲（その他タブ「AI」）は、指示文と現在のノートを"
             + "SynSpaceサーバー経由でGeminiへ送り、生成された"
             + "メロディ＋歌詞を配置します。会話が引き継がれるので"
             + "続き指示もできます。サーバーにAPIキーが未設定の場合は"
             + "エラーが表示されます。AI Pitchは端末内の小型学習モデルで"
             + "オフラインでピッチカーブを付ける機能です。教師データは"
             + "VOICEVOX歌唱教師（波音リツ）のピッチカーブです。"}
        };
    }
}
