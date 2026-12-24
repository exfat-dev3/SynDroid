import jp.kurowa.syndroid.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** デスクトップJVMテスト: エンジン音程/伸縮、.sde往復、実音源（任意） */
public class TestMain {
    static double[] synthVowel(double f0, double sec) {
        int len = (int)(sec * FaveEngine.SR);
        double[] out = new double[len];
        double[] formants = {800, 1200, 2500};
        for (int i = 0; i < len; i++) {
            double t = (double)i / FaveEngine.SR;
            double env = Math.min(1, i / (0.02 * FaveEngine.SR))
                       * Math.min(1, (len - i) / (0.05 * FaveEngine.SR));
            double s = 0;
            for (int h = 1; h <= 40; h++) {
                double freq = f0 * h;
                if (freq > 8000) break;
                double gain = 0.15;
                for (double fm : formants) { double d = (freq - fm) / 300; gain += Math.exp(-d*d); }
                s += Math.sin(2 * Math.PI * freq * t) * gain / h;
            }
            out[i] = s * 0.35 * env;
        }
        return out;
    }
    static double estimatePitch(double[] x) {
        int start = x.length / 3, len = x.length / 3;
        int minLag = FaveEngine.SR / 600, maxLag = FaveEngine.SR / 100;
        double best = -1; int bestLag = 0;
        for (int lag = minLag; lag <= maxLag; lag++) {
            double s = 0;
            for (int i = 0; i < len; i++) s += x[start + i] * x[start + i + lag];
            if (s > best) { best = s; bestLag = lag; }
        }
        return (double)FaveEngine.SR / bestLag;
    }
    static double estimatePitchRange(double[] x, double centerSec, double windowSec) {
        int len = (int)(windowSec * FaveEngine.SR);
        int start = Math.max(0, (int)(centerSec * FaveEngine.SR) - len / 2);
        int minLag = FaveEngine.SR / 700, maxLag = FaveEngine.SR / 100;
        if (start + len + maxLag >= x.length) len = x.length - start - maxLag - 1;
        double[] score = new double[maxLag + 1];
        double best = -1;
        for (int lag = minLag; lag <= maxLag; lag++) {
            double s = 0;
            for (int i = 0; i < len; i++) s += x[start + i] * x[start + i + lag];
            score[lag] = s;
            if (s > best) best = s;
        }
        // 倍周期（サブハーモニック）を避け、最大値に近い最小ラグを選ぶ
        int bestLag = maxLag;
        for (int lag = minLag; lag <= maxLag; lag++) {
            if (score[lag] >= 0.92 * best) { bestLag = lag; break; }
        }
        return (double)FaveEngine.SR / bestLag;
    }
    static double spectralCentroid(double[] x) {
        int n = 4096, start = Math.max(0, x.length / 2 - n / 2);
        double num = 0, den = 0;
        for (int k = 1; k < n / 2; k++) {
            double re = 0, im = 0;
            for (int i = 0; i < n && start + i < x.length; i++) {
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / n);
                double a = 2 * Math.PI * k * i / n;
                re += x[start + i] * w * Math.cos(a);
                im -= x[start + i] * w * Math.sin(a);
            }
            double m = Math.hypot(re, im);
            num += m * k * FaveEngine.SR / (double)n;
            den += m;
        }
        return den > 0 ? num / den : 0;
    }
    static double centsDiff(double hz, double base) {
        return 1200 * Math.log(hz / base) / Math.log(2);
    }
    static double rms(double[] x) {
        double s = 0; for (double v : x) s += v * v;
        return Math.sqrt(s / x.length);
    }
    static long usedMem() {
        System.gc();
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS" : "FAIL") + " " + name + " " + detail);
        if (!ok) System.exit(1);
    }


    /** Shift_JISエントリ名・UTF-8フラグなしのZIPを手書き生成（テト音源ZIPの再現） */
    static File writeSjisZip(Object[][] entries) throws Exception {
        return writeRawZip(entries, "Shift_JIS");
    }
    static File writeRawZip(Object[][] entries, String nameCharset) throws Exception {
        File f = File.createTempFile("syndroid-sjis", ".zip");
        ByteArrayOutputStream locals = new ByteArrayOutputStream();
        ByteArrayOutputStream central = new ByteArrayOutputStream();
        for (Object[] e : entries) {
            byte[] name = ((String) e[0]).getBytes(nameCharset);
            byte[] data = (byte[]) e[1];
            int method = (Integer) e[2];
            byte[] cdata = data;
            if (method == 8) {
                java.util.zip.Deflater def = new java.util.zip.Deflater(6, true);
                def.setInput(data); def.finish();
                byte[] buf = new byte[data.length + 1024];
                int n = def.deflate(buf); def.end();
                cdata = java.util.Arrays.copyOf(buf, n);
            }
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data);
            int offset = locals.size();
            java.nio.ByteBuffer lh = java.nio.ByteBuffer.allocate(30)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            lh.putInt(0x04034b50); lh.putShort((short)20); lh.putShort((short)0);
            lh.putShort((short)method); lh.putShort((short)0); lh.putShort((short)0);
            lh.putInt((int)crc.getValue()); lh.putInt(cdata.length);
            lh.putInt(data.length); lh.putShort((short)name.length);
            lh.putShort((short)0);
            locals.write(lh.array()); locals.write(name); locals.write(cdata);
            java.nio.ByteBuffer ch = java.nio.ByteBuffer.allocate(46)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            ch.putInt(0x02014b50); ch.putShort((short)20); ch.putShort((short)20);
            ch.putShort((short)0); ch.putShort((short)method);
            ch.putShort((short)0); ch.putShort((short)0);
            ch.putInt((int)crc.getValue()); ch.putInt(cdata.length);
            ch.putInt(data.length); ch.putShort((short)name.length);
            ch.putShort((short)0); ch.putShort((short)0); ch.putShort((short)0);
            ch.putShort((short)0); ch.putInt(0); ch.putInt(offset);
            central.write(ch.array()); central.write(name);
        }
        java.nio.ByteBuffer eocd = java.nio.ByteBuffer.allocate(22)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        eocd.putInt(0x06054b50); eocd.putShort((short)0); eocd.putShort((short)0);
        eocd.putShort((short)entries.length); eocd.putShort((short)entries.length);
        eocd.putInt(central.size()); eocd.putInt(locals.size());
        eocd.putShort((short)0);
        FileOutputStream out = new FileOutputStream(f);
        out.write(locals.toByteArray()); out.write(central.toByteArray());
        out.write(eocd.array()); out.close();
        return f;
    }


    // 倍音構成が switchMs で切り替わる合成セグメント（母音の頭マーカー）
    static double[] harmSwitchSeg(double switchMs, double f0, double sec) {
        int len = (int)(sec * FaveEngine.SR);
        int sw = (int)Math.round(switchMs / 1000 * FaveEngine.SR);
        double[] out = new double[len];
        for (int i = 0; i < len; i++) {
            double ph = 2 * Math.PI * f0 * i / FaveEngine.SR;
            double h3 = i < sw ? 0.02 : 0.6;
            double h2 = i < sw ? 0.3 : 0.05;
            out[i] = 0.4 * Math.sin(ph) + 0.4 * h2 * Math.sin(2 * ph)
                   + 0.4 * h3 * Math.sin(3 * ph);
            double env = Math.min(1, i / (0.01 * FaveEngine.SR))
                       * Math.min(1, (len - i) / (0.05 * FaveEngine.SR));
            out[i] *= env;
        }
        return out;
    }
    static double goertzelMag(double[] x, int start, int len, double freq) {
        double w = 2 * Math.PI * freq / FaveEngine.SR;
        double coeff = 2 * Math.cos(w), s1 = 0, s2 = 0;
        for (int i = Math.max(0, start); i < start + len && i < x.length; i++) {
            double v = x[i] + coeff * s1 - s2; s2 = s1; s1 = v;
        }
        return Math.sqrt(Math.max(0, s1 * s1 + s2 * s2 - coeff * s1 * s2)) / len;
    }
    /** レンダリング後の母音切替点が switchMs から何msずれるか（+が遅れ） */
    static double timingShiftMs(double switchMs, double fixedMs, double targetMs,
            double srcF0, final double tgtF0) {
        return timingShiftMs(switchMs, fixedMs, targetMs, srcF0, tgtF0, false);
    }
    static double timingShiftMs(double switchMs, double fixedMs, double targetMs,
            double srcF0, final double tgtF0, boolean tsuru) {
        double[] seg = harmSwitchSeg(switchMs, srcF0, 1.0);
        Params p = new Params(); p.B = 0;
        FaveEngine.F0Curve curve =
            new FaveEngine.F0Curve() { public double at(double t) { return tgtF0; } };
        double[] r = tsuru
            ? TsuruEngine.render(seg, null, p, targetMs, fixedMs, 120, curve)
            : FaveEngine.render(seg, null, p, targetMs, fixedMs, 120, curve);
        int win = (int)(0.004 * FaveEngine.SR), hop = 11;
        int from = Math.max(200, (int)((switchMs - 40) / 1000 * FaveEngine.SR));
        int to = (int)((switchMs + 40) / 1000 * FaveEngine.SR);
        double prev = Double.NaN; int prevC = 0;
        for (int c = from; c < to; c += hop) {
            double e1 = goertzelMag(r, c - win / 2, win, tgtF0);
            double e3 = goertzelMag(r, c - win / 2, win, 3 * tgtF0);
            double v = e1 > 1e-9 ? e3 / e1 : 0;
            if (!Double.isNaN(prev) && prev < 0.3 && v >= 0.3) {
                double frac = (0.3 - prev) / (v - prev);
                return (prevC + frac * hop) * 1000.0 / FaveEngine.SR - switchMs;
            }
            prev = v; prevC = c;
        }
        return Double.NaN;
    }
    // ---- 合成ONNXモデル生成（protobuf手書き） ----
    static byte[] pbVarint(long v) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int c = (int) (v & 0x7F); v >>>= 7;
            if (v == 0) { b.write(c); break; }
            b.write(c | 0x80);
        }
        return b.toByteArray();
    }
    static byte[] pbField(int field, byte[] payload) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(pbVarint((field << 3) | 2));
        b.write(pbVarint(payload.length));
        b.write(payload);
        return b.toByteArray();
    }
    static byte[] pbStr(int field, String s) throws Exception {
        return pbField(field, s.getBytes("UTF-8"));
    }
    static byte[] pbInt(int field, long v) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(pbVarint((field << 3) | 0));
        b.write(pbVarint(v));
        return b.toByteArray();
    }
    static byte[] cat(byte[]... parts) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] p : parts) b.write(p);
        return b.toByteArray();
    }
    static byte[] pbTensor(String name, int[] dims, float[] data) throws Exception {
        ByteArrayOutputStream dimsPacked = new ByteArrayOutputStream();
        for (int d : dims) dimsPacked.write(pbVarint(d));
        java.nio.ByteBuffer raw = java.nio.ByteBuffer.allocate(data.length * 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float v : data) raw.putFloat(v);
        return cat(pbField(1, dimsPacked.toByteArray()),
            pbInt(2, 1), pbStr(8, name), pbField(9, raw.array()));
    }
    static byte[] pbNode(String op, String[] ins, String[] outs,
            byte[]... attrs) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (String in : ins) b.write(pbStr(1, in));
        for (String out : outs) b.write(pbStr(2, out));
        b.write(pbStr(4, op));
        for (byte[] a : attrs) b.write(pbField(5, a));
        return b.toByteArray();
    }
    static byte[] pbAttrInt(String name, long v) throws Exception {
        return cat(pbStr(1, name), pbInt(3, v));
    }
    static byte[] pbAttrStr(String name, String v) throws Exception {
        return cat(pbStr(1, name), pbStr(4, v));
    }
    static byte[] pbTensorLong(String name, long[] data) throws Exception {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        for (long v : data) packed.write(pbVarint(v));
        return cat(pbField(1, pbVarint(data.length)),
            pbInt(2, 7), pbStr(8, name), pbField(7, packed.toByteArray()));
    }
    static byte[] pbAttrInts(String name, long... vs) throws Exception {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        for (long v : vs) packed.write(pbVarint(v));
        return cat(pbStr(1, name), pbField(8, packed.toByteArray()));
    }
    static byte[] pbValueInfo(String name, int... dims) throws Exception {
        ByteArrayOutputStream shape = new ByteArrayOutputStream();
        for (int d : dims) shape.write(pbField(1, pbInt(1, d)));
        byte[] tensorType = cat(pbInt(1, 1), pbField(2, shape.toByteArray()));
        byte[] type = pbField(1, tensorType);
        return cat(pbStr(1, name), pbField(2, type));
    }
    static byte[] pbModel(byte[] graph) throws Exception {
        return cat(pbInt(1, 7), pbStr(2, "syndroid-test"), pbField(7, graph));
    }
    /** Gemm+Relu の小さなモデル: [1,T,inDim] -> [1,T,outDim]（2D化はReshape省略、MatMul相当） */
    static byte[] synthGemmModel(int inDim, int outDim, float[] bias)
            throws Exception {
        float[] w = new float[inDim * outDim];
        java.util.Random rnd = new java.util.Random(42);
        for (int i = 0; i < w.length; i++) w[i] = (rnd.nextFloat() - 0.5f) * 0.1f;
        byte[] graph = cat(
            pbField(1, pbNode("MatMul", new String[]{"x", "W"}, new String[]{"y0"})),
            pbField(1, pbNode("Add", new String[]{"y0", "B"}, new String[]{"y"})),
            pbField(5, pbTensor("W", new int[]{inDim, outDim}, w)),
            pbField(5, pbTensor("B", new int[]{outDim}, bias)),
            pbField(11, pbValueInfo("x", 1, -1, inDim)),
            pbField(12, pbValueInfo("y", 1, -1, outDim)));
        return pbModel(graph);
    }

    public static void main(String[] args) throws Exception {
        // 1) 合成母音 220Hz(0.5s) → E4 329.63Hz / 1.0s（音程変更＋2倍伸縮）
        double[] input = synthVowel(220, 0.5);
        FaveEngine.Frq frq = FaveEngine.analyzeYin(input);
        System.out.printf("YIN avg=%.1fHz (期待220)%n", frq.avg);
        check("yin", Math.abs(frq.avg - 220) < 15, "avg=" + frq.avg);
        final double target = 329.63;
        double[] out = FaveEngine.render(input, frq, new Params(), 1000, 50, 120,
            new FaveEngine.F0Curve() { public double at(double sec) { return target; } });
        double pitch = estimatePitch(out);
        System.out.printf("render len=%d (期待44100) rms=%.3f pitch=%.1fHz (期待329.6)%n",
            out.length, rms(out), pitch);
        check("length", Math.abs(out.length - 44100) < 100, "len=" + out.length);
        check("pitch", Math.abs(pitch - target) / target < 0.06, "pitch=" + pitch);
        check("rms", rms(out) > 0.02 && rms(out) < 0.9, "rms=" + rms(out));

        // フラグが効くか（g-50 で波形が変わる）
        double[] outG = FaveEngine.render(input, frq, new Params().withFlags("g-50B80"),
            1000, 50, 120, new FaveEngine.F0Curve() { public double at(double s) { return target; } });
        double diff = 0; for (int i = 0; i < out.length; i++) diff += Math.abs(out[i] - outG[i]);
        check("flags-effect", diff / out.length > 0.001, "meanDiff=" + diff / out.length);

        // 1b) ピッチベンド +100cent 一定 → 推定ピッチが約+100centずれる
        List<PitchCurve.BendPoint> bend = new ArrayList<PitchCurve.BendPoint>();
        bend.add(new PitchCurve.BendPoint(0, 100));
        bend.add(new PitchCurve.BendPoint(1, 100));
        check("bend-math", Math.abs(PitchCurve.bendCentsAt(bend, 0.5) - 100) < 0.01,
            "cents=" + PitchCurve.bendCentsAt(bend, 0.5));
        double[] outBend = FaveEngine.render(input, frq, new Params(), 1000, 50, 120,
            PitchCurve.curve(target, bend, new PitchCurve.Vibrato(), 1.0, 0));
        double bendPitch = estimatePitch(outBend);
        double bendCents = centsDiff(bendPitch, target);
        System.out.printf("bend +100cent: pitch=%.1fHz cents=%+.0f (期待+100)%n", bendPitch, bendCents);
        check("bend-pitch", bendCents > 60 && bendCents < 140, "cents=" + bendCents);

        // 1c) ビブラート: 深さ150cent/周期200ms → 山(+)/谷(-)でピッチが上下
        PitchCurve.Vibrato vib = new PitchCurve.Vibrato();
        vib.on = true; vib.depthCents = 150; vib.periodMs = 200;
        vib.startPct = 0; vib.fadeInPct = 0; vib.fadeOutPct = 0;
        check("vibrato-math",
            Math.abs(PitchCurve.vibratoCentsAt(vib, 0.05, 1.0) - 150) < 1
            && Math.abs(PitchCurve.vibratoCentsAt(vib, 0.15, 1.0) + 150) < 1,
            "peak=" + PitchCurve.vibratoCentsAt(vib, 0.05, 1.0)
            + " trough=" + PitchCurve.vibratoCentsAt(vib, 0.15, 1.0));
        double[] outVib = FaveEngine.render(input, frq, new Params(), 1000, 50, 120,
            PitchCurve.curve(target, null, vib, 1.0, 0));
        double peakCents = centsDiff(estimatePitchRange(outVib, 0.45, 0.04), target);
        double troughCents = centsDiff(estimatePitchRange(outVib, 0.55, 0.04), target);
        System.out.printf("vibrato: peak=%+.0fcent trough=%+.0fcent spread=%.0fcent%n",
            peakCents, troughCents, peakCents - troughCents);
        check("vibrato-pitch", peakCents > 40 && troughCents < -40
            && peakCents - troughCents > 100,
            "peak=" + peakCents + " trough=" + troughCents);
        // デフォルトOFFでは素の音程のまま
        check("vibrato-default-off",
            PitchCurve.vibratoCentsAt(new PitchCurve.Vibrato(), 0.5, 1.0) == 0, "");

        // 2) .sde 往復
        Sde s = new Sde();
        s.id = "soft-test"; s.name = "Soft Test"; s.version = "1.0";
        s.author = "test"; s.type = "lisyn"; s.description = "やわらか";
        s.params.g = -15; s.params.B = 75; s.params.formantScale = 0.92; s.params.velocity = 90;
        Sde back = Sde.parse(s.toZip());
        check("sde-roundtrip",
            back.id.equals("soft-test") && back.params.g == -15 && back.params.B == 75
            && Math.abs(back.params.formantScale - 0.92) < 1e-9 && back.params.velocity == 90,
            "g=" + back.params.g + " B=" + back.params.B);
        // 未知typeは拒否
        Sde bad = new Sde(); bad.id = "x"; bad.name = "X"; bad.type = "native-code";
        boolean rejected = false;
        try { Sde.parse(bad.toZip()); } catch (IOException e) { rejected = true; }
        check("sde-unknown-type", rejected, "");

        // 3) サンプル.sde（引数で渡されたら）
        for (String path : args) {
            if (path.endsWith(".sde")) {
                Sde smp = Sde.parse(Files.readAllBytes(Paths.get(path)));
                System.out.printf("sample %s: id=%s name=%s g=%.0f B=%.0f H=%.0f vel=%.0f%n",
                    path, smp.id, smp.name, smp.params.g, smp.params.B, smp.params.H, smp.params.velocity);
            }
        }
        // 3.5) UI計算（リサイズスナップ/スクロール）とUndo/Redo履歴
        check("resize-snap", UiMath.resizedLength(1, 60, 100, 0.25, 0.25) == 1.5,
            "len=" + UiMath.resizedLength(1, 60, 100, 0.25, 0.25));
        check("resize-min", UiMath.resizedLength(1, -500, 100, 0.25, 0.25) == 0.25,
            "len=" + UiMath.resizedLength(1, -500, 100, 0.25, 0.25));
        check("scroll-offset", Math.abs(UiMath.scrollOffset(4, 50, 100) - 3.5) < 1e-9
            && UiMath.scrollOffset(0.2, 100, 100) == 0,
            "off=" + UiMath.scrollOffset(4, 50, 100));
        check("range-top", UiMath.rangeTop(72, 30, 20, 48, 96) == 73.5
            && UiMath.rangeTop(95, 100, 20, 48, 96) == 96,
            "top=" + UiMath.rangeTop(72, 30, 20, 48, 96));
        check("black-key", UiMath.isBlackKey(61) && !UiMath.isBlackKey(60)
            && UiMath.isBlackKey(70) && !UiMath.isBlackKey(72), "");
        History<String> hist = new History<String>(50);
        String cur = "empty";
        hist.push(cur); cur = "noteA";          // ノート追加
        hist.push(cur); cur = "noteAB";         // もう1つ追加
        check("history-can", hist.canUndo() && !hist.canRedo(), "");
        cur = hist.undo(cur);
        check("history-undo", "noteA".equals(cur) && hist.canRedo(), "cur=" + cur);
        cur = hist.undo(cur);
        check("history-undo2", "empty".equals(cur) && !hist.canUndo(), "cur=" + cur);
        cur = hist.redo(cur);
        check("history-redo", "noteA".equals(cur), "cur=" + cur);
        hist.push(cur); cur = "noteAC";         // 新規編集でRedo破棄
        check("history-redo-cleared", !hist.canRedo(), "");
        History<Integer> capped = new History<Integer>(50);
        for (int i = 0; i < 60; i++) capped.push(i);
        check("history-cap", capped.undoSize() == 50, "size=" + capped.undoSize());
        // 3.6) ノート重なり禁止（単旋律）と移動スナップ
        List<double[]> spans = new ArrayList<double[]>();
        spans.add(new double[]{0, 2});    // 0〜2拍
        spans.add(new double[]{4, 1});    // 4〜5拍
        check("overlap-inside", NoteLayout.overlaps(1, 1, spans, -1), "");
        check("overlap-partial", NoteLayout.overlaps(1.5, 1, spans, -1)
            && NoteLayout.overlaps(3.5, 1, spans, -1), "");
        check("overlap-adjacent-ok", !NoteLayout.overlaps(2, 2, spans, -1)
            && !NoteLayout.overlaps(3, 1, spans, -1)
            && !NoteLayout.overlaps(5, 1, spans, -1), "");
        // 上下（別音程）でも時間重なりは不可: spanは音程を持たないので同じ判定
        check("overlap-vertical", NoteLayout.overlaps(4.5, 0.25, spans, -1), "");
        check("overlap-exclude-self", !NoteLayout.overlaps(0, 2, spans, 0)
            && NoteLayout.overlaps(0, 5, spans, 0), "");
        check("max-length", NoteLayout.maxLength(0, spans, 0) == 4
            && NoteLayout.maxLength(2, spans, -1) == 2
            && NoteLayout.maxLength(1, spans, -1) == 0, "");
        check("clamp-length", NoteLayout.clampLength(0, 10, spans, 0, 0.25) == 4
            && NoteLayout.clampLength(2, 1, spans, -1, 0.25) == 1
            && NoteLayout.clampLength(2, 3, spans, -1, 0.25) == 2, "");
        check("moved-beat", UiMath.movedBeat(2, 60, 100, 0.25) == 2.5
            && UiMath.movedBeat(2, -60, 100, 0.25) == 1.5
            && UiMath.movedBeat(0.25, -500, 100, 0.25) == 0, "");
        check("moved-midi", UiMath.movedMidi(60, -25, 20, 24, 108) == 61
            && UiMath.movedMidi(60, 25, 20, 24, 108) == 59
            && UiMath.movedMidi(108, -100, 20, 24, 108) == 108, "");
        // 座標→MIDI（鍵盤/ロール共通）: 行中心タップでその行の音程になること
        // topMidi=72(C5), cellH=20: C4行=[240,260), C#4行=[220,240), B3行=[260,280)
        check("midi-at-y-center", UiMath.midiAtY(72, 250, 20) == 60
            && UiMath.midiAtY(72, 230, 20) == 61
            && UiMath.midiAtY(72, 270, 20) == 59, "");
        check("midi-at-y-boundary", UiMath.midiAtY(72, 240, 20) == 60
            && UiMath.midiAtY(72, 239.9, 20) == 61
            && UiMath.midiAtY(72, 259.9, 20) == 60
            && UiMath.midiAtY(72, 260, 20) == 59, "");
        // 連続オフセット（行途中で止まるスクロール）でも中心は正しい音程
        check("midi-at-y-continuous", UiMath.midiAtY(72.5, 260, 20) == 60
            && UiMath.midiAtY(72.5, UiMath.midiRowTop(72.5, 60, 20) + 10, 20) == 60
            && UiMath.midiAtY(71.3, UiMath.midiRowTop(71.3, 61, 20) + 10, 20) == 61, "");
        // 配置経路の往復: ラベル行の中心タップ→そのMIDIで配置→同じ行に描画される
        boolean roundtrip = true;
        double[] tops = {72, 72.5, 71.3, 84};
        int[] rows = {59, 60, 61, 72, 65};
        for (double top : tops) for (int m : rows) {
            double yCenter = UiMath.midiRowTop(top, m, 20) + 10;
            int placed = UiMath.midiAtY(top, yCenter, 20);
            if (placed != m) roundtrip = false;
            if (UiMath.midiRowTop(top, placed, 20) != UiMath.midiRowTop(top, m, 20))
                roundtrip = false;
        }
        check("placement-row-roundtrip", roundtrip, "");


        // 3.7) ポルタメント: 前音程→次音程へ滑らかに遷移
        check("portamento-start",
            PitchCurve.portamentoCentsAt(200, 0, 50) == 200
            && PitchCurve.portamentoCentsAt(200, -0.01, 50) == 200, "");
        check("portamento-end",
            PitchCurve.portamentoCentsAt(200, 0.05, 50) == 0
            && PitchCurve.portamentoCentsAt(200, 1.0, 50) == 0, "");
        double portMid = PitchCurve.portamentoCentsAt(200, 0.025, 50);
        check("portamento-mid", Math.abs(portMid - 100) < 1, "mid=" + portMid);
        check("portamento-off",
            PitchCurve.portamentoCentsAt(200, 0, 0) == 0
            && PitchCurve.portamentoCentsAt(0, 0, 50) == 0, "");
        // 実効MIDI: C4→E4 ポルタメント開始時はC4、遷移後はE4
        double effStart = PitchCurve.effectiveMidi(64, null, null, 0, 0.5, 60, 50);
        double effEnd = PitchCurve.effectiveMidi(64, null, null, 0.5, 0.5, 60, 50);
        check("effective-midi-portamento",
            Math.abs(effStart - 60) < 0.01 && Math.abs(effEnd - 64) < 0.01,
            "start=" + effStart + " end=" + effEnd);
        // カーブ合成: ベンド+100 + ビブラート山+150 + ポルタメント残り
        PitchCurve.Vibrato vib2 = new PitchCurve.Vibrato();
        vib2.on = true; vib2.depthCents = 150; vib2.periodMs = 200;
        vib2.startPct = 0; vib2.fadeInPct = 0; vib2.fadeOutPct = 0;
        List<PitchCurve.BendPoint> bend2 = new ArrayList<PitchCurve.BendPoint>();
        bend2.add(new PitchCurve.BendPoint(0, 100));
        bend2.add(new PitchCurve.BendPoint(1, 100));
        // ratio=0.05, noteSec=1.0: bend100 + vib150 + port(200cent,50ms@50ms=0) = 250
        double combined = PitchCurve.centsAt(bend2, vib2, 0.05, 1.0, 200, 50);
        check("curve-combined", Math.abs(combined - 250) < 1, "cents=" + combined);
        // ratio=0: bend100 + vib0 + port200 = 300
        double combined0 = PitchCurve.centsAt(bend2, vib2, 0, 1.0, 200, 50);
        check("curve-combined-start", Math.abs(combined0 - 300) < 1,
            "cents=" + combined0);
        // ポルタメント付きレンダリング: 前音程C4→E4、後半はE4付近
        double[] outPort = FaveEngine.render(input, frq, new Params(), 1000, 50, 120,
            PitchCurve.curve(target, null, null, 1.0, 0, 261.63, 100));
        double portPitch = estimatePitch(outPort);
        System.out.printf("portamento render pitch=%.1fHz (期待329.6)%n", portPitch);
        check("portamento-render", Math.abs(portPitch - target) / target < 0.06,
            "pitch=" + portPitch);

        // 3.8) .sdp 往復（ノート/ベンド/ビブラート/シンガー名/ポルタメント）
        Sdp.ProjectData proj = new Sdp.ProjectData();
        proj.name = "テスト曲";
        proj.bpm = 132; proj.beatsPerBar = 3;
        proj.singerId = "s123_456"; proj.singerName = "クロワ";
        proj.engineId = "soft"; proj.portamentoMs = 80;
        proj.aliasMode = "cv-only";
        Sdp.NoteData nd1 = new Sdp.NoteData();
        nd1.beat = 0; nd1.len = 1.5; nd1.midi = 60; nd1.lyric = "あ";
        nd1.flags = "g-20"; nd1.intensity = 120; nd1.portamentoMs = 0;
        nd1.env.attackMs = 120; nd1.env.decayMs = 200;
        nd1.env.sustainPct = 70; nd1.env.releaseMs = 300;
        nd1.bend.add(new PitchCurve.BendPoint(0, -50));
        nd1.bend.add(new PitchCurve.BendPoint(0.5, 100));
        nd1.vibrato.on = true; nd1.vibrato.depthCents = 40;
        nd1.vibrato.periodMs = 180; nd1.vibrato.startPct = 30;
        proj.notes.add(nd1);
        Sdp.NoteData nd2 = new Sdp.NoteData();
        nd2.beat = 1.5; nd2.len = 0.5; nd2.midi = 64; nd2.lyric = "きゃ";
        proj.notes.add(nd2);
        Sdp.ProjectData back2 = Sdp.parse(Sdp.toZip(proj));
        check("sdp-roundtrip-meta",
            back2.name.equals("テスト曲") && back2.bpm == 132
            && back2.beatsPerBar == 3 && back2.singerId.equals("s123_456")
            && back2.singerName.equals("クロワ")
            && back2.engineId.equals("soft") && back2.portamentoMs == 80
            && back2.aliasMode.equals("cv-only"),
            "name=" + back2.name + " singer=" + back2.singerName);
        check("sdp-roundtrip-notes",
            back2.notes.size() == 2
            && back2.notes.get(0).len == 1.5 && back2.notes.get(0).midi == 60
            && back2.notes.get(0).lyric.equals("あ")
            && back2.notes.get(0).flags.equals("g-20")
            && back2.notes.get(0).intensity == 120
            && Double.isNaN(back2.notes.get(0).modulation)
            && back2.notes.get(0).portamentoMs == 0
            && back2.notes.get(1).lyric.equals("きゃ")
            && Double.isNaN(back2.notes.get(1).portamentoMs), "");
        check("sdp-roundtrip-bend-vibrato",
            back2.notes.get(0).bend.size() == 2
            && back2.notes.get(0).bend.get(1).cents == 100
            && back2.notes.get(0).vibrato.on
            && back2.notes.get(0).vibrato.depthCents == 40
            && back2.notes.get(0).vibrato.periodMs == 180
            && back2.notes.get(0).vibrato.startPct == 30
            && !back2.notes.get(1).vibrato.on, "");
        check("sdp-roundtrip-envelope",
            back2.notes.get(0).env.attackMs == 120
            && back2.notes.get(0).env.decayMs == 200
            && back2.notes.get(0).env.sustainPct == 70
            && back2.notes.get(0).env.releaseMs == 300
            && back2.notes.get(1).env.isDefault(), "");

        // 3.9) 歌詞候補の正規化（単独音/連続音/サフィックス）
        check("lyric-normalize",
            Voicebank.normalizeLyric("- あ").equals("あ")
            && Voicebank.normalizeLyric("a い").equals("い")
            && Voicebank.normalizeLyric("あ_C4").equals("あ")
            && Voicebank.normalizeLyric("きゃ").equals("きゃ")
            && Voicebank.normalizeLyric("- かC#4").equals("か"), "");

        // 4) 壊れたZIP / oto.ini無しZIP で例外が捕捉できる（クラッシュしない）
        {
            File badZip = File.createTempFile("syndroid-bad", ".zip");
            FileOutputStream bo = new FileOutputStream(badZip);
            byte[] rnd = new byte[4096];
            new Random(42).nextBytes(rnd);
            bo.write(rnd); bo.close();
            boolean caught = false;
            try { Voicebank.loadZip(badZip); } catch (IOException e) { caught = true; }
            check("corrupt-zip", caught, "random bytes rejected");
            badZip.delete();

            File noOto = File.createTempFile("syndroid-nooto", ".zip");
            java.util.zip.ZipOutputStream zo =
                new java.util.zip.ZipOutputStream(new FileOutputStream(noOto));
            zo.putNextEntry(new java.util.zip.ZipEntry("readme.txt"));
            zo.write("hello".getBytes("UTF-8")); zo.closeEntry(); zo.close();
            caught = false;
            try { Voicebank.loadZip(noOto); } catch (IOException e) { caught = true; }
            check("no-oto-zip", caught, "oto.ini missing rejected");
            noOto.delete();
        }

        // 4.5) 音階別サブフォルダ＋複数oto.ini＋prefix.map＋character.yamlのみ（テト風合成ZIP）
        {
            File synth = File.createTempFile("syndroid-teto-like", ".zip");
            java.util.zip.ZipOutputStream zo =
                new java.util.zip.ZipOutputStream(new FileOutputStream(synth));
            byte[] wavA = Voicebank.encodeWav(synthVowel(261.63, 0.6));
            byte[] wavI = Voicebank.encodeWav(synthVowel(220.0, 0.6));
            String[][] entries = {
                {"character.yaml", "name: テト風テスト\n"},
                {"prefix.map", "C4\t\t_C4\nA3\t\t_A3\n"},
                {"C4/oto.ini", "あ.wav=- あ_C4,0,60,0,60,20\nい.wav=- い_C4,0,60,0,60,20\n"},
                {"A3/oto.ini", "あ.wav=- あ_A3,0,60,0,60,20\nい.wav=- い_A3,0,60,0,60,20\n"},
                {"readme.txt", "dummy"},
                {"project.ustx", "dummy"},
            };
            for (String[] e : entries) {
                zo.putNextEntry(new java.util.zip.ZipEntry(e[0]));
                zo.write(e[1].getBytes("UTF-8")); zo.closeEntry();
            }
            for (String dir : new String[]{"C4/", "A3/"}) {
                zo.putNextEntry(new java.util.zip.ZipEntry(dir + "あ.wav"));
                zo.write(wavA); zo.closeEntry();
                zo.putNextEntry(new java.util.zip.ZipEntry(dir + "い.wav"));
                zo.write(wavI); zo.closeEntry();
                zo.putNextEntry(new java.util.zip.ZipEntry(dir + "あ_wav.frq"));
                zo.write(new byte[128]); zo.closeEntry(); // 壊れたfrqでも落ちない
                zo.putNextEntry(new java.util.zip.ZipEntry(dir + "icon.png"));
                zo.write(new byte[1024]); zo.closeEntry();
            }
            zo.close();
            Voicebank vb = Voicebank.loadZip(synth);
            check("multi-oto-name", vb.name.equals("テト風テスト"), "name=" + vb.name);
            check("multi-oto-aliases", vb.aliasCount() == 4, "aliases=" + vb.aliasCount());
            check("multi-oto-lazy", vb.wavCacheSize() == 0, "cache=" + vb.wavCacheSize());
            Voicebank.Oto oC4 = vb.resolve("あ", 60, "");
            Voicebank.Oto oA3 = vb.resolve("あ", 57, "");
            check("prefix-map-resolve",
                oC4 != null && oC4.alias.equals("- あ_C4") && oC4.dir.equals("C4/")
                && oA3 != null && oA3.alias.equals("- あ_A3") && oA3.dir.equals("A3/"),
                (oC4 == null ? "null" : oC4.alias) + " / " + (oA3 == null ? "null" : oA3.alias));
            Voicebank.Segment seg = vb.segment(oC4);
            double[] r = FaveEngine.render(seg.samples, seg.frq, new Params(),
                600, seg.fixedMs, 120,
                new FaveEngine.F0Curve() { public double at(double t) { return 261.63; } });
            double p = estimatePitchRange(r, 0.3, 0.1);
            System.out.printf("teto-like render rms=%.3f pitch=%.1fHz (期待261.6)%n", rms(r), p);
            check("multi-oto-render", Math.abs(p - 261.63) / 261.63 < 0.08 && rms(r) > 0.01,
                "pitch=" + p);
            vb.close();
            synth.delete();
        }


        // 4.6) Shift_JISエントリ名ZIP（日本語フォルダ/ファイル名・UTF-8フラグなし）
        //      テト音源ZIPで MALFORMED エラーになっていたケースの再現・修正確認
        {
            byte[] wavA = Voicebank.encodeWav(synthVowel(261.63, 0.6));
            byte[] wavI = Voicebank.encodeWav(synthVowel(220.0, 0.6));
            File sjis = writeSjisZip(new Object[][]{
                {"重音テト/oto.ini",
                 "あ.wav=- あ,0,60,0,60,20\nい.wav=- い,0,60,0,60,20\n".getBytes("Shift_JIS"), 8},
                {"重音テト/character.txt",
                 "name=重音テトテスト\n".getBytes("Shift_JIS"), 8},
                {"重音テト/あ.wav", wavA, 8},   // deflate
                {"重音テト/い.wav", wavI, 0},   // stored
            });
            Voicebank vb = Voicebank.loadZip(sjis);
            check("sjis-zip-name", vb.name.equals("重音テトテスト"), "name=" + vb.name);
            check("sjis-zip-aliases", vb.aliasCount() == 2, "aliases=" + vb.aliasCount());
            check("sjis-zip-lazy", vb.wavCacheSize() == 0, "cache=" + vb.wavCacheSize());
            Voicebank.Oto oA = vb.resolve("あ", 60, "");
            Voicebank.Oto oI = vb.resolve("い", 60, "");
            check("sjis-zip-resolve", oA != null && oI != null
                && oA.dir.equals("重音テト/"),
                (oA == null ? "null" : oA.alias + "@" + oA.dir));
            Voicebank.Segment seg = vb.segment(oA);
            double[] r = FaveEngine.render(seg.samples, seg.frq, new Params(),
                600, seg.fixedMs, 120,
                new FaveEngine.F0Curve() { public double at(double t) { return 261.63; } });
            double p = estimatePitchRange(r, 0.3, 0.1);
            System.out.printf("sjis-zip render rms=%.3f pitch=%.1fHz (期待261.6)%n", rms(r), p);
            check("sjis-zip-render", Math.abs(p - 261.63) / 261.63 < 0.08 && rms(r) > 0.01,
                "pitch=" + p);
            // storedエントリも読める
            Voicebank.Segment segI = vb.segment(oI);
            check("sjis-zip-stored", segI.samples.length > 1000,
                "len=" + segI.samples.length);
            vb.close();
            sjis.delete();
        }


        // 4.7) UTF-8エントリ名・UTF-8フラグなしZIP（Linux系ツール製音源）
        {
            byte[] wavA = Voicebank.encodeWav(synthVowel(261.63, 0.6));
            File u8 = writeRawZip(new Object[][]{
                {"クロワ/oto.ini",
                 "あ.wav=- あ,0,60,0,60,20\n".getBytes("UTF-8"), 8},
                {"クロワ/character.txt",
                 "name=クロワテスト\n".getBytes("UTF-8"), 8},
                {"クロワ/あ.wav", wavA, 8},
            }, "UTF-8");
            Voicebank vb = Voicebank.loadZip(u8);
            check("utf8-noflag-name", vb.name.equals("クロワテスト"), "name=" + vb.name);
            Voicebank.Oto o = vb.resolve("あ", 60, "");
            check("utf8-noflag-resolve", o != null && o.dir.equals("クロワ/"),
                o == null ? "null" : o.alias + "@" + o.dir);
            Voicebank.Segment seg = vb.segment(o);
            check("utf8-noflag-segment", seg.samples.length > 1000,
                "len=" + seg.samples.length);
            vb.close();
            u8.delete();
        }


        // 4.8) エイリアス解決モード（連続音⇄単独音）
        {
            File f = File.createTempFile("syndroid-modes", ".zip");
            java.util.zip.ZipOutputStream zo =
                new java.util.zip.ZipOutputStream(new FileOutputStream(f));
            byte[] wav = Voicebank.encodeWav(synthVowel(261.63, 0.4));
            String oto = "a.wav=- あ,0,60,0,60,30\n"
                + "a2.wav=あ,0,60,0,60,30\n"
                + "ai.wav=a い,0,60,0,60,30\n"
                + "i.wav=- い,0,60,0,60,30\n"
                + "au.wav=a う,0,60,0,60,30\n"
                + "ka.wav=- か,0,60,0,60,30\n";
            zo.putNextEntry(new java.util.zip.ZipEntry("oto.ini"));
            zo.write(oto.getBytes("UTF-8")); zo.closeEntry();
            for (String fn : new String[]{"a.wav","a2.wav","ai.wav","i.wav","au.wav","ka.wav"}) {
                zo.putNextEntry(new java.util.zip.ZipEntry(fn));
                zo.write(wav); zo.closeEntry();
            }
            zo.close();
            Voicebank vb = Voicebank.loadZip(f);
            check("alias-vcv-first",
                vb.resolve("い", 60, "a", Voicebank.ResolveMode.VCV_FIRST).alias.equals("a い"), "");
            check("alias-cv-first",
                vb.resolve("い", 60, "a", Voicebank.ResolveMode.CV_FIRST).alias.equals("- い"), "");
            check("alias-vcv-only",
                vb.resolve("い", 60, "a", Voicebank.ResolveMode.VCV_ONLY).alias.equals("a い")
                && vb.resolve("か", 60, "a", Voicebank.ResolveMode.VCV_ONLY) == null
                && vb.resolve("か", 60, "", Voicebank.ResolveMode.VCV_ONLY).alias.equals("- か"), "");
            check("alias-cv-only",
                vb.resolve("い", 60, "a", Voicebank.ResolveMode.CV_ONLY).alias.equals("- い")
                && vb.resolve("う", 60, "a", Voicebank.ResolveMode.CV_ONLY) == null, "");
            check("alias-fallback",
                vb.resolve("う", 60, "a", Voicebank.ResolveMode.CV_FIRST).alias.equals("a う")
                && vb.resolve("か", 60, "a", Voicebank.ResolveMode.VCV_FIRST).alias.equals("- か"), "");
            check("alias-mode-id",
                Voicebank.ResolveMode.fromId("cv-only") == Voicebank.ResolveMode.CV_ONLY
                && Voicebank.ResolveMode.fromId("bogus") == Voicebank.ResolveMode.VCV_FIRST, "");
            vb.close(); f.delete();
        }

        // 4.9) ローマ字→ひらがな変換（a→あ）とモーラ分割
        check("romaji-basic",
            Lyrics.romajiToHiragana("kaeru").equals("かえる")
            && Lyrics.romajiToHiragana("kyou").equals("きょう")
            && Lyrics.romajiToHiragana("a").equals("あ"), "");
        check("romaji-sokuon-n",
            Lyrics.romajiToHiragana("gakkou").equals("がっこう")
            && Lyrics.romajiToHiragana("nn").equals("ん")
            && Lyrics.romajiToHiragana("kanji").equals("かんじ")
            && Lyrics.romajiToHiragana("onna").equals("おんな")
            && Lyrics.romajiToHiragana("issho").equals("いっしょ")
            && Lyrics.romajiToHiragana("matcha").equals("まっちゃ"), "");
        check("romaji-special",
            Lyrics.romajiToHiragana("shi").equals("し")
            && Lyrics.romajiToHiragana("chi").equals("ち")
            && Lyrics.romajiToHiragana("tsu").equals("つ")
            && Lyrics.romajiToHiragana("fa").equals("ふぁ")
            && Lyrics.romajiToHiragana("ti").equals("てぃ")
            && Lyrics.romajiToHiragana("di").equals("でぃ"), "");
        check("lyric-convert-mode",
            Lyrics.convertLyric("ka", true).equals("か")
            && Lyrics.convertLyric("ka", false).equals("ka")
            && Lyrics.convertLyric("か", true).equals("か"), "");
        check("mora-split",
            Lyrics.splitMora("かえるのうた", false).size() == 6
            && Lyrics.splitMora("きゃく、しゃしん。んっ", false)
                .equals(Arrays.asList("きゃ","く","しゃ","し","ん","ん","っ"))
            && Lyrics.splitMora("カエル", false)
                .equals(Arrays.asList("か","え","る")), "");
        check("mora-split-romaji",
            Lyrics.splitMora("kaeru no uta", true).size() == 6
            && Lyrics.splitMora("kaeru", false).size() == 1
            && Lyrics.splitMora("kyou wa, gakkou", true)
                .equals(Arrays.asList("きょ","う","わ","が","っ","こ","う")), "");

        // 4.10) エンベロープ（アタック/サステイン）と等パワークロスフェード
        {
            Envelope.Env slow = new Envelope.Env();
            slow.attackMs = 200;
            check("envelope-attack-gain",
                Envelope.gainAt(slow, 10, 1000, true) < 0.1
                && Envelope.gainAt(new Envelope.Env(), 10, 1000, true) > 0.9,
                "slow=" + Envelope.gainAt(slow, 10, 1000, true));
            Envelope.Env sus = new Envelope.Env();
            sus.decayMs = 100; sus.sustainPct = 50;
            check("envelope-sustain",
                Math.abs(Envelope.gainAt(sus, 500, 2000, true) - 0.5) < 0.01
                && Envelope.gainAt(sus, 20, 2000, true) > 0.8, "");
            double xfIn = Envelope.crossfadeInGain(0.3);
            double xfOut = Envelope.crossfadeOutGain(0.3);
            check("crossfade-linear",
                Math.abs(xfIn + xfOut - 1.0) < 1e-9 && xfIn == 0.3, "");
            // アタックを長くすると冒頭RMSが下がる
            double[] tone = new double[FaveEngine.SR / 2];
            for (int i = 0; i < tone.length; i++)
                tone[i] = 0.5 * Math.sin(2 * Math.PI * 261.63 * i / FaveEngine.SR);
            Envelope.Clip c1 = new Envelope.Clip();
            c1.samples = tone; c1.startSample = 0; c1.beatSample = 0;
            double[] mixDef = Envelope.mix(Arrays.asList(c1), tone.length, FaveEngine.SR);
            Envelope.Clip c2 = new Envelope.Clip();
            c2.samples = tone; c2.startSample = 0; c2.beatSample = 0;
            c2.env = slow;
            double[] mixSlow = Envelope.mix(Arrays.asList(c2), tone.length, FaveEngine.SR);
            int head = FaveEngine.SR / 20; // 冒頭50ms
            double rmsDef = rms(Arrays.copyOf(mixDef, head));
            double rmsSlow = rms(Arrays.copyOf(mixSlow, head));
            System.out.printf("envelope attack head RMS default=%.3f slow=%.3f%n",
                rmsDef, rmsSlow);
            check("envelope-attack-rms", rmsSlow < rmsDef * 0.6,
                "def=" + rmsDef + " slow=" + rmsSlow);
        }

        // 4.11) 連続音接続: 合成音源（VCV）2ノートの接続部RMS
        {
            File f = File.createTempFile("syndroid-vcv", ".zip");
            java.util.zip.ZipOutputStream zo =
                new java.util.zip.ZipOutputStream(new FileOutputStream(f));
            byte[] wav = Voicebank.encodeWav(synthVowel(261.63, 0.8));
            String oto = "a.wav=- あ,0,60,0,60,30\n"
                + "ai.wav=a い,0,60,0,60,30\n";
            zo.putNextEntry(new java.util.zip.ZipEntry("oto.ini"));
            zo.write(oto.getBytes("UTF-8")); zo.closeEntry();
            for (String fn : new String[]{"a.wav", "ai.wav"}) {
                zo.putNextEntry(new java.util.zip.ZipEntry(fn));
                zo.write(wav); zo.closeEntry();
            }
            zo.close();
            Voicebank vb = Voicebank.loadZip(f);
            // 1拍=0.5秒、pre=60ms、overlap=30ms で2ノート接続
            List<Envelope.Clip> clips = new ArrayList<Envelope.Clip>();
            String[] lyrics = {"あ", "い"};
            String prevVowel = "";
            Envelope.Clip prevClip = null;
            for (int k = 0; k < 2; k++) {
                Voicebank.Oto o = vb.resolve(lyrics[k], 60, prevVowel,
                    Voicebank.ResolveMode.VCV_FIRST);
                Voicebank.Segment seg = vb.segment(o);
                double[] r = FaveEngine.render(seg.samples, seg.frq, new Params(),
                    560, seg.fixedMs, 120,
                    new FaveEngine.F0Curve() {
                        public double at(double t) { return 261.63; } });
                Envelope.Clip clip = new Envelope.Clip();
                clip.beatSample = (int)((0.25 + 0.5 * k) * FaveEngine.SR);
                clip.startSample = clip.beatSample
                    - (int)(o.preutterance / 1000 * FaveEngine.SR);
                clip.samples = r;
                clip.overlapMs = o.overlap;
                clip.adjacentPrev = prevClip != null;
                if (prevClip != null) {
                    prevClip.adjacentNext = true;
                    prevClip.nextOverlapMs = o.overlap;
                }
                clips.add(clip);
                prevClip = clip;
                prevVowel = Voicebank.vowelOf(lyrics[k]);
            }
            int total = (int)(1.4 * FaveEngine.SR);
            double[] mixNew = Envelope.mix(clips, total, FaveEngine.SR);
            // 旧方式（フェードイン無し・終端5msフェードのみ）の再現
            double[] mixOld = new double[total];
            for (Envelope.Clip c : clips) {
                for (int i = 0; i < c.samples.length; i++) {
                    int pos = c.startSample + i;
                    if (pos < 0 || pos >= total) continue;
                    double g = 1;
                    int remain = c.samples.length - i;
                    if (remain < FaveEngine.SR / 200)
                        g = (double)remain / (FaveEngine.SR / 200);
                    mixOld[pos] += c.samples[i] * g;
                }
            }
            double preR = rms(Arrays.copyOfRange(mixNew,
                (int)(0.65 * FaveEngine.SR), (int)(0.70 * FaveEngine.SR)));
            double connR = rms(Arrays.copyOfRange(mixNew,
                (int)(0.735 * FaveEngine.SR), (int)(0.765 * FaveEngine.SR)));
            double postR = rms(Arrays.copyOfRange(mixNew,
                (int)(0.80 * FaveEngine.SR), (int)(0.85 * FaveEngine.SR)));
            double connOld = rms(Arrays.copyOfRange(mixOld,
                (int)(0.735 * FaveEngine.SR), (int)(0.765 * FaveEngine.SR)));
            System.out.printf("vcv connection RMS pre=%.3f conn(new)=%.3f "
                + "conn(old)=%.3f post=%.3f%n", preR, connR, connOld, postR);
            check("vcv-connection-rms",
                connR > 0.6 * Math.min(preR, postR)
                && connR < 1.5 * Math.max(preR, postR),
                "pre=" + preR + " conn=" + connR + " post=" + postR);
            vb.close(); f.delete();
        }



        // 4.11b) 連続音タイミング: 母音の頭（倍音構成の切替点）が
        // 先行発声位置からどれだけずれるか実測（遅れ方向の回帰テスト）
        {
            // VCV想定 pre=230/fixed=280 と CV想定 pre=30/fixed=80、
            // 原音ピッチ×目標ピッチの組み合わせで平均ずれを見る
            double[][] vcvCases = {{220,261.63},{261.63,261.63},{330,261.63},{261.63,329.63}};
            double vcvSum = 0;
            for (double[] c : vcvCases) {
                double sh = timingShiftMs(230, 280, 730, c[0], c[1]);
                System.out.printf("vcv timing src=%.0f tgt=%.0f shift=%+.2fms%n", c[0], c[1], sh);
                vcvSum += sh;
            }
            double vcvMean = vcvSum / vcvCases.length;
            check("vcv-timing-mean", Math.abs(vcvMean) < 1.0, "mean=" + vcvMean);
            double cv1 = timingShiftMs(30, 80, 530, 261.63, 261.63);
            double cv2 = timingShiftMs(30, 80, 530, 330, 261.63);
            System.out.printf("cv timing shifts=%+.2f,%+.2fms%n", cv1, cv2);
            check("cv-timing", Math.abs(cv1) < 1.0 && Math.abs(cv2) < 1.0,
                "cv1=" + cv1 + " cv2=" + cv2);
        }

        // 4.11c) 連続音接続の二重化回帰: overlapはoffsetからの位置で、
        // overlap点より前（前母音の頭部）は無音、窓内は線形クロスフェード。
        // 定数信号2クリップで mix が1.0を超えないこと（旧方式は最大1.5）。
        {
            int sr = FaveEngine.SR;
            double[] ones = new double[sr];
            Arrays.fill(ones, 1.0);
            Envelope.Clip a = new Envelope.Clip();
            a.samples = ones; a.startSample = 0; a.beatSample = 0;
            a.adjacentNext = true; a.nextOverlapMs = 30; a.nextPreMs = 290;
            Envelope.Clip b = new Envelope.Clip();
            b.samples = ones;
            b.beatSample = sr;
            b.startSample = sr - (int)(0.290 * sr);
            b.overlapMs = 30; b.adjacentPrev = true; b.prevLenMs = 500;
            double[] m = Envelope.mix(Arrays.asList(a, b), (int)(1.5 * sr), sr);
            double maxBoundary = 0;
            for (int i = (int)(0.70 * sr); i < sr; i++)
                maxBoundary = Math.max(maxBoundary, Math.abs(m[i]));
            // overlap点（0.74s）より前は前ノートのみ = 1.0
            double beforeOvl = m[(int)(0.72 * sr)];
            // 窓の中ほど（0.87s）も線形和で1.0
            double midWin = m[(int)(0.87 * sr)];
            System.out.printf("vcv no-double max=%.3f beforeOvl=%.3f mid=%.3f%n",
                maxBoundary, beforeOvl, midWin);
            check("vcv-no-double",
                maxBoundary < 1.05 && Math.abs(beforeOvl - 1.0) < 0.01
                && Math.abs(midWin - 1.0) < 0.02,
                "max=" + maxBoundary + " before=" + beforeOvl + " mid=" + midWin);
            // 入ってくる側だけなら overlap点より前は完全無音
            double[] inOnly = Envelope.mix(Arrays.asList(b), (int)(1.5 * sr), sr);
            check("vcv-head-silent",
                Math.abs(inOnly[(int)(0.72 * sr)]) < 1e-9
                && inOnly[(int)(0.99 * sr)] > 0.9,
                "head=" + inOnly[(int)(0.72 * sr)]);
        }

        // 4.12) ツール判定（選択/ピッチペン/消しゴム/グループ移動/貼り付け）
        {
            List<double[]> ns = Arrays.asList(
                new double[]{0, 1, 60}, new double[]{1, 1, 62},
                new double[]{2, 1, 64}, new double[]{4, 1, 60});
            List<Integer> sel = ToolMath.rectSelect(ns, 0.5, 2.5, 59, 63);
            check("tool-rect-select", sel.equals(Arrays.asList(0, 1)), "sel=" + sel);
            check("tool-pen-cents",
                Math.abs(ToolMath.penCents(61.5, 60) - 150) < 1e-9
                && ToolMath.penCents(90, 60) == 1200
                && ToolMath.penCents(30, 60) == -1200, "");
            // C4行中心の連続MIDIが60になる
            double cellH = 20, topMidi = 72;
            double yCenter60 = (topMidi - 60 + 0.5) * cellH;
            check("tool-pen-y",
                Math.abs(ToolMath.continuousMidiAtY(topMidi, yCenter60, cellH) - 60) < 1e-9
                && Math.abs(ToolMath.penCents(
                    ToolMath.continuousMidiAtY(topMidi, yCenter60 - cellH, cellH), 60) - 100) < 1e-9, "");
            check("tool-eraser",
                ToolMath.eraserHits(1, 1, 62, 1.5, 62.4)
                && !ToolMath.eraserHits(1, 1, 62, 1.5, 63)
                && ToolMath.eraserStrokeHits(2, 1, 64, 1.5, 60, 2.5, 68), "");
            java.util.Set<Integer> moving = new java.util.HashSet<Integer>(Arrays.asList(0, 1));
            check("tool-group-move",
                ToolMath.groupMoveValid(ns, moving, 0, 2)
                && !ToolMath.groupMoveValid(ns, moving, 1, 0)
                && !ToolMath.groupMoveValid(ns, moving, -1, 0), "");
            List<double[]> clip = Arrays.asList(new double[]{0, 1, 60}, new double[]{1, 1, 62});
            check("tool-paste",
                ToolMath.pasteValid(ns, clip, 6)
                && !ToolMath.pasteValid(ns, clip, 1)
                && !ToolMath.pasteValid(ns, clip, -1), "");
        }

        // 4.13) UST読み込み/書き出し（Shift_JIS・休符・ベンド・VBR・ENV）
        {
            String ust = "[#VERSION]\r\nUST Version1.2\r\n"
                + "[#SETTING]\r\nTempo=140\r\nTracks=1\r\n"
                + "[#0000]\r\nLength=480\r\nLyric=か\r\nNoteNum=60\r\n"
                + "Flags=g-20\r\nIntensity=90\r\nModulation=10\r\nVelocity=120\r\n"
                + "PreUtterance=55\r\nVoiceOverlap=25\r\n"
                + "Envelope=10,20,30,0,80,80,0,%,0,0,100\r\n"
                + "VBR=60,180,40,20,20,0,0\r\n"
                + "PBS=-40\r\nPBW=80,120\r\nPBY=0,100\r\n"
                + "[#0001]\r\nLength=240\r\nLyric=R\r\nNoteNum=60\r\n"
                + "[#0002]\r\nLength=960\r\nLyric=える\r\nNoteNum=64\r\n"
                + "[#TRACKEND]\r\n";
            byte[] ustBytes = ust.getBytes("Shift_JIS");
            check("ust-looks", Ust.looksLikeUst(ustBytes)
                && !Ust.looksLikeUst(new byte[]{'P','K',3,4}), "");
            Sdp.ProjectData up = Ust.parse(ustBytes, "test");
            check("ust-parse", up.bpm == 140 && up.notes.size() == 2
                && up.notes.get(0).lyric.equals("か")
                && up.notes.get(0).midi == 60 && up.notes.get(0).len == 1
                && up.notes.get(1).beat == 1.5 && up.notes.get(1).len == 2
                && up.notes.get(1).midi == 64,
                "bpm=" + up.bpm + " notes=" + up.notes.size());
            Sdp.NoteData un = up.notes.get(0);
            check("ust-params", un.flags.equals("g-20") && un.intensity == 90
                && un.modulation == 10 && un.velocity == 120
                && un.preutteranceMs == 55 && un.overlapMs == 25
                && un.env.attackMs == 10 && un.env.sustainPct == 80
                && un.vibrato.on && un.vibrato.depthCents == 40
                && un.vibrato.periodMs == 180 && un.vibrato.startPct == 40,
                "flags=" + un.flags + " vib=" + un.vibrato.on);
            check("ust-bend", un.bend.size() == 2
                && Math.abs(un.bend.get(1).cents - 100) < 1e-9
                && un.bend.get(1).ratio > 0 && un.bend.get(1).ratio < 0.5,
                "bend=" + un.bend.size());
            // 書き出し→再読み込み往復
            byte[] exported = Ust.export(up);
            Sdp.ProjectData up2 = Ust.parse(exported, "rt");
            check("ust-roundtrip", up2.notes.size() == 2
                && up2.notes.get(0).lyric.equals("か")
                && up2.notes.get(1).beat == 1.5
                && up2.notes.get(0).bend.size() >= 1
                && up2.notes.get(0).vibrato.on,
                "notes=" + up2.notes.size());
            // UTF-8 USTも読める
            Sdp.ProjectData up3 = Ust.parse(ust.getBytes("UTF-8"), "u8");
            check("ust-utf8", up3.notes.size() == 2
                && up3.notes.get(0).lyric.equals("か"), "");
        }

        // 4.14) oto.ini自動推定（無音→子音ノイズ→母音→無音）
        {
            int sr = FaveEngine.SR;
            double[] rec = new double[(int)(0.9 * sr)];
            java.util.Random rnd = new java.util.Random(42);
            // 100ms無音、80ms子音ノイズ、500ms母音(220Hz)、残り無音
            for (int i = (int)(0.10 * sr); i < (int)(0.18 * sr); i++)
                rec[i] = (rnd.nextDouble() * 2 - 1) * 0.25;
            double[] vowel = synthVowel(220, 0.5);
            System.arraycopy(vowel, 0, rec, (int)(0.18 * sr), vowel.length);
            OtoEstimator.Result est = OtoEstimator.estimate(rec, sr);
            System.out.printf("oto estimate left=%.0f consonant=%.0f right=%.0f pre=%.0f overlap=%.0f onset=%.0f vowel=%.0f end=%.0f%n",
                est.leftMs, est.consonantMs, est.rightMs, est.preutteranceMs,
                est.overlapMs, est.onsetMs, est.vowelMs, est.endMs);
            check("oto-onset", est.onsetMs > 60 && est.onsetMs < 160,
                "onset=" + est.onsetMs);
            check("oto-vowel", est.vowelMs > 140 && est.vowelMs < 320,
                "vowel=" + est.vowelMs);
            check("oto-values", est.leftMs >= 0 && est.leftMs < est.vowelMs
                && est.preutteranceMs >= 10 && est.overlapMs >= 5
                && est.consonantMs >= 20 && est.rightMs < -300,
                "left=" + est.leftMs + " pre=" + est.preutteranceMs);
            String line = OtoEstimator.otoLine("か.wav", "- か", est);
            check("oto-line", line.startsWith("か.wav=- か,")
                && line.split(",", -1).length == 6, line);
            // 母音のみ録音でも壊れない
            double[] rec2 = new double[(int)(0.7 * sr)];
            System.arraycopy(synthVowel(261.63, 0.5), 0, rec2, (int)(0.1 * sr),
                (int)(0.5 * sr));
            OtoEstimator.Result est2 = OtoEstimator.estimate(rec2, sr);
            check("oto-vowel-only", est2.preutteranceMs >= 10
                && est2.vowelMs < 300, "vowel=" + est2.vowelMs);
            // 無音でも壊れない
            OtoEstimator.Result est3 = OtoEstimator.estimate(new double[sr / 2], sr);
            check("oto-silence", est3.rightMs < 0, "");
        }

        // 4.13) TSURUエンジン（WORLD方式）
        {
            double[] in = synthVowel(220, 0.5);
            FaveEngine.Frq tfrq = FaveEngine.analyzeYin(in);
            long t0 = System.nanoTime();
            double[] tout = TsuruEngine.render(in, tfrq, new Params(), 1000, 50, 120,
                new FaveEngine.F0Curve() { public double at(double s) { return 329.63; } });
            long ms1 = (System.nanoTime() - t0) / 1000000;
            double est = FaveEngine.analyzeYin(tout).avg;
            double cents = 1200 * Math.log(est / 329.63) / Math.log(2);
            System.out.printf("tsuru len=%d rms=%.3f est=%.1fHz cents=%+.0f time=%dms cache=%d%n",
                tout.length, rms(tout), est, cents, ms1, TsuruEngine.cacheSize());
            check("tsuru-pitch", Math.abs(cents) < 30, "cents=" + cents);
            check("tsuru-length", Math.abs(tout.length - 44100) < 100,
                "len=" + tout.length);
            check("tsuru-rms", rms(tout) > 0.02 && rms(tout) < 0.9,
                "rms=" + rms(tout));
            // 2回目（解析キャッシュあり）500msノートの速度
            t0 = System.nanoTime();
            double[] out2 = TsuruEngine.render(in, tfrq, new Params(), 500, 50, 120,
                new FaveEngine.F0Curve() { public double at(double s) { return 261.63; } });
            long ms2 = (System.nanoTime() - t0) / 1000000;
            System.out.printf("tsuru 500ms note render=%dms (cache hit)%n", ms2);
            check("tsuru-speed", ms2 < 1000, "ms=" + ms2);
            // gフラグでスペクトル重心が動く
            double[] gNeg = TsuruEngine.render(in, tfrq,
                new Params().withFlags("g-80"), 500, 50, 120,
                new FaveEngine.F0Curve() { public double at(double s) { return 261.63; } });
            double[] gPos = TsuruEngine.render(in, tfrq,
                new Params().withFlags("g80"), 500, 50, 120,
                new FaveEngine.F0Curve() { public double at(double s) { return 261.63; } });
            double cNeg = spectralCentroid(gNeg), cBase = spectralCentroid(out2),
                   cPos = spectralCentroid(gPos);
            System.out.printf("tsuru centroid g-80=%.0f base=%.0f g80=%.0f%n",
                cNeg, cBase, cPos);
            check("tsuru-g-flag", cNeg > cBase && cBase > cPos,
                "g-80=" + cNeg + " base=" + cBase + " g80=" + cPos);
            // 連続音タイミング（平均ずれ1ms程度以内）
            double[][] cases = {{220,261.63},{261.63,261.63},{330,261.63},{261.63,329.63}};
            double sum = 0;
            for (double[] c : cases) {
                double sh = timingShiftMs(230, 280, 730, c[0], c[1], true);
                System.out.printf("tsuru vcv timing src=%.0f tgt=%.0f shift=%+.2fms%n",
                    c[0], c[1], sh);
                sum += sh;
            }
            double mean = sum / cases.length;
            check("tsuru-vcv-timing", Math.abs(mean) < 1.0, "mean=" + mean);
            // ベンド/ビブラートが効く（+100cent一定）
            List<PitchCurve.BendPoint> tbend = new ArrayList<PitchCurve.BendPoint>();
            tbend.add(new PitchCurve.BendPoint(0, 100));
            tbend.add(new PitchCurve.BendPoint(1, 100));
            double[] bent = TsuruEngine.render(in, tfrq, new Params(), 800, 50, 120,
                PitchCurve.curve(261.63, tbend, new PitchCurve.Vibrato(), 0.8, 0, 0, 0));
            double bentEst = FaveEngine.analyzeYin(bent).avg;
            double bentCents = 1200 * Math.log(bentEst / 261.63) / Math.log(2);
            System.out.printf("tsuru bend+100 est=%.1fHz cents=%+.0f%n",
                bentEst, bentCents);
            check("tsuru-bend", bentCents > 60 && bentCents < 140,
                "cents=" + bentCents);
        }

        // 最近使ったプロジェクト履歴
        {
            List<RecentProjects.Entry> recent = new ArrayList<RecentProjects.Entry>();
            for (int i = 0; i < 12; i++)
                recent = RecentProjects.add(recent, new RecentProjects.Entry(
                    "content://doc/" + i, "曲" + i, "テト", 1000 + i));
            check("recent-cap", recent.size() == RecentProjects.MAX
                && recent.get(0).uri.equals("content://doc/11"),
                "size=" + recent.size() + " head=" + recent.get(0).uri);
            // 同じURIは重複せず先頭へ寄る
            recent = RecentProjects.add(recent, new RecentProjects.Entry(
                "content://doc/5", "曲5改", "クロワ", 9999));
            int dup = 0;
            for (RecentProjects.Entry e : recent)
                if (e.uri.equals("content://doc/5")) dup++;
            check("recent-dedupe", dup == 1
                && recent.get(0).uri.equals("content://doc/5")
                && recent.get(0).name.equals("曲5改"), "dup=" + dup);
            // シリアライズ往復（タブ・改行・日本語含む）
            recent = RecentProjects.add(recent, new RecentProjects.Entry(
                "content://doc/a b", "タブ\t改行\n曲", "重音テト", 12345));
            List<RecentProjects.Entry> recentBack =
                RecentProjects.deserialize(RecentProjects.serialize(recent));
            check("recent-roundtrip", recentBack.size() == recent.size()
                && recentBack.get(0).uri.equals("content://doc/a b")
                && recentBack.get(0).name.equals("タブ\t改行\n曲")
                && recentBack.get(0).singerName.equals("重音テト")
                && recentBack.get(0).updatedAt == 12345,
                "size=" + recentBack.size());
            List<RecentProjects.Entry> removed =
                RecentProjects.remove(recentBack, "content://doc/a b");
            check("recent-remove", removed.size() == recentBack.size() - 1
                && !removed.get(0).uri.equals("content://doc/a b"), "");
            check("recent-empty", RecentProjects.deserialize("").isEmpty()
                && RecentProjects.deserialize(null).isEmpty(), "");
        }

        // ランダム歌詞＆ノート生成
        {
            List<double[]> existing = new ArrayList<double[]>();
            existing.add(new double[]{0, 2});
            existing.add(new double[]{4, 1});
            List<RandomNotes.GenNote> gen = RandomNotes.generate(
                32, 60, 72, 0, existing, new Random(42));
            boolean okRange = true, okScale = true, okLyric = true;
            List<double[]> all = new ArrayList<double[]>(existing);
            for (RandomNotes.GenNote g : gen) {
                if (g.midi < 60 || g.midi > 72) okRange = false;
                if (!RandomNotes.inScale(g.midi)) okScale = false;
                if (g.lyric == null || g.lyric.isEmpty()
                        || g.lyric.charAt(0) < 'ぁ' || g.lyric.charAt(0) > 'ん')
                    okLyric = false;
                all.add(new double[]{g.beat, g.len});
            }
            boolean okOverlap = true;
            for (int i = 0; i < all.size(); i++)
                if (NoteLayout.overlaps(all.get(i)[0], all.get(i)[1], all, i))
                    okOverlap = false;
            check("random-count", gen.size() == 32, "n=" + gen.size());
            check("random-range", okRange, "");
            check("random-scale", okScale, "");
            check("random-lyric-hiragana", okLyric, "");
            check("random-no-overlap", okOverlap, "");
            // 音域が逆・スケール音が無い範囲でも壊れない
            List<RandomNotes.GenNote> gen2 = RandomNotes.generate(
                4, 61, 61, 0, null, new Random(1));
            check("random-narrow-range", gen2.size() == 4
                && gen2.get(0).midi == 61, "midi=" + gen2.get(0).midi);
            check("random-zero", RandomNotes.generate(0, 60, 72, 0, null,
                new Random(1)).isEmpty(), "");
        }

        // MIDI書き出し/読み込み
        {
            Sdp.ProjectData mp = new Sdp.ProjectData();
            mp.name = "midi-test"; mp.bpm = 140; mp.beatsPerBar = 3;
            String[] lyrics = {"か", "え", "る", "よ"};
            int[] midis = {60, 62, 64, 67};
            for (int i = 0; i < 4; i++) {
                Sdp.NoteData nd = new Sdp.NoteData();
                nd.beat = i * 1.0; nd.len = i == 3 ? 2 : 1;
                nd.midi = midis[i]; nd.lyric = lyrics[i];
                mp.notes.add(nd);
            }
            byte[] midiBytes = Midi.export(mp);
            check("midi-looks", Midi.looksLikeMidi(midiBytes)
                && !Midi.looksLikeMidi(new byte[]{1, 2, 3}), "");
            Sdp.ProjectData midiBack = Midi.parse(midiBytes, "rt");
            boolean notesOk = midiBack.notes.size() == 4;
            for (int i = 0; i < 4 && notesOk; i++) {
                Sdp.NoteData nd = midiBack.notes.get(i);
                notesOk = nd.midi == midis[i] && nd.lyric.equals(lyrics[i])
                    && Math.abs(nd.beat - i) < 0.01
                    && Math.abs(nd.len - (i == 3 ? 2 : 1)) < 0.01;
            }
            check("midi-roundtrip", notesOk
                && Math.abs(midiBack.bpm - 140) < 0.5
                && midiBack.beatsPerBar == 3,
                "notes=" + midiBack.notes.size() + " bpm=" + midiBack.bpm
                + " bar=" + midiBack.beatsPerBar);
            // 壊れたファイルは例外で安全に弾く（クラッシュしない）
            boolean threw = false;
            try { Midi.parse(new byte[]{'M','T','h','d',0,0}, "x"); }
            catch (Exception e) { threw = true; }
            check("midi-broken-header", threw, "");
            threw = false;
            byte[] truncated = new byte[midiBytes.length / 2];
            System.arraycopy(midiBytes, 0, truncated, 0, truncated.length);
            try { Midi.parse(truncated, "x"); }
            catch (Exception e) { threw = true; }
            check("midi-broken-truncated", threw, "");
            threw = false;
            try { Midi.parse("not midi".getBytes("UTF-8"), "x"); }
            catch (Exception e) { threw = true; }
            check("midi-broken-garbage", threw, "");
            // 和音・重なりは単旋律化（同時開始は最高音、重なりは切り詰め）
            Sdp.ProjectData chord = new Sdp.ProjectData();
            chord.bpm = 120;
            int[][] spec = {{0, 60}, {0, 64}, {0, 67}, {2, 62}};
            for (int[] sp : spec) {
                Sdp.NoteData nd = new Sdp.NoteData();
                nd.beat = sp[0]; nd.len = 4; nd.midi = sp[1];
                nd.lyric = "";
                chord.notes.add(nd);
            }
            Sdp.ProjectData mono = Midi.parse(Midi.export(chord), "mono");
            check("midi-monophonic", mono.notes.size() == 2
                && mono.notes.get(0).midi == 67
                && Math.abs(mono.notes.get(0).len - 2) < 0.01
                && mono.notes.get(1).midi == 62
                && mono.notes.get(0).lyric.equals(Midi.DEFAULT_LYRIC),
                "notes=" + mono.notes.size());
        }

        // 再生速度・メトロノーム
        {
            check("speed-normalize",
                Playback.normalizeSpeed(0.5) == 0.5
                && Playback.normalizeSpeed(0.8) == 0.75
                && Playback.normalizeSpeed(1.4) == 1.5
                && Playback.normalizeSpeed(0) == 1.0
                && Playback.normalizeSpeed(Double.NaN) == 1.0
                && Playback.speedLabel(1.0).equals("1.0x")
                && Playback.speedLabel(0.75).equals("0.75x"), "");
            double[] mix = new double[FaveEngine.SR * 2];
            Playback.addMetronomeClicks(mix, FaveEngine.SR, 120, 4, 4);
            double atBeat0 = 0, atBeat1 = 0, between = 0;
            for (int i = 0; i < 1000; i++) {
                atBeat0 = Math.max(atBeat0, Math.abs(mix[i]));
                atBeat1 = Math.max(atBeat1,
                    Math.abs(mix[FaveEngine.SR / 2 + i]));
                between = Math.max(between,
                    Math.abs(mix[FaveEngine.SR / 4 + i]));
            }
            check("metronome-clicks", atBeat0 > 0.2 && atBeat1 > 0.1
                && atBeat0 > atBeat1 && between < 0.001,
                "accent=" + atBeat0 + " beat=" + atBeat1
                + " between=" + between);
        }

        // v1.3 神機能（NoteOps）
        {
            java.util.function.Supplier<List<Sdp.NoteData>> mk = () -> {
                List<Sdp.NoteData> list = new ArrayList<Sdp.NoteData>();
                String[] ly = {"か", "え", "る", "を"};
                int[] mi = {60, 62, 64, 65};
                for (int i = 0; i < 4; i++) {
                    Sdp.NoteData nd = new Sdp.NoteData();
                    nd.beat = i; nd.len = 1; nd.midi = mi[i]; nd.lyric = ly[i];
                    list.add(nd);
                }
                return list;
            };
            List<Sdp.NoteData> d1 = mk.get();
            check("ops-split", NoteOps.split(d1, null) == 4
                && d1.size() == 8 && d1.get(0).len == 0.5
                && d1.get(1).beat == 0.5, "size=" + d1.size());
            List<Sdp.NoteData> d2 = mk.get();
            d2.get(1).midi = 60; d2.get(1).lyric = "か";
            check("ops-join", NoteOps.join(d2) == 1 && d2.size() == 3
                && d2.get(0).len == 2, "size=" + d2.size());
            List<Sdp.NoteData> d3 = mk.get();
            d3.get(0).beat = 0.13; d3.get(1).beat = 1.3;
            NoteOps.quantize(d3, null, 0.25);
            check("ops-quantize", d3.get(0).beat == 0.25
                || d3.get(0).beat == 0, "beat=" + d3.get(0).beat);
            List<Sdp.NoteData> d4 = mk.get();
            d4.get(0).len = 0.5;
            check("ops-legato", NoteOps.legato(d4, null) >= 1
                && d4.get(0).len == 1, "len=" + d4.get(0).len);
            List<Sdp.NoteData> d5 = mk.get();
            NoteOps.staccato(d5, null);
            check("ops-staccato", d5.get(0).len == 0.5, "");
            List<Sdp.NoteData> d6 = mk.get();
            NoteOps.reverseTime(d6, null);
            boolean revOk = true;
            for (int i = 1; i < d6.size(); i++)
                if (d6.get(i).beat < d6.get(i - 1).beat + d6.get(i - 1).len - 1e-9)
                    revOk = false;
            check("ops-reverse", revOk && d6.size() == 4, "");
            List<Sdp.NoteData> d7 = mk.get();
            int beforeMirror = d7.get(0).midi;
            check("ops-mirror", NoteOps.mirror(d7, null) == 4
                && d7.get(0).midi != beforeMirror, "midi=" + d7.get(0).midi);
            List<Sdp.NoteData> d8 = mk.get();
            check("ops-octave", NoteOps.octave(d8, null, 12) == 4
                && d8.get(0).midi == 72
                && NoteOps.octave(d8, null, 60) == -1, "");
            List<Sdp.NoteData> d9 = mk.get();
            d9.get(0).midi = 61; // C# -> C or D
            NoteOps.scaleSnap(d9, null, 0);
            check("ops-scale-snap", d9.get(0).midi == 60 || d9.get(0).midi == 62,
                "midi=" + d9.get(0).midi);
            List<Sdp.NoteData> d10 = mk.get();
            check("ops-copy-bar", NoteOps.copyBar(d10, 0, 4) == 4
                && d10.size() == 8 && d10.get(4).beat == 4, "size=" + d10.size());
            List<Sdp.NoteData> d11 = mk.get();
            check("ops-delete-bar", NoteOps.deleteBar(d11, 0, 4) == 4
                && d11.isEmpty(), "");
            List<Sdp.NoteData> d12 = mk.get();
            NoteOps.insertEmptyBar(d12, 0, 4);
            check("ops-insert-bar", d12.get(0).beat == 4, "");
            List<Sdp.NoteData> d13 = mk.get();
            check("ops-lyric-replace",
                NoteOps.lyricSearchReplace(d13, "を", "お") == 1
                && d13.get(3).lyric.equals("お"), "");
            List<Sdp.NoteData> d14 = mk.get();
            NoteOps.vowelOnly(d14, null);
            check("ops-vowel-only", d14.get(0).lyric.equals("あ")
                && d14.get(1).lyric.equals("え")
                && d14.get(2).lyric.equals("う")
                && d14.get(3).lyric.equals("お"),
                d14.get(0).lyric + d14.get(1).lyric);
            List<Sdp.NoteData> d15 = mk.get();
            NoteOps.insertRest(d15, 2, 1);
            check("ops-insert-rest", d15.get(2).beat == 3
                && d15.get(0).beat == 0, "");
            List<Sdp.NoteData> d16 = mk.get();
            d16.get(0).flags = "g10B20";
            NoteOps.setGlobalGFlag(d16, -5);
            check("ops-gflag", d16.get(0).flags.equals("B20g-5")
                && d16.get(1).flags.equals("g-5"), d16.get(0).flags);
            NoteOps.Stats st = NoteOps.stats(mk.get());
            check("ops-stats", st.noteCount == 4 && st.lyricKinds == 4
                && st.minMidi == 60 && st.maxMidi == 65, "");
            List<Sdp.NoteData> d17 = mk.get();
            NoteOps.humanize(d17, null, new Random(1));
            boolean humOk = true;
            for (Sdp.NoteData nd : d17)
                if (nd.intensity < 90 || nd.intensity > 110) humOk = false;
            check("ops-humanize", humOk, "");
        }

        // v1.3 FX
        {
            double[] mono = new double[FaveEngine.SR];
            for (int i = 0; i < mono.length; i++)
                mono[i] = Math.sin(2 * Math.PI * 440 * i / FaveEngine.SR) * 0.5;
            Fx.Settings fs = new Fx.Settings();
            fs.pan = -1;
            double[][] st = Fx.process(mono, FaveEngine.SR, fs);
            double lPeak = 0, rPeak = 0;
            for (int i = 0; i < mono.length; i++) {
                lPeak = Math.max(lPeak, Math.abs(st[0][i]));
                rPeak = Math.max(rPeak, Math.abs(st[1][i]));
            }
            check("fx-pan-left", lPeak > 0.3 && rPeak < 0.01,
                "L=" + lPeak + " R=" + rPeak);
            Fx.Settings fs2 = new Fx.Settings();
            fs2.reverb = 0.8; fs2.echo = 0.5; fs2.chorus = 0.5;
            fs2.normalize = true; fs2.fadeInSec = 0.1; fs2.fadeOutSec = 0.1;
            double[][] st2 = Fx.process(mono, FaveEngine.SR, fs2);
            double peak2 = 0;
            for (int i = 0; i < mono.length; i++)
                peak2 = Math.max(peak2, Math.abs(st2[0][i]));
            check("fx-chain", peak2 > 0.5 && peak2 <= 0.98
                && Math.abs(st2[0][0]) < 0.01, "peak=" + peak2);
            // デフォルト設定のままFXを通しても無音にならない（v1.3無音バグ回帰）
            Fx.Settings def = new Fx.Settings();
            double[][] stDef = Fx.process(mono, FaveEngine.SR, def);
            double rmsL = rms(stDef[0]), rmsR = rms(stDef[1]);
            System.out.printf("fx default RMS L=%.3f R=%.3f (入力%.3f)%n",
                rmsL, rmsR, rms(mono));
            check("fx-default-not-silent", rmsL > 0.1 && rmsR > 0.1,
                "L=" + rmsL + " R=" + rmsR);
            // 異常な0/NaN設定のガード
            Fx.Settings badFx = new Fx.Settings();
            badFx.master = 0; badFx.eqLow = 0; badFx.eqHigh = Double.NaN;
            badFx.pan = Double.NaN; badFx.reverb = Double.NaN;
            badFx.sanitize();
            double[][] stBad = Fx.process(mono, FaveEngine.SR, badFx);
            check("fx-sanitize-zero",
                badFx.master == 1 && badFx.eqLow == 1 && badFx.eqHigh == 1
                && rms(stBad[0]) > 0.1 && rms(stBad[1]) > 0.1,
                "master=" + badFx.master + " rmsL=" + rms(stBad[0]));
            // ストリーミングバッファは最小値以上を確保
            check("stream-buffer",
                Playback.streamBufferBytes(17640) >= 35280
                && Playback.streamBufferBytes(0) == 65536
                && Playback.streamBufferBytes(-1) == 65536, "");
            check("lane-math",
                Math.abs(Playback.laneValueFromY(0, 100, 150) - 150) < 0.01
                && Math.abs(Playback.laneValueFromY(100, 100, 150)) < 0.01
                && Math.abs(Playback.laneYFromValue(75, 100, 150) - 50) < 0.01,
                "");
        }

        // おまかせ
        {
            List<Sdp.NoteData> notes = new ArrayList<Sdp.NoteData>();
            String[] ly = {"を", "a か", "しょ", "ん"};
            for (int i = 0; i < 4; i++) {
                Sdp.NoteData nd = new Sdp.NoteData();
                nd.beat = i; nd.len = i == 3 ? 2 : 1;
                nd.midi = 60 + i; nd.lyric = ly[i];
                nd.vibrato.on = true; nd.vibrato.depthCents = 99;
                notes.add(nd);
            }
            Omakase.Settings os = new Omakase.Settings();
            Omakase.Result res = Omakase.apply(notes, null, os, 120, null);
            check("omakase-wo", notes.get(0).lyric.contains("お")
                && !notes.get(0).lyric.contains("を"), notes.get(0).lyric);
            check("omakase-head-dash", notes.get(0).lyric.startsWith("- "),
                notes.get(0).lyric);
            check("omakase-cv", notes.get(1).lyric.equals("か")
                && res.suggestCvFirst, notes.get(1).lyric);
            check("omakase-velocity-volume",
                notes.get(0).velocity == 130
                && notes.get(0).intensity == 95, // お = 100*0.95
                "vel=" + notes.get(0).velocity
                + " int=" + notes.get(0).intensity);
            check("omakase-vibrato", notes.get(0).vibrato.on
                && notes.get(0).vibrato.depthCents == 20
                && notes.get(3).vibrato.depthCents == 50,
                "d0=" + notes.get(0).vibrato.depthCents
                + " d3=" + notes.get(3).vibrato.depthCents);
            check("omakase-ending", res.endingAdded == 1
                && notes.size() == 5
                && notes.get(4).lyric.equals("a R")
                && notes.get(4).len == 0.5,
                "added=" + res.endingAdded + " size=" + notes.size());
            check("omakase-portamento", notes.get(0).portamentoMs == 100,
                "port=" + notes.get(0).portamentoMs);
        }

        // リリースノートデータ
        {
            List<ReleaseNotes.Entry> notes = ReleaseNotes.all();
            // v1.3.7 が先頭、旧バージョンの項目も残る
            check("release-notes-versions",
                notes.size() == 30 && notes.get(0).version.equals("2.4.1")
                && notes.get(1).version.equals("2.4.0")
                && notes.get(2).version.equals("2.3.0")
                && notes.get(3).version.equals("2.2.2")
                && notes.get(4).version.equals("2.2.1")
                && notes.get(5).version.equals("2.2.0")
                && notes.get(6).version.equals("2.1.1")
                && notes.get(7).version.equals("2.1.0")
                && notes.get(8).version.equals("2.0.2")
                && notes.get(9).version.equals("2.0.1")
                && notes.get(10).version.equals("2.0.0")
                && notes.get(11).version.equals("1.4.0-beta.7")
                && notes.get(12).version.equals("1.4.0-beta.6")
                && notes.get(13).version.equals("1.4.0-beta.5")
                && notes.get(14).version.equals("1.4.0-beta.4")
                && notes.get(15).version.equals("1.4.0-beta.3")
                && notes.get(16).version.equals("1.4.0-beta.2")
                && notes.get(17).version.equals("1.4.0-beta.1")
                && notes.get(18).version.equals("1.3.7")
                && notes.get(19).version.equals("1.3.6")
                && notes.get(20).version.equals("1.3.5")
                && notes.get(21).version.equals("1.3.4")
                && notes.get(22).version.equals("1.3.3")
                && notes.get(23).version.equals("1.3.2")
                && notes.get(24).version.equals("1.3.1")
                && notes.get(25).version.equals("1.3")
                && notes.get(26).version.equals("1.2.1")
                && notes.get(27).version.equals("1.2")
                && notes.get(28).version.equals("1.1-pre")
                && notes.get(29).version.equals("1.0")
                && !notes.get(1).ja.isEmpty() && !notes.get(1).en.isEmpty()
                && !notes.get(6).ja.isEmpty() && !notes.get(6).en.isEmpty(),
                "entries=" + notes.size());
            check("release-notes-latest",
                notes.get(0).version.equals(ReleaseNotes.VERSION_NAME)
                && ReleaseNotes.VERSION_NAME.equals("2.4.1")
                && ReleaseNotes.VERSION_CODE == 44
                && ReleaseNotes.text(false).contains("v2.4.1")
                && ReleaseNotes.text(false).contains("v2.3.0")
                && ReleaseNotes.text(false).contains("v2.2.2")
                && ReleaseNotes.text(false).contains("v2.2.1")
                && ReleaseNotes.text(false).contains("v2.2.0")
                && ReleaseNotes.text(false).contains("v2.1.1")
                && ReleaseNotes.text(false).contains("v2.0.0")
                && ReleaseNotes.text(false).contains("v1.4.0-beta.7")
                && ReleaseNotes.text(false).contains("v1.3.5")
                && ReleaseNotes.text(false).contains("v1.3.4")
                && ReleaseNotes.text(false).contains("v1.3.3")
                && ReleaseNotes.text(false).contains("v1.3")
                && ReleaseNotes.text(false).contains("v1.2.1")
                && ReleaseNotes.text(false).contains("v1.2")
                && ReleaseNotes.text(false).contains("v1.1-pre")
                && ReleaseNotes.text(false).contains("v1.0")
                && ReleaseNotes.text(true).contains("v1.2"), "");
            // ピッチパターン（開始5種・終了5種）
            {
                double[] startFirst = {-200, 150, -400, -80, 0};
                double[] endLast = {-200, 150, -400, -80, -150};
                boolean okStart = true, okEnd = true, okShort = true;
                for (int i = 0; i < 5; i++) {
                    List<PitchCurve.BendPoint> sp =
                        PitchPatterns.startPoints(i, 1.0);
                    okStart &= sp.get(0).ratio == 0
                        && sp.get(0).cents == startFirst[i]
                        && sp.get(sp.size() - 1).cents == 0
                        && sp.get(sp.size() - 1).ratio <= 0.5;
                    List<PitchCurve.BendPoint> ep =
                        PitchPatterns.endPoints(i, 1.0);
                    okEnd &= ep.get(0).cents == 0
                        && ep.get(0).ratio >= 0.5
                        && ep.get(ep.size() - 1).ratio == 1.0
                        && ep.get(ep.size() - 1).cents == endLast[i];
                    // 短いノートでも範囲内・昇順・中間で干渉しない
                    List<PitchCurve.BendPoint> both = PitchPatterns.applyEnd(
                        PitchPatterns.applyStart(null, i, 0.25), i, 0.25);
                    double prev = -1;
                    for (PitchCurve.BendPoint b : both) {
                        okShort &= b.ratio >= 0 && b.ratio <= 1
                            && b.ratio >= prev
                            && Math.abs(b.cents) <= 400;
                        prev = b.ratio;
                    }
                }
                check("pitch-patterns-start", okStart, "");
                check("pitch-patterns-end", okEnd, "");
                check("pitch-patterns-short-note", okShort, "");
                // 開始と終了を組み合わせても互いを壊さない・中間点保持
                List<PitchCurve.BendPoint> base =
                    new ArrayList<PitchCurve.BendPoint>();
                base.add(new PitchCurve.BendPoint(0.5, 30));
                List<PitchCurve.BendPoint> combo = PitchPatterns.applyEnd(
                    PitchPatterns.applyStart(base, 2, 2.0), 2, 2.0);
                boolean hasMid = false;
                for (PitchCurve.BendPoint b : combo)
                    if (b.ratio == 0.5 && b.cents == 30) hasMid = true;
                check("pitch-patterns-combo",
                    combo.get(0).cents == -400
                    && combo.get(combo.size() - 1).cents == -400
                    && hasMid, "pts=" + combo.size());
            }
            check("experimental-flag",
                Experimental.ALL.length >= 1
                && Experimental.FLAG_RANDOM_NOTES.equals(Experimental.ALL[0]), "");
        }

        // ピンチズーム計算（中心固定・上下限クランプ）
        {
            check("zoom-clamp",
                ZoomMath.clampZoom(1) == 1
                && ZoomMath.clampZoom(100) == ZoomMath.MAX_ZOOM
                && ZoomMath.clampZoom(0.01) == ZoomMath.MIN_ZOOM
                && ZoomMath.clampZoom(0) == 1
                && ZoomMath.clampZoom(Double.NaN) == 1, "");
            check("zoom-axis-factor",
                ZoomMath.axisFactor(100, 200, 24) == 2
                && ZoomMath.axisFactor(200, 100, 24) == 0.5
                && ZoomMath.axisFactor(10, 200, 24) == 1
                && ZoomMath.axisFactor(100, 5, 24) == 1, "");
            // 中心固定: ズーム前後で中心下の拍が同じ画面位置にある
            double off = ZoomMath.zoomedBeatOffset(4, 300, 50, 100);
            check("zoom-beat-focus-fixed",
                Math.abs((4 + 300 / 50.0) - (off + 300 / 100.0)) < 1e-9
                && off == 7, "off=" + off);
            check("zoom-beat-offset-nonnegative",
                ZoomMath.zoomedBeatOffset(0, 100, 50, 25) == 0, "");
            double top = ZoomMath.zoomedTopMidi(72, 200, 20, 40, 36, 112);
            check("zoom-midi-focus-fixed",
                Math.abs((72 - 200 / 20.0) - (top - 200 / 40.0)) < 1e-9
                && top == 67, "top=" + top);
            check("zoom-midi-clamp",
                ZoomMath.zoomedTopMidi(112, 0, 20, 5, 36, 112) == 112
                && ZoomMath.zoomedTopMidi(36, 400, 20, 80, 36, 112) == 36, "");
        }

        // 移調の範囲チェック（クランプせず中止する判定）
        {
            List<Integer> midis = Arrays.asList(60, 64, 67);
            check("transpose-ok",
                ToolMath.canTranspose(midis, 12, 24, 108)
                && ToolMath.canTranspose(midis, -24, 24, 108),
                "");
            check("transpose-out-of-range",
                !ToolMath.canTranspose(Arrays.asList(60, 108), 1, 24, 108)
                && !ToolMath.canTranspose(Arrays.asList(24, 60), -1, 24, 108)
                && !ToolMath.canTranspose(midis, 0, 24, 108)
                && !ToolMath.canTranspose(new ArrayList<Integer>(), 5, 24, 108),
                "");
            check("transpose-boundary",
                ToolMath.canTranspose(Arrays.asList(96), 12, 24, 108)
                && ToolMath.canTranspose(Arrays.asList(36), -12, 24, 108), "");
        }

        // スナップ計算（1/4=1拍, 1/8=0.5, 1/16=0.25, なし=0）
        {
            check("snap-beat",
                UiMath.snapBeat(2.7, 1) == 2
                && UiMath.snapBeat(2.7, 0.5) == 2.5
                && UiMath.snapBeat(2.7, 0.25) == 2.5
                && UiMath.snapBeat(2.74, 0.25) == 2.5
                && UiMath.snapBeat(2.75, 0.25) == 2.75
                && UiMath.snapBeat(-1, 0.25) == 0, "");
            check("snap-beat-free",
                Math.abs(UiMath.snapBeat(2.734, 0) - 2.73) < 1e-9
                && UiMath.snapBeat(-0.5, 0) == 0, "");
            check("snap-length-grid",
                UiMath.resizedLength(1, 60, 100, 0.5, 0.25) == 1.5
                && UiMath.resizedLength(1, 30, 100, 1, 0.25) == 1
                && Math.abs(UiMath.resizedLength(1, 33, 100, 0, 0.25) - 1.33) < 1e-9
                && UiMath.resizedLength(1, -500, 100, 0, 0.25) == 0.25, "");
            check("snap-moved-beat",
                UiMath.movedBeat(2, 60, 100, 0.5) == 2.5
                && Math.abs(UiMath.movedBeat(2, 33, 100, 0) - 2.33) < 1e-9
                && UiMath.normalizeSnap(0.5) == 0.5
                && UiMath.normalizeSnap(0) == 0
                && UiMath.normalizeSnap(0.3) == 0.25, "");
        }

        // 自動保存データの往復
        {
            Sdp.ProjectData autoProj = new Sdp.ProjectData();
            autoProj.name = "自動保存テスト";
            autoProj.bpm = 140;
            autoProj.beatsPerBar = 3;
            autoProj.singerId = "singer-x";
            autoProj.singerName = "テスト音源";
            Sdp.NoteData nd = new Sdp.NoteData();
            nd.beat = 1.5; nd.len = 0.5; nd.midi = 67; nd.lyric = "か";
            autoProj.notes.add(nd);
            long savedAt = 1766000000000L;
            byte[] bytes = AutoSave.encode(autoProj, savedAt);
            AutoSave.Data autoBack = AutoSave.decode(bytes);
            check("autosave-roundtrip",
                autoBack.savedAt == savedAt
                && autoBack.project.name.equals("自動保存テスト")
                && autoBack.project.bpm == 140
                && autoBack.project.beatsPerBar == 3
                && autoBack.project.notes.size() == 1
                && autoBack.project.notes.get(0).midi == 67
                && autoBack.project.notes.get(0).lyric.equals("か"),
                "savedAt=" + autoBack.savedAt);
            // .sdp としてもそのまま読める
            check("autosave-is-sdp",
                Sdp.parse(bytes).notes.size() == 1, "");
            check("autosave-worth-restoring",
                AutoSave.worthRestoring(autoBack)
                && !AutoSave.worthRestoring(
                    AutoSave.decode(AutoSave.encode(new Sdp.ProjectData(), 1)))
                && !AutoSave.worthRestoring(null), "");
            boolean threw = false;
            try { AutoSave.decode(new byte[]{1, 2, 3}); }
            catch (Exception e) { threw = true; }
            check("autosave-broken", threw, "");
        }

        // 5) 実音源ZIP（引数で渡されたら）: 解析のみ読み込み→複数ノート合成
        for (String path : args) {
            if (path.endsWith(".zip")) {
                long memBefore = usedMem();
                Voicebank vb = Voicebank.loadZip(new File(path));
                long memAfterLoad = usedMem();
                System.out.println("bank: " + vb.name + " aliases=" + vb.aliasCount()
                    + " cacheAfterLoad=" + vb.wavCacheSize()
                    + " memDeltaMB=" + (memAfterLoad - memBefore) / 1048576);
                check("bank-lazy-load", vb.wavCacheSize() == 0,
                    "cache=" + vb.wavCacheSize());
                Voicebank.Oto oto = vb.resolve("あ", 60, "");
                check("bank-resolve", oto != null, oto == null ? "null" : oto.alias);
                Voicebank.Segment seg = vb.segment(oto);
                double[] r = FaveEngine.render(seg.samples, seg.frq, new Params(),
                    800, seg.fixedMs, 120,
                    new FaveEngine.F0Curve() { public double at(double s) { return 261.63; } });
                double p2 = estimatePitch(r);
                System.out.printf("bank render len=%d rms=%.3f pitch=%.1fHz (期待261.6)%n",
                    r.length, rms(r), p2);
                check("bank-pitch", Math.abs(p2 - 261.63) / 261.63 < 0.08, "pitch=" + p2);
                check("bank-rms", rms(r) > 0.01, "rms=" + rms(r));
                // 実音源レンダリング→デフォルトFXでも無音にならない
                double[][] bankFx = Fx.process(r, FaveEngine.SR,
                    new Fx.Settings());
                System.out.printf("bank fx default RMS L=%.3f R=%.3f%n",
                    rms(bankFx[0]), rms(bankFx[1]));
                check("bank-fx-default-not-silent",
                    rms(bankFx[0]) > 0.01 && rms(bankFx[1]) > 0.01,
                    "L=" + rms(bankFx[0]) + " R=" + rms(bankFx[1]));
                // 複数ノート分（40音以上）読んでもキャッシュは上限32以内
                int read = 0;
                for (String lyric : vb.lyricCandidates()) {
                    Voicebank.Oto o = vb.resolve(lyric, 60, "");
                    if (o == null) continue;
                    try { vb.segment(o); read++; } catch (IOException ignored) {}
                    if (read >= 48) break;
                }
                System.out.println("bank segments read=" + read
                    + " cache=" + vb.wavCacheSize()
                    + " memDeltaMB=" + (usedMem() - memBefore) / 1048576);
                check("bank-cache-limit", read >= 40 && vb.wavCacheSize() <= 32,
                    "read=" + read + " cache=" + vb.wavCacheSize());
                // 連続音解決
                Voicebank.Oto vcv = vb.resolve("い", 60, "a");
                System.out.println("vcv a い -> " + (vcv == null ? "null" : vcv.alias));
                vb.close();
            }
        }

        // ---- ベータ機能 + LineUnU（合成ONNXモデルで検証） ----
        {
            // Beta純ロジック
            check("beta-sample", Beta.sampleSong(false).notes.size() >= 16
                && Beta.sampleSong(true).name.equals("Sample Song"), "");
            List<Sdp.NoteData> mel = Beta.melodyOverChords(0, 4, 4, 123L, null);
            boolean noOverlap = true; double prevEnd = -1;
            List<Sdp.NoteData> sortedMel = new ArrayList<Sdp.NoteData>(mel);
            Collections.sort(sortedMel, new Comparator<Sdp.NoteData>() {
                public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                    return Double.compare(a.beat, b.beat);
                }
            });
            for (Sdp.NoteData nd : sortedMel) {
                if (nd.beat < prevEnd - 1e-9) noOverlap = false;
                prevEnd = nd.beat + nd.len;
            }
            check("beta-melody", !mel.isEmpty() && noOverlap, "n=" + mel.size());
            check("beta-chord-guide",
                Beta.chordGuideNotes(0, 4, 4).size() == 4, "");
            check("beta-tap-tempo",
                Math.abs(Beta.tapTempo(new long[]{0, 500, 1000, 1500}) - 120) < 1
                && Double.isNaN(Beta.tapTempo(new long[]{0})), "");
            check("beta-time-sig", Beta.beatsPerBar(6, 8) == 3.0, "");
            Map<String, String> sm = new TreeMap<String, String>();
            sm.put("a", "1"); sm.put("b", "x=y");
            check("beta-settings-io",
                Beta.importSettings(Beta.exportSettings(sm)).equals(sm), "");
            check("beta-tutorial-faq", Beta.tutorial(false).length >= 5
                && Beta.faq(false).length >= 6
                && Beta.tutorial(true).length >= 5, "");
            check("beta-note-color",
                Beta.noteColor(60, 1, 0) != Beta.noteColor(61, 1, 0)
                && Beta.noteColor(60, 0.25, 1) != Beta.noteColor(60, 4, 1), "");

            // 音素変換
            check("lineunu-phonemes",
                LineUnu.lyricToPhonemes("か").equals(Arrays.asList("k", "a"))
                && LineUnu.lyricToPhonemes("a しょ").equals(Arrays.asList("sh", "o"))
                && LineUnu.lyricToPhonemes("ん").equals(Arrays.asList("N")), "");

            // 合成ONNX: MatMul+Add
            float[] bias16 = new float[8];
            Arrays.fill(bias16, 0.5f);
            Onnx.Model gemm = Onnx.parse(synthGemmModel(16, 8, bias16));
            Onnx.Tensor in = new Onnx.Tensor(new int[]{1, 3, 16});
            Arrays.fill(in.data, 0.1f);
            Onnx.Tensor gout = gemm.run1(in);
            check("onnx-matmul-add", gout.shape.length == 3
                && gout.shape[1] == 3 && gout.shape[2] == 8
                && Math.abs(gout.data[0]) > 0.01, gout.shapeStr());
            check("onnx-unsupported-list", gemm.unsupportedOps().isEmpty(), "");

            // 合成ONNX: GRU（hidden=4, input=3, seq=2, batch=1）
            {
                int H = 4, I = 3;
                float[] W = new float[3 * H * I], R = new float[3 * H * H];
                float[] B = new float[6 * H];
                java.util.Random rnd = new java.util.Random(7);
                for (int i = 0; i < W.length; i++) W[i] = (rnd.nextFloat() - .5f) * .4f;
                for (int i = 0; i < R.length; i++) R[i] = (rnd.nextFloat() - .5f) * .4f;
                byte[] graph = cat(
                    pbField(1, pbNode("GRU",
                        new String[]{"x", "W", "R", "B"}, new String[]{"y", "yh"},
                        pbAttrInt("hidden_size", H))),
                    pbField(5, pbTensor("W", new int[]{1, 3 * H, I}, W)),
                    pbField(5, pbTensor("R", new int[]{1, 3 * H, H}, R)),
                    pbField(5, pbTensor("B", new int[]{1, 6 * H}, B)),
                    pbField(11, pbValueInfo("x", 2, 1, I)),
                    pbField(12, pbValueInfo("y", 2, 1, H)));
                Onnx.Model gru = Onnx.parse(pbModel(graph));
                Onnx.Tensor gx = new Onnx.Tensor(new int[]{2, 1, I});
                Arrays.fill(gx.data, 0.3f);
                Onnx.Tensor gy = gru.run1(gx);
                boolean bounded = true;
                for (float v : gy.data) if (Math.abs(v) > 1.01f) bounded = false;
                check("onnx-gru", gy.shape[0] == 2 && gy.shape[2] == 1 && gy.shape[3] == H
                    && bounded, gy.shapeStr());
            }
            // 合成ONNX: Conv1d + Relu + Transpose + Concat + Slice
            {
                float[] cw = new float[2 * 1 * 3];
                Arrays.fill(cw, 0.25f);
                byte[] graph = cat(
                    pbField(1, pbNode("Conv", new String[]{"x", "W", "B"},
                        new String[]{"c"}, pbAttrInts("pads", 1, 1))),
                    pbField(1, pbNode("Relu", new String[]{"c"}, new String[]{"y"})),
                    pbField(5, pbTensor("W", new int[]{2, 1, 3}, cw)),
                    pbField(5, pbTensor("B", new int[]{2}, new float[]{0, 0})),
                    pbField(11, pbValueInfo("x", 1, 1, 5)),
                    pbField(12, pbValueInfo("y", 1, 2, 5)));
                Onnx.Model conv = Onnx.parse(pbModel(graph));
                Onnx.Tensor cx = new Onnx.Tensor(new int[]{1, 1, 5});
                Arrays.fill(cx.data, 1f);
                Onnx.Tensor cy = conv.run1(cx);
                check("onnx-conv-relu", cy.shape[1] == 2 && cy.shape[2] == 5
                    && cy.data[2] > 0.5f, cy.shapeStr() + " v=" + cy.data[2]);
            }
            // 未対応オペレータは例外で知らせる（落とさない）
            {
                byte[] graph = cat(
                    pbField(1, pbNode("MysteryOp", new String[]{"x"},
                        new String[]{"y"})),
                    pbField(11, pbValueInfo("x", 1, 4)),
                    pbField(12, pbValueInfo("y", 1, 4)));
                Onnx.Model badModel = Onnx.parse(pbModel(graph));
                boolean threw = false;
                try {
                    badModel.run1(new Onnx.Tensor(new int[]{1, 4}));
                } catch (Onnx.UnsupportedOpException e) {
                    threw = e.getMessage().contains("MysteryOp");
                }
                check("onnx-unsupported-op", threw
                    && badModel.unsupportedOps().contains("MysteryOp"), "");
            }
            // ENUNU音源ZIP（合成）→ LineUnU合成まで
            {
                int inDim = 16, mgc = 40, outDim = mgc + 3; // +lf0+vuv+bap
                float[] bias = new float[outDim];
                bias[mgc] = 5.57f;     // lf0 ≒ log(261Hz)
                bias[mgc + 1] = 1f;    // vuv
                byte[] acoustic = synthGemmModel(inDim, outDim, bias);
                float[] durBias = new float[1];
                durBias[0] = 20f;      // 20フレーム=100ms
                byte[] duration = synthGemmModel(inDim, 1, durBias);
                File zipFile = File.createTempFile("enunu-test", ".zip");
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zipFile));
                zos.putNextEntry(new java.util.zip.ZipEntry("enuconfig.yaml"));
                zos.write(("name: TestENUNU\n"
                    + "duration_model: duration.onnx\n"
                    + "acoustic_model: acoustic.onnx\n").getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("duration.onnx"));
                zos.write(duration); zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("acoustic.onnx"));
                zos.write(acoustic); zos.closeEntry();
                zos.close();
                Enunu.Info info = Enunu.inspectZip(zipFile);
                check("enunu-inspect", info.enunu
                    && "TestENUNU".equals(info.name), info.summary(false));
                LineUnu.Engine engine = LineUnu.load(zipFile);
                check("lineunu-load", engine.ready()
                    && engine.durationModel != null, engine.describe(false));
                Sdp.ProjectData sampleProj = Beta.sampleSong(false);
                double[] wav = LineUnu.synthesize(engine, sampleProj);
                double r = rms(wav);
                System.out.printf("lineunu synth len=%d rms=%.4f%n",
                    wav.length, r);
                check("lineunu-synth", wav.length > FaveEngine.SR / 2
                    && r > 0.001 && r < 1.0, "rms=" + r);
                zipFile.delete();
            }
            // ENUNU: サブフォルダ構成＋空oto.ini＋config.yaml形式でも認識・合成
            {
                int inDim = 16, mgc = 40, outDim = mgc + 3;
                float[] bias = new float[outDim];
                bias[mgc] = 5.57f; bias[mgc + 1] = 1f;
                byte[] acoustic = synthGemmModel(inDim, outDim, bias);
                float[] durBias = new float[1]; durBias[0] = 20f;
                byte[] duration = synthGemmModel(inDim, 1, durBias);
                File zipFile = File.createTempFile("enunu-sub", ".zip");
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zipFile));
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "MySinger/character.yaml"));
                zos.write(("name: SubFolderSinger\n"
                    + "extensions:\n  enunu:\n    config: config.yaml\n")
                    .getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "MySinger/config.yaml"));
                zos.write(("duration_model: model/duration.onnx\n"
                    + "acoustic_model: model/acoustic.onnx\n")
                    .getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "MySinger/oto.ini"));
                zos.write(new byte[0]); zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "MySinger/model/duration.onnx"));
                zos.write(duration); zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "MySinger/model/acoustic.onnx"));
                zos.write(acoustic); zos.closeEntry();
                zos.close();
                Enunu.Info info = Enunu.inspectZip(zipFile);
                check("enunu-subfolder-inspect", info.enunu
                    && "SubFolderSinger".equals(info.name)
                    && info.onnxCount == 2, info.summary(false));
                Enunu.ModelFiles mf = Enunu.loadModels(zipFile);
                check("enunu-subfolder-models",
                    mf.onnx.containsKey("duration")
                    && mf.onnx.containsKey("acoustic"),
                    mf.onnx.keySet().toString());
                LineUnu.Engine engine = LineUnu.load(zipFile);
                double[] wav = LineUnu.synthesize(
                    engine, Beta.sampleSong(false));
                check("enunu-subfolder-synth", engine.ready()
                    && engine.durationModel != null
                    && wav.length > FaveEngine.SR / 2 && rms(wav) > 0.001,
                    "rms=" + rms(wav));
                zipFile.delete();
            }
            // ENUNU: .onnxだけ（設定なし）でもENUNU判定
            {
                float[] bias = new float[43];
                bias[40] = 5.57f; bias[41] = 1f;
                File zipFile = File.createTempFile("enunu-onnx", ".zip");
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zipFile));
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "Singer/model/acoustic.onnx"));
                zos.write(synthGemmModel(16, 43, bias)); zos.closeEntry();
                zos.close();
                Enunu.Info info = Enunu.inspectZip(zipFile);
                check("enunu-onnx-only", info.enunu
                    && "Singer".equals(info.name), info.summary(false));
                zipFile.delete();
            }
            // ENUNU: 5styles風（スタイル別フォルダ＋内ZIP＋vocoder＋大文字拡張子）
            {
                float[] bias = new float[43];
                bias[40] = 5.57f; bias[41] = 1f;
                byte[] acoustic = synthGemmModel(16, 43, bias);
                float[] durBias = new float[1]; durBias[0] = 20f;
                byte[] duration = synthGemmModel(16, 1, durBias);
                // スタイル1は内ZIP、スタイル2はフォルダ直置き
                java.io.ByteArrayOutputStream innerBos =
                    new java.io.ByteArrayOutputStream();
                java.util.zip.ZipOutputStream izos =
                    new java.util.zip.ZipOutputStream(innerBos);
                izos.putNextEntry(new java.util.zip.ZipEntry(
                    "style1/model/acoustic_model.ONNX"));
                izos.write(acoustic); izos.closeEntry();
                izos.putNextEntry(new java.util.zip.ZipEntry(
                    "style1/model/duration_model.onnx"));
                izos.write(duration); izos.closeEntry();
                izos.putNextEntry(new java.util.zip.ZipEntry(
                    "style1/model/vocoder_hn-uSFGAN.onnx"));
                izos.write(acoustic); izos.closeEntry();
                izos.close();
                File zipFile = File.createTempFile("enunu-5styles", ".zip");
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zipFile));
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "ENUNU_Test_5styles/enuconfig.yaml"));
                zos.write(("name: FiveStyles\n"
                    + "acoustic_model: styles\\style1\\model\\acoustic_model.onnx\n"
                    + "duration_model: styles\\style1\\model\\duration_model.onnx\n")
                    .getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "ENUNU_Test_5styles/styles/style1.zip"));
                zos.write(innerBos.toByteArray()); zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry(
                    "ENUNU_Test_5styles/styles/style2/model/acoustic_model.onnx"));
                zos.write(acoustic); zos.closeEntry();
                zos.close();
                Enunu.Info info = Enunu.inspectZip(zipFile);
                check("enunu-5styles-inspect", info.enunu
                    && info.onnxCount >= 4, info.summary(false)
                    + " onnx=" + info.onnxCount);
                Enunu.ModelFiles mf = Enunu.loadModels(zipFile);
                check("enunu-5styles-models",
                    mf.onnx.containsKey("acoustic")
                    && mf.onnx.containsKey("duration")
                    && mf.onnx.containsKey("vocoder"),
                    mf.onnx.keySet().toString() + " " + mf.foundPaths);
                LineUnu.Engine engine = LineUnu.load(zipFile);
                double[] wav = LineUnu.synthesize(
                    engine, Beta.sampleSong(false));
                check("enunu-5styles-synth", engine.ready()
                    && engine.durationModel != null
                    && wav.length > FaveEngine.SR / 2 && rms(wav) > 0.001,
                    "rms=" + rms(wav));
                zipFile.delete();
            }
        }


            // ---- v1.4.0-beta.2 ----
            {
                List<Sdp.NoteData> src = new ArrayList<Sdp.NoteData>();
                int[] midis = {60, 62, 64, 65};
                for (int i = 0; i < midis.length; i++) {
                    Sdp.NoteData nd = new Sdp.NoteData();
                    nd.beat = i; nd.len = 1; nd.midi = midis[i];
                    nd.lyric = "あ";
                    src.add(nd);
                }
                List<Sdp.NoteData> harm = Beta2.harmony(src, -3, true);
                check("beta2-harmony", harm.size() == 4
                    && harm.get(0).midi == 57
                    && Beta2.snapToMajor(61) == 60, "m=" + harm.get(0).midi);
                List<Sdp.NoteData> arp = Beta2.arpeggio(src, 0, 0.25);
                check("beta2-arpeggio", arp.size() == 16
                    && arp.get(1).midi == 64 && arp.get(3).midi == 72,
                    "n=" + arp.size());
                List<Sdp.NoteData> eighth = Beta2.rhythm(src, 0);
                List<Sdp.NoteData> shuffle = Beta2.rhythm(
                    Beta2.rhythm(src, 0), 2);
                check("beta2-rhythm", eighth.size() == 8
                    && Math.abs(shuffle.get(1).beat - 2.0 / 3.0) < 0.01,
                    "shuffleBeat=" + shuffle.get(1).beat);
                List<Sdp.NoteData> trip = Beta2.rhythm(src, 3);
                check("beta2-triplet", trip.size() == 4
                    && Math.abs(trip.get(0).len - 1.0) < 0.01, "");
                // フレーズ検出（2拍休符で分割）
                List<Sdp.NoteData> ph = new ArrayList<Sdp.NoteData>();
                for (int i = 0; i < 3; i++) {
                    Sdp.NoteData nd = new Sdp.NoteData();
                    nd.beat = i; nd.len = 1; nd.midi = 60; nd.lyric = "あ";
                    ph.add(nd);
                }
                Sdp.NoteData later = new Sdp.NoteData();
                later.beat = 6; later.len = 2; later.midi = 62;
                later.lyric = "か";
                ph.add(later);
                int[] ids = Beta2.phraseIds(ph, 1.0);
                check("beta2-phrase", ids[0] == 0 && ids[3] == 1
                    && Beta2.phraseColor(0) != Beta2.phraseColor(1), "");
                List<Double> breaths = Beta2.breathProposals(ph, 4);
                check("beta2-breath", breaths.contains(3.0),
                    "pos=" + breaths);
                List<Sdp.NoteData> withBr = Beta2.insertBreaths(ph, breaths);
                check("beta2-breath-insert", withBr.size() == ph.size() + 2,
                    "n=" + withBr.size());
                List<Sdp.NoteData> ending = Beta2.harmony(src, 0, false);
                Beta2.applyEndingPreset(ending, 3);
                check("beta2-ending", ending.get(0).bend.size() >= 2
                    && ending.get(0).env.releaseMs == 180, "");
                Beta2.Stats2 st2 = Beta2.stats2(src, 4);
                check("beta2-stats", st2.noteCount == 4
                    && st2.minMidi == 60 && st2.maxMidi == 65
                    && st2.pitchClassHist[0] == 1, "");
                check("beta2-practice",
                    Math.abs(Beta2.practiceSpeed(0.6, 1.0, 0, 5) - 0.6) < 1e-9
                    && Math.abs(Beta2.practiceSpeed(0.6, 1.0, 4, 5) - 1.0) < 1e-9,
                    "");
                // 音程検出 440Hz
                double[] sine = new double[8192];
                for (int i = 0; i < sine.length; i++)
                    sine[i] = Math.sin(2 * Math.PI * 440 * i / 44100.0) * 0.5;
                double hz = Beta2.detectPitchHz(sine, 44100);
                check("beta2-pitch-detect", Math.abs(hz - 440) < 5,
                    "hz=" + hz);
                double[] spec = Beta2.spectrum(sine, 0, 48);
                double specMax = 0;
                for (double v : spec) specMax = Math.max(specMax, v);
                check("beta2-spectrum", spec.length == 48 && specMax > 0.5,
                    "max=" + specMax);
                check("beta2-singer-search",
                    Beta2.singerMatches("Kasane Teto", "teto")
                    && !Beta2.singerMatches("Kasane Teto", "miku")
                    && Beta2.formatBytes(1536).contains("KB"), "");
                java.util.Map<String, String> fm =
                    Beta2.parseFlagMap("s1=g-10;s2=B30");
                check("beta2-flag-map", "g-10".equals(fm.get("s1"))
                    && Beta2.parseFlagMap(Beta2.formatFlagMap(fm)).equals(fm),
                    "");
            }
            {
                check("lyrics-kanji",
                    LyricsConvert.kanjiToHiragana("今日は良い天気")
                        .startsWith("きょう")
                    && LyricsConvert.kanjiToHiragana("夢の世界")
                        .equals("ゆめのせかい"),
                    LyricsConvert.kanjiToHiragana("夢の世界"));
                check("lyrics-english",
                    LyricsConvert.englishToKatakana("I love you")
                        .equals("アイ ラブ ユー")
                    && LyricsConvert.englishToKatakana("hello")
                        .equals("ハロー"),
                    LyricsConvert.englishToKatakana("I love you"));
                check("lyrics-katakana-hiragana",
                    LyricsConvert.katakanaToHiragana("アイラブ")
                        .equals("あいらぶ"), "");
            }
            {
                double[] l = new double[44100], r = new double[44100];
                double[] acc = new double[22050];
                Arrays.fill(acc, 0.5);
                Mixer.mixAccompMono(l, r, acc, 44100, 0.8, 0.5);
                check("mixer-accomp-offset", l[0] == 0
                    && Math.abs(l[22050] - 0.4) < 1e-9, "v=" + l[22050]);
                double[] loud = new double[44100];
                Arrays.fill(loud, 2.0);
                Mixer.limit(loud, 0.98);
                check("mixer-limiter", Mixer.peak(loud) <= 1.0
                    && Mixer.peak(loud) > 0.9, "peak=" + Mixer.peak(loud));
                double[] dyn = new double[44100];
                for (int i = 0; i < dyn.length; i++)
                    dyn[i] = Math.sin(2 * Math.PI * 440 * i / 44100.0)
                        * (i < 22050 ? 0.1 : 0.95);
                double before = Mixer.rms(
                    Arrays.copyOfRange(dyn, 30000, 40000));
                Mixer.compress(dyn, 44100, 1.0);
                double after = Mixer.rms(
                    Arrays.copyOfRange(dyn, 30000, 40000));
                check("mixer-compressor", after < before && after > before * 0.3
                    && Mixer.peak(dyn) < 1.5,
                    "before=" + before + " after=" + after);
                double[] hiss = new double[44100];
                java.util.Random rnd2 = new java.util.Random(3);
                for (int i = 0; i < hiss.length; i++)
                    hiss[i] = (rnd2.nextDouble() * 2 - 1) * 0.6;
                double hissBefore = Mixer.rms(hiss);
                Mixer.deess(hiss, 44100, 1.0);
                check("mixer-deesser", Mixer.rms(hiss) < hissBefore,
                    "before=" + hissBefore + " after=" + Mixer.rms(hiss));
                double[][] stem = Mixer.accompStem(acc, acc, 44100,
                    44100, 1.0, 0);
                check("mixer-stem", stem[0].length == 44100
                    && stem[0][0] == 0.5, "");
                Mixer.Settings ms = new Mixer.Settings();
                ms.vocalVol = Double.NaN;
                ms.sanitize();
                check("mixer-sanitize", ms.vocalVol == 1.0, "");
            }
            {
                String ustx = "name: TestSong\n"
                    + "bpm: 140\n"
                    + "beat_per_bar: 3\n"
                    + "tracks:\n"
                    + "- singer: Test\n"
                    + "voice_parts:\n"
                    + "- name: Part1\n"
                    + "  position: 0\n"
                    + "  notes:\n"
                    + "  - position: 0\n"
                    + "    duration: 480\n"
                    + "    tone: 60\n"
                    + "    lyric: あ\n"
                    + "    vibrato:\n"
                    + "      length: 50\n"
                    + "      depth: 30\n"
                    + "  - position: 480\n"
                    + "    duration: 960\n"
                    + "    tone: 64\n"
                    + "    lyric: か\n"
                    + "  - position: 1440\n"
                    + "    duration: 480\n"
                    + "    tone: 60\n"
                    + "    lyric: R\n";
                Sdp.ProjectData projUstx = Ustx.parseText(ustx, "fallback");
                check("ustx-parse", projUstx.name.equals("TestSong")
                    && projUstx.bpm == 140 && projUstx.beatsPerBar == 3
                    && projUstx.notes.size() == 2
                    && projUstx.notes.get(1).beat == 1.0
                    && projUstx.notes.get(1).len == 2.0
                    && projUstx.notes.get(0).vibrato.on,
                    "notes=" + projUstx.notes.size());
                check("ustx-looks",
                    Ustx.looksLikeUstx(ustx.getBytes("UTF-8")), "");
            }
            {
                // Sdpメタデータ往復
                Sdp.ProjectData projMeta = Beta.sampleSong(false);
                projMeta.author = "Muter";
                projMeta.genre = "pop";
                projMeta.comment = "test";
                Sdp.ProjectData backMeta = Sdp.parse(Sdp.toZip(projMeta));
                check("sdp-metadata", "Muter".equals(backMeta.author)
                    && "pop".equals(backMeta.genre)
                    && "test".equals(backMeta.comment), backMeta.author);
            }
            // 合成ONNX: 双方向GRU
            {
                int H = 4, I = 3;
                float[] W = new float[2 * 3 * H * I];
                float[] R = new float[2 * 3 * H * H];
                float[] B = new float[2 * 6 * H];
                java.util.Random rnd = new java.util.Random(11);
                for (int i = 0; i < W.length; i++)
                    W[i] = (rnd.nextFloat() - .5f) * .4f;
                for (int i = 0; i < R.length; i++)
                    R[i] = (rnd.nextFloat() - .5f) * .4f;
                byte[] graph = cat(
                    pbField(1, pbNode("GRU",
                        new String[]{"x", "W", "R", "B"},
                        new String[]{"y", "yh"},
                        pbAttrInt("hidden_size", H),
                        pbAttrStr("direction", "bidirectional"))),
                    pbField(5, pbTensor("W", new int[]{2, 3 * H, I}, W)),
                    pbField(5, pbTensor("R", new int[]{2, 3 * H, H}, R)),
                    pbField(5, pbTensor("B", new int[]{2, 6 * H}, B)),
                    pbField(11, pbValueInfo("x", 3, 1, I)),
                    pbField(12, pbValueInfo("y", 3, 1, 2, H)));
                Onnx.Model gru = Onnx.parse(pbModel(graph));
                Onnx.Tensor gx = new Onnx.Tensor(new int[]{3, 1, I});
                Arrays.fill(gx.data, 0.3f);
                Onnx.Tensor gy = gru.run1(gx);
                boolean bounded = true;
                for (float v : gy.data)
                    if (Math.abs(v) > 1.01f) bounded = false;
                check("onnx-gru-bidirectional",
                    gy.shape.length == 4 && gy.shape[2] == 2
                    && gy.shape[3] == H && bounded, gy.shapeStr());
            }
            // 合成ONNX: Resize（nearest, sizes入力）
            {
                byte[] graph = cat(
                    pbField(1, pbNode("Resize",
                        new String[]{"x", "", "", "sizes"},
                        new String[]{"y"},
                        pbAttrStr("mode", "nearest"))),
                    pbField(5, pbTensorLong("sizes",
                        new long[]{1, 1, 6})),
                    pbField(11, pbValueInfo("x", 1, 1, 3)),
                    pbField(12, pbValueInfo("y", 1, 1, 6)));
                Onnx.Model resize = Onnx.parse(pbModel(graph));
                Onnx.Tensor rx = new Onnx.Tensor(new int[]{1, 1, 3},
                    new float[]{1, 2, 3});
                Onnx.Tensor ry = resize.run1(rx);
                check("onnx-resize", ry.shape[2] == 6
                    && ry.data[0] == 1 && ry.data[5] == 3,
                    ry.shapeStr() + " v=" + ry.data[5]);
            }
            // LineUnUキャッシュ
            {
                int inDim = 16, mgc = 40, outDim = mgc + 3;
                float[] bias = new float[outDim];
                bias[mgc] = 5.57f;
                bias[mgc + 1] = 1f;
                byte[] acoustic = synthGemmModel(inDim, outDim, bias);
                File zipFile = File.createTempFile("enunu-cache", ".zip");
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zipFile));
                zos.putNextEntry(new java.util.zip.ZipEntry("enuconfig.yaml"));
                zos.write(("name: CacheTest\n"
                    + "acoustic_model: acoustic.onnx\n").getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("acoustic.onnx"));
                zos.write(acoustic); zos.closeEntry();
                zos.close();
                LineUnu.Engine engine = LineUnu.load(zipFile);
                Sdp.ProjectData projCache = Beta.sampleSong(false);
                double[] w1 = LineUnu.synthesize(engine, projCache);
                final double[] prog = {0};
                double[] w2 = LineUnu.synthesize(engine, projCache,
                    new LineUnu.Progress() {
                        public void onProgress(double ratio, String stage) {
                            prog[0] = ratio;
                        }
                    });
                check("lineunu-cache", engine.cacheHits == 1
                    && w1.length == w2.length && prog[0] == 1.0,
                    "hits=" + engine.cacheHits);
                zipFile.delete();
            }

            // --- beta.4: ENUNUシンガー維持とエラートースト抑制 ---
            {
                // 指定なし（MIDI/UST/USTX）は現在のシンガーを維持
                check("notice-keep-current",
                    Notice.resolveApply(false, null) == Notice.KEEP_CURRENT
                    && Notice.resolveApply(false, "s123")
                        == Notice.KEEP_CURRENT, "");
                check("notice-load-found",
                    Notice.resolveApply(true, "s123") == Notice.LOAD_FOUND,
                    "");
                // 見つからなくても内蔵へ落とさず保持＋通知対象
                check("notice-not-found-keep",
                    Notice.resolveApply(true, null)
                        == Notice.NOT_FOUND_KEEP
                    && Notice.resolveApply(true, "")
                        == Notice.NOT_FOUND_KEEP, "");
                // レンダリングガード: ENUNU選択中・未準備ならエラー
                check("notice-render-guard",
                    Notice.renderGuard("s123", "builtin", false, false)
                        != null
                    && Notice.renderGuard("s123", "builtin", false, true)
                        == null
                    && Notice.renderGuard("s123", "builtin", true, false)
                        == null
                    && Notice.renderGuard("builtin", "builtin",
                        false, false) == null, "");
                // 同一エラーの連打抑制
                check("notice-suppress",
                    Notice.shouldSuppress("err", 1000, "err", 2000)
                    && !Notice.shouldSuppress("err", 1000, "err", 6000)
                    && !Notice.shouldSuppress("err", 1000, "other", 2000)
                    && !Notice.shouldSuppress(null, 0, "err", 2000), "");
                // .sdp往復でENUNUシンガー指定が保持される
                Sdp.ProjectData ep = new Sdp.ProjectData();
                ep.name = "enunu-proj";
                ep.singerId = "s0123abcd_4567";
                ep.singerName = "MyEnunu";
                ep.singerSpecified = true;
                ep.engineSpecified = true;
                Sdp.ProjectData epBack = Sdp.parse(Sdp.toZip(ep));
                check("sdp-enunu-singer-kept",
                    "s0123abcd_4567".equals(epBack.singerId)
                    && "MyEnunu".equals(epBack.singerName)
                    && epBack.singerSpecified && epBack.engineSpecified,
                    epBack.singerId + "/" + epBack.singerName);
                // 指定なしプロジェクトは singerSpecified=false のまま
                Sdp.ProjectData np = new Sdp.ProjectData();
                check("sdp-unspecified-default",
                    !np.singerSpecified && !np.engineSpecified, "");
            }

            // ---- SimpleEnunu ----
            {
                // .npy読み込み
                java.io.ByteArrayOutputStream nb =
                    new java.io.ByteArrayOutputStream();
                nb.write(0x93); nb.write('N'); nb.write('U'); nb.write('M');
                nb.write('P'); nb.write('Y'); nb.write(1); nb.write(0);
                String hdr = "{'descr': '<f4', 'fortran_order': False, "
                    + "'shape': (3,), }";
                while ((10 + hdr.length() + 1) % 64 != 0) hdr += " ";
                hdr += "\n";
                nb.write(hdr.length() & 0xff); nb.write((hdr.length() >> 8) & 0xff);
                nb.write(hdr.getBytes("UTF-8"));
                for (float v : new float[]{1.5f, -2f, 3.25f}) {
                    int bits = Float.floatToIntBits(v);
                    for (int i = 0; i < 4; i++) nb.write((bits >> (8 * i)) & 0xff);
                }
                float[] npy = SimpleEnunu.loadNpy(nb.toByteArray());
                check("simpleenunu-npy", npy.length == 3
                    && Math.abs(npy[0] - 1.5f) < 1e-6
                    && Math.abs(npy[2] - 3.25f) < 1e-6,
                    java.util.Arrays.toString(npy));

                // pickleの任意コード実行拒否（os.system REDUCE）
                java.io.ByteArrayOutputStream zb =
                    new java.io.ByteArrayOutputStream();
                java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(zb);
                zos.putNextEntry(new java.util.zip.ZipEntry("model/data.pkl"));
                zos.write(("cos\nsystem\n(S'echo hacked'\ntR.").getBytes("UTF-8"));
                zos.closeEntry(); zos.close();
                boolean pklRejected = false;
                try { SimpleEnunu.loadPth(zb.toByteArray()); }
                catch (Exception ex) { pklRejected = true; }
                check("simpleenunu-pickle-reject", pklRejected, "");

                // SimpleEnunu形式の認識（onnxなし）
                File seZip = File.createTempFile("simpleenunu", ".zip");
                seZip.deleteOnExit();
                java.util.zip.ZipOutputStream z2 =
                    new java.util.zip.ZipOutputStream(
                        new FileOutputStream(seZip));
                String[][] entries = {
                    {"bank/config.yaml",
                     "sample_rate: 48000\nacoustic:\n  subphone_features: coarse_coding\n"},
                    {"bank/acoustic_model.pth", "dummy"},
                    {"bank/qst.hed", "QS \"C-Phone_a\" {a}\n"},
                    {"bank/oto.ini", ""},
                };
                for (String[] en : entries) {
                    z2.putNextEntry(new java.util.zip.ZipEntry(en[0]));
                    z2.write(en[1].getBytes("UTF-8"));
                    z2.closeEntry();
                }
                z2.close();
                check("simpleenunu-recognize",
                    SimpleEnunu.isSimpleEnunu(seZip)
                    && Enunu.inspectZip(seZip).enunu, "");

                // 言語特徴量の次元と音素位置
                Sdp.ProjectData sp = new Sdp.ProjectData();
                sp.bpm = 120;
                Sdp.NoteData sn = new Sdp.NoteData();
                sn.beat = 0; sn.len = 1; sn.midi = 60; sn.lyric = "\u3042";
                sp.notes.add(sn);
                java.util.List<SimpleEnunu.SPhone> sph =
                    SimpleEnunu.toPhones(new SimpleEnunu.Voicebank(),
                        sp.notes, 120);
                float[][] sfeat = SimpleEnunu.phoneFeatures(sph, 120);
                // 大きいテンソルはhalf-float保持でメモリ半減
                {
                    float[] big = new float[100000];
                    for (int i = 0; i < big.length; i++)
                        big[i] = (i % 200 - 100) / 37.0f;
                    SimpleEnunu.Tensor bt = new SimpleEnunu.Tensor(
                        new int[]{100000}, big);
                    float[] backHalf = bt.floats();
                    double maxErr = 0;
                    for (int i = 0; i < big.length; i++)
                        maxErr = Math.max(maxErr,
                            Math.abs(backHalf[i] - big[i]));
                    check("simpleenunu-half-tensor",
                        bt.data == null && bt.half != null
                        && bt.bytes() == 200000 && maxErr < 0.01,
                        "bytes=" + bt.bytes() + " maxErr=" + maxErr);
                }

                // ボコーダのフレーム境界が滑らか（不連続比が小さい）
                {
                    LineUnu.Engine ve = new LineUnu.Engine();
                    ve.mgcDim = 60; ve.bapDim = 5;
                    int fr = 200;
                    float[][] ac = new float[fr][67];
                    int[] vm = new int[fr];
                    String[] vp = new String[fr];
                    java.util.Random vr = new java.util.Random(7);
                    for (int f = 0; f < fr; f++) {
                        for (int d = 0; d < 60; d++)
                            ac[f][d] = (float) (Math.sin(d * 0.7) * 0.4
                                + vr.nextGaussian() * 0.05);
                        ac[f][60] = (float) Math.log(261.6);
                        ac[f][61] = 1;
                        vm[f] = 60; vp[f] = "a";
                    }
                    double[] vw = LineUnu.vocode(ve, ac, vm, vp);
                    int hop = LineUnu.SR * LineUnu.FRAME_SHIFT_MS / 1000;
                    double bSum = 0, aSum = 0; int bCnt = 0;
                    for (int i = 0; i + 1 < vw.length; i++) {
                        double d = Math.abs(vw[i + 1] - vw[i]);
                        aSum += d;
                        if ((i + 1) % hop == 0) { bSum += d; bCnt++; }
                    }
                    double ratio = (bSum / Math.max(1, bCnt))
                        / (aSum / Math.max(1, vw.length - 1));
                    double vpeak = 0;
                    for (double v : vw) vpeak = Math.max(vpeak, Math.abs(v));
                    check("lineunu-vocode-smooth",
                        ratio < 1.8 && vpeak <= 0.96 && vw.length > 0,
                        "ratio=" + ratio + " peak=" + vpeak);
                }

                check("simpleenunu-features",
                    sph.size() == 3 && "a".equals(sph.get(1).ph)
                    && sfeat[1].length == 112 && sfeat[1][11] == 1
                    && sfeat[1][62] == 1,
                    sph.size() + " phones");
            }

        // ---- OTAアップデート: バージョン比較 ----
        check("update-compare-basic",
            UpdateCheck.compareVersions("v2.0.2", "v2.1.0") < 0
            && UpdateCheck.compareVersions("2.1.0", "2.0.2") > 0
            && UpdateCheck.compareVersions("v2.1.0", "2.1.0") == 0
            && UpdateCheck.compareVersions("2.1", "2.1.0") == 0
            && UpdateCheck.compareVersions("2.0.10", "2.0.9") > 0
            && UpdateCheck.compareVersions("2.0.2+build5", "2.0.2") == 0,
            "");
        check("update-compare-prerelease",
            UpdateCheck.compareVersions("1.4.0-beta.7", "1.4.0") < 0
            && UpdateCheck.compareVersions("1.4.0-beta.7", "1.4.0-beta.6") > 0
            && UpdateCheck.compareVersions("v1.1-pre", "1.1") < 0
            && UpdateCheck.compareVersions("2.1.0-beta.1", "2.0.2") > 0
            && UpdateCheck.compareVersions("1.0-alpha", "1.0-alpha.1") < 0
            && UpdateCheck.compareVersions("1.0-alpha.1", "1.0-alpha.beta") < 0
            && UpdateCheck.compareVersions("1.0-beta", "1.0-beta.2") < 0
            && UpdateCheck.compareVersions("1.0-beta.2", "1.0-rc.1") < 0,
            "");
        check("update-is-newer",
            UpdateCheck.isNewer("v2.1.0", "2.0.2")
            && !UpdateCheck.isNewer("v2.0.2", "2.0.2")
            && !UpdateCheck.isNewer("v2.0.1", "2.0.2")
            && !UpdateCheck.isNewer("", "2.0.2")
            && !UpdateCheck.isNewer(null, "2.0.2"),
            "");
        // ---- OTAアップデート: GitHub Releases JSON解析 ----
        try {
            String json = "{\"tag_name\":\"v2.1.0\",\"name\":\"SynDroid v2.1.0\","
                + "\"body\":\"line1\\r\\nline2\",\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/exfat-dev3/SynDroid/releases/tag/v2.1.0\","
                + "\"assets\":["
                + "{\"name\":\"other.apk\",\"size\":111,"
                + "\"browser_download_url\":\"https://github.com/exfat-dev3/SynDroid/releases/download/v2.1.0/other.apk\"},"
                + "{\"name\":\"syndroid.apk\",\"size\":722444,"
                + "\"browser_download_url\":\"https://github.com/exfat-dev3/SynDroid/releases/download/v2.1.0/syndroid.apk\"},"
                + "{\"name\":\"lisyn.sde\",\"size\":222,"
                + "\"browser_download_url\":\"https://github.com/exfat-dev3/SynDroid/releases/download/v2.1.0/lisyn.sde\"}]}";
            UpdateCheck.Release rel = UpdateCheck.parseRelease(json);
            check("update-parse-release",
                "2.1.0".equals(rel.version()) && rel.hasApk()
                && "syndroid.apk".equals(rel.apkName)
                && rel.apkSize == 722444 && !rel.prerelease
                && rel.body.contains("line2"),
                rel.tag + " " + rel.apkName + " " + rel.apkSize);
            String json2 = "{\"tag_name\":\"v2.2.0-beta.1\",\"assets\":[]}";
            UpdateCheck.Release rel2 = UpdateCheck.parseRelease(json2);
            check("update-parse-no-apk",
                !rel2.hasApk() && "2.2.0-beta.1".equals(rel2.version()), "");
            boolean tagRejected = false;
            try { UpdateCheck.parseRelease("{\"assets\":[]}"); }
            catch (Exception e) { tagRejected = true; }
            check("update-parse-no-tag", tagRejected, "");
        } catch (Exception e) {
            check("update-parse-release", false, String.valueOf(e));
        }
        check("update-auto-interval",
            UpdateCheck.shouldAutoCheck(0, 1000000)
            && !UpdateCheck.shouldAutoCheck(1000000, 1000000 + 3600000)
            && UpdateCheck.shouldAutoCheck(1000000,
                   1000000 + UpdateCheck.AUTO_INTERVAL_MS),
            "");
        check("update-notes-head",
            "abc".equals(UpdateCheck.notesHead("abc", 10))
            && UpdateCheck.notesHead("abcdefghij", 4).startsWith("abcd")
            && "".equals(UpdateCheck.notesHead(null, 4)),
            "");
        check("update-version-consistency",
            ReleaseNotes.all().get(0).version.equals(ReleaseNotes.VERSION_NAME),
            ReleaseNotes.VERSION_NAME);


        // ---- v2.1.1 セキュリティ回帰テスト ----
        check("update-trusted-url",
            UpdateCheck.isTrustedDownloadUrl(
                "https://github.com/exfat-dev3/SynDroid/releases/download/v2.1.1/syndroid.apk")
            && UpdateCheck.isTrustedDownloadUrl(
                "https://release-assets.githubusercontent.com/x?sig=1")
            && !UpdateCheck.isTrustedDownloadUrl(
                "http://github.com/x/syndroid.apk")
            && !UpdateCheck.isTrustedDownloadUrl(
                "https://evil.example/syndroid.apk")
            && !UpdateCheck.isTrustedDownloadUrl(
                "https://github.com.evil.example/syndroid.apk")
            && !UpdateCheck.isTrustedDownloadUrl(
                "https://github.com@evil.example/syndroid.apk")
            && UpdateCheck.isTrustedPageUrl("https://github.com/a/b")
            && !UpdateCheck.isTrustedPageUrl("javascript:alert(1)"), "");
        try {
            String evilJson = "{\"tag_name\":\"v9.9.9\","
                + "\"html_url\":\"https://evil.example/x\",\"assets\":[{"
                + "\"name\":\"syndroid.apk\",\"size\":10,"
                + "\"browser_download_url\":\"https://evil.example/syndroid.apk\"}]}";
            UpdateCheck.Release evil = UpdateCheck.parseRelease(evilJson);
            check("update-untrusted-apk-dropped",
                !evil.hasApk() && evil.htmlUrl.isEmpty(), evil.apkUrl);
        } catch (Exception e) {
            check("update-untrusted-apk-dropped", false, String.valueOf(e));
        }
        try {
            // storedエントリの宣言サイズ(size)を小さく偽装しても
            // compSize側の上限で弾く
            java.io.ByteArrayOutputStream zb2 =
                new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos2 =
                new java.util.zip.ZipOutputStream(zb2);
            java.util.zip.ZipEntry ze =
                new java.util.zip.ZipEntry("big.bin");
            byte[] payload = new byte[100000];
            ze.setMethod(java.util.zip.ZipEntry.STORED);
            ze.setSize(payload.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(payload);
            ze.setCrc(crc.getValue());
            zos2.putNextEntry(ze);
            zos2.write(payload);
            zos2.closeEntry(); zos2.close();
            byte[] zipBytes = zb2.toByteArray();
            // 中央ディレクトリのsize欄(+24)を10に書き換える
            for (int i = 0; i + 4 < zipBytes.length; i++) {
                if (zipBytes[i] == 0x50 && zipBytes[i+1] == 0x4b
                        && zipBytes[i+2] == 0x01 && zipBytes[i+3] == 0x02) {
                    zipBytes[i+24] = 10; zipBytes[i+25] = 0;
                    zipBytes[i+26] = 0; zipBytes[i+27] = 0;
                }
            }
            File lieZip = File.createTempFile("lie", ".zip");
            lieZip.deleteOnExit();
            Files.write(lieZip.toPath(), zipBytes);
            SjisZip sz = new SjisZip(lieZip);
            boolean lieRejected = false;
            try { sz.read(sz.entries.get(0), 1024); }
            catch (Exception ex) { lieRejected = true; }
            sz.close();
            check("sjiszip-stored-size-lie", lieRejected, "");
        } catch (Exception e) {
            check("sjiszip-stored-size-lie", false, String.valueOf(e));
        }
        try {
            // project.json のzip bomb（展開32MB超）は例外で止める
            java.io.ByteArrayOutputStream zb3 =
                new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos3 =
                new java.util.zip.ZipOutputStream(zb3);
            zos3.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            byte[] chunk = new byte[1048576];
            java.util.Arrays.fill(chunk, (byte) ' ');
            for (int i = 0; i < 40; i++) zos3.write(chunk);
            zos3.closeEntry(); zos3.close();
            boolean bombRejected = false;
            try { Sdp.parse(zb3.toByteArray()); }
            catch (Exception ex) { bombRejected = true; }
            check("sdp-zip-bomb", bombRejected, "");
        } catch (Exception e) {
            check("sdp-zip-bomb", false, String.valueOf(e));
        }
        try {
            // Infinity級の数値・深い入れ子JSONで落ちない
            java.io.ByteArrayOutputStream zb4 =
                new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos4 =
                new java.util.zip.ZipOutputStream(zb4);
            zos4.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            zos4.write(("{\"formatVersion\":1,\"bpm\":1e999,\"notes\":[{"
                + "\"beat\":1e999,\"len\":1e999,\"midi\":60,"
                + "\"lyric\":\"あ\"}]}").getBytes("UTF-8"));
            zos4.closeEntry(); zos4.close();
            Sdp.ProjectData inf = Sdp.parse(zb4.toByteArray());
            check("sdp-infinity-clamped",
                inf.bpm >= 20 && inf.bpm <= 400
                && inf.notes.get(0).beat <= 1000000
                && inf.notes.get(0).len <= 100000,
                inf.bpm + " " + inf.notes.get(0).beat);
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 5000; i++) deep.append('[');
            java.io.ByteArrayOutputStream zb5 =
                new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos5 =
                new java.util.zip.ZipOutputStream(zb5);
            zos5.putNextEntry(new java.util.zip.ZipEntry("engine.json"));
            zos5.write(deep.toString().getBytes("UTF-8"));
            zos5.closeEntry(); zos5.close();
            boolean deepRejected = false;
            try { Sde.parse(zb5.toByteArray()); }
            catch (Exception ex) { deepRejected = true; }
            check("json-deep-nesting", deepRejected, "");
        } catch (Exception e) {
            check("sdp-infinity-clamped", false, String.valueOf(e));
        }
        try {
            // 負長のLONG4 pickleで無限ループ・クラッシュしない
            java.io.ByteArrayOutputStream zb6 =
                new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zos6 =
                new java.util.zip.ZipOutputStream(zb6);
            zos6.putNextEntry(new java.util.zip.ZipEntry("model/data.pkl"));
            zos6.write(new byte[]{(byte) 0x8b, (byte) 0xff, (byte) 0xff,
                (byte) 0xff, (byte) 0xff, '.'});
            zos6.closeEntry(); zos6.close();
            boolean pklBadRejected = false;
            try { SimpleEnunu.loadPth(zb6.toByteArray()); }
            catch (Exception ex) { pklBadRejected = true; }
            check("pickle-negative-long", pklBadRejected, "");
        } catch (Exception e) {
            check("pickle-negative-long", false, String.valueOf(e));
        }


        // ---- SynSpace APIクライアント純ロジック ----
        try {
            check("synspace-url-normalize",
                "http://100.93.193.75:8940".equals(
                    SynSpace.normalizeBaseUrl("http://100.93.193.75:8940/"))
                && "https://example.ts.net".equals(
                    SynSpace.normalizeBaseUrl(
                        "  https://example.ts.net///  "))
                && "https://192.168.1.5:8940".equals(
                    SynSpace.normalizeBaseUrl("192.168.1.5:8940"))
                && "http://192.168.240.1:8940".equals(
                    SynSpace.normalizeBaseUrl("192.168.240.1:8940"))
                && SynSpace.normalizeBaseUrl(
                    "https://example.com\\@evil.example") == null
                && "https://example.com/synspace".equals(
                    SynSpace.normalizeBaseUrl(
                        "https://example.com/synspace/?x=1")),
                String.valueOf(SynSpace.normalizeBaseUrl(
                    "https://example.ts.net///")));
            check("synspace-url-invalid",
                SynSpace.normalizeBaseUrl("") == null
                && SynSpace.normalizeBaseUrl(null) == null
                && SynSpace.normalizeBaseUrl("ftp://example.com") == null
                && SynSpace.normalizeBaseUrl("http://") == null
                && SynSpace.normalizeBaseUrl(
                    "http://user@example.com") == null
                && SynSpace.normalizeBaseUrl(
                    "http://example.com:99999") == null
                && SynSpace.normalizeBaseUrl(
                    "http://exa mple.com") == null,
                "");
            check("synspace-url-default",
                SynSpace.DEFAULT_BASE_URL.equals(
                    SynSpace.baseUrlOrDefault(""))
                && SynSpace.DEFAULT_BASE_URL.equals(
                    SynSpace.baseUrlOrDefault("not a url"))
                && "https://example.ts.net".equals(
                    SynSpace.baseUrlOrDefault("https://example.ts.net/")),
                SynSpace.baseUrlOrDefault(""));
            check("synspace-api-urls",
                (SynSpace.DEFAULT_BASE_URL
                    + "/api/songs?offset=50&limit=50").equals(
                    SynSpace.songsUrl("", 50, 50))
                && "https://h.example/api/songs/abc%2Fdef%20x/audio"
                    .equals(SynSpace.audioUrl(
                        "https://h.example/", "abc/def x"))
                && "https://h.example/api/songs/id1/project".equals(
                    SynSpace.projectUrl("https://h.example", "id1"))
                && "https://h.example/api/songs/id1/like".equals(
                    SynSpace.likeUrl("https://h.example", "id1"))
                && "https://h.example/api/songs".equals(
                    SynSpace.postSongUrl("https://h.example")),
                SynSpace.audioUrl("https://h.example/", "abc/def x"));
            SynSpace.SongList list = SynSpace.parseSongs(
                "{\"songs\":["
                + "{\"id\":\"a1\",\"title\":\"テスト曲\","
                + "\"author\":\"クロワ\",\"likes\":3,"
                + "\"created_at\":1766000000,\"has_project\":true},"
                + "{\"id\":42,\"title\":\"\",\"author\":\"\","
                + "\"likes\":0,\"created_at\":1766000000000,"
                + "\"has_project\":false},"
                + "{\"title\":\"idなし\",\"likes\":9},"
                + "\"broken\"],\"total\":10}");
            check("synspace-parse-songs",
                list.songs.size() == 2 && list.total == 10
                && "a1".equals(list.songs.get(0).id)
                && "テスト曲".equals(list.songs.get(0).title)
                && "クロワ".equals(list.songs.get(0).author)
                && list.songs.get(0).likes == 3
                && list.songs.get(0).hasProject
                && list.songs.get(0).createdAtMs() == 1766000000000L
                && "42".equals(list.songs.get(1).id)
                && !list.songs.get(1).hasProject
                && list.songs.get(1).createdAtMs() == 1766000000000L,
                "size=" + list.songs.size() + " total=" + list.total);
            SynSpace.SongList empty = SynSpace.parseSongs(
                "{\"songs\":[],\"total\":0}");
            check("synspace-parse-empty",
                empty.songs.isEmpty() && empty.total == 0, "");
            check("synspace-parse-like-error-id",
                SynSpace.parseLikes("{\"likes\":7}") == 7
                && "曲が見つかりません".equals(SynSpace.parseError(
                    "{\"error\":\"曲が見つかりません\"}"))
                && SynSpace.parseError("{}") == null
                && SynSpace.parseError("not json") == null
                && "xyz".equals(SynSpace.parseCreatedId(
                    "{\"id\":\"xyz\"}"))
                && "".equals(SynSpace.parseCreatedId("{}")),
                "");
            String postJson = SynSpace.buildPostJson(
                "題\"名\n改行", "作\\者", "QUJD", "REVG");
            check("synspace-post-json",
                ("{\"title\":\"題\\\"名 改行\",\"author\":\"作\\\\者\","
                    + "\"singer\":\"\",\"wav_base64\":\"QUJD\","
                    + "\"sdpj_base64\":\"REVG\"}")
                    .equals(postJson),
                postJson);
            String postJsonNoSdp = SynSpace.buildPostJson(
                "t", "a", "QUJD", null);
            check("synspace-post-json-no-sdp",
                ("{\"title\":\"t\",\"author\":\"a\",\"singer\":\"\","
                    + "\"wav_base64\":\"QUJD\"}")
                    .equals(postJsonNoSdp)
                && SynSpace.postJsonLength("t", "a", 3, 0)
                    == postJsonNoSdp.getBytes("UTF-8").length
                && SynSpace.postJsonLength("題", "作", 4, 3)
                    == SynSpace.buildPostJson("題", "作", "QUJDRA==",
                        "REVG").getBytes("UTF-8").length,
                postJsonNoSdp);
            check("synspace-base64-length",
                SynSpace.base64Length(0) == 0
                && SynSpace.base64Length(1) == 4
                && SynSpace.base64Length(3) == 4
                && SynSpace.base64Length(4) == 8
                && SynSpace.base64Length(1024 * 1024)
                    == ((1024 * 1024 + 2) / 3) * 4,
                "");
            java.util.LinkedHashSet<String> liked =
                new java.util.LinkedHashSet<String>();
            liked.add("a1"); liked.add("b2");
            // フォールバック候補: デフォルト時のみ複数、手動URLは単独
            check("synspace-candidates-default",
                SynSpace.candidateBaseUrls("", "").size() == 2
                && SynSpace.DEFAULT_BASE_URL.equals(
                    SynSpace.candidateBaseUrls("", "").get(0))
                && SynSpace.FALLBACK_BASE_URL.equals(
                    SynSpace.candidateBaseUrls("", "").get(1))
                && SynSpace.candidateBaseUrls("not a url", null).size() == 2
                && SynSpace.candidateBaseUrls(
                    SynSpace.DEFAULT_BASE_URL + "/", "").size() == 2,
                String.valueOf(SynSpace.candidateBaseUrls("", "")));
            check("synspace-candidates-manual-single",
                SynSpace.candidateBaseUrls(
                    "https://example.ts.net/", "").size() == 1
                && "https://example.ts.net".equals(
                    SynSpace.candidateBaseUrls(
                        "https://example.ts.net/",
                        SynSpace.FALLBACK_BASE_URL).get(0)),
                String.valueOf(SynSpace.candidateBaseUrls(
                    "https://example.ts.net/", "")));
            check("synspace-candidates-preferred-first",
                SynSpace.FALLBACK_BASE_URL.equals(
                    SynSpace.candidateBaseUrls("",
                        SynSpace.FALLBACK_BASE_URL).get(0))
                && SynSpace.DEFAULT_BASE_URL.equals(
                    SynSpace.candidateBaseUrls("",
                        SynSpace.FALLBACK_BASE_URL).get(1))
                && SynSpace.DEFAULT_BASE_URL.equals(
                    SynSpace.candidateBaseUrls("",
                        "https://unrelated.example").get(0)),
                String.valueOf(SynSpace.candidateBaseUrls("",
                    SynSpace.FALLBACK_BASE_URL)));
            // 到達不能判定: 接続系のみtrue、HTTPエラー等の通常IOExceptionはfalse
            check("synspace-unreachable",
                SynSpace.isUnreachable(
                    new java.net.ConnectException("refused"))
                && SynSpace.isUnreachable(
                    new java.net.UnknownHostException("x"))
                && SynSpace.isUnreachable(
                    new java.net.SocketTimeoutException("t"))
                && SynSpace.isUnreachable(
                    new java.net.NoRouteToHostException("r"))
                && SynSpace.isUnreachable(new java.io.IOException("wrap",
                    new java.net.ConnectException("refused")))
                && !SynSpace.isUnreachable(
                    new java.io.IOException("HTTP 500"))
                && !SynSpace.isUnreachable(
                    new java.io.IOException("cancelled"))
                && !SynSpace.isUnreachable(null),
                "");
            // 悪意あるサーバー応答: 巨大タイトル・異常値・重複・制御文字
            StringBuilder many = new StringBuilder("{\"songs\":[");
            for (int i = 0; i < 500; i++) {
                if (i > 0) many.append(',');
                many.append("{\"id\":\"id").append(i)
                    .append("\",\"title\":\"t\",\"likes\":1e30,")
                    .append("\"created_at\":1e30}");
            }
            many.append("],\"total\":1e30}");
            SynSpace.SongList cappedList =
                SynSpace.parseSongs(many.toString());
            check("synspace-parse-caps",
                cappedList.songs.size() == SynSpace.MAX_SONGS_PER_PAGE
                && cappedList.total == SynSpace.MAX_TOTAL
                && cappedList.songs.get(0).likes == SynSpace.MAX_LIKES
                && cappedList.songs.get(0).createdAtMs()
                    == SynSpace.MAX_CREATED_AT,
                "size=" + cappedList.songs.size()
                    + " total=" + cappedList.total);
            char[] bigTitle = new char[5000];
            java.util.Arrays.fill(bigTitle, 'x');
            SynSpace.SongList hostile = SynSpace.parseSongs(
                "{\"songs\":[{\"id\":\"a\\nb\",\"title\":\""
                + new String(bigTitle)
                + "\\u202Eevil\",\"author\":\"au\\nthor\"},"
                + "{\"id\":\"ab\",\"title\":\"dup\"}],"
                + "\"total\":2}");
            check("synspace-parse-hostile",
                hostile.songs.size() == 1
                && "ab".equals(hostile.songs.get(0).id)
                && hostile.songs.get(0).title.length()
                    == SynSpace.MAX_TITLE_CHARS
                && hostile.songs.get(0).title.indexOf('\u202E') < 0
                && "au thor".equals(hostile.songs.get(0).author),
                hostile.songs.isEmpty() ? "empty"
                    : hostile.songs.get(0).id + "/"
                        + hostile.songs.get(0).title.length());
            check("synspace-parse-clamps",
                SynSpace.parseLikes("{\"likes\":1e30}")
                    == SynSpace.MAX_LIKES
                && SynSpace.parseLikes("{\"likes\":-5}") == 0
                && SynSpace.parseError("{\"error\":\""
                    + new String(bigTitle) + "\"}").length() == 300
                && SynSpace.isPlaintextUrl(SynSpace.FALLBACK_BASE_URL)
                && !SynSpace.isPlaintextUrl(SynSpace.DEFAULT_BASE_URL),
                "");
            check("synspace-liked-roundtrip",
                SynSpace.deserializeLiked(
                    SynSpace.serializeLiked(liked)).equals(liked)
                && SynSpace.deserializeLiked("").isEmpty()
                && SynSpace.deserializeLiked(null).isEmpty(),
                SynSpace.serializeLiked(liked));

            // v2.3.0: singer/project_ext 解析、anonymous、投稿JSON、admin
            SynSpace.SongList v230 = SynSpace.parseSongs(
                "{\"songs\":[{\"id\":\"x1\",\"title\":\"t\","
                + "\"author\":\"anonymous\",\"singer\":\"重音テト\","
                + "\"has_project\":true,\"project_ext\":\"sdpj\"},"
                + "{\"id\":\"x2\",\"title\":\"old\",\"author\":\"\","
                + "\"has_project\":true,\"project_ext\":\"sdp\"},"
                + "{\"id\":\"x3\",\"title\":\"bad\","
                + "\"project_ext\":\"exe\"}],\"total\":3}");
            check("synspace-v230-parse",
                v230.songs.size() == 3
                && "anonymous".equals(v230.songs.get(0).author)
                && "重音テト".equals(v230.songs.get(0).singer)
                && "sdpj".equals(v230.songs.get(0).projectExt)
                && "sdp".equals(v230.songs.get(1).projectExt)
                && v230.songs.get(1).singer.isEmpty()
                && v230.songs.get(2).projectExt.isEmpty(),
                v230.songs.size() + " songs");
            String postJson230 = SynSpace.buildPostJson("曲", "", "音源A",
                "QUJD", "REVG");
            check("synspace-v230-post-json",
                postJson230.contains("\"author\":\"\"")
                && postJson230.contains("\"singer\":\"音源A\"")
                && postJson230.contains("\"sdpj_base64\":\"REVG\"")
                && SynSpace.postJsonLength("曲", "", "音源A", 3, 3)
                    == postJson230.getBytes("UTF-8").length,
                postJson230);
            check("synspace-v230-admin",
                "tok123".equals(SynSpace.parseAdminToken(
                    "{\"token\":\"tok123\",\"expires_at\":1}"))
                && SynSpace.parseAdminToken("{\"token\":\"a b\"}")
                    .isEmpty()
                && SynSpace.parseAdminToken("{}").isEmpty()
                && SynSpace.buildAdminLoginJson("p\"w")
                    .contains("p\\\"w")
                && SynSpace.adminLoginUrl("").endsWith("/api/admin/login")
                && SynSpace.deleteSongUrl("", "a/b")
                    .endsWith("/api/songs/a%2Fb"),
                "");
            // FSynEngine: 合成・ピッチ・速度（Fave比較）
            {
                double[] seg = new double[FaveEngine.SR / 2];
                for (int i = 0; i < seg.length; i++) {
                    double ph = 2 * Math.PI * 261.63 * i / FaveEngine.SR;
                    seg[i] = 0.5 * Math.sin(ph) + 0.25 * Math.sin(2 * ph)
                        + 0.12 * Math.sin(3 * ph);
                }
                FaveEngine.Frq frq230 = FaveEngine.analyzeYin(seg);
                Params pp = new Params();
                FaveEngine.F0Curve curve = new FaveEngine.F0Curve() {
                    public double at(double sec) { return 329.63; }
                };
                double[] out230 = FSynEngine.render(seg, frq230, pp, 500, 60,
                    120, curve);
                double rms = 0;
                for (double v : out230) rms += v * v;
                rms = Math.sqrt(rms / Math.max(1, out230.length));
                double est = FaveEngine.analyzeYin(out230).avg;
                check("fsyn-render",
                    out230.length > FaveEngine.SR / 4 && rms > 0.03
                    && Math.abs(1200 * Math.log(est / 329.63)
                        / Math.log(2)) < 100,
                    "len=" + out230.length + " rms=" + rms + " est=" + est);
                // 速度: ウォームアップ後に10回ずつ
                for (int i = 0; i < 3; i++) {
                    FSynEngine.render(seg, frq230, pp, 500, 60, 120, curve);
                    FaveEngine.render(seg, frq230, pp, 500, 60, 120, curve);
                }
                long t0 = System.nanoTime();
                for (int i = 0; i < 10; i++)
                    FSynEngine.render(seg, frq230, pp, 500, 60, 120, curve);
                long fsynMs = (System.nanoTime() - t0) / 1000000;
                t0 = System.nanoTime();
                for (int i = 0; i < 10; i++)
                    FaveEngine.render(seg, frq230, pp, 500, 60, 120, curve);
                long faveMs = (System.nanoTime() - t0) / 1000000;
                System.out.println("FSynEngine speed: fsyn=" + fsynMs
                    + "ms fave=" + faveMs + "ms (10 renders)");
                check("fsyn-speed", fsynMs <= faveMs * 2 + 50,
                    "fsyn=" + fsynMs + " fave=" + faveMs);
                // フラグ付きでも落ちない
                double[] flagged = FSynEngine.render(seg, frq230,
                    pp.withFlags("g-20B70O50T30S40b20H60t10P80w50s50"),
                    500, 60, 120, curve);
                check("fsyn-flags", flagged.length > 0, "");
            check("zoom-wheel-factor",
                ZoomMath.wheelFactor(-1) > 1.0
                && ZoomMath.wheelFactor(1) < 1.0
                && Math.abs(ZoomMath.wheelFactor(-1)
                    * ZoomMath.wheelFactor(1) - 1.0) < 1e-9
                && ZoomMath.wheelFactor(Double.NaN) == 1.0
                && ZoomMath.wheelFactor(0) == 1.0,
                String.valueOf(ZoomMath.wheelFactor(-1)));
                // エンジンID往復（.sdpj）
                Sdp.ProjectData proj230 = new Sdp.ProjectData();
                proj230.engineId = Sde.FSYN_ID;
                Sdp.ProjectData back230 = Sdp.parse(Sdp.toZip(proj230));
                check("fsyn-engine-id",
                    Sde.FSYN_ID.equals(back230.engineId)
                    && Sde.builtinFsyn().isBuiltin()
                    && Sde.builtinFsyn().isFsyn(),
                    back230.engineId);
            }

            // v2.4.0 Gemini作曲: リクエスト生成と応答検証
            {
                List<GeminiCompose.Message> msgs =
                    new ArrayList<GeminiCompose.Message>();
                msgs.add(new GeminiCompose.Message("user", "明るいサビ作って"));
                msgs.add(new GeminiCompose.Message("model", "できました"));
                msgs.add(new GeminiCompose.Message("user", "もっと明るく"));
                List<GeminiCompose.GenNote> cur240 =
                    new ArrayList<GeminiCompose.GenNote>();
                cur240.add(new GeminiCompose.GenNote(0, 1, 60, "あ"));
                String req = GeminiCompose.buildRequestJson(msgs, 120, 4, cur240);
                check("gemini-request",
                    req.indexOf("\"role\":\"user\"") >= 0
                    && req.indexOf("もっと明るく") >= 0
                    && req.indexOf("\"current_notes\"") >= 0
                    && req.indexOf("\"midi\":60") >= 0, req);
                GeminiCompose.Result gr = GeminiCompose.parseResponse(
                    "{\"reply\":\"はい\",\"notes\":[{\"beat\":0,\"len\":1,"
                    + "\"midi\":60,\"lyric\":\"あ\"},{\"beat\":1,\"len\":0.5,"
                    + "\"midi\":62,\"lyric\":\"い\"}]}");
                check("gemini-parse-ok",
                    gr.notes.size() == 2 && gr.notes.get(1).midi == 62
                    && "はい".equals(gr.reply), gr.reply);
                String[] bad240 = {
                    "{\"notes\":[]}",
                    "{\"notes\":[{\"beat\":0,\"len\":1,\"midi\":200,\"lyric\":\"あ\"}]}",
                    "{\"notes\":[{\"beat\":0,\"len\":99,\"midi\":60,\"lyric\":\"あ\"}]}",
                    "{\"notes\":[{\"beat\":0,\"len\":2,\"midi\":60,\"lyric\":\"あ\"},"
                        + "{\"beat\":1,\"len\":1,\"midi\":62,\"lyric\":\"い\"}]}",
                    "{\"notes\":[{\"beat\":0,\"len\":1,\"midi\":60,\"lyric\":\"\"}]}",
                    "{\"notes\":[{\"beat\":1e999,\"len\":1,\"midi\":60,\"lyric\":\"あ\"}]}",
                };
                boolean allBad = true;
                for (String b : bad240) {
                    try {
                        GeminiCompose.parseResponse(b);
                        allBad = false;
                    } catch (Exception expected) {
                    }
                }
                check("gemini-parse-rejects", allBad, "");
                check("gemini-compose-url",
                    SynSpace.composeUrl("https://example.com")
                        .equals("https://example.com/api/compose"), "");
            }
            // v2.4.0 AI Pitch: プリセットごとの傾向と妥当性
            {
                AiPitch.Result sad = AiPitch.predict(0, 1.0, 120, 2.0, 60,
                    0, -2, 4, 4, 1.0);
                AiPitch.Result robot = AiPitch.predict(3, 1.0, 120, 2.0, 60,
                    0, -2, 4, 4, 1.0);
                AiPitch.Result cute = AiPitch.predict(2, 1.0, 120, 1.0, 72,
                    2, 2, 0, 0, 0.5);
                double sadMax = 0, robotMax = 0;
                boolean sorted = true;
                double prevRatio = -1;
                for (PitchCurve.BendPoint bp : sad.bend) {
                    sadMax = Math.max(sadMax, Math.abs(bp.cents));
                    if (bp.ratio < prevRatio) sorted = false;
                    prevRatio = bp.ratio;
                }
                for (PitchCurve.BendPoint bp : robot.bend)
                    robotMax = Math.max(robotMax, Math.abs(bp.cents));
                check("aipitch-bend-shape",
                    sad.bend.size() >= 8 && sorted && sadMax <= 550
                    && sadMax > 30, "sadMax=" + sadMax);
                check("aipitch-robot-flat",
                    robotMax < sadMax && !robot.vibrato.on,
                    "robotMax=" + robotMax + " sadMax=" + sadMax);
                check("aipitch-long-vibrato", sad.vibrato.on,
                    "depth=" + sad.vibrato.depthCents);
                AiPitch.Result shortNote = AiPitch.predict(1, 1.0, 120,
                    0.25, 60, 0, 0, 0, 0, 0.5);
                check("aipitch-short-no-vibrato", !shortNote.vibrato.on,
                    "depth=" + shortNote.vibrato.depthCents);
                check("aipitch-presets",
                    AiPitch.PRESET_NAMES_JA.length == 4
                    && AiPitch.PRESET_NAMES_EN.length == 4
                    && cute.bend.size() >= 8, "");
                // v2.4.1: 前後文脈を使う predictPhrase と母音クラス
                java.util.List<AiPitch.Ctx> phrase =
                    new java.util.ArrayList<AiPitch.Ctx>();
                phrase.add(new AiPitch.Ctx(1, 60, "あ", 4));
                phrase.add(new AiPitch.Ctx(0.5, 64, "き", 0));
                phrase.add(new AiPitch.Ctx(2, 67, "う", 0));
                phrase.add(new AiPitch.Ctx(1, 65, "ん", 1));
                java.util.List<AiPitch.Result> pr =
                    AiPitch.predictPhrase(0, 1.0, 120, phrase);
                boolean phraseOk = pr.size() == 4;
                for (AiPitch.Result r : pr)
                    if (r.bend.size() != AiPitch.BEND_RATIOS.length)
                        phraseOk = false;
                check("aipitch-phrase", phraseOk, "n=" + pr.size());
                check("aipitch-vowel",
                    AiPitch.vowelOf("あ") == 0 && AiPitch.vowelOf("き") == 1
                    && AiPitch.vowelOf("ん") == 5
                    && AiPitch.vowelOf("") == 6, "");
            }
        } catch (Exception e) {
            check("synspace-tests", false, String.valueOf(e));
        }

        System.out.println("ALL TESTS PASSED");
    }
}
