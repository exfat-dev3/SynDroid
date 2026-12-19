package jp.kurowa.syndroid;

import java.util.*;

/**
 * v1.4.0-beta.2 の純ロジック（Android依存なし、テスト対象）。
 * ハーモニー/アルペジオ/リズム/フレーズ/ブレス/語尾/統計/練習/音程検出など。
 */
public class Beta2 {
    // ---------- ハーモニー ----------
    /** interval: 半音（+4=3度上, -3=3度下, +7=5度上, -5=4度下等）。scaleSnap=trueでCメジャーへ寄せる */
    public static List<Sdp.NoteData> harmony(List<Sdp.NoteData> src,
            int interval, boolean scaleSnap) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : src) {
            Sdp.NoteData h = copy(n);
            int m = n.midi + interval;
            if (scaleSnap) m = snapToMajor(m);
            h.midi = clampMidi(m);
            out.add(h);
        }
        return out;
    }
    public static int snapToMajor(int midi) {
        int[] scale = {0, 2, 4, 5, 7, 9, 11};
        int pc = ((midi % 12) + 12) % 12;
        int best = 0, bestD = 99;
        for (int s : scale) {
            int d = Math.min(Math.abs(pc - s), 12 - Math.abs(pc - s));
            if (d < bestD) { bestD = d; best = s; }
        }
        int delta = best - pc;
        if (delta > 6) delta -= 12;
        if (delta < -6) delta += 12;
        return midi + delta;
    }
    static int clampMidi(int m) { return Math.max(24, Math.min(108, m)); }
    public static Sdp.NoteData copy(Sdp.NoteData n) {
        Sdp.NoteData h = new Sdp.NoteData();
        h.beat = n.beat; h.len = n.len; h.midi = n.midi;
        h.lyric = n.lyric; h.flags = n.flags;
        h.intensity = n.intensity; h.modulation = n.modulation;
        h.velocity = n.velocity; h.portamentoMs = n.portamentoMs;
        h.preutteranceMs = n.preutteranceMs; h.overlapMs = n.overlapMs;
        for (PitchCurve.BendPoint b : n.bend)
            h.bend.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        h.vibrato.on = n.vibrato.on;
        h.vibrato.depthCents = n.vibrato.depthCents;
        h.vibrato.periodMs = n.vibrato.periodMs;
        h.vibrato.startPct = n.vibrato.startPct;
        h.vibrato.fadeInPct = n.vibrato.fadeInPct;
        h.vibrato.fadeOutPct = n.vibrato.fadeOutPct;
        h.env.attackMs = n.env.attackMs; h.env.decayMs = n.env.decayMs;
        h.env.sustainPct = n.env.sustainPct; h.env.releaseMs = n.env.releaseMs;
        return h;
    }

    // ---------- アルペジオ ----------
    /** pattern: 0=上昇 1=下降 2=上下 3=オクターブ。stepBeats刻みで各ノートを分割 */
    public static List<Sdp.NoteData> arpeggio(List<Sdp.NoteData> src,
            int pattern, double stepBeats) {
        int[][] pats = {{0, 4, 7, 12}, {12, 7, 4, 0},
            {0, 4, 7, 12, 7, 4}, {0, 12, 0, 12}};
        int[] pat = pats[Math.max(0, Math.min(pats.length - 1, pattern))];
        double step = stepBeats > 0 ? stepBeats : 0.25;
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : src) {
            int count = Math.max(1, (int) Math.round(n.len / step));
            for (int i = 0; i < count; i++) {
                Sdp.NoteData h = copy(n);
                h.beat = n.beat + i * step;
                h.len = Math.min(step, n.beat + n.len - h.beat);
                if (h.len <= 0.01) continue;
                h.midi = clampMidi(n.midi + pat[i % pat.length]);
                h.bend.clear();
                out.add(h);
            }
        }
        sortByBeat(out);
        return out;
    }

    // ---------- リズムパターン ----------
    /** mode: 0=8分化 1=16分化 2=シャッフル 3=三連符化。対象ノート列を置き換える */
    public static List<Sdp.NoteData> rhythm(List<Sdp.NoteData> src, int mode) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : src) {
            if (mode == 0 || mode == 1) {
                double step = mode == 0 ? 0.5 : 0.25;
                int count = Math.max(1, (int) Math.round(n.len / step));
                for (int i = 0; i < count; i++) {
                    Sdp.NoteData h = copy(n);
                    h.beat = n.beat + i * step;
                    h.len = Math.min(step, n.beat + n.len - h.beat);
                    if (h.len <= 0.01) continue;
                    h.bend.clear();
                    out.add(h);
                }
            } else if (mode == 2) {
                // シャッフル: 拍内の裏拍(0.5)を2/3位置へ寄せる
                Sdp.NoteData h = copy(n);
                double frac = n.beat - Math.floor(n.beat);
                if (Math.abs(frac - 0.5) < 0.01) {
                    h.beat = Math.floor(n.beat) + 2.0 / 3.0;
                    h.len = Math.max(0.125, n.len - 1.0 / 6.0);
                } else if (Math.abs(frac) < 0.01 && n.len <= 0.51) {
                    h.len = 2.0 / 3.0;
                }
                out.add(h);
            } else {
                // 三連符化: 1拍を3分割した位置へ最寄りスナップ
                Sdp.NoteData h = copy(n);
                double grid = 1.0 / 3.0;
                h.beat = Math.round(n.beat / grid) * grid;
                h.len = Math.max(grid,
                    Math.round(n.len / grid) * grid);
                out.add(h);
            }
        }
        sortByBeat(out);
        // 重なり解消（次ノート開始で切る）
        for (int i = 0; i + 1 < out.size(); i++) {
            Sdp.NoteData a = out.get(i), b = out.get(i + 1);
            if (a.beat + a.len > b.beat)
                a.len = Math.max(0.0625, b.beat - a.beat);
        }
        return out;
    }

    // ---------- フレーズ検出 ----------
    /** 休符（gapBeats以上の間隔）でフレーズ分割し、各ノートのフレーズ番号を返す */
    public static int[] phraseIds(List<Sdp.NoteData> src, double gapBeats) {
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(src);
        sortByBeat(sorted);
        Map<Sdp.NoteData, Integer> map =
            new IdentityHashMap<Sdp.NoteData, Integer>();
        int phrase = 0;
        double prevEnd = -1e9;
        for (Sdp.NoteData n : sorted) {
            if (n.beat - prevEnd >= gapBeats && prevEnd > -1e8) phrase++;
            map.put(n, phrase);
            prevEnd = Math.max(prevEnd, n.beat + n.len);
        }
        int[] out = new int[src.size()];
        for (int i = 0; i < src.size(); i++) {
            Integer v = map.get(src.get(i));
            out[i] = v != null ? v : 0;
        }
        return out;
    }
    public static final int[] PHRASE_COLORS = {
        0xFF3A7BD5, 0xFFE0567A, 0xFF2E9E6B, 0xFFF0A030,
        0xFF8A5FD6, 0xFF1FA8B8, 0xFFD64545, 0xFF6B8E23};
    public static int phraseColor(int phraseId) {
        return PHRASE_COLORS[Math.abs(phraseId) % PHRASE_COLORS.length];
    }

    // ---------- ブレス提案 ----------
    /** 長いフレーズの切れ目（休符前・小節頭前）にブレスを入れるべき拍位置を提案 */
    public static List<Double> breathProposals(List<Sdp.NoteData> src,
            int beatsPerBar) {
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(src);
        sortByBeat(sorted);
        List<Double> out = new ArrayList<Double>();
        double phraseStart = sorted.isEmpty() ? 0 : sorted.get(0).beat;
        for (int i = 0; i < sorted.size(); i++) {
            Sdp.NoteData n = sorted.get(i);
            double end = n.beat + n.len;
            double nextBeat = i + 1 < sorted.size()
                ? sorted.get(i + 1).beat : end + 99;
            double phraseLen = end - phraseStart;
            boolean gap = nextBeat - end >= 0.5;
            boolean barLine = beatsPerBar > 0
                && Math.abs(end % beatsPerBar) < 0.01;
            if ((gap && phraseLen >= 2) || (barLine && phraseLen >= 8)) {
                out.add(end);
                phraseStart = nextBeat > end + 90 ? end : nextBeat;
            }
        }
        return out;
    }
    /** 提案位置に「ブレス」ノート（歌詞 br）を挿入した列を返す（重なる場合は短く） */
    public static List<Sdp.NoteData> insertBreaths(List<Sdp.NoteData> src,
            List<Double> positions) {
        List<Sdp.NoteData> out = new ArrayList<Sdp.NoteData>();
        for (Sdp.NoteData n : src) out.add(copy(n));
        for (double pos : positions) {
            boolean overlap = false;
            for (Sdp.NoteData n : out)
                if (pos >= n.beat - 0.01 && pos < n.beat + n.len - 0.01)
                    overlap = true;
            if (overlap) continue;
            Sdp.NoteData br = new Sdp.NoteData();
            br.beat = pos; br.len = 0.25; br.midi = 60; br.lyric = "br";
            out.add(br);
        }
        sortByBeat(out);
        return out;
    }

    // ---------- 語尾処理プリセット ----------
    /** preset: 0=やわらかく消える 1=はっきり切る 2=余韻長め 3=しゃくり下げて終わる */
    public static int applyEndingPreset(List<Sdp.NoteData> notes, int preset) {
        int count = 0;
        for (Sdp.NoteData n : notes) {
            switch (preset) {
                case 0:
                    n.env.releaseMs = 220; n.env.sustainPct = 70;
                    break;
                case 1:
                    n.env.releaseMs = 30; n.env.sustainPct = 100;
                    break;
                case 2:
                    n.env.releaseMs = 420; n.env.sustainPct = 85;
                    n.vibrato.on = true;
                    break;
                default:
                    n.env.releaseMs = 180;
                    for (int bi = n.bend.size() - 1; bi >= 0; bi--)
                        if (n.bend.get(bi).ratio >= 0.6) n.bend.remove(bi);
                    n.bend.add(new PitchCurve.BendPoint(0.6, 0));
                    n.bend.add(new PitchCurve.BendPoint(1.0, -180));
                    break;
            }
            n.env.clampAll();
            count++;
        }
        return count;
    }

    // ---------- 統計 ----------
    public static class Stats2 {
        public int noteCount, phraseCount, breathCount;
        public int minMidi = 127, maxMidi = 0, modeMidi = 60;
        public double totalBeat, avgLen, densityPerBar;
        public String topLyric = "";
        public int[] pitchClassHist = new int[12];
    }
    public static Stats2 stats2(List<Sdp.NoteData> notes, int beatsPerBar) {
        Stats2 s = new Stats2();
        s.noteCount = notes.size();
        if (notes.isEmpty()) return s;
        Map<Integer, Integer> midiCount = new HashMap<Integer, Integer>();
        Map<String, Integer> lyricCount = new HashMap<String, Integer>();
        double lenSum = 0;
        for (Sdp.NoteData n : notes) {
            s.minMidi = Math.min(s.minMidi, n.midi);
            s.maxMidi = Math.max(s.maxMidi, n.midi);
            s.totalBeat = Math.max(s.totalBeat, n.beat + n.len);
            lenSum += n.len;
            s.pitchClassHist[((n.midi % 12) + 12) % 12]++;
            Integer c = midiCount.get(n.midi);
            midiCount.put(n.midi, c == null ? 1 : c + 1);
            Integer lc = lyricCount.get(n.lyric);
            lyricCount.put(n.lyric, lc == null ? 1 : lc + 1);
            if ("br".equals(n.lyric) || "息".equals(n.lyric)) s.breathCount++;
        }
        s.avgLen = lenSum / notes.size();
        int best = -1;
        for (Map.Entry<Integer, Integer> e : midiCount.entrySet())
            if (e.getValue() > best) { best = e.getValue(); s.modeMidi = e.getKey(); }
        int bestL = -1;
        for (Map.Entry<String, Integer> e : lyricCount.entrySet())
            if (e.getValue() > bestL) { bestL = e.getValue(); s.topLyric = e.getKey(); }
        int[] ids = phraseIds(notes, 1.0);
        int maxPhrase = 0;
        for (int id : ids) maxPhrase = Math.max(maxPhrase, id);
        s.phraseCount = maxPhrase + 1;
        double bars = beatsPerBar > 0 ? s.totalBeat / beatsPerBar : 0;
        s.densityPerBar = bars > 0 ? s.noteCount / bars : 0;
        return s;
    }

    // ---------- 練習モード ----------
    /** 練習: repeat回目の速度（start→targetへ線形） */
    public static double practiceSpeed(double start, double target,
            int repeat, int totalRepeats) {
        if (totalRepeats <= 1) return target;
        double t = Math.max(0, Math.min(1,
            (double) repeat / (totalRepeats - 1)));
        return start + (target - start) * t;
    }

    // ---------- 音程検出（自己相関） ----------
    /** 戻り値: 推定周波数Hz（検出失敗は -1） */
    public static double detectPitchHz(double[] samples, int sampleRate) {
        if (samples == null || samples.length < 512) return -1;
        double rms = 0;
        for (double v : samples) rms += v * v;
        rms = Math.sqrt(rms / samples.length);
        if (rms < 0.01) return -1;
        int minLag = Math.max(2, sampleRate / 1000);   // 1000Hzまで
        int maxLag = Math.min(samples.length / 2, sampleRate / 60); // 60Hzまで
        double best = -1; int bestLag = -1;
        double[] corr = new double[maxLag + 1];
        for (int lag = minLag; lag <= maxLag; lag++) {
            double sum = 0;
            int n = samples.length - lag;
            for (int i = 0; i < n; i++) sum += samples[i] * samples[i + lag];
            corr[lag] = sum / n;
            if (corr[lag] > best) { best = corr[lag]; bestLag = lag; }
        }
        if (bestLag < 0) return -1;
        // オクターブ誤り対策: 半分のlagでも十分強ければそちら
        for (int lag = minLag; lag < bestLag; lag++) {
            if (corr[lag] > best * 0.9
                    && (lag == minLag || corr[lag] >= corr[lag - 1])
                    && corr[lag] >= corr[lag + 1]) {
                bestLag = lag;
                break;
            }
        }
        // 放物線補間
        double shift = 0;
        if (bestLag > minLag && bestLag < maxLag) {
            double a = corr[bestLag - 1], b = corr[bestLag], c = corr[bestLag + 1];
            double denom = a - 2 * b + c;
            if (denom != 0) shift = 0.5 * (a - c) / denom;
        }
        return sampleRate / (bestLag + shift);
    }
    public static double hzToMidi(double hz) {
        return hz <= 0 ? -1 : 69 + 12 * Math.log(hz / 440.0) / Math.log(2);
    }

    // ---------- スペクトラム ----------
    /** 窓付きFFTの大きさ（bins個、0..1正規化） */
    public static double[] spectrum(double[] samples, int offset, int bins) {
        int n = 1024;
        double[] re = new double[n], im = new double[n];
        for (int i = 0; i < n; i++) {
            int idx = offset + i;
            double v = idx >= 0 && idx < samples.length ? samples[idx] : 0;
            double win = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1));
            re[i] = v * win;
        }
        fft(re, im);
        double[] out = new double[bins];
        double max = 1e-9;
        for (int b = 0; b < bins; b++) {
            // 対数スケールで低域を広く
            double f0 = Math.pow(2, (double) b / bins * 8) ; // 1..256
            double f1 = Math.pow(2, (double) (b + 1) / bins * 8);
            int i0 = Math.max(1, (int) f0), i1 = Math.max(i0 + 1, (int) f1);
            double m = 0;
            for (int i = i0; i < Math.min(i1, n / 2); i++)
                m = Math.max(m, Math.hypot(re[i], im[i]));
            out[b] = m;
            max = Math.max(max, m);
        }
        for (int b = 0; b < bins; b++)
            out[b] = Math.min(1, Math.log1p(out[b] / max * 9) / Math.log(10));
        return out;
    }
    static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cwr = 1, cwi = 0;
                for (int k = 0; k < len / 2; k++) {
                    int u = i + k, v = i + k + len / 2;
                    double vr = re[v] * cwr - im[v] * cwi;
                    double vi = re[v] * cwi + im[v] * cwr;
                    re[v] = re[u] - vr; im[v] = im[u] - vi;
                    re[u] += vr; im[u] += vi;
                    double nwr = cwr * wr - cwi * wi;
                    cwi = cwr * wi + cwi * wr; cwr = nwr;
                }
            }
        }
    }
    /** 波形ピーク列（表示用、bins個の最大絶対値） */
    public static double[] waveformPeaks(double[] samples, int bins) {
        double[] out = new double[bins];
        if (samples.length == 0) return out;
        for (int b = 0; b < bins; b++) {
            int i0 = (int) ((long) b * samples.length / bins);
            int i1 = (int) ((long) (b + 1) * samples.length / bins);
            double m = 0;
            for (int i = i0; i < Math.max(i1, i0 + 1) && i < samples.length; i++)
                m = Math.max(m, Math.abs(samples[i]));
            out[b] = m;
        }
        return out;
    }

    // ---------- ノート長プリセット ----------
    public static final double[] LENGTH_PRESETS = {4, 2, 1, 0.5, 0.25};
    public static final String[] LENGTH_NAMES_JA =
        {"全音符", "2分", "4分", "8分", "16分"};
    public static final String[] LENGTH_NAMES_EN =
        {"Whole", "Half", "Quarter", "8th", "16th"};

    // ---------- アクセントカラー ----------
    public static final int[] ACCENT_COLORS = {
        0xFF3A7BD5, 0xFFE0567A, 0xFF2E9E6B, 0xFFF0A030,
        0xFF8A5FD6, 0xFF1FA8B8, 0xFFD64545, 0xFF5B6B7A};
    public static final String[] ACCENT_NAMES_JA =
        {"青", "ピンク", "緑", "オレンジ", "紫", "水色", "赤", "グレー"};
    public static final String[] ACCENT_NAMES_EN =
        {"Blue", "Pink", "Green", "Orange", "Purple", "Cyan", "Red", "Gray"};

    // ---------- シンガーライブラリ補助 ----------
    public static boolean singerMatches(String name, String query) {
        if (query == null || query.trim().isEmpty()) return true;
        return name != null
            && name.toLowerCase(Locale.ROOT)
                .contains(query.trim().toLowerCase(Locale.ROOT));
    }
    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.ROOT, "%.1f MB",
                bytes / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.2f GB",
            bytes / (1024.0 * 1024 * 1024));
    }
    /** 推奨フラグの保存形式 "singerId=flags;singerId2=flags2" の読み書き */
    public static Map<String, String> parseFlagMap(String text) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (text == null) return out;
        for (String part : text.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) out.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return out;
    }
    public static String formatFlagMap(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static void sortByBeat(List<Sdp.NoteData> list) {
        Collections.sort(list, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
    }
}
