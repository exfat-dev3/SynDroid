package jp.kurowa.syndroid;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.*;

/**
 * UST (UTAU Sequence Text) 読み込み/書き出し。Android依存なし。
 * 480tick = 1拍。Shift_JIS / UTF-8 両対応（Voicebank.decodeText）。
 * 対応: Tempo / Length / Lyric(R=休符) / NoteNum / Flags / Intensity /
 * Modulation / Velocity / Envelope / Vibrato(VBR) / PBS・PBW・PBY /
 * PreUtterance・VoiceOverlap 上書き。未知項目は読み飛ばす。
 */
public class Ust {
    public static boolean looksLikeUst(byte[] bytes) {
        if (bytes == null || bytes.length < 4) return false;
        if (bytes[0] == 'P' && bytes[1] == 'K') return false;   // ZIP (.sdp)
        String head = Voicebank.decodeText(
            Arrays.copyOf(bytes, Math.min(bytes.length, 4096)));
        return head.contains("[#") || head.contains("Lyric=")
            || head.contains("NoteNum=");
    }

    static double num(String s, double def) {
        if (s == null) return def;
        try { return Double.parseDouble(s.trim()); }
        catch (Exception e) { return def; }
    }
    static List<Double> numList(String s) {
        List<Double> out = new ArrayList<Double>();
        if (s == null) return out;
        for (String part : s.split(",", -1)) {
            part = part.trim();
            if (part.isEmpty()) { out.add(0.0); continue; }
            try { out.add(Double.parseDouble(part)); }
            catch (Exception e) { out.add(0.0); }
        }
        return out;
    }

    public static Sdp.ProjectData parse(byte[] bytes, String fallbackName)
            throws IOException {
        String text = Voicebank.decodeText(bytes);
        if (!text.contains("[#"))
            throw new IOException("UST形式ではありません / not a UST file");
        Sdp.ProjectData p = new Sdp.ProjectData();
        p.name = fallbackName != null && !fallbackName.isEmpty()
            ? fallbackName : "UST Project";
        p.bpm = 120;
        double beat = 0;
        String section = "";
        Map<String, String> cur = null;
        List<Map<String, String>> noteSections =
            new ArrayList<Map<String, String>>();
        for (String raw : text.split("\\r\\n|\\r|\\n")) {
            String line = raw.trim();
            if (line.startsWith("[#") && line.endsWith("]")) {
                section = line.substring(2, line.length() - 1);
                if (section.matches("\\d+")) {
                    cur = new LinkedHashMap<String, String>();
                    noteSections.add(cur);
                } else {
                    cur = null;
                    if (section.equalsIgnoreCase("SETTING")) cur = null;
                }
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim();
            if (section.equalsIgnoreCase("SETTING")) {
                if (key.equalsIgnoreCase("Tempo")) p.bpm = num(val, p.bpm);
                else if (key.equalsIgnoreCase("ProjectName")
                        || key.equalsIgnoreCase("Name")) {
                    if (!val.isEmpty()) p.name = val;
                }
            } else if (cur != null) {
                cur.put(key, val);
            }
        }
        double curBpm = p.bpm;
        for (Map<String, String> m : noteSections) {
            double lenTicks = num(m.get("Length"), 480);
            double lenBeats = Math.max(0.0625, lenTicks / 480.0);
            if (m.containsKey("Tempo")) {
                double t = num(m.get("Tempo"), curBpm);
                if (t > 0) {
                    if (p.notes.isEmpty() && beat == 0) p.bpm = t;
                    curBpm = t;   // 途中テンポ変更は先頭以外は近似で無視
                }
            }
            String lyric = m.get("Lyric");
            if (lyric == null) lyric = "";
            lyric = lyric.trim();
            if (!lyric.equalsIgnoreCase("R") && !lyric.isEmpty()) {
                Sdp.NoteData n = new Sdp.NoteData();
                n.beat = beat;
                n.len = lenBeats;
                n.midi = (int) Math.max(24, Math.min(108,
                    Math.round(num(m.get("NoteNum"), 60))));
                n.lyric = lyric;
                n.flags = m.containsKey("Flags") ? m.get("Flags").trim() : "";
                if (m.containsKey("Intensity"))
                    n.intensity = num(m.get("Intensity"), Double.NaN);
                if (m.containsKey("Modulation"))
                    n.modulation = num(m.get("Modulation"), Double.NaN);
                if (m.containsKey("Velocity"))
                    n.velocity = num(m.get("Velocity"), Double.NaN);
                if (m.containsKey("PreUtterance"))
                    n.preutteranceMs = num(m.get("PreUtterance"), Double.NaN);
                if (m.containsKey("VoiceOverlap"))
                    n.overlapMs = num(m.get("VoiceOverlap"), Double.NaN);
                double noteSec = lenBeats * 60.0 / curBpm;
                applyEnvelope(n, m.get("Envelope"));
                applyVibrato(n, m.get("VBR"));
                applyBend(n, m, noteSec * 1000);
                p.notes.add(n);
            }
            beat += lenBeats;
        }
        if (p.bpm <= 0) p.bpm = 120;
        return p;
    }

    /** Envelope=p1,p2,p3,v1,v2,v3,v4,%,p4,p5,v5 → ADSRへ近似 */
    static void applyEnvelope(Sdp.NoteData n, String env) {
        if (env == null) return;
        List<Double> v = numList(env);
        if (v.size() < 7) return;
        n.env.attackMs = clamp(v.get(0), 0, 500);
        n.env.decayMs = clamp(v.get(1), 0, 1000);
        n.env.releaseMs = clamp(v.get(2), 0, 1000);
        n.env.sustainPct = clamp(v.get(4), 0, 100);
        n.env.clampAll();
    }

    /** VBR=長さ%,周期ms,深さcent,フェードイン%,フェードアウト%,位相,高さ */
    static void applyVibrato(Sdp.NoteData n, String vbr) {
        if (vbr == null) return;
        List<Double> v = numList(vbr);
        if (v.size() < 3 || v.get(0) <= 0 || v.get(2) == 0) return;
        PitchCurve.Vibrato vib = n.vibrato;
        vib.on = true;
        vib.startPct = clamp(100 - v.get(0), 0, 90);
        vib.periodMs = clamp(v.get(1), 50, 500);
        vib.depthCents = clamp(Math.abs(v.get(2)), 0, 200);
        if (v.size() > 3) vib.fadeInPct = clamp(v.get(3), 0, 50);
        if (v.size() > 4) vib.fadeOutPct = clamp(v.get(4), 0, 50);
    }

    /** PBS/PBW/PBY → ベンド制御点。PBSはノート開始からの開始ms（負可） */
    static void applyBend(Sdp.NoteData n, Map<String, String> m, double noteMs) {
        if (noteMs <= 0) return;
        List<Double> pby = numList(m.get("PBY"));
        if (pby.isEmpty()) return;
        List<Double> pbw = numList(m.get("PBW"));
        double t = num(m.get("PBS"), -40);
        for (int i = 0; i < pby.size(); i++) {
            double ratio = clamp(t / noteMs, 0, 1);
            n.bend.add(new PitchCurve.BendPoint(ratio, clamp(pby.get(i), -1200, 1200)));
            double w = i < pbw.size() ? pbw.get(i) : 0;
            t += w;
        }
        // 同ratio重複を整理して昇順に
        Collections.sort(n.bend, new Comparator<PitchCurve.BendPoint>() {
            public int compare(PitchCurve.BendPoint a, PitchCurve.BendPoint b) {
                return Double.compare(a.ratio, b.ratio);
            }
        });
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** UST書き出し（Shift_JIS）。休符はノート間の隙間から生成。 */
    public static byte[] export(Sdp.ProjectData p) {
        StringBuilder sb = new StringBuilder();
        sb.append("[#VERSION]\r\nUST Version1.2\r\n");
        sb.append("[#SETTING]\r\n");
        sb.append("Tempo=").append(fmt(p.bpm)).append("\r\n");
        sb.append("Tracks=1\r\n");
        sb.append("ProjectName=").append(p.name).append("\r\n");
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(p.notes);
        Collections.sort(sorted, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        double beat = 0;
        int idx = 0;
        for (Sdp.NoteData n : sorted) {
            if (n.beat > beat + 1e-9) {
                sb.append(section(idx++));
                sb.append("Length=").append(ticks(n.beat - beat)).append("\r\n");
                sb.append("Lyric=R\r\nNoteNum=60\r\n");
                beat = n.beat;
            }
            sb.append(section(idx++));
            sb.append("Length=").append(ticks(n.len)).append("\r\n");
            sb.append("Lyric=").append(n.lyric).append("\r\n");
            sb.append("NoteNum=").append(n.midi).append("\r\n");
            if (n.flags != null && !n.flags.isEmpty())
                sb.append("Flags=").append(n.flags).append("\r\n");
            if (!Double.isNaN(n.intensity))
                sb.append("Intensity=").append(fmt(n.intensity)).append("\r\n");
            if (!Double.isNaN(n.modulation))
                sb.append("Modulation=").append(fmt(n.modulation)).append("\r\n");
            if (!Double.isNaN(n.velocity))
                sb.append("Velocity=").append(fmt(n.velocity)).append("\r\n");
            if (!Double.isNaN(n.preutteranceMs))
                sb.append("PreUtterance=").append(fmt(n.preutteranceMs)).append("\r\n");
            if (!Double.isNaN(n.overlapMs))
                sb.append("VoiceOverlap=").append(fmt(n.overlapMs)).append("\r\n");
            sb.append("Envelope=").append(fmt(n.env.attackMs)).append(",")
              .append(fmt(n.env.decayMs)).append(",")
              .append(fmt(n.env.releaseMs)).append(",0,")
              .append(fmt(n.env.sustainPct)).append(",")
              .append(fmt(n.env.sustainPct)).append(",0,%,0,0,100\r\n");
            if (n.vibrato.on) {
                PitchCurve.Vibrato v = n.vibrato;
                sb.append("VBR=").append(fmt(100 - v.startPct)).append(",")
                  .append(fmt(v.periodMs)).append(",")
                  .append(fmt(v.depthCents)).append(",")
                  .append(fmt(v.fadeInPct)).append(",")
                  .append(fmt(v.fadeOutPct)).append(",0,0\r\n");
            }
            if (!n.bend.isEmpty()) {
                double noteMs = n.len * 60.0 / p.bpm * 1000;
                List<PitchCurve.BendPoint> pts =
                    new ArrayList<PitchCurve.BendPoint>(n.bend);
                Collections.sort(pts, new Comparator<PitchCurve.BendPoint>() {
                    public int compare(PitchCurve.BendPoint a, PitchCurve.BendPoint b) {
                        return Double.compare(a.ratio, b.ratio);
                    }
                });
                sb.append("PBS=").append(fmt(pts.get(0).ratio * noteMs)).append("\r\n");
                sb.append("PBW=");
                for (int i = 0; i < pts.size(); i++) {
                    if (i > 0) sb.append(",");
                    double next = i + 1 < pts.size()
                        ? pts.get(i + 1).ratio : 1.0;
                    sb.append(fmt(Math.max(0, (next - pts.get(i).ratio) * noteMs)));
                }
                sb.append("\r\nPBY=");
                for (int i = 0; i < pts.size(); i++) {
                    if (i > 0) sb.append(",");
                    sb.append(fmt(pts.get(i).cents));
                }
                sb.append("\r\n");
            }
            beat = Math.max(beat, n.beat + n.len);
        }
        sb.append("[#TRACKEND]\r\n");
        try {
            return sb.toString().getBytes(Charset.forName("Shift_JIS"));
        } catch (Exception e) {
            return sb.toString().getBytes(Charset.forName("UTF-8"));
        }
    }
    static String section(int i) {
        return String.format(Locale.ROOT, "[#%04d]\r\n", i);
    }
    static int ticks(double beats) {
        return Math.max(1, (int) Math.round(beats * 480));
    }
    static String fmt(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v)
            : String.format(Locale.ROOT, "%.2f", v);
    }
}
