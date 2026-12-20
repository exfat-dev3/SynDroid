package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.*;

/**
 * .sdpj プロジェクトファイル: ZIPパッケージ（project.json 必須）。
 * 形式の詳細は SDP_FORMAT.md。Android依存なし（デスクトップテスト対象）。
 */
public class Sdp {
    public static class NoteData {
        public double beat, len = 1;
        public int midi = 60;
        public String lyric = "あ", flags = "";
        public final List<PitchCurve.BendPoint> bend =
            new ArrayList<PitchCurve.BendPoint>();
        public final PitchCurve.Vibrato vibrato = new PitchCurve.Vibrato();
        // NaN = エンジン/プロジェクト設定のまま
        public double intensity = Double.NaN, modulation = Double.NaN;
        public double velocity = Double.NaN, portamentoMs = Double.NaN;
        public double preutteranceMs = Double.NaN, overlapMs = Double.NaN; // UST上書き
        public final Envelope.Env env = new Envelope.Env();
    }

    public static class ProjectData {
        public int formatVersion = 1;
        public String name = "Untitled";
        public double bpm = 120;
        public int beatsPerBar = 4;
        public String singerId = "builtin", singerName = "";
        public String engineId = Sde.BUILTIN_ID;
        // .sdpj由来でシンガー/エンジンが明示されているか。MIDI/UST/USTX
        // 読み込みでは false のままとなり、現在のシンガーを維持する
        // （勝手に内蔵ボイスへ切り替えないため）。
        public boolean singerSpecified = false;
        public boolean engineSpecified = false;
        public double portamentoMs = 50;
        public String aliasMode = Voicebank.ResolveMode.VCV_FIRST.id;
        public String author = "", comment = "", genre = ""; // メタデータ
        public final List<NoteData> notes = new ArrayList<NoteData>();
    }

    public static byte[] toZip(ProjectData p) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        zos.putNextEntry(new ZipEntry("project.json"));
        zos.write(toJson(p).getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("README.txt"));
        zos.write((p.name + "\n\nSynDroid project (.sdpj)\n")
            .getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    static String num(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "null";
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
    static void field(StringBuilder sb, String indent, String k, String v, boolean comma) {
        sb.append(indent).append('"').append(k).append("\": \"")
          .append(Sde.esc(v == null ? "" : v)).append(comma ? "\",\n" : "\"\n");
    }
    static void numField(StringBuilder sb, String indent, String k, double v, boolean comma) {
        sb.append(indent).append('"').append(k).append("\": ").append(num(v))
          .append(comma ? ",\n" : "\n");
    }

    public static String toJson(ProjectData p) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"formatVersion\": 1,\n");
        field(sb, "  ", "name", p.name, true);
        numField(sb, "  ", "bpm", p.bpm, true);
        numField(sb, "  ", "beatsPerBar", p.beatsPerBar, true);
        field(sb, "  ", "singerId", p.singerId, true);
        field(sb, "  ", "singerName", p.singerName, true);
        field(sb, "  ", "engineId", p.engineId, true);
        numField(sb, "  ", "portamentoMs", p.portamentoMs, true);
        field(sb, "  ", "aliasMode", p.aliasMode, true);
        field(sb, "  ", "author", p.author, true);
        field(sb, "  ", "comment", p.comment, true);
        field(sb, "  ", "genre", p.genre, true);
        sb.append("  \"notes\": [\n");
        for (int i = 0; i < p.notes.size(); i++) {
            NoteData n = p.notes.get(i);
            sb.append("    {\n");
            numField(sb, "      ", "beat", n.beat, true);
            numField(sb, "      ", "len", n.len, true);
            numField(sb, "      ", "midi", n.midi, true);
            field(sb, "      ", "lyric", n.lyric, true);
            field(sb, "      ", "flags", n.flags, true);
            numField(sb, "      ", "intensity", n.intensity, true);
            numField(sb, "      ", "modulation", n.modulation, true);
            numField(sb, "      ", "velocity", n.velocity, true);
            numField(sb, "      ", "portamentoMs", n.portamentoMs, true);
            numField(sb, "      ", "preutteranceMs", n.preutteranceMs, true);
            numField(sb, "      ", "overlapMs", n.overlapMs, true);
            sb.append("      \"envelope\": {");
            sb.append("\"attackMs\": ").append(num(n.env.attackMs));
            sb.append(", \"decayMs\": ").append(num(n.env.decayMs));
            sb.append(", \"sustainPct\": ").append(num(n.env.sustainPct));
            sb.append(", \"releaseMs\": ").append(num(n.env.releaseMs));
            sb.append("},\n");
            sb.append("      \"bend\": [");
            for (int j = 0; j < n.bend.size(); j++) {
                PitchCurve.BendPoint b = n.bend.get(j);
                if (j > 0) sb.append(", ");
                sb.append("[").append(num(b.ratio)).append(", ")
                  .append(num(b.cents)).append("]");
            }
            sb.append("],\n");
            PitchCurve.Vibrato v = n.vibrato;
            sb.append("      \"vibrato\": {");
            sb.append("\"on\": ").append(v.on);
            sb.append(", \"depthCents\": ").append(num(v.depthCents));
            sb.append(", \"periodMs\": ").append(num(v.periodMs));
            sb.append(", \"startPct\": ").append(num(v.startPct));
            sb.append(", \"fadeInPct\": ").append(num(v.fadeInPct));
            sb.append(", \"fadeOutPct\": ").append(num(v.fadeOutPct));
            sb.append("}\n");
            sb.append("    }").append(i + 1 < p.notes.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    public static ProjectData parse(byte[] zipBytes) throws IOException {
        String json = Sde.readZipJson(zipBytes, "project.json",
            32 * 1024 * 1024);
        if (json == null) throw new IOException("project.json がありません");
        Object root = new Sde.JsonParser(json).parse();
        if (!(root instanceof Map)) throw new IOException("project.json の形式が不正です");
        Map<?, ?> m = (Map<?, ?>) root;
        ProjectData p = new ProjectData();
        p.formatVersion = (int) Sde.num(m.get("formatVersion"), 0);
        if (p.formatVersion != 1)
            throw new IOException("未対応の formatVersion: " + p.formatVersion);
        p.name = Sde.str(m.get("name"));
        if (p.name.isEmpty()) p.name = "Untitled";
        p.bpm = Math.max(20, Math.min(400, Sde.num(m.get("bpm"), 120)));
        p.beatsPerBar = (int) Sde.num(m.get("beatsPerBar"), 4);
        if (p.beatsPerBar < 1 || p.beatsPerBar > 16) p.beatsPerBar = 4;
        p.singerId = Sde.str(m.get("singerId"));
        p.singerSpecified = m.containsKey("singerId")
            || m.containsKey("singerName");
        if (p.singerId.isEmpty()) p.singerId = "builtin";
        p.singerName = Sde.str(m.get("singerName"));
        p.engineId = Sde.str(m.get("engineId"));
        p.engineSpecified = m.containsKey("engineId");
        if (p.engineId.isEmpty()) p.engineId = Sde.BUILTIN_ID;
        p.portamentoMs = Math.max(0,
            Math.min(1000, Sde.num(m.get("portamentoMs"), 50)));
        p.aliasMode = Voicebank.ResolveMode.fromId(Sde.str(m.get("aliasMode"))).id;
        p.author = Sde.str(m.get("author"));
        p.comment = Sde.str(m.get("comment"));
        p.genre = Sde.str(m.get("genre"));
        Object notesObj = m.get("notes");
        if (notesObj instanceof List) {
            if (((List<?>) notesObj).size() > 100000)
                throw new IOException("ノートが多すぎます");
            for (Object o : (List<?>) notesObj) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> nm = (Map<?, ?>) o;
                NoteData n = new NoteData();
                n.beat = Math.max(0,
                    Math.min(1000000, Sde.num(nm.get("beat"), 0)));
                n.len = Math.max(0.25,
                    Math.min(100000, Sde.num(nm.get("len"), 1)));
                n.midi = (int) Math.max(24, Math.min(108, Sde.num(nm.get("midi"), 60)));
                n.lyric = Sde.str(nm.get("lyric"));
                if (n.lyric.length() > 200) n.lyric = n.lyric.substring(0, 200);
                if (n.lyric.isEmpty()) n.lyric = "あ";
                n.flags = Sde.str(nm.get("flags"));
                if (n.flags.length() > 200) n.flags = n.flags.substring(0, 200);
                n.intensity = Sde.num(nm.get("intensity"), Double.NaN);
                n.modulation = Sde.num(nm.get("modulation"), Double.NaN);
                n.velocity = Sde.num(nm.get("velocity"), Double.NaN);
                n.portamentoMs = Sde.num(nm.get("portamentoMs"), Double.NaN);
                n.preutteranceMs = Sde.num(nm.get("preutteranceMs"), Double.NaN);
                n.overlapMs = Sde.num(nm.get("overlapMs"), Double.NaN);
                Object envObj = nm.get("envelope");
                if (envObj instanceof Map) {
                    Map<?, ?> em = (Map<?, ?>) envObj;
                    n.env.attackMs = Sde.num(em.get("attackMs"), n.env.attackMs);
                    n.env.decayMs = Sde.num(em.get("decayMs"), n.env.decayMs);
                    n.env.sustainPct = Sde.num(em.get("sustainPct"), n.env.sustainPct);
                    n.env.releaseMs = Sde.num(em.get("releaseMs"), n.env.releaseMs);
                    n.env.clampAll();
                }
                Object bendObj = nm.get("bend");
                if (bendObj instanceof List) {
                    int bendCount = 0;
                    for (Object bo : (List<?>) bendObj) {
                        if (++bendCount > 10000) break;
                        if (bo instanceof List) {
                            List<?> pair = (List<?>) bo;
                            if (pair.size() >= 2) n.bend.add(new PitchCurve.BendPoint(
                                Math.max(0, Math.min(1, Sde.num(pair.get(0), 0))),
                                Math.max(-2400, Math.min(2400,
                                    Sde.num(pair.get(1), 0)))));
                        }
                    }
                }
                Object vibObj = nm.get("vibrato");
                if (vibObj instanceof Map) {
                    Map<?, ?> vm = (Map<?, ?>) vibObj;
                    PitchCurve.Vibrato v = n.vibrato;
                    v.on = Boolean.TRUE.equals(vm.get("on"));
                    v.depthCents = Math.max(0, Math.min(1200,
                        Sde.num(vm.get("depthCents"), v.depthCents)));
                    v.periodMs = Math.max(10, Math.min(2000,
                        Sde.num(vm.get("periodMs"), v.periodMs)));
                    v.startPct = Math.max(0, Math.min(100,
                        Sde.num(vm.get("startPct"), v.startPct)));
                    v.fadeInPct = Math.max(0, Math.min(100,
                        Sde.num(vm.get("fadeInPct"), v.fadeInPct)));
                    v.fadeOutPct = Math.max(0, Math.min(100,
                        Sde.num(vm.get("fadeOutPct"), v.fadeOutPct)));
                }
                p.notes.add(n);
            }
        }
        Collections.sort(p.notes, new Comparator<NoteData>() {
            public int compare(NoteData a, NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        return p;
    }
}
