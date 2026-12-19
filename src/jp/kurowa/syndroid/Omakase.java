package jp.kurowa.syndroid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 「おまかせ」自動調整（UTAUプラグイン「おまかせ2020」風、Android依存なし）。
 * 設定デフォルトはスクショの状態に合わせる。適用は呼び出し側でUndo 1回分。
 */
public class Omakase {
    public static class Settings {
        // 歌詞
        public boolean convertCv = true;       // 単独音に変換する
        public boolean vowelSmooth = true;     // あいうえおんをなめらかに繋ぐ
        public boolean headDash = true;        // 先頭は「- あ」系を使う
        public boolean vowelVolume = true;     // 母音ごとに音量を変える
        public boolean woToO = true;           // 「を」を「お」に置換
        public boolean writePrefix = false;    // prefix.mapの音階を書き込む
        public boolean otherFolder = false;    // 床フォルダ以外の音源（未対応）
        // ピッチ点
        public int pitchSpeedMs = 100;         // 音程が変わる速さ
        public int pitchTimingMs = 50;         // 音程が変わるタイミング（ms前）
        public boolean shortPitch = true;      // 短い音符に短いピッチ点
        // その他
        public boolean envelopeReset = true;   // エンベロープをリセット
        public boolean trimAttack = false;     // 余計なアタックを削る
        public boolean setVelocity = true;
        public int velocity = 130;             // 子音速度
        public boolean setVolume = true;
        public int volume = 100;               // 音量
        public boolean setModulation = true;
        public int modulation = 0;             // モジュレーション
        public boolean setFlags = false;       // フラグを設定する
        public String flags = "";
        public boolean endingNote = true;      // 語尾ノートを入力する
        public String endingLyric = "a R";
        public double endingLenBeats = 0.5;    // 8分音符
        // ビブラート
        public boolean vibLightAll = true;     // すべての音符に軽く
        public boolean vibLong = true;         // 長い音符に
        public boolean vibLastDeep = true;     // 最後の音符に深く
        public boolean vibClear = true;        // すでにあるビブラートを消去
        // 対象
        public boolean targetSelection = false; // false=全ノート true=選択範囲
    }

    public interface PrefixProvider {
        /** [prefix, suffix] または null */
        String[] prefixSuffix(int midi);
    }

    public static class Result {
        public int applied;
        public int endingAdded;
        public boolean suggestCvFirst;
    }

    static double vowelFactor(String lyric) {
        String v = Voicebank.vowelOf(lyric);
        if ("a".equals(v)) return 1.0;
        if ("i".equals(v)) return 0.85;
        if ("u".equals(v)) return 0.9;
        if ("e".equals(v)) return 0.95;
        if ("o".equals(v)) return 0.95;
        if ("n".equals(v)) return 0.8;
        return 1.0;
    }

    static boolean isVowelLyric(String lyric) {
        return lyric != null && lyric.length() == 1
            && "あいうえおん".contains(lyric);
    }

    public static Result apply(List<Sdp.NoteData> notes, Set<Integer> sel,
            Settings s, double bpm, PrefixProvider prefixProvider) {
        Result result = new Result();
        if (notes.isEmpty()) return result;
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(notes);
        Collections.sort(sorted, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        List<Sdp.NoteData> target = new ArrayList<Sdp.NoteData>();
        if (s.targetSelection && sel != null && !sel.isEmpty()) {
            List<Sdp.NoteData> orig = new ArrayList<Sdp.NoteData>(notes);
            for (int i : sel)
                if (i >= 0 && i < orig.size()) target.add(orig.get(i));
            Collections.sort(target, new Comparator<Sdp.NoteData>() {
                public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                    return Double.compare(a.beat, b.beat);
                }
            });
        } else {
            target.addAll(sorted);
        }
        Set<Sdp.NoteData> targetSet = Collections.newSetFromMap(
            new java.util.IdentityHashMap<Sdp.NoteData, Boolean>());
        targetSet.addAll(target);
        double spbMs = bpm > 0 ? 60000.0 / bpm : 500;

        for (int idx = 0; idx < sorted.size(); idx++) {
            Sdp.NoteData n = sorted.get(idx);
            if (!targetSet.contains(n)) continue;
            Sdp.NoteData prev = idx > 0 ? sorted.get(idx - 1) : null;
            Sdp.NoteData next = idx + 1 < sorted.size() ? sorted.get(idx + 1) : null;
            boolean phraseHead = prev == null
                || n.beat - (prev.beat + prev.len) >= 0.5;
            boolean phraseTail = next == null
                || next.beat - (n.beat + n.len) >= 1.0;
            boolean adjacentPrev = prev != null
                && Math.abs(prev.beat + prev.len - n.beat) < 0.001;

            // --- 歌詞 ---
            if (s.woToO && n.lyric != null)
                n.lyric = n.lyric.replace("を", "お").replace("ヲ", "オ");
            if (s.convertCv && n.lyric != null) {
                // 連続音表記「a か」→「か」（先頭の「- あ」は残す）
                String ly = n.lyric.trim();
                if (ly.length() >= 3 && ly.charAt(1) == ' '
                        && "aiueon".indexOf(ly.charAt(0)) >= 0)
                    n.lyric = ly.substring(2);
                result.suggestCvFirst = true;
            }
            if (s.headDash && phraseHead && n.lyric != null
                    && !n.lyric.startsWith("-")
                    && !n.lyric.contains(" "))
                n.lyric = "- " + n.lyric;
            if (s.writePrefix && prefixProvider != null && n.lyric != null) {
                String[] ps = prefixProvider.prefixSuffix(n.midi);
                if (ps != null) {
                    String base = n.lyric.startsWith("- ")
                        ? n.lyric.substring(2) : n.lyric;
                    String withPrefix = (ps[0] == null ? "" : ps[0]) + base
                        + (ps[1] == null ? "" : ps[1]);
                    n.lyric = n.lyric.startsWith("- ")
                        ? "- " + withPrefix : withPrefix;
                }
            }
            if (s.vowelSmooth && adjacentPrev
                    && (isVowelLyric(n.lyric) || isVowelLyric(
                        prev.lyric == null ? "" : prev.lyric.replace("- ", "")))) {
                // 母音接続をなめらかに: オーバーラップ長め＋緩やかなアタック
                n.overlapMs = 40;
                n.env.attackMs = Math.max(n.env.attackMs, 30);
            }

            // --- ピッチ点（ポルタメント時間＋ベンド点） ---
            double noteMs = n.len * spbMs;
            double port = s.pitchSpeedMs;
            if (s.shortPitch && noteMs < 500)
                port = Math.min(port, Math.max(20, noteMs * 0.4));
            n.portamentoMs = port;
            if (prev != null && adjacentPrev && prev.midi != n.midi) {
                // タイミング（ms前）をベンド点の位置に反映するアンカー点
                double ratio = Math.max(0, Math.min(0.5,
                    s.pitchTimingMs / Math.max(1, noteMs)));
                boolean hasAnchor = false;
                for (PitchCurve.BendPoint b : n.bend)
                    if (Math.abs(b.ratio - ratio) < 0.01) hasAnchor = true;
                if (!hasAnchor)
                    n.bend.add(new PitchCurve.BendPoint(ratio, 0));
                Collections.sort(n.bend,
                    new Comparator<PitchCurve.BendPoint>() {
                        public int compare(PitchCurve.BendPoint a,
                                PitchCurve.BendPoint b) {
                            return Double.compare(a.ratio, b.ratio);
                        }
                    });
            }

            // --- その他 ---
            if (s.envelopeReset) {
                n.env.attackMs = adjacentPrev ? 20 : 5;
                n.env.decayMs = 0;
                n.env.sustainPct = 100;
                n.env.releaseMs = 5;
                if (!adjacentPrev) n.overlapMs = Double.NaN;
            }
            if (s.trimAttack) {
                n.env.attackMs = 0;
                if (!Double.isNaN(n.preutteranceMs))
                    n.preutteranceMs = Math.max(0, n.preutteranceMs - 20);
            }
            if (s.setVelocity) n.velocity = s.velocity;
            if (s.setVolume) n.intensity = s.volume;
            if (s.vowelVolume) {
                double base = Double.isNaN(n.intensity) ? 100 : n.intensity;
                n.intensity = Math.round(base * vowelFactor(
                    n.lyric == null ? "" : n.lyric.replace("- ", "")));
            }
            if (s.setModulation) n.modulation = s.modulation;
            if (s.setFlags) n.flags = s.flags == null ? "" : s.flags;

            // --- ビブラート ---
            if (s.vibClear) n.vibrato.on = false;
            if (s.vibLightAll) {
                n.vibrato.on = true;
                n.vibrato.depthCents = 20;
                n.vibrato.periodMs = 175;
                n.vibrato.startPct = 40;
                n.vibrato.fadeInPct = 15;
                n.vibrato.fadeOutPct = 10;
            }
            if (s.vibLong && n.len >= 2) {
                n.vibrato.on = true;
                n.vibrato.depthCents = 35;
                n.vibrato.startPct = 25;
            }
            if (s.vibLastDeep && phraseTail && n.len >= 1) {
                n.vibrato.on = true;
                n.vibrato.depthCents = 50;
                n.vibrato.startPct = 20;
                n.vibrato.fadeInPct = 20;
            }
            result.applied++;
        }

        // --- 語尾ノート ---
        if (s.endingNote) {
            List<Sdp.NoteData> add = new ArrayList<Sdp.NoteData>();
            for (int idx = 0; idx < sorted.size(); idx++) {
                Sdp.NoteData n = sorted.get(idx);
                if (!targetSet.contains(n)) continue;
                Sdp.NoteData next = idx + 1 < sorted.size()
                    ? sorted.get(idx + 1) : null;
                double gap = next == null ? Double.MAX_VALUE
                    : next.beat - (n.beat + n.len);
                if (gap < 1.0) continue;
                if (s.endingLyric.equals(n.lyric)) continue;
                double len = Math.min(s.endingLenBeats,
                    gap == Double.MAX_VALUE ? s.endingLenBeats : gap);
                if (len < 0.1) continue;
                Sdp.NoteData tail = new Sdp.NoteData();
                tail.beat = n.beat + n.len;
                tail.len = len;
                tail.midi = n.midi;
                tail.lyric = s.endingLyric;
                tail.intensity = 70;
                tail.modulation = 0;
                add.add(tail);
            }
            notes.addAll(add);
            result.endingAdded = add.size();
            NoteOps.sortByBeat(notes);
        }
        return result;
    }
}
