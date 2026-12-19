package jp.kurowa.syndroid;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** UTAU音源（ZIP）の読み込み: oto.ini / character.txt / prefix.map / WAV / frq */
public class Voicebank {
    public String name = "音源";
    public final Map<String, Oto> byAlias = new LinkedHashMap<String, Oto>();
    // 遅延読み込み: ZIPはファイルのまま保持し、WAV/frqは必要時にだけ読む。
    // 全WAVをメモリ保持すると大きな音源（75MB級）でOOMクラッシュするため。
    File zipSource;
    SjisZip zip;
    final Map<String, SjisZip.Entry> entryNames = new HashMap<String, SjisZip.Entry>(); // 小文字パス→エントリ
    final List<String[]> prefixMap = new ArrayList<String[]>(); // [音名, prefix, suffix]
    static final int CACHE_MAX = 32;
    final Map<String, double[]> wavCache = lruCache();
    final Map<String, FaveEngine.Frq> frqCache = lruCache();
    static <K, V> Map<K, V> lruCache() {
        return new LinkedHashMap<K, V>(16, 0.75f, true) {
            protected boolean removeEldestEntry(Map.Entry<K, V> e) {
                return size() > CACHE_MAX;
            }
        };
    }
    /** テスト/デバッグ用: 現在キャッシュしているWAV数 */
    public synchronized int wavCacheSize() { return wavCache.size(); }
    public synchronized void close() {
        if (zip != null) { zip.close(); zip = null; }
    }

    public static class Oto {
        public String file, alias, dir;
        public double left, consonant, right, preutterance, overlap;
    }

    public int aliasCount() { return byAlias.size(); }

    /**
     * 歌詞候補一覧。エイリアスを歌詞として使える形に正規化して重複除去する。
     * 単独音「- あ」→「あ」、連続音「a い」→「い」、音程サフィックス「あ_C4」→「あ」。
     */
    public List<String> lyricCandidates() {
        LinkedHashSet<String> set = new LinkedHashSet<String>();
        for (String alias : byAlias.keySet()) {
            String c = normalizeLyric(alias);
            if (!c.isEmpty()) set.add(c);
        }
        return new ArrayList<String>(set);
    }
    public static String normalizeLyric(String alias) {
        if (alias == null) return "";
        String a = alias.trim();
        int sp = a.lastIndexOf(' ');
        if (sp >= 0) a = a.substring(sp + 1).trim();
        a = a.replaceAll("^[\\-_]+", "");
        a = a.replaceAll("_?[A-G][#b]?[0-9]$", "");
        a = a.replaceAll("[0-9]+$", "");
        return a.trim();
    }

    /**
     * 音源ZIPを開く。oto.ini / character.txt / prefix.map の解析だけ行い、
     * WAVは読み込まない（segment() で必要時に都度デコードする）。
     */
    public static Voicebank loadZip(File zipFile) throws IOException {
        Voicebank vb = new Voicebank();
        vb.zipSource = zipFile;
        // Shift_JISファイル名ZIP（テト等）対応の自前リーダー。壊れたZIPはここで例外
        vb.zip = new SjisZip(zipFile);
        try {
            List<String> otoPaths = new ArrayList<String>();
            String characterPath = null, characterYamlPath = null;
            List<String> prefixPaths = new ArrayList<String>();
            for (SjisZip.Entry e : vb.zip.entries) {
                if (e.isDirectory()) continue;
                String path = e.name;
                String lower = path.toLowerCase(Locale.ROOT);
                if (!vb.entryNames.containsKey(lower)) vb.entryNames.put(lower, e);
                String base = lower.substring(lower.lastIndexOf('/') + 1);
                if (base.equals("oto.ini")) otoPaths.add(path);
                else if (base.equals("character.txt") && characterPath == null) characterPath = path;
                else if (base.equals("character.yaml") && characterYamlPath == null) characterYamlPath = path;
                else if (base.equals("prefix.map")) prefixPaths.add(path);
            }
            if (otoPaths.isEmpty()) throw new IOException("oto.ini が見つかりません（UTAU音源ZIPではないようです）"
                + " / oto.ini not found (not a UTAU voicebank ZIP?)");
            for (String otoPath : otoPaths) {
                String dir = otoPath.contains("/") ? otoPath.substring(0, otoPath.lastIndexOf('/') + 1) : "";
                String text = decodeText(vb.readEntry(otoPath, 8 * 1024 * 1024));
                for (String line : text.split("\r\n|\r|\n")) {
                    Oto o = parseOtoLine(line, dir);
                    if (o != null && !vb.byAlias.containsKey(o.alias)) vb.byAlias.put(o.alias, o);
                }
            }
            if (vb.byAlias.isEmpty()) throw new IOException("oto.ini にエイリアスがありません"
                + " / no aliases in oto.ini");
            if (characterPath != null) {
                String text = decodeText(vb.readEntry(characterPath, 1024 * 1024));
                for (String line : text.split("\r\n|\r|\n")) {
                    if (line.startsWith("name=")) { vb.name = line.substring(5).trim(); break; }
                }
            }
            if (characterPath == null && characterYamlPath != null) {
                // OpenUtau形式: character.yaml の name: を拾う（無くても落ちない）
                String text = decodeText(vb.readEntry(characterYamlPath, 1024 * 1024));
                for (String line : text.split("\r\n|\r|\n")) {
                    String t = line.trim();
                    if (t.startsWith("name:")) {
                        vb.name = t.substring(5).trim()
                            .replaceAll("^['\"]|['\"]$", "");
                        break;
                    }
                }
            }
            for (String prefixPath : prefixPaths) {
                String text = decodeText(vb.readEntry(prefixPath, 1024 * 1024));
                for (String line : text.split("\r\n|\r|\n")) {
                    String[] parts = line.split("\t", -1);
                    if (parts.length >= 3 && vb.prefixSuffixByName(parts[0].trim()) == null)
                        vb.prefixMap.add(new String[]{parts[0].trim(), parts[1], parts[2]});
                }
            }
            return vb;
        } catch (IOException | RuntimeException e) {
            vb.close();
            throw e;
        }
    }

    /** ZIPエントリを上限付きで読む。無ければ null、上限超過は例外。 */
    synchronized byte[] readEntry(String path, int maxBytes) throws IOException {
        if (zip == null) throw new IOException("音源が閉じています / voicebank is closed");
        SjisZip.Entry e = entryNames.get(path.toLowerCase(Locale.ROOT));
        if (e == null) return null;
        return zip.read(e, maxBytes);
    }

    static Oto parseOtoLine(String line, String dir) {
        int eq = line.indexOf('=');
        if (eq < 0) return null;
        String file = line.substring(0, eq).trim();
        String[] p = line.substring(eq + 1).split(",", -1);
        if (p.length < 6) return null;
        Oto o = new Oto();
        o.file = file; o.dir = dir;
        o.alias = p[0].trim().isEmpty()
            ? file.replaceAll("(?i)\\.wav$", "") : p[0].trim();
        o.left = num(p[1]); o.consonant = num(p[2]); o.right = num(p[3]);
        o.preutterance = num(p[4]); o.overlap = num(p[5]);
        return o;
    }
    static double num(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return 0; }
    }

    /** UTF-8として厳密に読めればUTF-8、だめならShift_JIS */
    public static String decodeText(byte[] bytes) {
        if (bytes == null) return "";
        if (bytes.length >= 3 && (bytes[0]&0xFF)==0xEF && (bytes[1]&0xFF)==0xBB && (bytes[2]&0xFF)==0xBF)
            return new String(bytes, 3, bytes.length - 3, Charset.forName("UTF-8"));
        try {
            return Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("Shift_JIS"));
        }
    }

    static final String[] NOTE_NAMES = {"C","C#","D","D#","E","F","F#","G","G#","A","A#","B"};
    public static String noteName(int midi) {
        return NOTE_NAMES[((midi % 12) + 12) % 12] + (midi / 12 - 1);
    }

    /** エイリアス解決モード（連続音⇄単独音） */
    public enum ResolveMode {
        VCV_FIRST("vcv-first"),   // 連続音優先（無ければ単独音）
        CV_FIRST("cv-first"),     // 単独音優先（無ければ連続音）
        VCV_ONLY("vcv-only"),     // 連続音のみ（フォールバックなし）
        CV_ONLY("cv-only");       // 単独音のみ（フォールバックなし）
        public final String id;
        ResolveMode(String id) { this.id = id; }
        public static ResolveMode fromId(String id) {
            for (ResolveMode m : values()) if (m.id.equals(id)) return m;
            return VCV_FIRST;
        }
        public boolean isOnly() { return this == VCV_ONLY || this == CV_ONLY; }
    }

    /** 連続音優先でエイリアス解決（従来動作）。prefix.map も試す。 */
    public Oto resolve(String lyric, int midi, String prevVowel) {
        return resolve(lyric, midi, prevVowel, ResolveMode.VCV_FIRST);
    }

    /**
     * モードに応じたエイリアス解決。
     * 連続音候補: 前母音あり「a い」、先頭（前母音なし）は「- あ」（連続音の開始形）。
     * 単独音候補: 「- あ」「あ」。prefix.map の音域別候補は各候補の前に試す。
     */
    public Oto resolve(String lyric, int midi, String prevVowel, ResolveMode mode) {
        if (mode == null) mode = ResolveMode.VCV_FIRST;
        List<String> vcv = new ArrayList<String>();
        if (prevVowel != null && !prevVowel.isEmpty())
            vcv.add(prevVowel + " " + lyric);
        else
            vcv.add("- " + lyric);
        List<String> cv = new ArrayList<String>();
        cv.add("- " + lyric);
        cv.add(lyric);
        List<String> candidates = new ArrayList<String>();
        // 歌詞に空白が含まれる場合はエイリアス直接指定として最優先
        if (lyric != null && lyric.contains(" ")) candidates.add(lyric);
        switch (mode) {
            case VCV_FIRST: candidates.addAll(vcv); candidates.addAll(cv); break;
            case CV_FIRST:  candidates.addAll(cv);  candidates.addAll(vcv); break;
            case VCV_ONLY:  candidates.addAll(vcv); break;
            case CV_ONLY:   candidates.addAll(cv);  break;
        }
        String[] ps = prefixSuffix(midi);
        LinkedHashSet<String> tried = new LinkedHashSet<String>();
        for (String c : candidates) {
            if (ps != null) {
                String withPs = ps[0] + c + ps[1];
                if (tried.add(withPs)) {
                    Oto o = byAlias.get(withPs);
                    if (o != null) return o;
                }
            }
            if (tried.add(c)) {
                Oto o = byAlias.get(c);
                if (o != null) return o;
            }
        }
        return null;
    }
    String[] prefixSuffix(int midi) { return prefixSuffixByName(noteName(midi)); }
    String[] prefixSuffixByName(String nn) {
        for (String[] row : prefixMap) if (row[0].equals(nn)) return new String[]{row[1], row[2]};
        return null;
    }

    /** 歌詞の母音（連続音の接続用） */
    public static String vowelOf(String lyric) {
        if (lyric == null || lyric.isEmpty()) return "";
        String last = lyric.substring(lyric.length() - 1);
        if ("あかさたなはまやらわがざだばぱぁゃ".contains(last)) return "a";
        if ("いきしちにひみりぎじぢびぴぃ".contains(last)) return "i";
        if ("うくすつぬふむゆるぐずづぶぷぅゅゔ".contains(last)) return "u";
        if ("えけせてねへめれげぜでべぺぇ".contains(last)) return "e";
        if ("おこそとのほもよろをごぞどぼぽぉょ".contains(last)) return "o";
        if (last.equals("ん")) return "n";
        if (last.equals("っ")) return "";
        return "a";
    }

    /** oto の offset〜cutoff 区間（44100Hz）と frq を返す。WAV/frqはここで初めて読む。 */
    public synchronized Segment segment(Oto o) throws IOException {
        String wavPath = o.dir + o.file;
        double[] wav = wavCache.get(wavPath);
        if (wav == null) {
            byte[] bytes = readEntry(wavPath, 64 * 1024 * 1024);
            if (bytes == null) throw new IOException("WAVがありません: " + o.file + " / WAV not found");
            wav = decodeWav(bytes);
            wavCache.put(wavPath, wav);
        }
        double durMs = wav.length * 1000.0 / FaveEngine.SR;
        double startMs = Math.max(0, o.left);
        double endMs = o.right < 0 ? startMs + Math.abs(o.right) : durMs - o.right;
        endMs = Math.min(durMs, Math.max(startMs + 10, endMs));
        int start = (int)(startMs / 1000 * FaveEngine.SR);
        int end = Math.min(wav.length, (int)(endMs / 1000 * FaveEngine.SR));
        double[] seg = Arrays.copyOfRange(wav, start, Math.max(start + 1, end));
        FaveEngine.Frq frq = frqCache.get(wavPath);
        if (frq == null && !frqCache.containsKey(wavPath)) {
            String frqPath = wavPath.replaceAll("(?i)\\.wav$", "_wav.frq");
            byte[] fb = readEntry(frqPath, 16 * 1024 * 1024);
            if (fb == null) fb = readEntry(wavPath.replaceAll("(?i)\\.wav$", ".frq"), 16 * 1024 * 1024);
            frq = fb != null ? FaveEngine.parseFrq(fb) : null;
            frqCache.put(wavPath, frq);
        }
        FaveEngine.Frq sliced = frq != null
            ? FaveEngine.sliceFrq(frq, startMs, endMs - startMs) : null;
        return new Segment(seg, sliced, Math.max(0, o.consonant));
    }
    public static class Segment {
        public double[] samples; public FaveEngine.Frq frq; public double fixedMs;
        Segment(double[] s, FaveEngine.Frq f, double fx) { samples=s; frq=f; fixedMs=fx; }
    }

    /** WAVデコード: PCM 8/16/24/32・float32/64、モノ/ステレオ→44100Hzモノラル */
    public static double[] decodeWav(byte[] b) throws IOException {
        if (b.length < 44 || !(b[0]=='R'&&b[1]=='I'&&b[2]=='F'&&b[3]=='F'))
            throw new IOException("WAV形式ではありません / not a WAV file");
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int format = 1, channels = 1, sampleRate = 44100, bits = 16;
        int dataOff = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, Charset.forName("US-ASCII"));
            int size = bb.getInt(pos + 4);
            if (id.equals("fmt ")) {
                format = bb.getShort(pos + 8) & 0xFFFF;
                channels = Math.max(1, bb.getShort(pos + 10) & 0xFFFF);
                sampleRate = bb.getInt(pos + 12);
                bits = bb.getShort(pos + 22) & 0xFFFF;
                if (format == 0xFFFE && size >= 40) format = bb.getShort(pos + 32) & 0xFFFF;
            } else if (id.equals("data")) {
                dataOff = pos + 8; dataLen = Math.min(size, b.length - dataOff);
                break;
            }
            pos += 8 + size + (size % 2);
        }
        if (dataOff < 0) throw new IOException("WAVのdataチャンクがありません / no data chunk in WAV");
        int bytesPer = Math.max(1, bits / 8);
        int frames = dataLen / (bytesPer * channels);
        double[] out = new double[frames];
        for (int i = 0; i < frames; i++) {
            double sum = 0;
            for (int ch = 0; ch < channels; ch++) {
                int off = dataOff + (i * channels + ch) * bytesPer;
                double v;
                if (format == 3) { // float
                    v = bits == 64 ? bb.getDouble(off) : bb.getFloat(off);
                } else if (bits == 8) {
                    v = ((b[off] & 0xFF) - 128) / 128.0;
                } else if (bits == 16) {
                    v = bb.getShort(off) / 32768.0;
                } else if (bits == 24) {
                    int x = (b[off]&0xFF) | ((b[off+1]&0xFF)<<8) | (b[off+2]<<16);
                    v = x / 8388608.0;
                } else if (bits == 32) {
                    v = bb.getInt(off) / 2147483648.0;
                } else v = 0;
                sum += v;
            }
            out[i] = sum / channels;
        }
        return FaveEngine.resampleCubic(out, sampleRate, FaveEngine.SR);
    }

    /** WAVデコード（ステレオ保持）: {L, R} 44100Hz。モノラルは両ch同じ */
    public static double[][] decodeWavStereo(byte[] b) throws IOException {
        if (b.length < 44 || !(b[0]=='R'&&b[1]=='I'&&b[2]=='F'&&b[3]=='F'))
            throw new IOException("WAV形式ではありません / not a WAV file");
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int format = 1, channels = 1, sampleRate = 44100, bits = 16;
        int dataOff = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, Charset.forName("US-ASCII"));
            int size = bb.getInt(pos + 4);
            if (id.equals("fmt ")) {
                format = bb.getShort(pos + 8) & 0xFFFF;
                channels = Math.max(1, bb.getShort(pos + 10) & 0xFFFF);
                sampleRate = bb.getInt(pos + 12);
                bits = bb.getShort(pos + 22) & 0xFFFF;
                if (format == 0xFFFE && size >= 40)
                    format = bb.getShort(pos + 32) & 0xFFFF;
            } else if (id.equals("data")) {
                dataOff = pos + 8; dataLen = Math.min(size, b.length - dataOff);
                break;
            }
            pos += 8 + size + (size % 2);
        }
        if (dataOff < 0)
            throw new IOException("WAVのdataチャンクがありません / no data chunk");
        int bytesPer = Math.max(1, bits / 8);
        int frames = dataLen / (bytesPer * channels);
        double[] left = new double[frames], right = new double[frames];
        for (int i = 0; i < frames; i++) {
            for (int ch = 0; ch < Math.min(2, channels); ch++) {
                int off = dataOff + (i * channels + ch) * bytesPer;
                double v;
                if (format == 3) {
                    v = bits == 64 ? bb.getDouble(off) : bb.getFloat(off);
                } else if (bits == 8) {
                    v = ((b[off] & 0xFF) - 128) / 128.0;
                } else if (bits == 16) {
                    v = bb.getShort(off) / 32768.0;
                } else if (bits == 24) {
                    int x = (b[off]&0xFF) | ((b[off+1]&0xFF)<<8)
                        | (b[off+2]<<16);
                    v = x / 8388608.0;
                } else if (bits == 32) {
                    v = bb.getInt(off) / 2147483648.0;
                } else v = 0;
                if (ch == 0) left[i] = v; else right[i] = v;
            }
            if (channels == 1) right[i] = left[i];
        }
        return new double[][]{
            FaveEngine.resampleCubic(left, sampleRate, FaveEngine.SR),
            FaveEngine.resampleCubic(right, sampleRate, FaveEngine.SR)};
    }

    /** 16bit WAVエンコード */
    public static byte[] encodeWav(double[] samples) {
        ByteBuffer bb = ByteBuffer.allocate(44 + samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        bb.put("RIFF".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(36 + samples.length * 2);
        bb.put("WAVEfmt ".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(16); bb.putShort((short)1); bb.putShort((short)1);
        bb.putInt(FaveEngine.SR); bb.putInt(FaveEngine.SR * 2);
        bb.putShort((short)2); bb.putShort((short)16);
        bb.put("data".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(samples.length * 2);
        for (double v : samples) {
            double c = Math.max(-1, Math.min(1, v));
            bb.putShort((short)Math.round(c * 32767));
        }
        return bb.array();
    }

    /** ステレオWAV（16bit PCM） */
    public static byte[] encodeWavStereo(double[] left, double[] right) {
        int frames = Math.min(left.length, right.length);
        ByteBuffer bb = ByteBuffer.allocate(44 + frames * 4)
            .order(ByteOrder.LITTLE_ENDIAN);
        bb.put("RIFF".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(36 + frames * 4);
        bb.put("WAVEfmt ".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(16); bb.putShort((short)1); bb.putShort((short)2);
        bb.putInt(FaveEngine.SR); bb.putInt(FaveEngine.SR * 4);
        bb.putShort((short)4); bb.putShort((short)16);
        bb.put("data".getBytes(Charset.forName("US-ASCII")));
        bb.putInt(frames * 4);
        for (int i = 0; i < frames; i++) {
            bb.putShort((short)Math.round(
                Math.max(-1, Math.min(1, left[i])) * 32767));
            bb.putShort((short)Math.round(
                Math.max(-1, Math.min(1, right[i])) * 32767));
        }
        return bb.array();
    }
}
