package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 試験運用機能「ランダム歌詞＆ノート」の生成ロジック（純Java、テスト対象）。
 * Cメジャースケール内の音程とランダムなひらがな歌詞のノートを、
 * 既存ノートと重ならない位置に順番に配置する。
 */
public class RandomNotes {
    public static class GenNote {
        public double beat, len;
        public int midi;
        public String lyric;
        GenNote(double beat, double len, int midi, String lyric) {
            this.beat = beat; this.len = len; this.midi = midi; this.lyric = lyric;
        }
    }

    static final int[] SCALE = {0, 2, 4, 5, 7, 9, 11};  // Cメジャー
    static final String[] LYRICS = {
        "あ", "い", "う", "え", "お",
        "か", "き", "く", "け", "こ",
        "さ", "し", "す", "せ", "そ",
        "た", "ち", "つ", "て", "と",
        "な", "に", "ぬ", "ね", "の",
        "は", "ひ", "ふ", "へ", "ほ",
        "ま", "み", "む", "め", "も",
        "や", "ゆ", "よ", "ら", "り", "る", "れ", "ろ",
        "わ", "を", "ん"
    };
    static final double[] LENGTHS = {0.5, 1, 1, 1, 1.5, 2};

    public static boolean inScale(int midi) {
        int pc = ((midi % 12) + 12) % 12;
        for (int s : SCALE) if (s == pc) return true;
        return false;
    }

    /**
     * count個のノートを生成する。
     * startBeat から順に配置し、existingSpans（{開始拍,長さ拍}）や
     * 生成済みノートと重なる場合は重ならない位置まで後ろへずらす。
     * 音域 [lowMidi, highMidi] 内のスケール音だけを使う
     * （スケール音が1つも無い音域では半音階にフォールバック）。
     */
    public static List<GenNote> generate(int count, int lowMidi, int highMidi,
            double startBeat, List<double[]> existingSpans, Random rnd) {
        List<GenNote> out = new ArrayList<GenNote>();
        if (count <= 0) return out;
        if (lowMidi > highMidi) { int t = lowMidi; lowMidi = highMidi; highMidi = t; }
        lowMidi = Math.max(24, Math.min(108, lowMidi));
        highMidi = Math.max(24, Math.min(108, highMidi));
        List<Integer> pitches = new ArrayList<Integer>();
        for (int m = lowMidi; m <= highMidi; m++)
            if (inScale(m)) pitches.add(m);
        if (pitches.isEmpty())
            for (int m = lowMidi; m <= highMidi; m++) pitches.add(m);

        List<double[]> spans = new ArrayList<double[]>();
        if (existingSpans != null) spans.addAll(existingSpans);

        double beat = Math.max(0, startBeat);
        int prevMidi = -1;
        for (int i = 0; i < count; i++) {
            double len = LENGTHS[rnd.nextInt(LENGTHS.length)];
            // 重なる間は、重なっている既存ノートの終わりまで進める
            boolean moved = true;
            while (moved) {
                moved = false;
                for (double[] sp : spans) {
                    double s = sp[0], e = s + sp[1];
                    if (beat < e - 1e-9 && s < beat + len - 1e-9) {
                        beat = e;
                        moved = true;
                    }
                }
            }
            // 音程: 前の音から大きく跳びすぎないよう近傍を優先
            int midi;
            if (prevMidi >= 0 && pitches.size() > 1 && rnd.nextInt(100) < 70) {
                List<Integer> near = new ArrayList<Integer>();
                for (int p : pitches) if (Math.abs(p - prevMidi) <= 7) near.add(p);
                midi = near.isEmpty()
                    ? pitches.get(rnd.nextInt(pitches.size()))
                    : near.get(rnd.nextInt(near.size()));
            } else {
                midi = pitches.get(rnd.nextInt(pitches.size()));
            }
            prevMidi = midi;
            String lyric = LYRICS[rnd.nextInt(LYRICS.length)];
            out.add(new GenNote(beat, len, midi, lyric));
            spans.add(new double[]{beat, len});
            beat += len;
        }
        return out;
    }
}
