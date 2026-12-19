package jp.kurowa.syndroid;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Standard MIDI File 読み書き（Android依存なし、テスト対象）。
 * 書き出しは format 0 / 480 ticks per beat、歌詞は Lyric メタイベント。
 * 読み込みはノート数の最も多いトラックを単旋律として取り込む。
 */
public class Midi {
    public static final int TICKS_PER_BEAT = 480;
    public static final String DEFAULT_LYRIC = "ら";

    // ---------------- 書き出し ----------------

    private static class Ev {
        final long tick; final int order; final byte[] data;
        Ev(long tick, int order, byte[] data) {
            this.tick = tick; this.order = order; this.data = data;
        }
    }

    public static byte[] export(Sdp.ProjectData p) {
        List<Ev> events = new ArrayList<Ev>();
        double bpm = p.bpm > 0 ? p.bpm : 120;
        int mpq = (int) Math.round(60000000.0 / bpm);
        events.add(new Ev(0, 0, new byte[]{(byte) 0xFF, 0x51, 0x03,
            (byte) (mpq >> 16), (byte) (mpq >> 8), (byte) mpq}));
        int beats = p.beatsPerBar >= 1 && p.beatsPerBar <= 32 ? p.beatsPerBar : 4;
        events.add(new Ev(0, 1, new byte[]{(byte) 0xFF, 0x58, 0x04,
            (byte) beats, 0x02, 0x18, 0x08}));
        List<Sdp.NoteData> notes = new ArrayList<Sdp.NoteData>(p.notes);
        Collections.sort(notes, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                int c = Double.compare(a.beat, b.beat);
                return c != 0 ? c : Integer.compare(b.midi, a.midi);
            }
        });
        for (Sdp.NoteData n : notes) {
            long start = Math.max(0, Math.round(n.beat * TICKS_PER_BEAT));
            long len = Math.max(1, Math.round(n.len * TICKS_PER_BEAT));
            int midi = Math.max(0, Math.min(127, n.midi));
            String lyric = n.lyric == null ? "" : n.lyric.trim();
            if (!lyric.isEmpty()) {
                byte[] text;
                try { text = lyric.getBytes("UTF-8"); }
                catch (UnsupportedEncodingException e) { text = new byte[0]; }
                ByteArrayOutputStream meta = new ByteArrayOutputStream();
                meta.write(0xFF); meta.write(0x05);
                writeVlq(meta, text.length);
                meta.write(text, 0, text.length);
                events.add(new Ev(start, 2, meta.toByteArray()));
            }
            events.add(new Ev(start, 3,
                new byte[]{(byte) 0x90, (byte) midi, 100}));
            events.add(new Ev(start + len, 1,
                new byte[]{(byte) 0x80, (byte) midi, 0}));
        }
        Collections.sort(events, new Comparator<Ev>() {
            public int compare(Ev a, Ev b) {
                int c = Long.compare(a.tick, b.tick);
                return c != 0 ? c : Integer.compare(a.order, b.order);
            }
        });
        ByteArrayOutputStream track = new ByteArrayOutputStream();
        long last = 0;
        for (Ev e : events) {
            writeVlq(track, e.tick - last);
            last = e.tick;
            track.write(e.data, 0, e.data.length);
        }
        writeVlq(track, 0);
        track.write(0xFF); track.write(0x2F); track.write(0x00);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "MThd");
        writeInt32(out, 6);
        writeInt16(out, 0);              // format 0
        writeInt16(out, 1);              // 1 track
        writeInt16(out, TICKS_PER_BEAT);
        writeAscii(out, "MTrk");
        writeInt32(out, track.size());
        byte[] tb = track.toByteArray();
        out.write(tb, 0, tb.length);
        return out.toByteArray();
    }

    private static void writeVlq(ByteArrayOutputStream out, long value) {
        if (value < 0) value = 0;
        int shift = 28;
        while (shift > 0 && ((value >> shift) & 0x7F) == 0) shift -= 7;
        for (; shift > 0; shift -= 7)
            out.write((int) ((value >> shift) & 0x7F) | 0x80);
        out.write((int) (value & 0x7F));
    }
    private static void writeAscii(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }
    private static void writeInt16(ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xFF); out.write(v & 0xFF);
    }
    private static void writeInt32(ByteArrayOutputStream out, int v) {
        out.write((v >> 24) & 0xFF); out.write((v >> 16) & 0xFF);
        out.write((v >> 8) & 0xFF); out.write(v & 0xFF);
    }

    // ---------------- 読み込み ----------------

    private static class RawNote {
        long startTick, endTick; int midi;
    }
    private static class TrackData {
        final List<RawNote> notes = new ArrayList<RawNote>();
        final Map<Long, String> lyrics = new HashMap<Long, String>();
    }

    private static class Reader {
        final byte[] b; int pos; final int end;
        Reader(byte[] b, int pos, int end) { this.b = b; this.pos = pos; this.end = end; }
        int u8() throws IOException {
            if (pos >= end) throw new IOException("Unexpected end of MIDI file");
            return b[pos++] & 0xFF;
        }
        int peek() throws IOException {
            if (pos >= end) throw new IOException("Unexpected end of MIDI file");
            return b[pos] & 0xFF;
        }
        long vlq() throws IOException {
            long v = 0;
            for (int i = 0; i < 5; i++) {
                int c = u8();
                v = (v << 7) | (c & 0x7F);
                if ((c & 0x80) == 0) return v;
            }
            throw new IOException("Invalid variable-length quantity");
        }
        void skip(long n) throws IOException {
            if (n < 0 || pos + n > end)
                throw new IOException("Unexpected end of MIDI file");
            pos += (int) n;
        }
        byte[] bytes(int n) throws IOException {
            if (n < 0 || pos + n > end)
                throw new IOException("Unexpected end of MIDI file");
            byte[] out = new byte[n];
            System.arraycopy(b, pos, out, 0, n);
            pos += n;
            return out;
        }
        String ascii(int n) throws IOException {
            byte[] raw = bytes(n);
            StringBuilder sb = new StringBuilder();
            for (byte c : raw) sb.append((char) (c & 0xFF));
            return sb.toString();
        }
        int u16() throws IOException { return (u8() << 8) | u8(); }
        long u32() throws IOException {
            return ((long) u8() << 24) | ((long) u8() << 16)
                | ((long) u8() << 8) | u8();
        }
    }

    public static boolean looksLikeMidi(byte[] bytes) {
        return bytes != null && bytes.length >= 14
            && bytes[0] == 'M' && bytes[1] == 'T'
            && bytes[2] == 'h' && bytes[3] == 'd';
    }

    public static Sdp.ProjectData parse(byte[] bytes, String name)
            throws IOException {
        if (!looksLikeMidi(bytes)) throw new IOException("Not a MIDI file");
        Reader r = new Reader(bytes, 0, bytes.length);
        r.ascii(4); // MThd
        long headerLen = r.u32();
        if (headerLen < 6 || r.pos + headerLen > bytes.length)
            throw new IOException("Invalid MIDI header");
        int format = r.u16();
        int trackCount = r.u16();
        int division = r.u16();
        r.skip(headerLen - 6);
        if (format > 2) throw new IOException("Unsupported MIDI format: " + format);
        if ((division & 0x8000) != 0)
            throw new IOException("SMPTE time division is not supported");
        if (division == 0) throw new IOException("Invalid MIDI time division");

        List<TrackData> tracks = new ArrayList<TrackData>();
        double bpm = 0;
        int beatsPerBar = 0;
        for (int t = 0; t < trackCount; t++) {
            // MTrk 以外のチャンクは読み飛ばす
            String type;
            long chunkLen;
            while (true) {
                if (r.pos + 8 > bytes.length)
                    throw new IOException("Unexpected end of MIDI file");
                type = r.ascii(4);
                chunkLen = r.u32();
                if (chunkLen > bytes.length - r.pos)
                    throw new IOException("Invalid MIDI chunk size");
                if (type.equals("MTrk")) break;
                r.skip(chunkLen);
            }
            int trackEnd = r.pos + (int) chunkLen;
            Reader tr = new Reader(bytes, r.pos, trackEnd);
            TrackData td = new TrackData();
            Map<Integer, Long> open = new HashMap<Integer, Long>();
            long tick = 0;
            int running = -1;
            while (tr.pos < trackEnd) {
                tick += tr.vlq();
                int status = tr.peek();
                if ((status & 0x80) != 0) {
                    status = tr.u8();
                    if (status < 0xF0) running = status;
                } else {
                    if (running < 0) throw new IOException("Invalid MIDI event");
                    status = running;
                }
                if (status == 0xFF) { // メタイベント
                    int metaType = tr.u8();
                    long len = tr.vlq();
                    if (len > trackEnd - tr.pos)
                        throw new IOException("Invalid MIDI meta event");
                    byte[] data = tr.bytes((int) len);
                    if (metaType == 0x51 && data.length == 3 && bpm == 0) {
                        int mpq = ((data[0] & 0xFF) << 16)
                            | ((data[1] & 0xFF) << 8) | (data[2] & 0xFF);
                        if (mpq > 0) bpm = 60000000.0 / mpq;
                    } else if (metaType == 0x58 && data.length >= 2
                            && beatsPerBar == 0) {
                        int num = data[0] & 0xFF;
                        if (num >= 1 && num <= 32) beatsPerBar = num;
                    } else if (metaType == 0x05 && data.length > 0) {
                        String lyric = decodeText(data).trim();
                        if (!lyric.isEmpty() && !td.lyrics.containsKey(tick))
                            td.lyrics.put(tick, lyric);
                    }
                } else if (status == 0xF0 || status == 0xF7) { // SysEx
                    long len = tr.vlq();
                    tr.skip(len);
                    running = -1;
                } else if (status >= 0xF1) {
                    throw new IOException("Unsupported MIDI event: " + status);
                } else {
                    int kind = status & 0xF0;
                    int d1 = tr.u8();
                    int d2 = (kind == 0xC0 || kind == 0xD0) ? 0 : tr.u8();
                    if (d1 > 127 || d2 > 127)
                        throw new IOException("Invalid MIDI data byte");
                    int key = ((status & 0x0F) << 8) | d1;
                    if (kind == 0x90 && d2 > 0) {
                        if (!open.containsKey(key)) open.put(key, tick);
                    } else if (kind == 0x80 || (kind == 0x90 && d2 == 0)) {
                        Long start = open.remove(key);
                        if (start != null && tick > start) {
                            RawNote rn = new RawNote();
                            rn.startTick = start; rn.endTick = tick;
                            rn.midi = d1;
                            td.notes.add(rn);
                        }
                    }
                }
            }
            // 閉じていないノートはトラック末尾で閉じる
            for (Map.Entry<Integer, Long> e : open.entrySet()) {
                if (tick > e.getValue()) {
                    RawNote rn = new RawNote();
                    rn.startTick = e.getValue(); rn.endTick = tick;
                    rn.midi = e.getKey() & 0xFF;
                    td.notes.add(rn);
                }
            }
            tracks.add(td);
            r.pos = trackEnd;
        }

        TrackData best = null;
        for (TrackData td : tracks)
            if (best == null || td.notes.size() > best.notes.size()) best = td;
        if (best == null || best.notes.isEmpty())
            throw new IOException("No notes in MIDI file");

        Collections.sort(best.notes, new Comparator<RawNote>() {
            public int compare(RawNote a, RawNote b) {
                int c = Long.compare(a.startTick, b.startTick);
                return c != 0 ? c : Integer.compare(b.midi, a.midi);
            }
        });

        Sdp.ProjectData p = new Sdp.ProjectData();
        p.name = name == null || name.isEmpty() ? "MIDI" : name;
        if (bpm > 0) p.bpm = Math.max(20, Math.min(400, bpm));
        if (beatsPerBar > 0) p.beatsPerBar = beatsPerBar;

        // 単旋律化: 同時開始は最高音のみ、重なりは前のノートを切り詰める
        List<RawNote> mono = new ArrayList<RawNote>();
        for (RawNote rn : best.notes) {
            if (!mono.isEmpty()) {
                RawNote prev = mono.get(mono.size() - 1);
                if (rn.startTick == prev.startTick) continue; // 和音は最高音のみ
                if (rn.startTick < prev.endTick) {
                    prev.endTick = rn.startTick;
                    if (prev.endTick <= prev.startTick)
                        mono.remove(mono.size() - 1);
                }
            }
            RawNote copy = new RawNote();
            copy.startTick = rn.startTick; copy.endTick = rn.endTick;
            copy.midi = rn.midi;
            mono.add(copy);
        }
        for (RawNote rn : mono) {
            Sdp.NoteData nd = new Sdp.NoteData();
            nd.beat = rn.startTick / (double) division;
            nd.len = Math.max(0.05, (rn.endTick - rn.startTick) / (double) division);
            nd.midi = Math.max(24, Math.min(108, rn.midi));
            String lyric = best.lyrics.get(rn.startTick);
            nd.lyric = lyric != null ? lyric : DEFAULT_LYRIC;
            p.notes.add(nd);
        }
        return p;
    }

    private static String decodeText(byte[] data) {
        try {
            String s = new String(data, "UTF-8");
            if (s.indexOf('�') < 0) return s;
        } catch (UnsupportedEncodingException ignored) {}
        try { return new String(data, "Shift_JIS"); }
        catch (UnsupportedEncodingException e) { return ""; }
    }
}
