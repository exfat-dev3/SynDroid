package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * USTX（OpenUtauプロジェクト、YAML）読み込み（Android依存なし、テスト対象）。
 * voice_parts の notes（position/duration/tone/lyric、tick=480/拍）を
 * 中心に対応し、bpm・拍子・プロジェクト名・ビブラート・ピッチ点も拾う。
 * 未知の項目は安全に読み飛ばす。
 */
public class Ustx {
    public static boolean looksLikeUstx(byte[] bytes) {
        String head = new String(bytes, 0, Math.min(bytes.length, 4096),
            Charset.forName("UTF-8"));
        return head.contains("voice_parts:") || head.contains("ustx_version")
            || (head.contains("tracks:") && head.contains("notes:"));
    }

    public static Sdp.ProjectData parse(byte[] bytes, String fallbackName)
            throws IOException {
        String text = new String(bytes, Charset.forName("UTF-8"));
        return parseText(text, fallbackName);
    }

    public static Sdp.ProjectData parseText(String text, String fallbackName)
            throws IOException {
        Sdp.ProjectData p = new Sdp.ProjectData();
        p.name = fallbackName != null && !fallbackName.isEmpty()
            ? fallbackName : "Untitled";
        p.bpm = 120;
        p.beatsPerBar = 4;
        String[] lines = text.split("\r?\n");
        boolean inVoiceParts = false;
        boolean inNotes = false;
        int voicePartsIndent = -1;
        int notesIndent = -1;
        double partPosition = 0;
        Sdp.NoteData cur = null;
        boolean inPitch = false;
        boolean inVibrato = false;
        int pitchIndent = -1, vibratoIndent = -1;
        List<double[]> pitchPoints = new ArrayList<double[]>();
        for (String raw : lines) {
            if (raw.trim().isEmpty() || raw.trim().startsWith("#")) continue;
            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ')
                indent++;
            String line = raw.trim();
            boolean listItem = line.startsWith("- ");
            String content = listItem ? line.substring(2).trim() : line;
            int colon = content.indexOf(':');
            String key = colon >= 0 ? content.substring(0, colon).trim() : "";
            String value = colon >= 0
                ? unquote(content.substring(colon + 1).trim()) : "";

            if (!inVoiceParts) {
                if (key.equals("name") && indent == 0 && !value.isEmpty())
                    p.name = value;
                else if (key.equals("bpm"))
                    p.bpm = num(value, p.bpm);
                else if (key.equals("beat_per_bar")
                        || key.equals("beats_per_bar"))
                    p.beatsPerBar = (int) num(value, p.beatsPerBar);
                else if (key.equals("voice_parts")) {
                    inVoiceParts = true;
                    voicePartsIndent = indent;
                }
                continue;
            }
            // voice_parts の中
            if (indent <= voicePartsIndent && !listItem
                    && !key.equals("voice_parts")) {
                // 次のトップレベルセクションへ
                if (cur != null) { finishNote(p, cur, pitchPoints); cur = null; }
                inVoiceParts = false;
                inNotes = false;
                if (key.equals("bpm")) p.bpm = num(value, p.bpm);
                continue;
            }
            if (key.equals("notes") && value.isEmpty()) {
                inNotes = true;
                notesIndent = indent;
                continue;
            }
            if (!inNotes) {
                if (key.equals("position"))
                    partPosition = num(value, 0);
                continue;
            }
            // notes の中
            if (indent <= notesIndent && !listItem) {
                if (cur != null) { finishNote(p, cur, pitchPoints); cur = null; }
                inNotes = false;
                if (key.equals("position")) partPosition = num(value, 0);
                continue;
            }
            if (listItem && indent <= notesIndent + 2
                    && (key.equals("position") || key.isEmpty())) {
                if (cur != null) finishNote(p, cur, pitchPoints);
                cur = new Sdp.NoteData();
                pitchPoints = new ArrayList<double[]>();
                inPitch = false; inVibrato = false;
                if (key.equals("position"))
                    cur.beat = (partPosition + num(value, 0)) / 480.0;
                continue;
            }
            if (cur == null) continue;
            if (key.equals("pitch") && value.isEmpty()) {
                inPitch = true; inVibrato = false; pitchIndent = indent;
                continue;
            }
            if (key.equals("vibrato") && value.isEmpty()) {
                inVibrato = true; inPitch = false; vibratoIndent = indent;
                continue;
            }
            if (inPitch && indent > pitchIndent) {
                // pitch: data: [{x: .., y: ..}, ...] 形式と
                // - x: .. / y: .. 形式の両方を拾う
                if (key.equals("data")) {
                    parsePitchData(value, pitchPoints);
                } else if (key.equals("x")) {
                    pitchPoints.add(new double[]{num(value, 0), 0});
                } else if (key.equals("y") && !pitchPoints.isEmpty()) {
                    pitchPoints.get(pitchPoints.size() - 1)[1] = num(value, 0);
                }
                continue;
            }
            if (inVibrato && indent > vibratoIndent) {
                if (key.equals("length"))
                    cur.vibrato.on = num(value, 0) > 0;
                else if (key.equals("depth"))
                    cur.vibrato.depthCents = num(value, 25);
                else if (key.equals("period"))
                    cur.vibrato.periodMs = num(value, 175);
                else if (key.equals("in"))
                    cur.vibrato.fadeInPct = num(value, 10);
                else if (key.equals("out"))
                    cur.vibrato.fadeOutPct = num(value, 10);
                continue;
            }
            inPitch = false; inVibrato = false;
            if (key.equals("position"))
                cur.beat = (partPosition + num(value, 0)) / 480.0;
            else if (key.equals("duration"))
                cur.len = Math.max(0.0625, num(value, 480) / 480.0);
            else if (key.equals("tone"))
                cur.midi = (int) Math.max(24, Math.min(108, num(value, 60)));
            else if (key.equals("lyric"))
                cur.lyric = value.isEmpty() ? "あ" : value;
        }
        if (cur != null) finishNote(p, cur, pitchPoints);
        if (p.beatsPerBar < 1 || p.beatsPerBar > 16) p.beatsPerBar = 4;
        if (p.bpm <= 0 || p.bpm > 400) p.bpm = 120;
        Collections.sort(p.notes, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        // 単旋律化: 重なるノートは後勝ちで前を切る
        List<Sdp.NoteData> mono = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : p.notes) {
            if ("R".equals(n.lyric) || "r".equals(n.lyric)) continue;
            if (!mono.isEmpty()) {
                Sdp.NoteData prev = mono.get(mono.size() - 1);
                if (prev.beat + prev.len > n.beat) {
                    prev.len = n.beat - prev.beat;
                    if (prev.len < 0.0625) mono.remove(mono.size() - 1);
                }
            }
            mono.add(n);
        }
        p.notes.clear();
        p.notes.addAll(mono);
        if (p.notes.isEmpty())
            throw new IOException("USTXにノートが見つかりませんでした");
        return p;
    }

    static void finishNote(Sdp.ProjectData p, Sdp.NoteData cur,
            List<double[]> pitchPoints) {
        if (cur.lyric == null || cur.lyric.isEmpty()) cur.lyric = "あ";
        // ピッチ点: x=ノート開始からのtick、y=cent（近似で ratio へ）
        double lenTicks = cur.len * 480;
        for (double[] pt : pitchPoints) {
            double ratio = lenTicks > 0 ? pt[0] / lenTicks : 0;
            if (ratio < -0.5 || ratio > 1.5) continue;
            cur.bend.add(new PitchCurve.BendPoint(
                Math.max(0, Math.min(1, ratio)), pt[1]));
        }
        p.notes.add(cur);
    }
    static void parsePitchData(String value, List<double[]> out) {
        // [{x: -40, y: 0, shape: io}, {x: 40, y: 0}] 形式
        int i = 0;
        while (i < value.length()) {
            int xIdx = value.indexOf("x:", i);
            if (xIdx < 0) break;
            int yIdx = value.indexOf("y:", xIdx);
            if (yIdx < 0) break;
            double x = num(extractNum(value, xIdx + 2), 0);
            double y = num(extractNum(value, yIdx + 2), 0);
            out.add(new double[]{x, y});
            i = yIdx + 2;
        }
    }
    static String extractNum(String s, int from) {
        int i = from;
        while (i < s.length() && (s.charAt(i) == ' ')) i++;
        int start = i;
        while (i < s.length()
                && "-+0123456789.".indexOf(s.charAt(i)) >= 0) i++;
        return s.substring(start, i);
    }
    static double num(String s, double def) {
        try { return Double.parseDouble(s.trim()); }
        catch (Exception e) { return def; }
    }
    static String unquote(String s) {
        if (s.length() >= 2
                && ((s.startsWith("'") && s.endsWith("'"))
                    || (s.startsWith("\"") && s.endsWith("\""))))
            return s.substring(1, s.length() - 1);
        return s;
    }
}
