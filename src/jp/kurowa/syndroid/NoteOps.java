package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * ノート一括編集操作（Android依存なし、テスト対象）。
 * 対象は Sdp.NoteData のリストと対象インデックス集合（空集合=全体）。
 * 単旋律（時間の重なり禁止）を壊さないよう各操作で調整する。
 */
public class NoteOps {
    public static final int MIN_MIDI = 24, MAX_MIDI = 108;

    static List<Integer> targets(List<Sdp.NoteData> notes, Set<Integer> sel) {
        List<Integer> out = new ArrayList<Integer>();
        if (sel == null || sel.isEmpty()) {
            for (int i = 0; i < notes.size(); i++) out.add(i);
        } else {
            for (int i : sel) if (i >= 0 && i < notes.size()) out.add(i);
            Collections.sort(out);
        }
        return out;
    }
    static void sortByBeat(List<Sdp.NoteData> notes) {
        Collections.sort(notes, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                int c = Double.compare(a.beat, b.beat);
                return c != 0 ? c : Integer.compare(a.midi, b.midi);
            }
        });
    }
    static Sdp.NoteData copyOf(Sdp.NoteData n) {
        Sdp.NoteData c = new Sdp.NoteData();
        c.beat = n.beat; c.len = n.len; c.midi = n.midi;
        c.lyric = n.lyric; c.flags = n.flags;
        c.intensity = n.intensity; c.modulation = n.modulation;
        c.velocity = n.velocity; c.portamentoMs = n.portamentoMs;
        c.preutteranceMs = n.preutteranceMs; c.overlapMs = n.overlapMs;
        for (PitchCurve.BendPoint b : n.bend)
            c.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        c.vibrato.on = n.vibrato.on;
        c.vibrato.depthCents = n.vibrato.depthCents;
        c.vibrato.periodMs = n.vibrato.periodMs;
        c.vibrato.startPct = n.vibrato.startPct;
        c.vibrato.fadeInPct = n.vibrato.fadeInPct;
        c.vibrato.fadeOutPct = n.vibrato.fadeOutPct;
        c.env.attackMs = n.env.attackMs; c.env.decayMs = n.env.decayMs;
        c.env.sustainPct = n.env.sustainPct; c.env.releaseMs = n.env.releaseMs;
        return c;
    }

    /** 8. ノート分割: 対象ノートを半分に（後半は同じ歌詞） */
    public static int split(List<Sdp.NoteData> notes, Set<Integer> sel) {
        List<Integer> t = targets(notes, sel);
        List<Sdp.NoteData> add = new ArrayList<Sdp.NoteData>();
        int count = 0;
        for (int i : t) {
            Sdp.NoteData n = notes.get(i);
            if (n.len < 0.1) continue;
            double half = n.len / 2;
            Sdp.NoteData second = copyOf(n);
            second.beat = n.beat + half;
            second.len = n.len - half;
            n.len = half;
            add.add(second);
            count++;
        }
        notes.addAll(add);
        sortByBeat(notes);
        return count;
    }

    /** 9. ノート結合: 隣接する同音程・同歌詞ノートを結合 */
    public static int join(List<Sdp.NoteData> notes) {
        sortByBeat(notes);
        int count = 0;
        for (int i = notes.size() - 2; i >= 0; i--) {
            Sdp.NoteData a = notes.get(i), b = notes.get(i + 1);
            if (a.midi == b.midi && a.lyric.equals(b.lyric)
                    && Math.abs(a.beat + a.len - b.beat) < 0.001) {
                a.len = b.beat + b.len - a.beat;
                notes.remove(i + 1);
                count++;
            }
        }
        return count;
    }

    /** 10. クオンタイズ: 開始位置をグリッドに揃える（重なりは切り詰め） */
    public static int quantize(List<Sdp.NoteData> notes, Set<Integer> sel,
            double grid) {
        if (grid <= 0) grid = 0.25;
        int count = 0;
        for (int i : targets(notes, sel)) {
            Sdp.NoteData n = notes.get(i);
            double q = Math.round(n.beat / grid) * grid;
            if (Math.abs(q - n.beat) > 1e-9) { n.beat = Math.max(0, q); count++; }
        }
        fixOverlaps(notes);
        return count;
    }

    /** 重なり解消: 開始順に前のノートを切り詰める（潰れたら削除） */
    public static void fixOverlaps(List<Sdp.NoteData> notes) {
        sortByBeat(notes);
        for (int i = notes.size() - 2; i >= 0; i--) {
            Sdp.NoteData a = notes.get(i), b = notes.get(i + 1);
            if (a.beat + a.len > b.beat) {
                a.len = b.beat - a.beat;
                if (a.len < 0.05) notes.remove(i);
            }
        }
    }

    /** 11. ヒューマナイズ: タイミング±0.03拍・強さ90〜110を微ランダム */
    public static int humanize(List<Sdp.NoteData> notes, Set<Integer> sel,
            Random rnd) {
        sortByBeat(notes);
        Set<Sdp.NoteData> targetSet =
            Collections.newSetFromMap(new java.util.IdentityHashMap<Sdp.NoteData, Boolean>());
        for (int i : targets(notes, sel)) targetSet.add(notes.get(i));
        int count = 0;
        for (int i = 0; i < notes.size(); i++) {
            Sdp.NoteData n = notes.get(i);
            if (!targetSet.contains(n)) continue;
            double shift = (rnd.nextDouble() * 2 - 1) * 0.03;
            double lo = i > 0 ? notes.get(i - 1).beat + notes.get(i - 1).len
                              : 0;
            double hi = i + 1 < notes.size()
                ? notes.get(i + 1).beat - n.len : Double.MAX_VALUE;
            n.beat = Math.max(lo, Math.min(hi, n.beat + shift));
            if (n.beat < 0) n.beat = 0;
            n.intensity = 90 + rnd.nextInt(21);
            count++;
        }
        return count;
    }

    /** 12. レガート: 次のノート開始まで伸ばす */
    public static int legato(List<Sdp.NoteData> notes, Set<Integer> sel) {
        sortByBeat(notes);
        Set<Sdp.NoteData> targetSet =
            Collections.newSetFromMap(new java.util.IdentityHashMap<Sdp.NoteData, Boolean>());
        for (int i : targets(notes, sel)) targetSet.add(notes.get(i));
        int count = 0;
        for (int i = 0; i + 1 < notes.size(); i++) {
            Sdp.NoteData n = notes.get(i);
            if (!targetSet.contains(n)) continue;
            double nl = notes.get(i + 1).beat - n.beat;
            if (nl > n.len + 1e-9) { n.len = nl; count++; }
        }
        return count;
    }

    /** 13. スタッカート化: 長さを半分に */
    public static int staccato(List<Sdp.NoteData> notes, Set<Integer> sel) {
        int count = 0;
        for (int i : targets(notes, sel)) {
            Sdp.NoteData n = notes.get(i);
            double nl = Math.max(0.05, n.len / 2);
            if (nl < n.len) { n.len = nl; count++; }
        }
        return count;
    }

    /** 14. 時間反転: 対象範囲内で開始位置を逆順にする（長さは各ノートのまま） */
    public static int reverseTime(List<Sdp.NoteData> notes, Set<Integer> sel) {
        List<Integer> t = targets(notes, sel);
        if (t.size() < 2) return 0;
        List<Sdp.NoteData> target = new ArrayList<Sdp.NoteData>();
        for (int i : t) target.add(notes.get(i));
        Collections.sort(target, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        double start = target.get(0).beat;
        double end = start;
        for (Sdp.NoteData n : target) end = Math.max(end, n.beat + n.len);
        // 逆順のスロット（開始位置の集合を反転）に各ノートを配置
        List<Double> slots = new ArrayList<Double>();
        for (Sdp.NoteData n : target) slots.add(end - (n.beat + n.len));
        Collections.sort(slots);
        for (int i = 0; i < target.size(); i++) {
            Sdp.NoteData n = target.get(i);
            // 元の並びの逆順でスロットを割り当てる
            n.beat = slots.get(slots.size() - 1 - i);
            if (n.beat < start) n.beat = start;
        }
        fixOverlaps(notes);
        return target.size();
    }

    /** 15. 音程ミラー: 中心音（対象の平均）で音程を反転。音域外は中止(-1) */
    public static int mirror(List<Sdp.NoteData> notes, Set<Integer> sel) {
        List<Integer> t = targets(notes, sel);
        if (t.isEmpty()) return 0;
        double sum = 0;
        for (int i : t) sum += notes.get(i).midi;
        double center = sum / t.size();
        for (int i : t) {
            int m = (int) Math.round(2 * center - notes.get(i).midi);
            if (m < MIN_MIDI || m > MAX_MIDI) return -1;
        }
        for (int i : t)
            notes.get(i).midi = (int) Math.round(2 * center - notes.get(i).midi);
        return t.size();
    }

    /** 16. オクターブ上下（音域外は中止-1） */
    public static int octave(List<Sdp.NoteData> notes, Set<Integer> sel,
            int delta) {
        List<Integer> t = targets(notes, sel);
        for (int i : t) {
            int m = notes.get(i).midi + delta;
            if (m < MIN_MIDI || m > MAX_MIDI) return -1;
        }
        for (int i : t) notes.get(i).midi += delta;
        return t.size();
    }

    // Cメジャー等の音階（半音クラス集合）
    public static final int[][] SCALES = {
        {0, 2, 4, 5, 7, 9, 11},        // C major
        {0, 2, 3, 5, 7, 8, 10},        // C natural minor
        {0, 2, 4, 7, 9},               // C major pentatonic
        {0, 3, 5, 7, 10},              // C minor pentatonic
    };
    /** 17. スケールスナップ: 最も近い音階音へ寄せる */
    public static int scaleSnap(List<Sdp.NoteData> notes, Set<Integer> sel,
            int scaleIndex) {
        int[] scale = SCALES[Math.max(0, Math.min(SCALES.length - 1, scaleIndex))];
        Set<Integer> classes = new HashSet<Integer>();
        for (int c : scale) classes.add(c);
        int count = 0;
        for (int i : targets(notes, sel)) {
            Sdp.NoteData n = notes.get(i);
            if (classes.contains(((n.midi % 12) + 12) % 12)) continue;
            int best = n.midi, bestDiff = Integer.MAX_VALUE;
            for (int d = -6; d <= 6; d++) {
                int m = n.midi + d;
                if (m < MIN_MIDI || m > MAX_MIDI) continue;
                if (!classes.contains(((m % 12) + 12) % 12)) continue;
                if (Math.abs(d) < bestDiff) { bestDiff = Math.abs(d); best = m; }
            }
            if (best != n.midi) { n.midi = best; count++; }
        }
        return count;
    }

    /** 18. 小節コピー: 指定小節（0始まり）のノートを曲末へ複製 */
    public static int copyBar(List<Sdp.NoteData> notes, int bar,
            int beatsPerBar) {
        double from = bar * (double) beatsPerBar;
        double to = from + beatsPerBar;
        double end = 0;
        for (Sdp.NoteData n : notes) end = Math.max(end, n.beat + n.len);
        double dest = Math.ceil(end / beatsPerBar) * beatsPerBar;
        if (dest <= from) dest = to;
        List<Sdp.NoteData> add = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : notes) {
            if (n.beat >= from && n.beat < to) {
                Sdp.NoteData c = copyOf(n);
                c.beat = dest + (n.beat - from);
                if (c.beat + c.len > dest + beatsPerBar)
                    c.len = dest + beatsPerBar - c.beat;
                if (c.len >= 0.05) add.add(c);
            }
        }
        notes.addAll(add);
        sortByBeat(notes);
        return add.size();
    }

    /** 19. 小節削除: 指定小節のノートを消し、後ろを詰める */
    public static int deleteBar(List<Sdp.NoteData> notes, int bar,
            int beatsPerBar) {
        double from = bar * (double) beatsPerBar;
        double to = from + beatsPerBar;
        int removed = 0;
        for (int i = notes.size() - 1; i >= 0; i--) {
            Sdp.NoteData n = notes.get(i);
            if (n.beat >= from && n.beat < to) { notes.remove(i); removed++; }
            else if (n.beat >= to) n.beat -= beatsPerBar;
            else if (n.beat + n.len > from) n.len = from - n.beat;
        }
        fixOverlaps(notes);
        return removed;
    }

    /** 20. 空小節挿入: 指定小節位置に1小節分の空白を入れる */
    public static int insertEmptyBar(List<Sdp.NoteData> notes, int bar,
            int beatsPerBar) {
        double at = bar * (double) beatsPerBar;
        int moved = 0;
        for (Sdp.NoteData n : notes)
            if (n.beat >= at) { n.beat += beatsPerBar; moved++; }
        return moved;
    }

    /** 21. 歌詞検索置換 */
    public static int lyricSearchReplace(List<Sdp.NoteData> notes,
            String from, String to) {
        if (from == null || from.isEmpty()) return 0;
        int count = 0;
        for (Sdp.NoteData n : notes) {
            if (n.lyric != null && n.lyric.contains(from)) {
                n.lyric = n.lyric.replace(from, to == null ? "" : to);
                count++;
            }
        }
        return count;
    }

    /** 22. 歌詞一括クリア（デフォルト歌詞に戻す） */
    public static int lyricClear(List<Sdp.NoteData> notes, Set<Integer> sel) {
        int count = 0;
        for (int i : targets(notes, sel)) {
            notes.get(i).lyric = "あ";
            count++;
        }
        return count;
    }

    /** 23. 母音変換: 全歌詞を母音だけにする（んはそのまま） */
    public static int vowelOnly(List<Sdp.NoteData> notes, Set<Integer> sel) {
        int count = 0;
        for (int i : targets(notes, sel)) {
            Sdp.NoteData n = notes.get(i);
            String v = Voicebank.vowelOf(n.lyric);
            String kana = "a".equals(v) ? "あ" : "i".equals(v) ? "い"
                : "u".equals(v) ? "う" : "e".equals(v) ? "え"
                : "o".equals(v) ? "お" : "n".equals(v) ? "ん" : n.lyric;
            if (!kana.equals(n.lyric)) { n.lyric = kana; count++; }
        }
        return count;
    }

    /** 24. 休符挿入: 指定拍位置以降を beats 拍ずらして空白を作る */
    public static int insertRest(List<Sdp.NoteData> notes, double atBeat,
            double beats) {
        int moved = 0;
        for (Sdp.NoteData n : notes) {
            if (n.beat >= atBeat) { n.beat += beats; moved++; }
            else if (n.beat + n.len > atBeat) n.len = atBeat - n.beat;
        }
        fixOverlaps(notes);
        return moved;
    }

    /** 35. 全体gフラグ一括設定（既存のgは置き換え、nullで除去） */
    public static int setGlobalGFlag(List<Sdp.NoteData> notes, Integer g) {
        int count = 0;
        for (Sdp.NoteData n : notes) {
            String f = n.flags == null ? "" : n.flags;
            f = f.replaceAll("g-?\\d+", "");
            if (g != null) f = f + "g" + g;
            n.flags = f;
            count++;
        }
        return count;
    }

    /** 47. プロジェクト統計 */
    public static class Stats {
        public int noteCount, lyricKinds, minMidi, maxMidi;
        public double totalBeat, avgNoteLen;
    }
    public static Stats stats(List<Sdp.NoteData> notes) {
        Stats st = new Stats();
        st.noteCount = notes.size();
        st.minMidi = Integer.MAX_VALUE; st.maxMidi = Integer.MIN_VALUE;
        Set<String> lyrics = new HashSet<String>();
        double lenSum = 0;
        for (Sdp.NoteData n : notes) {
            lyrics.add(n.lyric);
            st.minMidi = Math.min(st.minMidi, n.midi);
            st.maxMidi = Math.max(st.maxMidi, n.midi);
            st.totalBeat = Math.max(st.totalBeat, n.beat + n.len);
            lenSum += n.len;
        }
        st.lyricKinds = lyrics.size();
        st.avgNoteLen = notes.isEmpty() ? 0 : lenSum / notes.size();
        if (notes.isEmpty()) { st.minMidi = 0; st.maxMidi = 0; }
        return st;
    }
}
