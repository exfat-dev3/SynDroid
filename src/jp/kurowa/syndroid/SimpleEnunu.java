package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.concurrent.*;

/**
 * SimpleEnunu形式（nnsvs系 .pthモデル）音源のオンデバイス推論（LineUnU）。
 *
 * 対応構成（実音源: ENUNU_波音リツCC_#4130_5styles_WD_HN-uSFGAN で検証）:
 *   config.yaml + duration/timelag/acoustic/vocoder *_model.pth(.yaml)
 *   + in_/out_ scaler .npy + qst.hed + kana2phonemes.table
 * アーキテクチャ:
 *   duration/timelag: VariancePredictor(MDN)
 *   acoustic: NPSSMDNMultistreamParametricModel
 *     lf0: BiLSTMResF0NonAttentiveDecoder
 *     mgc/bap: GaussianDiffusion(FFConvLSTM encoder + DiffNet)
 *     vuv: FFConvLSTM
 *   vocoder(uSFGAN): 未使用。WORLD方式簡易ボコーダで代替する。
 *
 * .pth は zip形式checkpointの data.pkl を「コード実行なし」で解釈し、
 * テンソル（名前→形状・データ）だけを取り出す。pickleの GLOBAL/REDUCE は
 * 許可リスト（OrderedDict / tensor再構築 / storage）以外を拒否する。
 *
 * 正直な制限:
 * - 言語特徴量は qst.hed の質問順（QS binary + CQS numeric）に沿って
 *   構築するが、数値特徴の一部（位置系）は近似である。
 * - Diffusionは速度のため DDIM でステップを間引く（既定10ステップ）。
 * - スタイル指定（flag）は既定スタイル（standard）固定。
 * Android依存なし（デスクトップテスト対象）。
 */
public class SimpleEnunu {

    // ================= テンソル =================
    /**
     * 大きい重みは half-float（2バイト/要素）で保持してヒープを半減する。
     * 演算時は floats() で一時的に展開する（保持はしない）。
     */
    public static class Tensor {
        public int[] shape;
        public float[] data;   // 小さいテンソルのみ。大きい場合は null
        public short[] half;   // 大きいテンソルの half-float 保持
        public int numel;
        static final int HALF_THRESHOLD = 32768;
        public Tensor(int[] shape, float[] data) {
            this.shape = shape;
            this.numel = data.length;
            if (data.length > HALF_THRESHOLD) {
                this.half = new short[data.length];
                for (int i = 0; i < data.length; i++)
                    this.half[i] = encodeHalf(data[i]);
                this.data = null;
            } else {
                this.data = data;
            }
        }
        Tensor(int[] shape, short[] half) {
            this.shape = shape;
            this.half = half;
            this.numel = half.length;
        }
        public int size() { return numel; }
        public float get(int i) {
            return data != null ? data[i] : decodeHalf(half[i]);
        }
        /** float配列として使う（half保持なら一時展開。呼び出し側で保持しない） */
        public float[] floats() {
            if (data != null) return data;
            float[] out = new float[numel];
            for (int i = 0; i < numel; i++) out[i] = decodeHalf(half[i]);
            return out;
        }
        /** 保持バイト数の目安 */
        public long bytes() {
            return half != null ? half.length * 2L : numel * 4L;
        }
    }

    static short encodeHalf(float f) {
        int bits = Float.floatToIntBits(f);
        int sign = (bits >>> 16) & 0x8000;
        int exp = ((bits >>> 23) & 0xff) - 112;
        int frac = bits & 0x7fffff;
        if (exp >= 31) return (short) (sign | 0x7c00 | (frac != 0 ? 0x200 : 0));
        if (exp <= 0) {
            if (exp < -10) return (short) sign;
            frac |= 0x800000;
            int shift = 14 - exp;
            int halfFrac = frac >> shift;
            if ((frac >> (shift - 1) & 1) != 0
                    && (halfFrac & 1) != 0) halfFrac++;
            return (short) (sign | halfFrac);
        }
        int halfFrac = frac >> 13;
        if ((frac & 0x1000) != 0 && (halfFrac & 1) != 0) {
            halfFrac++;
            if (halfFrac >= 0x400) { halfFrac = 0; exp++; }
        }
        return (short) (sign | (exp << 10) | halfFrac);
    }
    static float decodeHalf(short hs) {
        int h = hs & 0xffff;
        int sign = (h >> 15) & 1, exp = (h >> 10) & 0x1f, frac = h & 0x3ff;
        if (exp == 0) {
            float v = frac / 1024f * 0.00006097555f; // 2^-14
            return sign == 1 ? -v : v;
        }
        if (exp == 31)
            return frac == 0 ? (sign == 1 ? Float.NEGATIVE_INFINITY
                                          : Float.POSITIVE_INFINITY)
                             : Float.NaN;
        float v = (1 + frac / 1024f) * (float) Math.pow(2, exp - 15);
        return sign == 1 ? -v : v;
    }

    /** .pth（zip checkpoint）からテンソル辞書を取り出す。コード実行なし。 */
    public static Map<String, Tensor> loadPth(byte[] bytes) throws IOException {
        // zipエントリを自前で読む（SjisZipはFile前提のため簡易パーサ）
        Map<String, byte[]> entries = unzip(bytes);
        byte[] pkl = null;
        String prefix = "";
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            if (e.getKey().endsWith("data.pkl")) {
                pkl = e.getValue();
                prefix = e.getKey().substring(0,
                    e.getKey().length() - "data.pkl".length());
                break;
            }
        }
        if (pkl == null)
            throw new IOException("SimpleEnunu: .pth内にdata.pklがありません"
                + "（旧形式checkpointは未対応）");
        final Map<String, byte[]> ent = entries;
        final String pre = prefix;
        Pickle pk = new Pickle(pkl, new StorageLoader() {
            public byte[] load(String id) {
                byte[] raw = ent.remove(pre + "data/" + id);
                if (raw == null) raw = ent.remove("data/" + id);
                if (raw == null) {
                    for (String k : new ArrayList<String>(ent.keySet()))
                        if (k.endsWith("data/" + id)) {
                            raw = ent.remove(k); break;
                        }
                }
                return raw;
            }
        });
        Object root = pk.parse();
        Map<String, Tensor> out = new LinkedHashMap<String, Tensor>();
        collectTensors(root, "", out);
        if (out.isEmpty())
            throw new IOException("SimpleEnunu: .pthからテンソルを取り出せませんでした");
        return stripPrefixes(out);
    }

    /**
     * .pthファイルをストリーミングで読む。ZIP全体や全エントリを
     * メモリに保持せず、data.pklと各storageを1つずつ読んで変換する。
     * 大きい重みはhalf-float保持になるため、ピークは概ね
     * 「half重み合計 + 最大storage 1個分」に収まる。
     */
    public static Map<String, Tensor> loadPth(File file) throws IOException {
        final SjisZip zip = new SjisZip(file);
        try {
            SjisZip.Entry pklEntry = null;
            String prefix = "";
            final Map<String, SjisZip.Entry> byName =
                new HashMap<String, SjisZip.Entry>();
            for (SjisZip.Entry e : zip.entries) {
                byName.put(e.name, e);
                if (e.name.endsWith("data.pkl") && pklEntry == null) {
                    pklEntry = e;
                    prefix = e.name.substring(0,
                        e.name.length() - "data.pkl".length());
                }
            }
            if (pklEntry == null)
                throw new IOException("SimpleEnunu: .pth内にdata.pklが"
                    + "ありません（旧形式checkpointは未対応）");
            byte[] pkl = zip.read(pklEntry, 64 * 1024 * 1024);
            final String pre = prefix;
            Pickle pk = new Pickle(pkl, new StorageLoader() {
                public byte[] load(String id) throws IOException {
                    SjisZip.Entry e = byName.get(pre + "data/" + id);
                    if (e == null) e = byName.get("data/" + id);
                    if (e == null) {
                        for (SjisZip.Entry cand : zip.entries)
                            if (cand.name.endsWith("data/" + id)) {
                                e = cand; break;
                            }
                    }
                    if (e == null) return null;
                    return zip.read(e, 512 * 1024 * 1024);
                }
            });
            Object root = pk.parse();
            Map<String, Tensor> out = new LinkedHashMap<String, Tensor>();
            collectTensors(root, "", out);
            if (out.isEmpty())
                throw new IOException(
                    "SimpleEnunu: .pthからテンソルを取り出せませんでした");
            return stripPrefixes(out);
        } finally {
            zip.close();
        }
    }

    private static Map<String, Tensor> stripPrefixes(
            Map<String, Tensor> out) {
        for (String pre : new String[]{"state_dict.", "module."}) {
            boolean all = true;
            for (String k : out.keySet())
                if (!k.startsWith(pre)) { all = false; break; }
            if (all && !out.isEmpty()) {
                Map<String, Tensor> stripped =
                    new LinkedHashMap<String, Tensor>();
                for (Map.Entry<String, Tensor> e : out.entrySet())
                    stripped.put(e.getKey().substring(pre.length()),
                        e.getValue());
                out = stripped;
            }
        }
        return out;
    }

    private static void collectTensors(Object o, String path,
                                       Map<String, Tensor> out) {
        collectTensors(o, path, out, 0);
    }

    private static void collectTensors(Object o, String path,
                                       Map<String, Tensor> out, int depth) {
        if (depth > 64) return; // 深い入れ子でスタックを溢れさせない
        if (o instanceof Tensor) {
            out.put(path, (Tensor) o);
        } else if (o instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                String k = String.valueOf(e.getKey());
                collectTensors(e.getValue(),
                    path.isEmpty() ? k : path + "." + k, out, depth + 1);
            }
        } else if (o instanceof List) {
            List<?> l = (List<?>) o;
            for (int i = 0; i < l.size(); i++)
                collectTensors(l.get(i), path + "." + i, out, depth + 1);
        }
    }

    /** zip（stored/deflate）を名前→バイト列に展開する。 */
    static Map<String, byte[]> unzip(byte[] b) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<String, byte[]>();
        long totalSize = 0;
        // End of central directory を探す
        int eocd = -1;
        for (int i = b.length - 22; i >= 0 && i >= b.length - 22 - 65536; i--) {
            if (b[i] == 0x50 && b[i + 1] == 0x4b && b[i + 2] == 0x05
                    && b[i + 3] == 0x06) { eocd = i; break; }
        }
        if (eocd < 0) throw new IOException("SimpleEnunu: zip形式ではありません");
        int count = u16(b, eocd + 10);
        if (count > 100000)
            throw new IOException("SimpleEnunu: zipエントリが多すぎます");
        long cdOff = u32(b, eocd + 16);
        int p = (int) cdOff;
        for (int i = 0; i < count; i++) {
            if (p + 46 > b.length || b[p] != 0x50 || b[p + 1] != 0x4b
                    || b[p + 2] != 0x01 || b[p + 3] != 0x02)
                throw new IOException("SimpleEnunu: zip中央ディレクトリが壊れています");
            int method = u16(b, p + 10);
            long compSize = u32(b, p + 20);
            long size = u32(b, p + 24);
            int nameLen = u16(b, p + 28);
            int extraLen = u16(b, p + 30);
            int commentLen = u16(b, p + 32);
            long localOff = u32(b, p + 42);
            if (p + 46 + nameLen + extraLen + commentLen > b.length)
                throw new IOException("SimpleEnunu: zip中央ディレクトリが壊れています");
            String name = new String(b, p + 46, nameLen,
                Charset.forName("UTF-8"));
            // ZIP64 extra
            int ep = p + 46 + nameLen;
            int eEnd = ep + extraLen;
            while (ep + 4 <= eEnd) {
                int tag = u16(b, ep), len = u16(b, ep + 2);
                if (tag == 0x0001) {
                    int q = ep + 4;
                    if (size == 0xffffffffL) { size = u64(b, q); q += 8; }
                    if (compSize == 0xffffffffL) { compSize = u64(b, q); q += 8; }
                    if (localOff == 0xffffffffL) { localOff = u64(b, q); }
                }
                ep += 4 + len;
            }
            p += 46 + nameLen + extraLen + commentLen;
            if (name.endsWith("/")) continue;
            int lp = (int) localOff;
            if (lp + 30 > b.length || b[lp] != 0x50 || b[lp + 1] != 0x4b
                    || b[lp + 2] != 0x03 || b[lp + 3] != 0x04) continue;
            int lName = u16(b, lp + 26), lExtra = u16(b, lp + 28);
            int dataOff = lp + 30 + lName + lExtra;
            if (size < 0 || size > 512L * 1024 * 1024
                    || compSize < 0 || dataOff < 0
                    || dataOff + compSize > b.length)
                throw new IOException("SimpleEnunu: エントリが大きすぎます " + name);
            totalSize += size;
            if (totalSize > 512L * 1024 * 1024)
                throw new IOException(
                    "SimpleEnunu: zip展開後の合計が大きすぎます（上限512MB）");
            byte[] raw = new byte[(int) size];
            if (method == 0) {
                System.arraycopy(b, dataOff, raw, 0, (int) size);
            } else if (method == 8) {
                java.util.zip.Inflater inf =
                    new java.util.zip.Inflater(true);
                inf.setInput(b, dataOff, (int) compSize);
                try {
                    int got = inf.inflate(raw);
                    if (got != size) {
                        // 念のため残りを読み切る
                        while (!inf.finished() && got < size) {
                            int r = inf.inflate(raw, got, (int) size - got);
                            if (r <= 0) break;
                            got += r;
                        }
                    }
                } catch (java.util.zip.DataFormatException ex) {
                    throw new IOException("SimpleEnunu: zip展開失敗 " + name);
                } finally { inf.end(); }
            } else {
                throw new IOException("SimpleEnunu: 未対応のzip圧縮方式 " + method);
            }
            out.put(name, raw);
        }
        return out;
    }
    static int u16(byte[] b, int p) {
        return (b[p] & 0xff) | ((b[p + 1] & 0xff) << 8);
    }
    static long u32(byte[] b, int p) {
        return (b[p] & 0xffL) | ((b[p + 1] & 0xffL) << 8)
            | ((b[p + 2] & 0xffL) << 16) | ((b[p + 3] & 0xffL) << 24);
    }
    static long u64(byte[] b, int p) {
        return u32(b, p) | (u32(b, p + 4) << 32);
    }

    // ================= pickle（安全サブセット） =================
    static class StorageRef {
        String id; String dtype;
        StorageRef(String id, String dtype) { this.id = id; this.dtype = dtype; }
    }
    static class GlobalRef {
        String name;
        GlobalRef(String name) { this.name = name; }
    }

    interface StorageLoader {
        byte[] load(String id) throws IOException;
    }

    static class Pickle {
        final byte[] b;
        final StorageLoader loader;
        int pos;
        final List<Object> stack = new ArrayList<Object>();
        final Map<Integer, Object> memo = new HashMap<Integer, Object>();
        static final Object MARK = new Object();

        Pickle(byte[] b, StorageLoader loader) {
            this.b = b; this.loader = loader;
        }

        Object parse() throws IOException {
            try {
                return parseInner();
            } catch (IndexOutOfBoundsException | NumberFormatException e) {
                // 壊れたpickleは例外で止める（クラッシュさせない）
                throw new IOException("SimpleEnunu: pickleが壊れています");
            }
        }

        Object parseInner() throws IOException {
            while (pos < b.length) {
                int op = b[pos++] & 0xff;
                switch (op) {
                    case 0x80: pos++; break;              // PROTO
                    case 0x95: pos += 8; break;           // FRAME
                    case '.':                             // STOP
                        return stack.isEmpty() ? null
                            : stack.get(stack.size() - 1);
                    case '(': push(MARK); break;          // MARK
                    case 'N': push(null); break;          // NONE
                    case 0x88: push(Boolean.TRUE); break;
                    case 0x89: push(Boolean.FALSE); break;
                    case 'I': {                           // INT (text)
                        String s = readLine();
                        push(s.equals("01") ? Boolean.TRUE
                            : s.equals("00") ? Boolean.FALSE
                            : (Object) Long.valueOf(s.trim()));
                        break;
                    }
                    case 'J': push((long) i32()); break;  // BININT
                    case 'K': push((long) (b[pos++] & 0xff)); break;
                    case 'M': push((long) u16(b, pos)); pos += 2; break;
                    case 0x8a: {                          // LONG1
                        int n = b[pos++] & 0xff;
                        push(readLongBytes(n)); break;
                    }
                    case 0x8b: {                          // LONG4
                        int n = i32(); push(readLongBytes(n)); break;
                    }
                    case 'F': push(Double.valueOf(readLine().trim())); break;
                    case 'G': {                           // BINFLOAT (BE)
                        long bits = 0;
                        for (int i = 0; i < 8; i++)
                            bits = (bits << 8) | (b[pos++] & 0xffL);
                        push(Double.longBitsToDouble(bits)); break;
                    }
                    case 'X': { int n = i32(); push(readUtf8(n)); break; }
                    case 0x8c: { int n = b[pos++] & 0xff; push(readUtf8(n)); break; }
                    case 'V': push(unicodeEscape(readLine())); break;
                    case 'S': push(stringLiteral(readLine())); break;
                    case 'T': { int n = i32(); push(readLatin1(n)); break; }
                    case 'U': { int n = b[pos++] & 0xff; push(readLatin1(n)); break; }
                    case 'C': { int n = b[pos++] & 0xff; push(readBytes(n)); break; }
                    case 'B': { int n = i32(); push(readBytes(n)); break; }
                    case 0x8e: { need(8); long n = u64(b, pos); pos += 8;
                                 if (n < 0 || n > b.length)
                                     throw new IOException(
                                         "SimpleEnunu: 不正なbytes長");
                                 push(readBytes((int) n)); break; }
                    case ']': push(new ArrayList<Object>()); break;
                    case ')': push(new ArrayList<Object>()); break; // EMPTY_TUPLE→list
                    case '}': push(new LinkedHashMap<Object, Object>()); break;
                    case 0x8f: push(new ArrayList<Object>()); break; // EMPTY_SET
                    case 'l': case 't': {                 // LIST/TUPLE
                        List<Object> items = popMark();
                        push(items); break;
                    }
                    case 'd': {                           // DICT
                        List<Object> items = popMark();
                        Map<Object, Object> m =
                            new LinkedHashMap<Object, Object>();
                        for (int i = 0; i + 1 < items.size(); i += 2)
                            m.put(items.get(i), items.get(i + 1));
                        push(m); break;
                    }
                    case 'a': {                           // APPEND
                        Object v = pop();
                        Object list = peek();
                        if (list instanceof List) {
                            if (((List) list).size() >= 1000000)
                                throw new IOException(
                                    "SimpleEnunu: pickleが複雑すぎます");
                            ((List) list).add(v);
                        }
                        break;
                    }
                    case 'e': {                           // APPENDS
                        List<Object> items = popMark();
                        Object list = peek();
                        if (list instanceof List) {
                            if (((List) list).size() + items.size() > 1000000)
                                throw new IOException(
                                    "SimpleEnunu: pickleが複雑すぎます");
                            ((List) list).addAll(items);
                        }
                        break;
                    }
                    case 's': {                           // SETITEM
                        Object v = pop(), k = pop();
                        Object m = peek();
                        if (m instanceof Map) ((Map) m).put(k, v);
                        break;
                    }
                    case 'u': {                           // SETITEMS
                        List<Object> items = popMark();
                        Object m = peek();
                        if (m instanceof Map) {
                            for (int i = 0; i + 1 < items.size(); i += 2)
                                ((Map) m).put(items.get(i), items.get(i + 1));
                        }
                        break;
                    }
                    case 0x90: {                          // ADDITEMS
                        List<Object> items = popMark();
                        Object list = peek();
                        if (list instanceof List) {
                            if (((List) list).size() + items.size() > 1000000)
                                throw new IOException(
                                    "SimpleEnunu: pickleが複雑すぎます");
                            ((List) list).addAll(items);
                        }
                        break;
                    }
                    case '0': pop(); break;               // POP
                    case '1': popMark(); break;           // POP_MARK
                    case '2': push(peek()); break;        // DUP
                    case 'p': memoPut(Integer.valueOf(readLine().trim()), peek()); break;
                    case 'q': memoPut(b[pos++] & 0xff, peek()); break;
                    case 'r': memoPut(i32(), peek()); break;
                    case 0x94: memoPut(memo.size(), peek()); break; // MEMOIZE
                    case 'g': push(memo.get(Integer.valueOf(readLine().trim()))); break;
                    case 'h': push(memo.get(b[pos++] & 0xff)); break;
                    case 'j': push(memo.get(i32())); break;
                    case 'c': {                           // GLOBAL
                        String mod = readLine(), name = readLine();
                        push(new GlobalRef(mod + "." + name)); break;
                    }
                    case 0x93: {                          // STACK_GLOBAL
                        String name = String.valueOf(pop());
                        String mod = String.valueOf(pop());
                        push(new GlobalRef(mod + "." + name)); break;
                    }
                    case 'Q': {                           // BINPERSID
                        Object id = pop();
                        push(persistent(id)); break;
                    }
                    case 'P': push(persistent(readLine())); break;
                    case 'R': {                           // REDUCE（許可リストのみ）
                        Object args = pop();
                        Object fn = pop();
                        push(reduce(fn, args)); break;
                    }
                    case 'b': {                           // BUILD: 状態は捨てる
                        pop(); break;
                    }
                    case 0x85: case 0x86: case 0x87: {    // TUPLE1/2/3
                        int cnt = op - 0x84;
                        List<Object> tuple = new ArrayList<Object>();
                        for (int k = 0; k < cnt; k++)
                            tuple.add(0, pop());
                        push(tuple); break;
                    }
                    case 0x81: {                          // NEWOBJ
                        Object args = pop();
                        Object cls = pop();
                        push(reduce(cls, args)); break;
                    }
                    case 0x92: {                          // NEWOBJ_EX
                        pop(); Object args = pop(); Object cls = pop();
                        push(reduce(cls, args)); break;
                    }
                    default:
                        throw new IOException(
                            "SimpleEnunu: 未対応のpickle opcode 0x"
                            + Integer.toHexString(op)
                            + "（安全のため読み込みを中止）");
                }
            }
            return stack.isEmpty() ? null : stack.get(stack.size() - 1);
        }

        void memoPut(int key, Object o) throws IOException {
            if (memo.size() >= 1000000 && !memo.containsKey(key))
                throw new IOException("SimpleEnunu: pickleが複雑すぎます");
            memo.put(key, o);
        }
        void push(Object o) throws IOException {
            if (stack.size() >= 1000000)
                throw new IOException("SimpleEnunu: pickleが複雑すぎます");
            stack.add(o);
        }
        Object pop() { return stack.remove(stack.size() - 1); }
        Object peek() { return stack.get(stack.size() - 1); }
        List<Object> popMark() {
            List<Object> items = new ArrayList<Object>();
            while (!stack.isEmpty()) {
                Object o = pop();
                if (o == MARK) break;
                items.add(0, o);
            }
            return items;
        }
        void need(int n) throws IOException {
            if (n < 0 || pos < 0 || pos + n > b.length)
                throw new IOException("SimpleEnunu: pickleが途中で終わっています");
        }
        int i32() throws IOException {
            need(4);
            int v = (b[pos] & 0xff) | ((b[pos + 1] & 0xff) << 8)
                | ((b[pos + 2] & 0xff) << 16) | ((b[pos + 3] & 0xff) << 24);
            pos += 4; return v;
        }
        long readLongBytes(int n) throws IOException {
            if (n < 0 || n > 16)
                throw new IOException("SimpleEnunu: 不正なLONG長 " + n);
            need(n);
            long v = 0;
            for (int i = n - 1; i >= 0; i--) v = (v << 8) | (b[pos + i] & 0xffL);
            pos += n;
            // 符号拡張（最上位バイトの符号ビット）
            if (n > 0 && n < 8 && (b[pos - 1] & 0x80) != 0)
                v |= -1L << (n * 8);
            return v;
        }
        String readLine() {
            int start = pos;
            while (pos < b.length && b[pos] != '\n') pos++;
            String s = new String(b, start, pos - start,
                Charset.forName("UTF-8"));
            pos++; // \n
            return s;
        }
        String readUtf8(int n) throws IOException {
            need(n);
            String s = new String(b, pos, n, Charset.forName("UTF-8"));
            pos += n; return s;
        }
        String readLatin1(int n) throws IOException {
            need(n);
            String s = new String(b, pos, n, Charset.forName("ISO-8859-1"));
            pos += n; return s;
        }
        byte[] readBytes(int n) throws IOException {
            need(n);
            byte[] out = Arrays.copyOfRange(b, pos, pos + n);
            pos += n; return out;
        }
        String unicodeEscape(String s) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    char n = s.charAt(++i);
                    if (n == 'u' && i + 4 < s.length()) {
                        sb.append((char) Integer.parseInt(
                            s.substring(i + 1, i + 5), 16));
                        i += 4;
                    } else if (n == 'n') sb.append('\n');
                    else if (n == 't') sb.append('\t');
                    else if (n == 'r') sb.append('\r');
                    else sb.append(n);
                } else sb.append(c);
            }
            return sb.toString();
        }
        String stringLiteral(String s) {
            String t = s.trim();
            if (t.length() >= 2 && (t.startsWith("'") || t.startsWith("\"")))
                t = t.substring(1, t.length() - 1);
            return unicodeEscape(t);
        }

        /** persistent_id: ('storage', dtype, key, location, size) 等 */
        Object persistent(Object id) throws IOException {
            if (id instanceof List) {
                List<?> l = (List<?>) id;
                if (l.size() >= 3 && "storage".equals(String.valueOf(l.get(0)))) {
                    String dtype = String.valueOf(l.get(1));
                    String key = String.valueOf(l.get(2));
                    return new StorageRef(key, dtype);
                }
            }
            throw new IOException("SimpleEnunu: 未対応のpersistent_id " + id);
        }

        /** REDUCE/NEWOBJ の許可リスト実行（任意コード実行はしない） */
        Object reduce(Object fn, Object args) throws IOException {
            if (!(fn instanceof GlobalRef))
                throw new IOException("SimpleEnunu: 不正なpickle（関数でないREDUCE）");
            String name = ((GlobalRef) fn).name;
            List<?> a = args instanceof List ? (List<?>) args
                : Collections.emptyList();
            if (name.equals("collections.OrderedDict")
                    || name.equals("builtins.dict")
                    || name.equals("__builtin__.dict")) {
                Map<Object, Object> m = new LinkedHashMap<Object, Object>();
                if (!a.isEmpty() && a.get(0) instanceof List) {
                    for (Object pair : (List<?>) a.get(0)) {
                        if (pair instanceof List
                                && ((List<?>) pair).size() >= 2)
                            m.put(((List<?>) pair).get(0),
                                  ((List<?>) pair).get(1));
                    }
                }
                return m;
            }
            if (name.equals("builtins.list") || name.equals("builtins.tuple")
                    || name.equals("builtins.set")) {
                if (!a.isEmpty() && a.get(0) instanceof List)
                    return new ArrayList<Object>((List<?>) a.get(0));
                return new ArrayList<Object>();
            }
            if (name.endsWith("._rebuild_tensor_v2")
                    || name.endsWith("._rebuild_tensor")
                    || name.endsWith("._rebuild_parameter")
                    || name.endsWith("._rebuild_meta_tensor_no_storage")) {
                // (storage, storage_offset, size, stride, ...)
                if (a.size() < 3 || !(a.get(0) instanceof StorageRef))
                    throw new IOException("SimpleEnunu: tensor再構築の引数が不正");
                StorageRef st = (StorageRef) a.get(0);
                long offset = a.get(1) instanceof Number
                    ? ((Number) a.get(1)).longValue() : 0;
                int[] shape = toIntArray(a.get(2));
                int[] stride = a.size() > 3 ? toIntArray(a.get(3)) : null;
                return readTensor(st, offset, shape, stride);
            }
            if (name.contains("UntypedStorage") || name.contains("TypedStorage")
                    || name.endsWith("_load_from_bytes")) {
                // storage自体は中身を使わない（persistent_id経由で解決）
                return new StorageRef("", name);
            }
            throw new IOException("SimpleEnunu: 安全のため未許可のpickle関数 "
                + name + "（読み込み中止）");
        }

        int[] toIntArray(Object o) {
            if (!(o instanceof List)) return new int[0];
            List<?> l = (List<?>) o;
            int[] out = new int[l.size()];
            for (int i = 0; i < l.size(); i++)
                out[i] = l.get(i) instanceof Number
                    ? ((Number) l.get(i)).intValue() : 0;
            return out;
        }

        Tensor readTensor(StorageRef st, long offset, int[] shape,
                          int[] stride) throws IOException {
            byte[] raw = loader.load(st.id);
            if (raw == null)
                throw new IOException("SimpleEnunu: storage data/" + st.id
                    + " が.pth内にありません");
            long numelL = 1;
            for (int s : shape) {
                if (s < 0)
                    throw new IOException("SimpleEnunu: 不正なテンソル形状");
                numelL *= s;
                if (numelL > 268435456L)
                    throw new IOException(
                        "SimpleEnunu: テンソルが大きすぎます");
            }
            if (shape.length == 0) numelL = 1;
            int numel = (int) numelL;
            // 大きいテンソルはfloat配列を作らずhalfへ直接エンコード
            boolean toHalf = numel > Tensor.HALF_THRESHOLD;
            float[] data = toHalf ? null : new float[numel];
            short[] half = toHalf ? new short[numel] : null;
            String dtype = st.dtype == null ? "" : st.dtype;
            int elemSize = dtype.contains("Double") ? 8
                : dtype.contains("Half") || dtype.contains("BFloat16") ? 2
                : dtype.contains("Long") ? 8
                : dtype.contains("Int") ? 4
                : dtype.contains("Short") ? 2
                : dtype.contains("Byte") || dtype.contains("Char")
                    || dtype.contains("Bool") ? 1 : 4;
            // stride（要素単位）。無ければ連続
            int[] st2 = new int[shape.length];
            if (stride != null && stride.length == shape.length) {
                st2 = stride;
            } else {
                int acc = 1;
                for (int i = shape.length - 1; i >= 0; i--) {
                    st2[i] = acc; acc *= Math.max(1, shape[i]);
                }
            }
            int[] idx = new int[shape.length];
            for (int n = 0; n < numel; n++) {
                long elemPos = offset;
                for (int i = 0; i < shape.length; i++)
                    elemPos += (long) idx[i] * st2[i];
                long bytePos = elemPos * elemSize;
                float v = readScalar(raw, (int) bytePos, dtype, elemSize);
                if (toHalf) half[n] = encodeHalf(v);
                else data[n] = v;
                for (int i = shape.length - 1; i >= 0; i--) {
                    if (++idx[i] < shape[i]) break;
                    idx[i] = 0;
                }
            }
            return toHalf ? new Tensor(shape, half)
                          : new Tensor(shape, data);
        }

        float readScalar(byte[] raw, int p, String dtype, int elemSize) {
            if (p < 0 || p + elemSize > raw.length) return 0f;
            if (dtype.contains("Double")) {
                long bits = u64(raw, p);
                return (float) Double.longBitsToDouble(bits);
            }
            if (dtype.contains("Half")) {
                int h = u16(raw, p);
                int sign = (h >> 15) & 1, exp = (h >> 10) & 0x1f,
                    frac = h & 0x3ff;
                if (exp == 0) return (sign == 1 ? -1 : 1) * frac / 1024f
                    * (float) Math.pow(2, -14);
                if (exp == 31) return frac == 0
                    ? (sign == 1 ? Float.NEGATIVE_INFINITY
                                 : Float.POSITIVE_INFINITY) : Float.NaN;
                return (sign == 1 ? -1 : 1) * (1 + frac / 1024f)
                    * (float) Math.pow(2, exp - 15);
            }
            if (dtype.contains("BFloat16")) {
                int bits = u16(raw, p) << 16;
                return Float.intBitsToFloat(bits);
            }
            if (elemSize == 8) return (float) u64(raw, p);
            if (elemSize == 4) {
                int bits = (int) u32(raw, p);
                if (dtype.contains("Int")) return bits;
                return Float.intBitsToFloat(bits);
            }
            if (elemSize == 2) return (short) u16(raw, p);
            return raw[p] & 0xff;
        }
    }

    // ================= .npy =================
    public static float[] loadNpy(byte[] b) throws IOException {
        if (b.length < 10 || b[0] != (byte) 0x93 || b[1] != 'N')
            throw new IOException("SimpleEnunu: .npy形式ではありません");
        int major = b[6] & 0xff;
        int headerLen, off;
        if (major >= 2) { headerLen = (int) u32(b, 8); off = 12; }
        else { headerLen = u16(b, 8); off = 10; }
        String header = new String(b, off, headerLen,
            Charset.forName("ISO-8859-1"));
        off += headerLen;
        boolean isDouble = header.contains("<f8") || header.contains("float64");
        boolean isHalf = header.contains("<f2");
        int count = 1;
        int si = header.indexOf("'shape'");
        if (si >= 0) {
            int l = header.indexOf('(', si), r = header.indexOf(')', l);
            String inside = header.substring(l + 1, r).trim();
            if (!inside.isEmpty()) {
                count = 1;
                for (String part : inside.split(",")) {
                    part = part.trim();
                    if (!part.isEmpty()) count *= Integer.parseInt(part);
                }
            }
        }
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            if (isDouble) {
                out[i] = (float) Double.longBitsToDouble(u64(b, off + i * 8));
            } else if (isHalf) {
                int h = u16(b, off + i * 2);
                int sign = (h >> 15) & 1, exp = (h >> 10) & 0x1f,
                    frac = h & 0x3ff;
                out[i] = exp == 0 ? (sign == 1 ? -1 : 1) * frac / 1024f
                        * (float) Math.pow(2, -14)
                    : (sign == 1 ? -1 : 1) * (1 + frac / 1024f)
                        * (float) Math.pow(2, exp - 15);
            } else {
                out[i] = Float.intBitsToFloat((int) u32(b, off + i * 4));
            }
        }
        return out;
    }

    // ================= NN演算（[T][C]形式） =================
    static Tensor need(Map<String, Tensor> w, String name) throws IOException {
        Tensor t = w.get(name);
        if (t == null)
            throw new IOException("SimpleEnunu: 未対応アーキテクチャ（重み "
                + name + " がありません）");
        return t;
    }
    static Tensor opt(Map<String, Tensor> w, String name) {
        return w.get(name);
    }

    // 並列実行（大きな行列演算用）
    private static ExecutorService pool;
    static synchronized ExecutorService pool() {
        if (pool == null) {
            int n = Math.max(1, Math.min(8,
                Runtime.getRuntime().availableProcessors()));
            pool = Executors.newFixedThreadPool(n, new ThreadFactory() {
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "lineunu-nn");
                    t.setDaemon(true);
                    return t;
                }
            });
        }
        return pool;
    }
    interface RowTask { void run(int from, int to); }
    static void parallelRows(int rows, long workPerRow, final RowTask task) {
        int threads = Math.max(1, Math.min(8,
            Runtime.getRuntime().availableProcessors()));
        if (threads == 1 || rows < 8 || (long) rows * workPerRow < 200000) {
            task.run(0, rows);
            return;
        }
        List<Future<?>> futures = new ArrayList<Future<?>>();
        int chunk = (rows + threads - 1) / threads;
        for (int start = 0; start < rows; start += chunk) {
            final int from = start;
            final int to = Math.min(rows, start + chunk);
            futures.add(pool().submit(new Runnable() {
                public void run() { task.run(from, to); }
            }));
        }
        for (Future<?> f : futures) {
            try { f.get(); }
            catch (Exception ex) {
                throw new RuntimeException("LineUnU並列演算エラー", ex);
            }
        }
    }

    /** Linear: weight [out][in], bias [out] */
    static float[][] linear(final float[][] x, Tensor weight, Tensor bias) {
        final int in = weight.shape[1], out = weight.shape[0];
        final float[][] y = new float[x.length][out];
        final float[] wd = weight.floats();
        final float[] bd = bias != null ? bias.floats() : null;
        parallelRows(x.length, (long) in * out, new RowTask() {
            public void run(int from, int to) {
                for (int i = from; i < to; i++) {
                    float[] xi = x[i], yi = y[i];
                    for (int o = 0; o < out; o++) {
                        float sum = bd != null ? bd[o] : 0;
                        int base = o * in;
                        for (int j = 0; j < in; j++)
                            sum += wd[base + j] * xi[j];
                        yi[o] = sum;
                    }
                }
            }
        });
        return y;
    }
    static float[] linearVec(float[] x, Tensor weight, Tensor bias) {
        return linear(new float[][]{x}, weight, bias)[0];
    }

    static void relu(float[][] x) {
        for (float[] row : x)
            for (int i = 0; i < row.length; i++)
                if (row[i] < 0) row[i] = 0;
    }
    static double sigmoid(double v) {
        return v >= 0 ? 1 / (1 + Math.exp(-v))
                      : Math.exp(v) / (1 + Math.exp(v));
    }

    /**
     * Conv1d: weight [out][in][k], stride1, dilation, padding（ゼロ or 反射）。
     * 入出力 [T][C]。
     */
    static float[][] conv1d(final float[][] x, Tensor weight, Tensor bias,
                            final int dilation, final int pad,
                            final boolean reflect) {
        final int t = x.length, in = weight.shape[1],
            out = weight.shape[0], k = weight.shape[2];
        final float[][] y = new float[t][out];
        final float[] wd = transposedConv(weight);
        final float[] bd = bias != null ? bias.floats() : null;
        parallelRows(t, (long) in * out * k, new RowTask() {
            public void run(int from, int to) {
                for (int i = from; i < to; i++) {
                    float[] yi = y[i];
                    if (bd != null)
                        System.arraycopy(bd, 0, yi, 0, out);
                    for (int kk = 0; kk < k; kk++) {
                        int pos = i + kk * dilation - pad;
                        if (reflect) pos = reflectIndex(pos, t);
                        else if (pos < 0 || pos >= t) continue;
                        float[] xp = x[pos];
                        for (int j = 0; j < in; j++) {
                            float xv = xp[j];
                            if (xv == 0) continue;
                            int base = (kk * in + j) * out;
                            for (int o = 0; o < out; o++)
                                yi[o] += wd[base + o] * xv;
                        }
                    }
                }
            }
        });
        return y;
    }
    // conv重みの転置キャッシュ（[k][in][out]で内側ループを連続化）
    private static final Map<Tensor, float[]> convTransposeCache =
        Collections.synchronizedMap(new WeakHashMap<Tensor, float[]>());
    static float[] transposedConv(Tensor weight) {
        float[] cached = convTransposeCache.get(weight);
        if (cached != null) return cached;
        int out = weight.shape[0], in = weight.shape[1], k = weight.shape[2];
        float[] tw = new float[out * in * k];
        float[] wd = weight.floats();
        for (int o = 0; o < out; o++)
            for (int j = 0; j < in; j++)
                for (int kk = 0; kk < k; kk++)
                    tw[(kk * in + j) * out + o] = wd[(o * in + j) * k + kk];
        // 大きい重みの転置を保持するとメモリを圧迫するため、
        // 小さいものだけキャッシュする
        if (weight.size() <= 131072 && convTransposeCache.size() < 64)
            convTransposeCache.put(weight, tw);
        return tw;
    }
    static int reflectIndex(int pos, int t) {
        if (t <= 1) return 0;
        while (pos < 0 || pos >= t) {
            if (pos < 0) pos = -pos;
            if (pos >= t) pos = 2 * (t - 1) - pos;
        }
        return pos;
    }

    /** BatchNorm1d（推論）: weight/bias/running_mean/running_var */
    static void batchNorm(float[][] x, Map<String, Tensor> w, String prefix) {
        Tensor gamma = opt(w, prefix + ".weight");
        Tensor beta = opt(w, prefix + ".bias");
        Tensor mean = opt(w, prefix + ".running_mean");
        Tensor var = opt(w, prefix + ".running_var");
        if (mean == null || var == null) return;
        int c = mean.size();
        for (float[] row : x) {
            for (int j = 0; j < c && j < row.length; j++) {
                double g = gamma != null ? gamma.get(j) : 1;
                double bb = beta != null ? beta.get(j) : 0;
                row[j] = (float) ((row[j] - mean.get(j))
                    / Math.sqrt(var.get(j) + 1e-5) * g + bb);
            }
        }
    }

    /** LayerNorm（チャンネル方向、nnsvs LayerNorm dim=1相当） */
    static void layerNorm(float[][] x, Map<String, Tensor> w, String prefix) {
        Tensor gamma = opt(w, prefix + ".weight");
        Tensor beta = opt(w, prefix + ".bias");
        for (float[] row : x) {
            int c = row.length;
            double mean = 0;
            for (float v : row) mean += v;
            mean /= c;
            double var = 0;
            for (float v : row) var += (v - mean) * (v - mean);
            var /= c;
            double inv = 1 / Math.sqrt(var + 1e-5);
            for (int j = 0; j < c; j++) {
                double g = gamma != null && j < gamma.size()
                    ? gamma.get(j) : 1;
                double bb = beta != null && j < beta.size()
                    ? beta.get(j) : 0;
                row[j] = (float) ((row[j] - mean) * inv * g + bb);
            }
        }
    }

    /** LSTM 1層（PyTorch形式 weight_ih/hh [4H][in], bias_ih/hh） */
    static float[][] lstmLayer(float[][] x, Map<String, Tensor> w,
                               String prefix, boolean reverse)
            throws IOException {
        Tensor wih = need(w, prefix + ".weight_ih_l0");
        Tensor whh = need(w, prefix + ".weight_hh_l0");
        Tensor bih = opt(w, prefix + ".bias_ih_l0");
        Tensor bhh = opt(w, prefix + ".bias_hh_l0");
        return lstmRun(x, wih, whh, bih, bhh, reverse);
    }
    static float[][] lstmRun(float[][] x, Tensor wih, Tensor whh,
                             Tensor bih, Tensor bhh, boolean reverse) {
        int t = x.length, in = wih.shape[1], h = whh.shape[1];
        final float[] wihD = wih.floats(), whhD = whh.floats();
        final float[] bihD = bih != null ? bih.floats() : null;
        final float[] bhhD = bhh != null ? bhh.floats() : null;
        float[][] y = new float[t][h];
        double[] hc = new double[h], cc = new double[h];
        for (int step = 0; step < t; step++) {
            int i = reverse ? t - 1 - step : step;
            double[] gates = new double[4 * h];
            for (int g = 0; g < 4 * h; g++) {
                double s = (bihD != null ? bihD[g] : 0)
                    + (bhhD != null ? bhhD[g] : 0);
                int baseI = g * in;
                for (int j = 0; j < in; j++) s += wihD[baseI + j] * x[i][j];
                int baseH = g * h;
                for (int j = 0; j < h; j++) s += whhD[baseH + j] * hc[j];
                gates[g] = s;
            }
            for (int j = 0; j < h; j++) {
                double ig = sigmoid(gates[j]);
                double fg = sigmoid(gates[h + j]);
                double gg = Math.tanh(gates[2 * h + j]);
                double og = sigmoid(gates[3 * h + j]);
                cc[j] = fg * cc[j] + ig * gg;
                hc[j] = og * Math.tanh(cc[j]);
                y[i][j] = (float) hc[j];
            }
        }
        return y;
    }

    /**
     * nn.LSTM（複数層・双方向）prefix.lstm.weight_ih_l{layer}[_reverse] 等。
     * prefix は "lstm" を含む手前まで（例 "mgc_model.encoder"）。
     */
    static float[][] lstmStack(float[][] x, Map<String, Tensor> w,
                               String prefix, int layers, boolean bidir)
            throws IOException {
        float[][] cur = x;
        for (int layer = 0; layer < layers; layer++) {
            String p = prefix + ".lstm";
            Tensor wih = need(w, p + ".weight_ih_l" + layer);
            Tensor whh = need(w, p + ".weight_hh_l" + layer);
            Tensor bih = opt(w, p + ".bias_ih_l" + layer);
            Tensor bhh = opt(w, p + ".bias_hh_l" + layer);
            float[][] fwd = lstmRun(cur, wih, whh, bih, bhh, false);
            if (bidir) {
                Tensor wihR = need(w, p + ".weight_ih_l" + layer + "_reverse");
                Tensor whhR = need(w, p + ".weight_hh_l" + layer + "_reverse");
                Tensor bihR = opt(w, p + ".bias_ih_l" + layer + "_reverse");
                Tensor bhhR = opt(w, p + ".bias_hh_l" + layer + "_reverse");
                float[][] rev = lstmRun(cur, wihR, whhR, bihR, bhhR, true);
                cur = concat(fwd, rev);
            } else {
                cur = fwd;
            }
        }
        return cur;
    }

    static float[][] concat(float[][] a, float[][] b) {
        int t = a.length;
        float[][] y = new float[t][a[0].length + b[0].length];
        for (int i = 0; i < t; i++) {
            System.arraycopy(a[i], 0, y[i], 0, a[i].length);
            System.arraycopy(b[i], 0, y[i], a[i].length, b[i].length);
        }
        return y;
    }
    static float[][] concat3(float[][] a, float[][] b, float[][] c) {
        return concat(concat(a, b), c);
    }

    /**
     * 音素embedding前処理（FFConvLSTM/BiLSTM共通）:
     * emb[argmax(onehot)] + fc_in([x_first, x_last])
     */
    static float[][] embedInput(float[][] x, Map<String, Tensor> w,
                                String prefix, int phStart, int phEnd,
                                int inDim) throws IOException {
        Tensor emb = opt(w, prefix + ".emb.weight");
        if (emb == null) return x;
        Tensor fcInW = need(w, prefix + ".fc_in.weight");
        Tensor fcInB = opt(w, prefix + ".fc_in.bias");
        int vocab = phEnd - phStart;
        int t = x.length;
        int restDim = inDim - vocab;
        float[][] rest = new float[t][restDim];
        int[] ph = new int[t];
        for (int i = 0; i < t; i++) {
            int best = 0; float bv = -Float.MAX_VALUE;
            for (int j = 0; j < vocab; j++) {
                float v = x[i][phStart + j];
                if (v > bv) { bv = v; best = j; }
            }
            ph[i] = best;
            System.arraycopy(x[i], 0, rest[i], 0, phStart);
            System.arraycopy(x[i], phEnd, rest[i], phStart,
                inDim - phEnd);
        }
        float[][] y = linear(rest, fcInW, fcInB);
        int embedDim = emb.shape[1];
        for (int i = 0; i < t; i++) {
            int base = Math.min(ph[i], emb.shape[0] - 1) * embedDim;
            for (int j = 0; j < embedDim && j < y[i].length; j++)
                y[i][j] += emb.get(base + j);
        }
        return y;
    }

    /** FFConvLSTM（encoder用途・vuv用途共通） */
    static float[][] ffConvLstm(float[][] x, Map<String, Tensor> w,
                                String prefix, int inDim, int phStart,
                                int phEnd, int numLstmLayers)
            throws IOException {
        float[][] cur = embedInput(x, w, prefix, phStart, phEnd, inDim);
        // ff: Linear/ReLU x3 (ff.0, ff.2, ff.4)
        for (int li : new int[]{0, 2, 4}) {
            cur = linear(cur, need(w, prefix + ".ff." + li + ".weight"),
                         opt(w, prefix + ".ff." + li + ".bias"));
            relu(cur);
        }
        // conv: (pad,conv,bn,relu) x3 → conv.1/2, conv.5/6, conv.9/10
        int[][] convIdx = {{1, 2}, {5, 6}, {9, 10}};
        for (int[] ci : convIdx) {
            cur = conv1d(cur, need(w, prefix + ".conv." + ci[0] + ".weight"),
                         opt(w, prefix + ".conv." + ci[0] + ".bias"),
                         1, 3, true);
            batchNorm(cur, w, prefix + ".conv." + ci[1]);
            relu(cur);
        }
        cur = lstmStack(cur, w, prefix, numLstmLayers, true);
        cur = linear(cur, need(w, prefix + ".fc.weight"),
                     opt(w, prefix + ".fc.bias"));
        return cur;
    }

    /**
     * MDNLayer推論: 最も確率の高い成分のmuを返す。
     * 重み名は fc_pi/fc_sigma/fc_mu または pi/sigma/mu 系を探索する。
     */
    static float[][] mdnMu(float[][] h, Map<String, Tensor> w, String prefix,
                           int outDim, int numGaussians) throws IOException {
        Tensor piW = firstOf(w, prefix + ".log_pi.weight", prefix + ".fc_pi.weight",
            prefix + ".pi.weight");
        Tensor muW = firstOf(w, prefix + ".fc_mu.weight",
            prefix + ".mu.weight");
        if (piW == null || muW == null) {
            // 単一Linearに [pi(G), sigma(G*D), mu(G*D)] が詰まっている形式
            Tensor all = firstOf(w, prefix + ".weight",
                prefix + ".fc_out.weight", prefix + ".out.weight");
            if (all == null)
                throw new IOException("SimpleEnunu: MDN層の重みが見つかりません（"
                    + prefix + "）未対応アーキテクチャ");
            float[][] y = linear(h, all, opt(w, prefix + ".bias"));
            return mdnPick(y, outDim, numGaussians, true);
        }
        float[][] logPi = linear(h, piW,
            firstOf(w, prefix + ".log_pi.bias", prefix + ".fc_pi.bias",
                prefix + ".pi.bias"));
        float[][] mu = linear(h, muW,
            firstOf(w, prefix + ".fc_mu.bias", prefix + ".mu.bias"));
        int t = h.length;
        float[][] out = new float[t][outDim];
        for (int i = 0; i < t; i++) {
            int best = 0;
            for (int g = 1; g < numGaussians && g < logPi[i].length; g++)
                if (logPi[i][g] > logPi[i][best]) best = g;
            for (int d = 0; d < outDim; d++) {
                int idx = best * outDim + d;
                out[i][d] = idx < mu[i].length ? mu[i][d] : 0;
            }
        }
        return out;
    }
    static float[][] mdnPick(float[][] y, int outDim, int numGaussians,
                             boolean packed) {
        int t = y.length;
        float[][] out = new float[t][outDim];
        for (int i = 0; i < t; i++) {
            int best = 0;
            for (int g = 1; g < numGaussians && g < y[i].length; g++)
                if (y[i][g] > y[i][best]) best = g;
            int muOff = numGaussians + numGaussians * outDim
                + best * outDim;
            for (int d = 0; d < outDim; d++)
                out[i][d] = muOff + d < y[i].length ? y[i][muOff + d] : 0;
        }
        return out;
    }
    static Tensor firstOf(Map<String, Tensor> w, String... names) {
        for (String n : names) {
            Tensor t = w.get(n);
            if (t != null) return t;
        }
        return null;
    }

    static String join(String prefix, String rest) {
        return prefix == null || prefix.isEmpty() ? rest : prefix + "." + rest;
    }
    /** 重み名の末尾からモデルプレフィックスを逆算する */
    static String modelPrefix(Map<String, Tensor> w, String suffix) {
        if (w.containsKey(suffix)) return "";
        for (String k : w.keySet())
            if (k.endsWith("." + suffix))
                return k.substring(0, k.length() - suffix.length() - 1);
        return "";
    }

    /** VariancePredictor(MDN): Conv1d+ReLU+LayerNorm の積み重ね */
    static float[][] variancePredictor(float[][] x, Map<String, Tensor> w,
                                       String prefix, int numLayers,
                                       int kernel, int outDim,
                                       int numGaussians) throws IOException {
        float[][] cur = x;
        int pad = (kernel - 1) / 2;
        for (int li = 0; li < numLayers; li++) {
            String p = join(prefix, "conv." + li + ".0");
            cur = conv1d(cur, need(w, p + ".weight"),
                         opt(w, p + ".bias"), 1, pad, false);
            relu(cur);
            layerNorm(cur, w, join(prefix, "conv." + li + ".2"));
        }
        return mdnMu(cur, w, join(prefix, "mdn_layer"), outDim, numGaussians);
    }

    // ================= Diffusion (DiffNet) =================
    /**
     * GaussianDiffusion推論（DDIM・決定的）。
     * encoder出力 cond [T][condDim] を条件に、outDim次元の特徴を生成する。
     * steps は間引きステップ数（本来K_step=100）。
     */
    static float[][] diffusion(float[][] cond, Map<String, Tensor> w,
                               String prefix, int outDim, int steps,
                               double normScale, long seed)
            throws IOException {
        int t = cond.length;
        // betas/alphas_cumprodはモデル内バッファがあれば実値を使う
        Tensor betasT = opt(w, prefix + ".betas");
        Tensor alphasCumT = opt(w, prefix + ".alphas_cumprod");
        int K = betasT != null ? betasT.size() : 100;
        double[] alphasCum = new double[K];
        if (alphasCumT != null && alphasCumT.size() == K) {
            for (int i = 0; i < K; i++) alphasCum[i] = alphasCumT.get(i);
        } else {
            double acc = 1;
            for (int i = 0; i < K; i++) {
                double beta = betasT != null ? betasT.get(i)
                    : 0.0001 + (0.06 - 0.0001) * i / Math.max(1, K - 1);
                acc *= 1 - beta;
                alphasCum[i] = acc;
            }
        }

        Random rnd = new Random(seed);
        float[][] x = new float[t][outDim];
        for (int i = 0; i < t; i++)
            for (int d = 0; d < outDim; d++)
                x[i][d] = (float) rnd.nextGaussian();

        // DDIM: t = K-1, K-1-stride, ..., 0
        int stride = Math.max(1, K / Math.max(1, steps));
        List<Integer> ts = new ArrayList<Integer>();
        for (int tt = K - 1; tt >= 0; tt -= stride) ts.add(tt);
        if (ts.get(ts.size() - 1) != 0) ts.add(0);
        for (int si = 0; si < ts.size(); si++) {
            int tt = ts.get(si);
            float[][] eps = diffNet(x, tt, cond, w, prefix + ".denoise_fn");
            double aCum = alphasCum[tt];
            double sqrtACum = Math.sqrt(aCum);
            double sqrt1m = Math.sqrt(1 - aCum);
            int tPrev = si + 1 < ts.size() ? ts.get(si + 1) : -1;
            double aCumPrev = tPrev >= 0 ? alphasCum[tPrev] : 1.0;
            for (int i = 0; i < t; i++) {
                for (int d = 0; d < outDim; d++) {
                    double x0 = (x[i][d] - sqrt1m * eps[i][d]) / sqrtACum;
                    // 暴走防止クリップ（正規化特徴の想定範囲）
                    x0 = Math.max(-6, Math.min(6, x0));
                    double dir = Math.sqrt(Math.max(0, 1 - aCumPrev))
                        * eps[i][d];
                    x[i][d] = (float) (Math.sqrt(aCumPrev) * x0 + dir);
                }
            }
        }
        if (normScale != 1.0) {
            for (int i = 0; i < t; i++)
                for (int d = 0; d < outDim; d++)
                    x[i][d] *= (float) normScale;
        }
        return x;
    }

    /**
     * DiffNet（DiffSinger系denoiser）:
     * input_projection(1x1) → residual blocks（dilated gated conv +
     * cond投影 + step埋め込み）→ skip集約 → output_projection。
     * 重み名は実モデルの命名に合わせて複数候補を探索する。
     */
    static float[][] diffNet(float[][] x, int step, float[][] cond,
                             Map<String, Tensor> w, String prefix)
            throws IOException {
        int t = x.length;
        Tensor inProj = firstOf(w, prefix + ".input_projection.weight",
            prefix + ".input_proj.weight", prefix + ".in_proj.weight");
        if (inProj == null)
            throw new IOException("SimpleEnunu: DiffNetの入力投影が見つかりません（"
                + prefix + "）未対応アーキテクチャ");
        int channels = inProj.shape[0];
        float[][] h = conv1d(x, inProj,
            firstOf(w, prefix + ".input_projection.bias",
                    prefix + ".input_proj.bias"), 1, 0, false);
        // diffusion step embedding: sinusoidal → mlp
        float[] stepEmb = sinusoidal(step, channels);
        Tensor mlp0 = firstOf(w, prefix + ".mlp.0.weight",
            prefix + ".diffusion_mlp.0.weight",
            prefix + ".step_mlp.0.weight");
        if (mlp0 != null) {
            float[] e = linearVec(stepEmb, mlp0,
                firstOf(w, prefix + ".mlp.0.bias",
                        prefix + ".diffusion_mlp.0.bias"));
            for (int i = 0; i < e.length; i++)
                e[i] = (float) (e[i] * sigmoid(e[i])); // mish近似(silu)
            Tensor mlp2 = firstOf(w, prefix + ".mlp.2.weight",
                prefix + ".diffusion_mlp.2.weight",
                prefix + ".step_mlp.2.weight");
            if (mlp2 != null)
                e = linearVec(e, mlp2,
                    firstOf(w, prefix + ".mlp.2.bias",
                            prefix + ".diffusion_mlp.2.bias"));
            stepEmb = e;
        }
        // residual blocks
        float[][] skipSum = new float[t][channels];
        int layer = 0;
        while (true) {
            String bp = prefix + ".residual_layers." + layer;
            Tensor dilW = firstOf(w, bp + ".dilated_conv.weight",
                bp + ".conv.weight", bp + ".dilated.weight");
            if (dilW == null) break;
            int dilation = 1 << (layer % 4);
            int kernel = dilW.shape[2];
            int pad = dilation * (kernel - 1) / 2;
            // diffusion step埋め込みをhに加算（DiffSinger系）
            float[][] hin = h;
            Tensor stepW = firstOf(w, bp + ".diffusion_projection.weight",
                bp + ".step_projection.weight", bp + ".time_projection.weight");
            if (stepW != null) {
                float[] sp = linearVec(stepEmb, stepW,
                    firstOf(w, bp + ".diffusion_projection.bias",
                            bp + ".step_projection.bias"));
                hin = new float[t][channels];
                for (int i = 0; i < t; i++)
                    for (int c = 0; c < channels; c++)
                        hin[i][c] = h[i][c] + (c < sp.length ? sp[c] : 0);
            }
            float[][] g = conv1d(hin, dilW,
                firstOf(w, bp + ".dilated_conv.bias", bp + ".conv.bias"),
                dilation, pad, false);
            // cond投影（conditioner_projection）
            Tensor condW = firstOf(w, bp + ".conditioner_projection.weight",
                bp + ".cond_projection.weight",
                bp + ".cond_proj.weight", bp + ".conditioner.weight");
            if (condW != null) {
                float[][] cp = conv1d(cond, condW,
                    firstOf(w, bp + ".conditioner_projection.bias",
                            bp + ".cond_projection.bias",
                            bp + ".cond_proj.bias"), 1, 0, false);
                for (int i = 0; i < t; i++)
                    for (int c = 0; c < g[i].length && c < cp[i].length; c++)
                        g[i][c] += cp[i][c];
            }
            // gated activation: tanh(a) * sigmoid(b)（前半/後半）
            int half = g[0].length / 2;
            float[][] act = new float[t][half];
            for (int i = 0; i < t; i++)
                for (int c = 0; c < half; c++)
                    act[i][c] = (float) (Math.tanh(g[i][c])
                        * sigmoid(g[i][half + c]));
            // output_projection: [2C][C][1] → residual/skipに分割
            Tensor outW = firstOf(w, bp + ".output_projection.weight",
                bp + ".residual_projection.weight", bp + ".res_proj.weight");
            if (outW != null) {
                float[][] r = conv1d(act, outW,
                    firstOf(w, bp + ".output_projection.bias",
                            bp + ".residual_projection.bias",
                            bp + ".res_proj.bias"), 1, 0, false);
                boolean split = r[0].length >= 2 * channels;
                for (int i = 0; i < t; i++) {
                    for (int c = 0; c < channels; c++) {
                        h[i][c] = (float) ((h[i][c] + r[i][c])
                            / Math.sqrt(2));
                        if (split) skipSum[i][c] += r[i][channels + c];
                    }
                }
                if (!split) {
                    Tensor skipW = firstOf(w,
                        bp + ".skip_projection.weight",
                        bp + ".skip_proj.weight");
                    if (skipW != null) {
                        float[][] sk = conv1d(act, skipW,
                            firstOf(w, bp + ".skip_projection.bias",
                                    bp + ".skip_proj.bias"), 1, 0, false);
                        for (int i = 0; i < t; i++)
                            for (int c = 0; c < channels
                                    && c < sk[i].length; c++)
                                skipSum[i][c] += sk[i][c];
                    }
                }
            }
            layer++;
            if (layer > 64) break;
        }
        if (layer == 0)
            throw new IOException("SimpleEnunu: DiffNetのresidual層が見つかりません（"
                + prefix + "）未対応アーキテクチャ");
        double norm = Math.sqrt(layer);
        for (int i = 0; i < t; i++)
            for (int c = 0; c < channels; c++) skipSum[i][c] /= norm;
        // output projection: 1x1 → relu → 1x1
        float[][] y = skipSum;
        Tensor skipProj = firstOf(w, prefix + ".skip_projection.weight",
            prefix + ".skip_proj.weight");
        if (skipProj != null) {
            y = conv1d(y, skipProj,
                firstOf(w, prefix + ".skip_projection.bias",
                        prefix + ".skip_proj.bias"), 1, 0, false);
            relu(y);
        }
        Tensor out0 = firstOf(w, prefix + ".output_projection.0.weight",
            prefix + ".output_proj.0.weight", prefix + ".out_proj.0.weight");
        Tensor out2 = firstOf(w, prefix + ".output_projection.2.weight",
            prefix + ".output_proj.2.weight", prefix + ".out_proj.2.weight");
        if (out0 != null) {
            y = conv1d(y, out0,
                firstOf(w, prefix + ".output_projection.0.bias",
                        prefix + ".output_proj.0.bias"), 1, 0, false);
            relu(y);
        }
        if (out2 != null) {
            y = conv1d(y, out2,
                firstOf(w, prefix + ".output_projection.2.bias",
                        prefix + ".output_proj.2.bias"), 1, 0, false);
        } else {
            Tensor outSingle = firstOf(w,
                prefix + ".output_projection.weight",
                prefix + ".output_proj.weight");
            if (outSingle != null)
                y = conv1d(y, outSingle,
                    firstOf(w, prefix + ".output_projection.bias",
                            prefix + ".output_proj.bias"), 1, 0, false);
        }
        return y;
    }

    static float[] sinusoidal(int step, int dim) {
        float[] out = new float[dim];
        int half = dim / 2;
        for (int i = 0; i < half; i++) {
            double freq = Math.exp(-Math.log(10000.0) * i / Math.max(1, half));
            out[i] = (float) Math.sin(step * freq);
            out[half + i] = (float) Math.cos(step * freq);
        }
        return out;
    }

    // ================= lf0モデル =================
    /**
     * BiLSTMResF0NonAttentiveDecoder推論。
     * x: acoustic入力特徴 [T][inDim]（in_lf0_idx に正規化lf0スコア）
     * 返り値: 正規化lf0 [T][1]
     */
    static float[][] lf0Model(float[][] x, Map<String, Tensor> w,
                              String prefix, int inDim, int phStart,
                              int phEnd, int numLstmLayers,
                              int decoderLayers, int reduction,
                              int inLf0Idx, double inLf0Min,
                              double inLf0Max, double outLf0Mean,
                              double outLf0Scale) throws IOException {
        int t = x.length;
        float[][] lf0Score = new float[t][1];
        for (int i = 0; i < t; i++) lf0Score[i][0] = x[i][inLf0Idx];
        float[][] cur = embedInput(x, w, prefix, phStart, phEnd, inDim);
        for (int li : new int[]{0, 2, 4}) {
            cur = linear(cur, need(w, prefix + ".ff." + li + ".weight"),
                         opt(w, prefix + ".ff." + li + ".bias"));
            relu(cur);
        }
        cur = concat(cur, lf0Score);
        int[][] convIdx = {{1, 2}, {5, 6}, {9, 10}};
        for (int[] ci : convIdx) {
            cur = conv1d(cur, need(w, prefix + ".conv." + ci[0] + ".weight"),
                         opt(w, prefix + ".conv." + ci[0] + ".bias"),
                         1, 3, true);
            batchNorm(cur, w, prefix + ".conv." + ci[1]);
            relu(cur);
        }
        cur = lstmStack(cur, w, prefix, numLstmLayers, true);
        cur = concat(cur, lf0Score);
        // decoder: conv_downsample（depthwise, kernel=stride=reduction）
        String dp = prefix + ".decoder";
        float[][] enc = cur;
        Tensor downW = opt(w, dp + ".conv_downsample.weight");
        int steps = t;
        if (reduction > 1) {
            steps = (t + reduction - 1) / reduction;
            float[][] down = new float[steps][enc[0].length];
            if (downW != null) {
                // depthwise: weight [C][1][reduction], bias [C]
                Tensor downB = opt(w, dp + ".conv_downsample.bias");
                int ch = enc[0].length;
                for (int s = 0; s < steps; s++) {
                    for (int c = 0; c < ch; c++) {
                        double sum = downB != null ? downB.get(c) : 0;
                        for (int kk = 0; kk < reduction; kk++) {
                            int pos = s * reduction + kk;
                            if (pos < t)
                                sum += downW.get(c * reduction + kk)
                                    * enc[pos][c];
                        }
                        down[s][c] = (float) sum;
                    }
                }
            } else {
                for (int s = 0; s < steps; s++) {
                    int pos = Math.min(t - 1,
                        s * reduction + reduction - 1);
                    down[s] = enc[pos].clone();
                }
            }
            enc = down;
        }
        // autoregressive LSTMCell decoder（prenetなし、prev_outにdropout相当は無効化）
        Tensor hh0 = firstOf(w, dp + ".lstm.0.cell.weight_hh",
            dp + ".lstm.0.lstm.weight_hh");
        if (hh0 == null)
            throw new IOException("SimpleEnunu: lf0 decoder LSTMが"
                + "見つかりません（未対応アーキテクチャ）");
        int hidden = hh0.shape[1];
        double[][] hs = new double[decoderLayers][hidden];
        double[][] cs = new double[decoderLayers][hidden];
        float[] prevOut = new float[1];
        float[][] out = new float[t][1];
        Tensor featW = need(w, dp + ".feat_out.weight");
        // decoder重みはステップループ前に一度だけ展開する
        float[][] decWih = new float[decoderLayers][];
        float[][] decWhh = new float[decoderLayers][];
        float[][] decBih = new float[decoderLayers][];
        float[][] decBhh = new float[decoderLayers][];
        int[] decIn = new int[decoderLayers];
        for (int layer = 0; layer < decoderLayers; layer++) {
            String lp = opt(w, dp + ".lstm." + layer + ".cell.weight_ih") != null
                ? dp + ".lstm." + layer + ".cell"
                : dp + ".lstm." + layer + ".lstm";
            Tensor tw = need(w, lp + ".weight_ih");
            decIn[layer] = tw.shape[1];
            decWih[layer] = tw.floats();
            decWhh[layer] = need(w, lp + ".weight_hh").floats();
            Tensor tb = opt(w, lp + ".bias_ih");
            decBih[layer] = tb != null ? tb.floats() : null;
            tb = opt(w, lp + ".bias_hh");
            decBhh[layer] = tb != null ? tb.floats() : null;
        }
        double maxRatio = 600 * Math.log(2) / 1200;
        for (int s = 0; s < steps; s++) {
            float[] inp = new float[enc[s].length + 1];
            System.arraycopy(enc[s], 0, inp, 0, enc[s].length);
            inp[inp.length - 1] = prevOut[0];
            double[] curIn = new double[inp.length];
            for (int i = 0; i < inp.length; i++) curIn[i] = inp[i];
            for (int layer = 0; layer < decoderLayers; layer++) {
                float[] wihD = decWih[layer], whhD = decWhh[layer];
                float[] bihD = decBih[layer], bhhD = decBhh[layer];
                double[] gates = new double[4 * hidden];
                int in = decIn[layer];
                for (int g = 0; g < 4 * hidden; g++) {
                    double sum = (bihD != null ? bihD[g] : 0)
                        + (bhhD != null ? bhhD[g] : 0);
                    for (int j = 0; j < in && j < curIn.length; j++)
                        sum += wihD[g * in + j] * curIn[j];
                    for (int j = 0; j < hidden; j++)
                        sum += whhD[g * hidden + j] * hs[layer][j];
                    gates[g] = sum;
                }
                for (int j = 0; j < hidden; j++) {
                    double ig = sigmoid(gates[j]);
                    double fg = sigmoid(gates[hidden + j]);
                    double gg = Math.tanh(gates[2 * hidden + j]);
                    double og = sigmoid(gates[3 * hidden + j]);
                    cs[layer][j] = fg * cs[layer][j] + ig * gg;
                    hs[layer][j] = og * Math.tanh(cs[layer][j]);
                }
                curIn = hs[layer].clone();
            }
            // feat_out: [reduction][hidden+encDim]
            float[] hcs = new float[hidden + enc[s].length];
            for (int j = 0; j < hidden; j++) hcs[j] = (float) hs[decoderLayers - 1][j];
            System.arraycopy(enc[s], 0, hcs, hidden, enc[s].length);
            float[] feat = linearVec(hcs, featW, null);
            for (int r = 0; r < reduction; r++) {
                int frame = s * reduction + r;
                if (frame >= t) break;
                double residual = maxRatio * Math.tanh(
                    r < feat.length ? feat[r] : 0);
                double scoreDenorm = lf0Score[frame][0]
                    * (inLf0Max - inLf0Min) + inLf0Min;
                double pred = (scoreDenorm + residual - outLf0Mean)
                    / outLf0Scale;
                out[frame][0] = (float) pred;
                prevOut[0] = (float) pred;
            }
        }
        return out;
    }

    // ================= 音源 =================
    public static class Voicebank {
        public String name = "";
        public Map<String, Tensor> duration, timelag, acoustic;
        public String configText = "";
        public String acousticYaml = "", durationYaml = "", timelagYaml = "";
        public float[] inDurationMin, inDurationScale;
        public float[] inTimelagMin, inTimelagScale;
        public float[] inAcousticMin, inAcousticScale;
        public float[] outDurationMean, outDurationScale;
        public float[] outTimelagMean, outTimelagScale;
        public float[] outAcousticMean, outAcousticScale;
        public String qstText = "";
        public Map<String, String[]> kanaTable =
            new LinkedHashMap<String, String[]>();
        public int sampleRate = 48000;
        public int framePeriodMs = 5;
        public final List<String> warnings = new ArrayList<String>();
        public int diffusionSteps = 10;

        public boolean ready() { return acoustic != null; }
    }

    /** ZIP内にSimpleEnunu形式のファイル群があるか */
    public static boolean isSimpleEnunu(File zip) {
        try {
            Enunu.Collected c = Enunu.collect(zip);
            try {
                boolean pth = false, qst = false, cfg = false;
                for (Enunu.Item it : c.items) {
                    String b = Enunu.baseName(it.path)
                        .toLowerCase(Locale.ROOT);
                    if (b.endsWith("_model.pth") || b.equals("acoustic_model.pth"))
                        pth = true;
                    if (b.equals("qst.hed")) qst = true;
                    if (b.equals("config.yaml") || b.equals("config.yml"))
                        cfg = true;
                }
                return pth && (qst || cfg);
            } finally { c.close(); }
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * SimpleEnunu音源ZIPを読み込む。
     * .pthモデルは一時ファイルへストリーミング展開してから読み、
     * ZIP全体・全エントリをメモリに保持しない。vocoderは読み込まない。
     */
    public static Voicebank load(File zip) throws IOException {
        Enunu.Collected c = Enunu.collect(zip);
        try {
            Voicebank vb = new Voicebank();
            Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
            Map<String, Enunu.Item> pthItems =
                new LinkedHashMap<String, Enunu.Item>();
            Map<String, String> pthPaths = new HashMap<String, String>();
            boolean hasVocoder = false;
            for (Enunu.Item it : c.items) {
                String b = Enunu.baseName(it.path).toLowerCase(Locale.ROOT);
                if (b.equals("vocoder_model.pth")) { hasVocoder = true; continue; }
                if (b.endsWith("_model.pth")) {
                    String prev = pthPaths.get(b);
                    if (prev == null || it.path.length() < prev.length()) {
                        pthItems.put(b, it);
                        pthPaths.put(b, it.path);
                    }
                } else if (b.endsWith("_model.yaml")
                        || b.equals("config.yaml") || b.equals("qst.hed")
                        || b.equals("kana2phonemes.table")
                        || b.equals("character.txt")
                        || (b.contains("scaler") && b.endsWith(".npy"))) {
                    // 同名は浅い階層を優先
                    String prev = null;
                    for (String k : files.keySet())
                        if (k.equals(b)) prev = k;
                    if (prev == null || it.path.length() < prev.length())
                        files.put(b, Enunu.readItem(it, 64 * 1024 * 1024));
                }
            }
            if (!pthItems.containsKey("acoustic_model.pth"))
                throw new IOException("SimpleEnunu: acoustic_model.pth が"
                    + "見つかりません（" + c.summary() + "）");
            vb.acoustic = loadPthItem(pthItems.get("acoustic_model.pth"));
            if (pthItems.containsKey("duration_model.pth"))
                vb.duration = loadPthItem(pthItems.get("duration_model.pth"));
            if (pthItems.containsKey("timelag_model.pth"))
                vb.timelag = loadPthItem(pthItems.get("timelag_model.pth"));
            vb.configText = text(files.get("config.yaml"));
            vb.acousticYaml = text(files.get("acoustic_model.yaml"));
            vb.durationYaml = text(files.get("duration_model.yaml"));
            vb.timelagYaml = text(files.get("timelag_model.yaml"));
            vb.qstText = text(files.get("qst.hed"));
            String kana = text(files.get("kana2phonemes.table"));
            for (String line : kana.split("\\r?\\n")) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2)
                    vb.kanaTable.put(parts[0],
                        Arrays.copyOfRange(parts, 1, parts.length));
            }
            String ch = text(files.get("character.txt"));
            for (String line : ch.split("\\r?\\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("name="))
                    vb.name = line.substring(5).trim();
            }
            if (vb.name.isEmpty()) {
                String n = zip.getName();
                vb.name = n.toLowerCase(Locale.ROOT).endsWith(".zip")
                    ? n.substring(0, n.length() - 4) : n;
            }
            Map<String, String> cfg = Enunu.parseSimpleYaml(vb.configText);
            vb.sampleRate = parseInt(cfg.get("sample_rate"), 48000);
            vb.framePeriodMs = parseInt(cfg.get("frame_period"), 5);
            vb.inDurationMin = npy(files, "in_duration_scaler_min.npy");
            vb.inDurationScale = npy(files, "in_duration_scaler_scale.npy");
            vb.inTimelagMin = npy(files, "in_timelag_scaler_min.npy");
            vb.inTimelagScale = npy(files, "in_timelag_scaler_scale.npy");
            vb.inAcousticMin = npy(files, "in_acoustic_scaler_min.npy");
            vb.inAcousticScale = npy(files, "in_acoustic_scaler_scale.npy");
            vb.outDurationMean = npy(files, "out_duration_scaler_mean.npy");
            vb.outDurationScale = npy(files, "out_duration_scaler_scale.npy");
            vb.outTimelagMean = npy(files, "out_timelag_scaler_mean.npy");
            vb.outTimelagScale = npy(files, "out_timelag_scaler_scale.npy");
            vb.outAcousticMean = npy(files, "out_acoustic_scaler_mean.npy");
            vb.outAcousticScale = npy(files, "out_acoustic_scaler_scale.npy");
            if (hasVocoder)
                vb.warnings.add("vocoder(uSFGAN)は未使用、WORLD簡易ボコーダで代替");
            return vb;
        } finally { c.close(); }
    }

    /** .pthエントリを一時ファイルへストリーミング展開して読み込む */
    static Map<String, Tensor> loadPthItem(Enunu.Item it) throws IOException {
        File tmp = File.createTempFile("lineunu-model", ".pth");
        try {
            InputStream in = it.zip.openStream(it.entry);
            try {
                OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(tmp));
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally { out.close(); }
            } finally { in.close(); }
            return loadPth(tmp);
        } finally {
            tmp.delete();
        }
    }

    static String text(byte[] b) {
        if (b == null) return "";
        String s = new String(b, Charset.forName("UTF-8"));
        if (s.indexOf('\uFFFD') >= 0) {
            try {
                s = new String(b, Charset.forName("Shift_JIS"));
            } catch (Exception ignored) { }
        }
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        return s;
    }
    static float[] npy(Map<String, byte[]> files, String name)
            throws IOException {
        byte[] b = files.get(name);
        return b == null ? null : loadNpy(b);
    }
    static int parseInt(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException ex) { return def; }
    }
    static double yamlDouble(String yaml, String key, double def) {
        for (String line : yaml.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith(key + ":")) {
                try {
                    return Double.parseDouble(
                        t.substring(key.length() + 1).trim());
                } catch (NumberFormatException ex) { return def; }
            }
        }
        return def;
    }
    static int yamlInt(String yaml, String key, int def) {
        return (int) yamlDouble(yaml, key, def);
    }

    // ================= 言語特徴量 =================
    public static class SPhone {
        public String ph;
        public int midi;          // ノートのMIDI（休符は前ノート）
        public double noteBeats;  // ノート長（拍）
        public int noteIndex;
        public int phonesInNote;
        public int phoneIndexInNote;
        public boolean rest;
        public double startBeat;
    }

    /** ノート列→音素列（silで挟む）。kana2phonemesがあれば優先 */
    public static List<SPhone> toPhones(Voicebank vb, List<Sdp.NoteData> notes,
                                 double bpm) {
        List<Sdp.NoteData> sorted = new ArrayList<Sdp.NoteData>(notes);
        Collections.sort(sorted, new Comparator<Sdp.NoteData>() {
            public int compare(Sdp.NoteData a, Sdp.NoteData b) {
                return Double.compare(a.beat, b.beat);
            }
        });
        List<SPhone> out = new ArrayList<SPhone>();
        SPhone sil = new SPhone();
        sil.ph = "sil"; sil.rest = true; sil.midi = 60;
        sil.noteBeats = 0.5; sil.phonesInNote = 1; sil.noteIndex = -1;
        out.add(sil);
        double cursor = 0;
        int ni = 0;
        for (Sdp.NoteData n : sorted) {
            if (n.beat > cursor + 0.01) {
                SPhone pau = new SPhone();
                pau.ph = "pau"; pau.rest = true; pau.midi = n.midi;
                pau.noteBeats = n.beat - cursor; pau.noteIndex = ni;
                pau.phonesInNote = 1; pau.startBeat = cursor;
                out.add(pau);
            }
            List<String> phs = lyricPhones(vb, n.lyric);
            for (int i = 0; i < phs.size(); i++) {
                SPhone p = new SPhone();
                p.ph = phs.get(i);
                p.midi = n.midi;
                p.noteBeats = n.len;
                p.noteIndex = ni;
                p.phonesInNote = phs.size();
                p.phoneIndexInNote = i;
                p.rest = phs.get(i).equals("pau") || phs.get(i).equals("sil");
                p.startBeat = n.beat;
                out.add(p);
            }
            cursor = Math.max(cursor, n.beat + n.len);
            ni++;
        }
        SPhone sil2 = new SPhone();
        sil2.ph = "sil"; sil2.rest = true;
        sil2.midi = sorted.isEmpty() ? 60 : sorted.get(sorted.size() - 1).midi;
        sil2.noteBeats = 0.5; sil2.phonesInNote = 1;
        sil2.noteIndex = ni;
        out.add(sil2);
        return out;
    }

    static List<String> lyricPhones(Voicebank vb, String lyric) {
        if (vb != null && !vb.kanaTable.isEmpty() && lyric != null) {
            String s = lyric.trim();
            int sp = s.lastIndexOf(' ');
            if (sp >= 0) s = s.substring(sp + 1);
            if (s.startsWith("-")) s = s.substring(1).trim();
            List<String> out = new ArrayList<String>();
            int i = 0;
            while (i < s.length()) {
                boolean matched = false;
                for (int len = Math.min(3, s.length() - i); len >= 1; len--) {
                    String key = s.substring(i, i + len);
                    String[] phs = vb.kanaTable.get(key);
                    if (phs != null) {
                        out.addAll(Arrays.asList(phs));
                        i += len; matched = true; break;
                    }
                }
                if (!matched) i++;
            }
            if (!out.isEmpty()) return out;
        }
        return LineUnu.lyricToPhonemes(lyric);
    }

    static final String[] PHONE_QS = {
        "sil","pau","A","E","I","N","O","U","a","b","br","by","ch","cl",
        "d","dy","e","f","g","gy","h","hy","i","j","k","ky","m","my","n",
        "ny","o","p","py","r","ry","s","sh","t","ts","ty","u","v","w","y","z"
    };
    static boolean isVoicedPh(String ph) {
        String[] v = {"a","i","u","e","o","v","b","by","m","my","w","z","j",
            "d","dy","n","ny","N","r","ry","g","gy","y"};
        for (String s : v) if (s.equals(ph)) return true;
        return false;
    }

    /**
     * 音素単位の言語特徴量 [numPhones][112]（生値、スケーリング前）。
     * 0..79: QS binary（Muon/VUV/phone/style）、80..111: CQS numeric。
     * pitch系（80,81,82）は lf0 として後段で直接正規化するため生lf0を入れる。
     */
    public static float[][] phoneFeatures(List<SPhone> phones, double bpm) {
        int n = phones.size();
        float[][] out = new float[n][112];
        double spb = 60.0 / Math.max(1, bpm);
        for (int i = 0; i < n; i++) {
            SPhone p = phones.get(i);
            float[] row = out[i];
            if (p.ph.equals("sil") || p.ph.equals("pau")) row[0] = 1;
            if (isVoicedPh(p.ph)) row[1] = 1;
            else if (!p.rest) row[2] = 1;
            for (int j = 0; j < PHONE_QS.length; j++)
                if (PHONE_QS[j].equals(p.ph)) row[3 + j] = 1;
            // style: standard（52+12..14 の3つ）を既定にする
            // QS順: loudest(50-52) loud(53-55) normal(56-58) soft(59-61)
            //        standard(62-64) sweet(65-67) rock(68-70)
            //        breathy(71-76) pop(77-79)
            row[62] = 1; row[63] = 1; row[64] = 1;
            // numeric
            double lf0 = Math.log(440.0 * Math.pow(2, (p.midi - 69) / 12.0));
            double lf0Prev = i > 0 ? Math.log(440.0
                * Math.pow(2, (phones.get(i - 1).midi - 69) / 12.0)) : lf0;
            double lf0Next = i + 1 < n ? Math.log(440.0
                * Math.pow(2, (phones.get(i + 1).midi - 69) / 12.0)) : lf0;
            row[80] = (float) lf0Prev;
            row[81] = (float) lf0;
            row[82] = (float) lf0Next;
            row[83] = (float) ((p.midi - (i > 0 ? phones.get(i - 1).midi
                : p.midi)));                       // e2 relative pitch
            row[84] = i;                           // p12
            row[85] = n - 1 - i;                   // p13
            row[86] = p.phoneIndexInNote;          // p14
            row[87] = p.phonesInNote - 1 - p.phoneIndexInNote; // p15
            row[88] = p.phonesInNote;              // b1
            row[89] = p.phoneIndexInNote;          // b2
            row[90] = p.phonesInNote - 1 - p.phoneIndexInNote; // b3
            double noteSec = p.noteBeats * spb;
            row[91] = (float) (noteSec * 100);     // e6 (10ms)
            row[92] = (float) (p.noteBeats * 96);  // e7 (96th)
            row[93] = (float) noteSec;             // e8
            // 位置系（近似）: 小節内/フレーズ内
            double beatInMeasure = p.startBeat % 4;
            row[94] = (float) beatInMeasure;
            row[95] = (float) (4 - beatInMeasure);
            row[96] = (float) (beatInMeasure * spb * 100);
            row[97] = (float) ((4 - beatInMeasure) * spb * 100);
            row[98] = (float) (beatInMeasure * 96);
            row[99] = (float) ((4 - beatInMeasure) * 96);
            row[100] = (float) (beatInMeasure / 4 * 100);
            row[101] = (float) ((4 - beatInMeasure) / 4 * 100);
            row[102] = p.noteIndex;
            row[103] = Math.max(0, phones.get(n - 1).noteIndex - p.noteIndex);
            row[104] = (float) (p.startBeat * spb * 100);
            row[105] = 0;
            row[106] = (float) (p.startBeat * 96);
            row[107] = 0;
            row[108] = n <= 1 ? 0 : (float) (100.0 * i / (n - 1));
            row[109] = n <= 1 ? 0 : (float) (100.0 * (n - 1 - i) / (n - 1));
            row[110] = (float) ((i + 1 < n ? phones.get(i + 1).midi
                : p.midi) - p.midi);               // e57
            row[111] = (float) (p.midi - (i > 0 ? phones.get(i - 1).midi
                : p.midi));                        // e58
        }
        return out;
    }

    /**
     * MinMaxスケーリング＋クリップ。pitch次元（80,81,82）は
     * lf0のmin/maxで直接 0..1 に正規化する（in_lf0_idx=81 対応）。
     */
    static float[][] scaleFeatures(float[][] raw, float[] min, float[] scale,
                                   double lf0Min, double lf0Max) {
        int n = raw.length, dim = raw[0].length;
        float[][] out = new float[n][dim];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < dim; j++) {
                double v;
                if (j >= 80 && j <= 82) {
                    v = (raw[i][j] - lf0Min) / Math.max(1e-6, lf0Max - lf0Min);
                } else if (min != null && scale != null
                        && j < min.length && j < scale.length) {
                    v = (raw[i][j] - min[j]) * scale[j];
                } else {
                    v = raw[i][j];
                }
                out[i][j] = (float) Math.max(0, Math.min(1, v));
            }
        }
        return out;
    }

    // ================= 合成 =================
    /**
     * プロジェクトをSimpleEnunu音源で合成する。
     * @return 44100Hzモノラル波形
     */
    public static double[] synthesize(Voicebank vb, Sdp.ProjectData proj,
                                      LineUnu.Progress progress)
            throws IOException {
        if (vb == null || !vb.ready())
            throw new IOException("LineUnU(SimpleEnunu): acousticモデルが"
                + "読み込まれていません");
        String ay = vb.acousticYaml;
        int inDim = yamlInt(ay, "in_dim", 116);
        int phStart = 3, phEnd = 50;
        double inLf0Min = yamlDouble(ay, "in_lf0_min", 4.989291667938232);
        double inLf0Max = yamlDouble(ay, "in_lf0_max", 6.895446300506592);
        double outLf0Mean = yamlDouble(ay, "out_lf0_mean", 5.902666063336356);
        double outLf0Scale = yamlDouble(ay, "out_lf0_scale", 0.2881153540998682);
        int inLf0Idx = yamlInt(ay, "in_lf0_idx", 81);

        if (progress != null) progress.onProgress(0.05, "phones");
        List<SPhone> phones = toPhones(vb, proj.notes, proj.bpm);
        float[][] raw = phoneFeatures(phones, proj.bpm);
        int n = phones.size();

        // ---- duration ----
        if (progress != null) progress.onProgress(0.15, "duration");
        double[] durFrames = new double[n];
        double spb = 60.0 / Math.max(1, proj.bpm);
        for (int i = 0; i < n; i++) {
            SPhone p = phones.get(i);
            double sec = p.rest ? p.noteBeats * spb
                : p.noteBeats * spb / Math.max(1, p.phonesInNote);
            durFrames[i] = Math.max(1, sec * 1000 / vb.framePeriodMs);
        }
        if (vb.duration != null) {
            float[][] feat = scaleFeatures(raw, vb.inDurationMin,
                vb.inDurationScale, inLf0Min, inLf0Max);
            float[][] pred = variancePredictor(feat, vb.duration,
                modelPrefix(vb.duration, "conv.0.0.weight"), 5, 5, 1, 4);
            for (int i = 0; i < n; i++) {
                double v = pred[i][0];
                if (vb.outDurationMean != null && vb.outDurationScale != null)
                    v = v * vb.outDurationScale[0] + vb.outDurationMean[0];
                // duration出力はフレーム数（5ms単位）の想定。
                // 譜面長から極端に外れた予測は特徴量近似の誤差として捨てる
                if (v > durFrames[i] * 0.25 && v < durFrames[i] * 4)
                    durFrames[i] = Math.max(1, v);
            }
        }
        // ノート長に合わせて音素長をスケール（譜面のタイミングを守る）
        // silはそのまま、ノート内音素は合計がノート長になるよう調整
        {
            int i = 0;
            while (i < n) {
                int j = i;
                while (j < n && phones.get(j).noteIndex == phones.get(i).noteIndex
                        && phones.get(j).startBeat == phones.get(i).startBeat)
                    j++;
                double sum = 0;
                for (int k = i; k < j; k++) sum += durFrames[k];
                double target = phones.get(i).noteBeats * spb * 1000
                    / vb.framePeriodMs;
                if (sum > 0 && target > 0 && !phones.get(i).ph.equals("sil")) {
                    // 譜面のタイミングを守るため合計をノート長に一致させる
                    double ratio = target / sum;
                    for (int k = i; k < j; k++)
                        durFrames[k] = Math.max(1, durFrames[k] * ratio);
                }
                i = j;
            }
        }

        // ---- timelag（任意・軽く反映） ----
        if (progress != null) progress.onProgress(0.25, "timelag");
        double[] lagFrames = new double[n];
        if (vb.timelag != null) {
            try {
                float[][] feat = scaleFeatures(raw, vb.inTimelagMin,
                    vb.inTimelagScale, inLf0Min, inLf0Max);
                float[][] pred = variancePredictor(feat, vb.timelag,
                    modelPrefix(vb.timelag, "conv.0.0.weight"), 3, 3, 1, 4);
                for (int i = 0; i < n; i++) {
                    double v = pred[i][0];
                    if (vb.outTimelagMean != null
                            && vb.outTimelagScale != null)
                        v = v * vb.outTimelagScale[0] + vb.outTimelagMean[0];
                    lagFrames[i] = Math.max(-20, Math.min(20, v));
                }
            } catch (IOException ex) {
                vb.warnings.add("timelag推論失敗のため無視: " + ex.getMessage());
            }
        }

        // ---- フレーム展開 ----
        int totalFrames = 0;
        int[] phoneStart = new int[n];
        for (int i = 0; i < n; i++) {
            phoneStart[i] = totalFrames;
            totalFrames += Math.max(1, (int) Math.round(durFrames[i]));
        }
        if (totalFrames > 200_000)
            throw new IOException("LineUnU(SimpleEnunu): 曲が長すぎます");
        float[][] acousticRaw = new float[totalFrames][inDim];
        int[] frameMidi = new int[totalFrames];
        String[] framePh = new String[totalFrames];
        for (int i = 0; i < n; i++) {
            int start = phoneStart[i];
            int len = Math.max(1, (int) Math.round(durFrames[i]));
            for (int f = 0; f < len && start + f < totalFrames; f++) {
                float[] row = acousticRaw[start + f];
                System.arraycopy(raw[i], 0, row, 0,
                    Math.min(112, inDim));
                // subphone coarse_coding（4次元・近似）: 音素内位置
                if (inDim >= 116) {
                    double pos = len <= 1 ? 0.5 : (double) f / (len - 1);
                    row[112] = (float) pos;
                    row[113] = (float) (pos - 0.5);
                    row[114] = (float) Math.min(1, f / 4.0);
                    row[115] = (float) Math.min(1, (len - 1 - f) / 4.0);
                }
                frameMidi[start + f] = phones.get(i).midi;
                framePh[start + f] = phones.get(i).ph;
            }
        }
        float[][] x = scaleFeatures(acousticRaw, vb.inAcousticMin,
            vb.inAcousticScale, inLf0Min, inLf0Max);
        // subphone次元はスケーラ範囲外の近似値のため0..1に収める（済）

        Map<String, Tensor> w = vb.acoustic;
        String base = modelPrefix(w, "lf0_model.ff.0.weight");
        if (opt(w, join(base, "lf0_model.ff.0.weight")) == null)
            throw new IOException("SimpleEnunu: lf0_modelが見つかりません"
                + "（未対応アーキテクチャ）");

        // ---- lf0 ----
        if (progress != null) progress.onProgress(0.35, "lf0");
        float[][] lf0 = lf0Model(x, w, join(base, "lf0_model"), inDim,
            phStart, phEnd, 2, 1, 4, inLf0Idx,
            inLf0Min, inLf0Max, outLf0Mean, outLf0Scale);

        // ---- mgc / bap (diffusion) ----
        if (progress != null) progress.onProgress(0.45, "mgc");
        float[][] mgcIn = concat(x, lf0);
        float[][] mgcCond = ffConvLstm(mgcIn, w,
            join(base, "mgc_model.encoder"), inDim + 1, phStart, phEnd, 2);
        float[][] mgc = diffusion(mgcCond, w, join(base, "mgc_model"),
            60, vb.diffusionSteps, 1.0, 12345);
        if (progress != null) progress.onProgress(0.7, "bap");
        float[][] bapCond = ffConvLstm(mgcIn, w,
            join(base, "bap_model.encoder"), inDim + 1, phStart, phEnd, 2);
        float[][] bap = diffusion(bapCond, w, join(base, "bap_model"),
            5, vb.diffusionSteps, 10.0, 54321);

        // ---- vuv ----
        if (progress != null) progress.onProgress(0.85, "vuv");
        float[][] vuvIn = concat3(x, mgc, lf0);
        float[][] vuv = ffConvLstm(vuvIn, w, join(base, "vuv_model"),
            inDim + 60 + 1, phStart, phEnd, 2);

        // ---- 逆正規化して vocode ----
        if (progress != null) progress.onProgress(0.92, "vocode");
        int frames = totalFrames;
        float[][] acoustic = new float[frames][67];
        for (int f = 0; f < frames; f++) {
            for (int d = 0; d < 60; d++) acoustic[f][d] = mgc[f][d];
            acoustic[f][60] = lf0[f][0];
            acoustic[f][61] = (float) sigmoid(vuv[f][0]);
            for (int d = 0; d < 5; d++) acoustic[f][62 + d] = bap[f][d];
            if (vb.outAcousticMean != null && vb.outAcousticScale != null) {
                for (int d = 0; d < 67
                        && d < vb.outAcousticMean.length; d++) {
                    if (d == 61) continue; // vuvはsigmoid済み
                    acoustic[f][d] = acoustic[f][d]
                        * vb.outAcousticScale[d] + vb.outAcousticMean[d];
                }
            }
        }
        LineUnu.Engine dummy = new LineUnu.Engine();
        dummy.mgcDim = 60;
        dummy.bapDim = 5;
        double[] wave = LineUnu.vocode(dummy, acoustic, frameMidi, framePh);
        if (progress != null) progress.onProgress(1.0, "done");
        return wave;
    }
}
