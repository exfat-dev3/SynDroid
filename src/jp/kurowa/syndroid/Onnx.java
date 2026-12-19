package jp.kurowa.syndroid;

import java.io.*;
import java.nio.*;
import java.util.*;

/**
 * 純Java ONNX推論エンジン（LineUnU用）。
 * protobufワイヤ形式を自前でパースし、主要オペレータを実行する。
 * 対応: Constant/Identity/MatMul/Gemm/Add/Sub/Mul/Div/Pow/Sqrt/Exp/Log/
 * Relu/Tanh/Sigmoid/LeakyRelu/Elu/Clip/Softmax/Transpose/Reshape/Concat/
 * Slice/Gather/Unsqueeze/Squeeze/Expand/Tile/Cast/Conv(1D・2D)/
 * GRU/LSTM/RNN（順/逆/双方向）/Resize（nearest・linear）/LayerNormalization/ReduceMean/Mean/
 * BatchNormalization（推論）/Pad（constant）/Neg/Abs/Floor/Ceil/
 * MaxPool/AveragePool（1D・2D）/Split/Where/Equal/Less/Greater。
 * 未対応オペレータ・構成は UnsupportedOpException で知らせる（落とさない）。
 * Android依存なし（デスクトップテスト対象）。Java 8互換。
 */
public class Onnx {
    public static class UnsupportedOpException extends IOException {
        public UnsupportedOpException(String msg) { super(msg); }
    }

    /** テンソル: floatデータ主体。形状/添字用にlongデータも保持できる */
    public static class Tensor {
        public int[] shape;
        public float[] data;
        public long[] ldata; // int64/int32テンソルの場合
        public Tensor(int[] shape) {
            this.shape = shape;
            this.data = new float[size(shape)];
        }
        public Tensor(int[] shape, float[] data) {
            this.shape = shape; this.data = data;
        }
        public static int size(int[] shape) {
            long n = 1;
            for (int d : shape) n *= Math.max(0, d);
            if (n > 200_000_000L) throw new IllegalArgumentException("tensor too large");
            return (int) n;
        }
        public int rank() { return shape.length; }
        public Tensor copy() {
            Tensor t = new Tensor(shape.clone(), data.clone());
            if (ldata != null) t.ldata = ldata.clone();
            return t;
        }
        public String shapeStr() {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < shape.length; i++) {
                if (i > 0) sb.append(",");
                sb.append(shape[i]);
            }
            return sb.append("]").toString();
        }
    }

    static class Node {
        String op = "", name = "";
        final List<String> inputs = new ArrayList<String>();
        final List<String> outputs = new ArrayList<String>();
        final Map<String, Object> attrs = new HashMap<String, Object>();
    }

    public static class Model {
        final List<Node> nodes = new ArrayList<Node>();
        final Map<String, Tensor> initializers = new HashMap<String, Tensor>();
        public final List<String> inputNames = new ArrayList<String>();
        public final List<String> outputNames = new ArrayList<String>();
        public final Map<String, int[]> inputShapes = new HashMap<String, int[]>();
        public final Map<String, int[]> outputShapes = new HashMap<String, int[]>();
        public String producer = "";

        /** 使われているオペレータ一覧（対応可否の事前確認用） */
        public Set<String> ops() {
            Set<String> s = new TreeSet<String>();
            for (Node n : nodes) s.add(n.op);
            return s;
        }
        /** 未対応オペレータ一覧（空なら実行可能見込み） */
        public List<String> unsupportedOps() {
            List<String> out = new ArrayList<String>();
            for (String op : ops()) if (!SUPPORTED.contains(op)) out.add(op);
            return out;
        }
        /** 入力名→テンソルで推論し、出力名→テンソルを返す */
        public Map<String, Tensor> run(Map<String, Tensor> inputs) throws IOException {
            Map<String, Tensor> env = new HashMap<String, Tensor>(initializers);
            env.putAll(inputs);
            for (Node n : nodes) exec(n, env);
            Map<String, Tensor> out = new LinkedHashMap<String, Tensor>();
            for (String name : outputNames) {
                Tensor t = env.get(name);
                if (t != null) out.put(name, t);
            }
            if (out.isEmpty() && !nodes.isEmpty()) {
                for (String name : nodes.get(nodes.size() - 1).outputs) {
                    Tensor t = env.get(name);
                    if (t != null) out.put(name, t);
                }
            }
            return out;
        }
        /** 単一入力・単一出力の簡易実行 */
        public Tensor run1(Tensor in) throws IOException {
            Map<String, Tensor> m = new HashMap<String, Tensor>();
            String name = inputNames.isEmpty() ? "input" : inputNames.get(0);
            m.put(name, in);
            Map<String, Tensor> out = run(m);
            if (out.isEmpty()) throw new IOException("ONNX: 出力が得られませんでした");
            return out.values().iterator().next();
        }
    }

    static final Set<String> SUPPORTED = new HashSet<String>(Arrays.asList(
        "Constant","Identity","MatMul","Gemm","Add","Sub","Mul","Div","Pow",
        "Sqrt","Exp","Log","Neg","Abs","Floor","Ceil","Relu","Tanh","Sigmoid",
        "LeakyRelu","Elu","Clip","Softmax","Transpose","Reshape","Concat",
        "Slice","Gather","Unsqueeze","Squeeze","Expand","Tile","Cast","Conv",
        "GRU","LSTM","RNN","LayerNormalization","ReduceMean","Mean",
        "BatchNormalization","Pad","MaxPool","AveragePool","Split","Where",
        "Equal","Less","Greater","Flatten","Dropout","Resize"));

    // ---------------- protobuf ワイヤパーサ ----------------
    static class Reader {
        final byte[] b; int pos; final int end;
        Reader(byte[] b, int off, int len) { this.b = b; pos = off; end = off + len; }
        boolean has() { return pos < end; }
        long varint() throws IOException {
            long v = 0; int shift = 0;
            while (true) {
                if (pos >= end) throw new IOException("ONNX: protobufが途中で終わっています");
                int c = b[pos++] & 0xFF;
                v |= (long)(c & 0x7F) << shift;
                if ((c & 0x80) == 0) break;
                shift += 7;
                if (shift > 63) throw new IOException("ONNX: varintが壊れています");
            }
            return v;
        }
        int tag() throws IOException { return (int) varint(); }
        byte[] bytes() throws IOException {
            int len = (int) varint();
            if (len < 0 || pos + len > end)
                throw new IOException("ONNX: フィールド長が壊れています");
            byte[] out = Arrays.copyOfRange(b, pos, pos + len);
            pos += len;
            return out;
        }
        String string() throws IOException {
            return new String(bytes(), "UTF-8");
        }
        float f32() throws IOException {
            if (pos + 4 > end) throw new IOException("ONNX: floatが途中で終わっています");
            float v = ByteBuffer.wrap(b, pos, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
            pos += 4; return v;
        }
        double f64() throws IOException {
            if (pos + 8 > end) throw new IOException("ONNX: doubleが途中で終わっています");
            double v = ByteBuffer.wrap(b, pos, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble();
            pos += 8; return v;
        }
        void skip(int wire) throws IOException {
            switch (wire) {
                case 0: varint(); break;
                case 1: pos += 8; break;
                case 2: { int len = (int) varint(); pos += len; break; }
                case 5: pos += 4; break;
                default: throw new IOException("ONNX: 未対応のwire type " + wire);
            }
            if (pos > end) throw new IOException("ONNX: フィールドがはみ出しています");
        }
    }

    public static Model parse(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0)
            throw new IOException("ONNXモデルが空です");
        Model m = new Model();
        Reader r = new Reader(bytes, 0, bytes.length);
        boolean gotGraph = false;
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (field == 7 && wire == 2) { // graph
                byte[] g = r.bytes();
                parseGraph(m, g);
                gotGraph = true;
            } else if (field == 2 && wire == 2) {
                m.producer = r.string();
            } else r.skip(wire);
        }
        if (!gotGraph) throw new IOException("ONNX: graphが見つかりません（モデルファイルではない可能性）");
        return m;
    }

    static void parseGraph(Model m, byte[] g) throws IOException {
        Reader r = new Reader(g, 0, g.length);
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (wire != 2) { r.skip(wire); continue; }
            byte[] sub = r.bytes();
            switch (field) {
                case 1: m.nodes.add(parseNode(sub)); break;          // node
                case 5: {                                             // initializer
                    Object[] t = parseTensor(sub);
                    if (t[0] != null && !((String) t[0]).isEmpty())
                        m.initializers.put((String) t[0], (Tensor) t[1]);
                    break;
                }
                case 11: parseValueInfo(sub, m.inputNames, m.inputShapes); break;
                case 12: parseValueInfo(sub, m.outputNames, m.outputShapes); break;
                default: break;
            }
        }
        // initializerは入力一覧から除く（実入力だけ残す）
        m.inputNames.removeAll(m.initializers.keySet());
    }

    static void parseValueInfo(byte[] b, List<String> names,
            Map<String, int[]> shapes) throws IOException {
        Reader r = new Reader(b, 0, b.length);
        String name = ""; int[] shape = null;
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (field == 1 && wire == 2) name = r.string();
            else if (field == 2 && wire == 2) shape = parseTypeShape(r.bytes());
            else r.skip(wire);
        }
        if (!name.isEmpty()) {
            names.add(name);
            if (shape != null) shapes.put(name, shape);
        }
    }
    static int[] parseTypeShape(byte[] b) throws IOException {
        Reader r = new Reader(b, 0, b.length);
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (field == 1 && wire == 2) { // tensor_type
                Reader tr = new Reader(r.bytes(), 0, 0);
                byte[] tb = null;
                // 上のReaderは長さ0なので作り直す
                // （bytes()で消費済みのため、ここでは再取得できない→下で処理）
                return parseTensorType(b);
            } else r.skip(wire);
        }
        return null;
    }
    static int[] parseTensorType(byte[] typeBytes) throws IOException {
        Reader r = new Reader(typeBytes, 0, typeBytes.length);
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (field == 1 && wire == 2) {
                byte[] tt = r.bytes();
                Reader tr = new Reader(tt, 0, tt.length);
                while (tr.has()) {
                    int t2 = tr.tag(); int f2 = t2 >>> 3; int w2 = t2 & 7;
                    if (f2 == 2 && w2 == 2) { // shape
                        byte[] sb = tr.bytes();
                        Reader sr = new Reader(sb, 0, sb.length);
                        List<Integer> dims = new ArrayList<Integer>();
                        while (sr.has()) {
                            int t3 = sr.tag(); int f3 = t3 >>> 3; int w3 = t3 & 7;
                            if (f3 == 1 && w3 == 2) {
                                byte[] db = sr.bytes();
                                Reader dr = new Reader(db, 0, db.length);
                                int dim = -1;
                                while (dr.has()) {
                                    int t4 = dr.tag(); int f4 = t4 >>> 3; int w4 = t4 & 7;
                                    if (f4 == 1 && w4 == 0) dim = (int) dr.varint();
                                    else dr.skip(w4);
                                }
                                dims.add(dim);
                            } else sr.skip(w3);
                        }
                        int[] out = new int[dims.size()];
                        for (int i = 0; i < out.length; i++) out[i] = dims.get(i);
                        return out;
                    } else tr.skip(w2);
                }
            } else r.skip(wire);
        }
        return null;
    }

    static Node parseNode(byte[] b) throws IOException {
        Node n = new Node();
        Reader r = new Reader(b, 0, b.length);
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            if (wire != 2) { r.skip(wire); continue; }
            switch (field) {
                case 1: n.inputs.add(r.string()); break;
                case 2: n.outputs.add(r.string()); break;
                case 3: n.name = r.string(); break;
                case 4: n.op = r.string(); break;
                case 5: parseAttribute(r.bytes(), n.attrs); break;
                default: r.skip(wire); break;
            }
        }
        return n;
    }

    static void parseAttribute(byte[] b, Map<String, Object> attrs) throws IOException {
        Reader r = new Reader(b, 0, b.length);
        String name = ""; Object value = null;
        List<Float> floats = new ArrayList<Float>();
        List<Long> ints = new ArrayList<Long>();
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            switch (field) {
                case 1: name = r.string(); break;                 // name
                case 2: value = r.f32(); break;                   // f
                case 3: value = r.varint(); break;                // i
                case 4: value = r.string(); break;                // s
                case 5: value = parseTensor(r.bytes())[1]; break; // t
                case 7:                                           // floats
                    if (wire == 2) {
                        byte[] fb = r.bytes();
                        Reader fr = new Reader(fb, 0, fb.length);
                        while (fr.has()) floats.add(fr.f32());
                    } else floats.add(r.f32());
                    break;
                case 8:                                           // ints
                    if (wire == 2) {
                        byte[] ib = r.bytes();
                        Reader ir = new Reader(ib, 0, ib.length);
                        while (ir.has()) ints.add(ir.varint());
                    } else ints.add(r.varint());
                    break;
                default: r.skip(wire); break;
            }
        }
        if (!floats.isEmpty()) {
            float[] a = new float[floats.size()];
            for (int i = 0; i < a.length; i++) a[i] = floats.get(i);
            value = a;
        } else if (!ints.isEmpty()) {
            long[] a = new long[ints.size()];
            for (int i = 0; i < a.length; i++) a[i] = ints.get(i);
            value = a;
        }
        if (!name.isEmpty() && value != null) attrs.put(name, value);
    }

    /** TensorProto → {name, Tensor} */
    static Object[] parseTensor(byte[] b) throws IOException {
        Reader r = new Reader(b, 0, b.length);
        List<Integer> dims = new ArrayList<Integer>();
        int dataType = 1; String name = "";
        List<Float> floatData = new ArrayList<Float>();
        List<Long> intData = new ArrayList<Long>();
        List<Double> doubleData = new ArrayList<Double>();
        byte[] raw = null;
        while (r.has()) {
            int tag = r.tag(); int field = tag >>> 3; int wire = tag & 7;
            switch (field) {
                case 1: // dims (packed or repeated)
                    if (wire == 2) {
                        byte[] db = r.bytes();
                        Reader dr = new Reader(db, 0, db.length);
                        while (dr.has()) dims.add((int) dr.varint());
                    } else dims.add((int) r.varint());
                    break;
                case 2: dataType = (int) r.varint(); break;
                case 4: // float_data
                    if (wire == 2) {
                        byte[] fb = r.bytes();
                        Reader fr = new Reader(fb, 0, fb.length);
                        while (fr.has()) floatData.add(fr.f32());
                    } else floatData.add(r.f32());
                    break;
                case 5: case 7: case 11: // int32/int64/uint64
                    if (wire == 2) {
                        byte[] ib = r.bytes();
                        Reader ir = new Reader(ib, 0, ib.length);
                        while (ir.has()) intData.add(ir.varint());
                    } else intData.add(r.varint());
                    break;
                case 8: name = r.string(); break;
                case 9: raw = r.bytes(); break;
                case 10: // double_data
                    if (wire == 2) {
                        byte[] db = r.bytes();
                        Reader dr = new Reader(db, 0, db.length);
                        while (dr.has()) doubleData.add(dr.f64());
                    } else doubleData.add(r.f64());
                    break;
                default: r.skip(wire); break;
            }
        }
        int[] shape = new int[dims.size()];
        for (int i = 0; i < shape.length; i++) shape[i] = dims.get(i);
        Tensor t = new Tensor(shape);
        int n = t.data.length;
        if (raw != null) {
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            switch (dataType) {
                case 1: // float32
                    for (int i = 0; i < n && bb.remaining() >= 4; i++) t.data[i] = bb.getFloat();
                    break;
                case 10: // float16
                    for (int i = 0; i < n && bb.remaining() >= 2; i++)
                        t.data[i] = halfToFloat(bb.getShort() & 0xFFFF);
                    break;
                case 11: // double
                    for (int i = 0; i < n && bb.remaining() >= 8; i++) t.data[i] = (float) bb.getDouble();
                    break;
                case 6: case 7: // int32/int64
                    t.ldata = new long[n];
                    if (dataType == 6) {
                        for (int i = 0; i < n && bb.remaining() >= 4; i++) {
                            t.ldata[i] = bb.getInt(); t.data[i] = t.ldata[i];
                        }
                    } else {
                        for (int i = 0; i < n && bb.remaining() >= 8; i++) {
                            t.ldata[i] = bb.getLong(); t.data[i] = t.ldata[i];
                        }
                    }
                    break;
                case 3: case 2: case 4: case 5: // int8/uint8/uint16/int16
                    t.ldata = new long[n];
                    for (int i = 0; i < n && bb.hasRemaining(); i++) {
                        long v;
                        if (dataType == 3) v = bb.get();
                        else if (dataType == 2) v = bb.get() & 0xFF;
                        else if (dataType == 4) v = bb.getShort() & 0xFFFF;
                        else v = bb.getShort();
                        t.ldata[i] = v; t.data[i] = v;
                    }
                    break;
                case 9: // bool
                    t.ldata = new long[n];
                    for (int i = 0; i < n && bb.hasRemaining(); i++) {
                        t.ldata[i] = bb.get() != 0 ? 1 : 0; t.data[i] = t.ldata[i];
                    }
                    break;
                default:
                    throw new UnsupportedOpException(
                        "ONNX: 未対応のテンソル型 data_type=" + dataType);
            }
        } else if (!floatData.isEmpty()) {
            for (int i = 0; i < Math.min(n, floatData.size()); i++)
                t.data[i] = floatData.get(i);
        } else if (!doubleData.isEmpty()) {
            for (int i = 0; i < Math.min(n, doubleData.size()); i++)
                t.data[i] = (float) (double) doubleData.get(i);
        } else if (!intData.isEmpty()) {
            t.ldata = new long[n];
            for (int i = 0; i < Math.min(n, intData.size()); i++) {
                t.ldata[i] = intData.get(i); t.data[i] = t.ldata[i];
            }
        }
        return new Object[]{name, t};
    }

    static float halfToFloat(int h) {
        int sign = (h >> 15) & 1, exp = (h >> 10) & 0x1F, frac = h & 0x3FF;
        float v;
        if (exp == 0) v = (float) (frac / 1024.0 * Math.pow(2, -14));
        else if (exp == 31) v = frac == 0 ? Float.POSITIVE_INFINITY : Float.NaN;
        else v = (float) ((1 + frac / 1024.0) * Math.pow(2, exp - 15));
        return sign == 1 ? -v : v;
    }

    // ---------------- 実行 ----------------
    static Tensor get(Map<String, Tensor> env, Node n, int i) throws IOException {
        if (i >= n.inputs.size() || n.inputs.get(i).isEmpty()) return null;
        Tensor t = env.get(n.inputs.get(i));
        if (t == null) throw new IOException("ONNX: 入力 " + n.inputs.get(i)
            + " が見つかりません（" + n.op + "）");
        return t;
    }
    static void put(Map<String, Tensor> env, Node n, int i, Tensor t) {
        if (i < n.outputs.size() && !n.outputs.get(i).isEmpty())
            env.put(n.outputs.get(i), t);
    }
    static long attrI(Node n, String k, long def) {
        Object v = n.attrs.get(k);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }
    static double attrF(Node n, String k, double def) {
        Object v = n.attrs.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }
    static long[] attrInts(Node n, String k) {
        Object v = n.attrs.get(k);
        return v instanceof long[] ? (long[]) v : null;
    }
    static float[] attrFloats(Node n, String k) {
        Object v = n.attrs.get(k);
        return v instanceof float[] ? (float[]) v : null;
    }

    static void exec(Node n, Map<String, Tensor> env) throws IOException {
        String op = n.op;
        if ("Constant".equals(op)) {
            Object v = n.attrs.get("value");
            if (v instanceof Tensor) { put(env, n, 0, (Tensor) v); return; }
            throw new UnsupportedOpException("ONNX: Constantにvalueがありません");
        }
        if ("Identity".equals(op) || "Dropout".equals(op)) {
            put(env, n, 0, get(env, n, 0)); return;
        }
        if ("MatMul".equals(op)) { put(env, n, 0, matmul(get(env,n,0), get(env,n,1))); return; }
        if ("Gemm".equals(op)) { put(env, n, 0, gemm(n, env)); return; }
        if (isBinary(op)) { put(env, n, 0, binary(op, get(env,n,0), get(env,n,1))); return; }
        if (isUnary(op)) { put(env, n, 0, unary(op, n, get(env,n,0))); return; }
        if ("Transpose".equals(op)) { put(env, n, 0, transpose(n, get(env,n,0))); return; }
        if ("Reshape".equals(op)) { put(env, n, 0, reshape(n, env)); return; }
        if ("Flatten".equals(op)) {
            Tensor a = get(env, n, 0);
            int axis = (int) attrI(n, "axis", 1);
            if (axis < 0) axis += a.rank();
            int d0 = 1, d1 = 1;
            for (int i = 0; i < axis; i++) d0 *= a.shape[i];
            for (int i = axis; i < a.rank(); i++) d1 *= a.shape[i];
            Tensor t = new Tensor(new int[]{d0, d1}, a.data.clone());
            put(env, n, 0, t); return;
        }
        if ("Concat".equals(op)) { put(env, n, 0, concat(n, env)); return; }
        if ("Slice".equals(op)) { put(env, n, 0, slice(n, env)); return; }
        if ("Gather".equals(op)) { put(env, n, 0, gather(n, env)); return; }
        if ("Unsqueeze".equals(op)) { put(env, n, 0, unsqueeze(n, env)); return; }
        if ("Squeeze".equals(op)) { put(env, n, 0, squeeze(n, env)); return; }
        if ("Expand".equals(op)) { put(env, n, 0, expand(n, env)); return; }
        if ("Tile".equals(op)) { put(env, n, 0, tile(n, env)); return; }
        if ("Cast".equals(op)) { put(env, n, 0, get(env,n,0).copy()); return; }
        if ("Conv".equals(op)) { put(env, n, 0, conv(n, env)); return; }
        if ("GRU".equals(op) || "LSTM".equals(op) || "RNN".equals(op)) {
            rnn(op, n, env); return;
        }
        if ("LayerNormalization".equals(op)) { put(env, n, 0, layerNorm(n, env)); return; }
        if ("BatchNormalization".equals(op)) { put(env, n, 0, batchNorm(n, env)); return; }
        if ("ReduceMean".equals(op) || "Mean".equals(op)) {
            put(env, n, 0, reduceMean(n, env)); return;
        }
        if ("Pad".equals(op)) { put(env, n, 0, pad(n, env)); return; }
        if ("MaxPool".equals(op) || "AveragePool".equals(op)) {
            put(env, n, 0, pool(op, n, env)); return;
        }
        if ("Split".equals(op)) { split(n, env); return; }
        if ("Where".equals(op)) { put(env, n, 0, where(n, env)); return; }
        if ("Resize".equals(op)) { put(env, n, 0, resize(n, env)); return; }
        throw new UnsupportedOpException("ONNX: 未対応オペレータ " + op
            + "（このモデル構成には対応していません）");
    }

    static boolean isBinary(String op) {
        return Arrays.asList("Add","Sub","Mul","Div","Pow","Equal","Less","Greater")
            .contains(op);
    }
    static boolean isUnary(String op) {
        return Arrays.asList("Sqrt","Exp","Log","Neg","Abs","Floor","Ceil",
            "Relu","Tanh","Sigmoid","LeakyRelu","Elu","Clip","Softmax").contains(op);
    }

    static int[] broadcastShape(int[] a, int[] b) throws IOException {
        int r = Math.max(a.length, b.length);
        int[] out = new int[r];
        for (int i = 0; i < r; i++) {
            int da = i < r - a.length ? 1 : a[i - (r - a.length)];
            int db = i < r - b.length ? 1 : b[i - (r - b.length)];
            if (da != db && da != 1 && db != 1)
                throw new IOException("ONNX: 形状が合いません "
                    + Arrays.toString(a) + " vs " + Arrays.toString(b));
            out[i] = Math.max(da, db);
        }
        return out;
    }
    static int[] strides(int[] shape) {
        int[] s = new int[shape.length];
        int acc = 1;
        for (int i = shape.length - 1; i >= 0; i--) { s[i] = acc; acc *= shape[i]; }
        return s;
    }
    static float broadcastAt(Tensor t, int[] outShape, int[] idx) {
        int off = outShape.length - t.rank();
        int pos = 0; int[] st = strides(t.shape);
        for (int i = 0; i < t.rank(); i++)
            pos += (t.shape[i] == 1 ? 0 : idx[off + i]) * st[i];
        return t.data[pos];
    }
    static Tensor binary(String op, Tensor a, Tensor b) throws IOException {
        int[] shape = broadcastShape(a.shape, b.shape);
        Tensor out = new Tensor(shape);
        int[] idx = new int[shape.length];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = shape.length - 1; d >= 0; d--) {
                idx[d] = shape[d] == 0 ? 0 : rem % shape[d];
                rem /= Math.max(1, shape[d]);
            }
            float x = broadcastAt(a, shape, idx), y = broadcastAt(b, shape, idx);
            float v;
            switch (op) {
                case "Add": v = x + y; break;
                case "Sub": v = x - y; break;
                case "Mul": v = x * y; break;
                case "Div": v = x / y; break;
                case "Pow": v = (float) Math.pow(x, y); break;
                case "Equal": v = x == y ? 1 : 0; break;
                case "Less": v = x < y ? 1 : 0; break;
                case "Greater": v = x > y ? 1 : 0; break;
                default: v = x;
            }
            out.data[i] = v;
        }
        return out;
    }
    static Tensor unary(String op, Node n, Tensor a) {
        Tensor out = new Tensor(a.shape.clone());
        if ("Softmax".equals(op)) {
            int axis = (int) attrI(n, "axis", -1);
            if (axis < 0) axis += a.rank();
            int outer = 1, inner = 1;
            for (int i = 0; i < axis; i++) outer *= a.shape[i];
            for (int i = axis + 1; i < a.rank(); i++) inner *= a.shape[i];
            int dim = a.shape[axis];
            for (int o = 0; o < outer; o++) for (int inn = 0; inn < inner; inn++) {
                float mx = -Float.MAX_VALUE;
                for (int d = 0; d < dim; d++)
                    mx = Math.max(mx, a.data[(o * dim + d) * inner + inn]);
                double sum = 0;
                for (int d = 0; d < dim; d++) {
                    double e = Math.exp(a.data[(o * dim + d) * inner + inn] - mx);
                    out.data[(o * dim + d) * inner + inn] = (float) e;
                    sum += e;
                }
                for (int d = 0; d < dim; d++)
                    out.data[(o * dim + d) * inner + inn] /= sum;
            }
            return out;
        }
        double alpha = attrF(n, "alpha", "LeakyRelu".equals(op) ? 0.01 : 1.0);
        double lo = attrF(n, "min", -Float.MAX_VALUE);
        double hi = attrF(n, "max", Float.MAX_VALUE);
        for (int i = 0; i < a.data.length; i++) {
            float x = a.data[i]; float v;
            switch (op) {
                case "Sqrt": v = (float) Math.sqrt(x); break;
                case "Exp": v = (float) Math.exp(x); break;
                case "Log": v = (float) Math.log(x); break;
                case "Neg": v = -x; break;
                case "Abs": v = Math.abs(x); break;
                case "Floor": v = (float) Math.floor(x); break;
                case "Ceil": v = (float) Math.ceil(x); break;
                case "Relu": v = Math.max(0, x); break;
                case "Tanh": v = (float) Math.tanh(x); break;
                case "Sigmoid": v = (float) (1 / (1 + Math.exp(-x))); break;
                case "LeakyRelu": v = x >= 0 ? x : (float) (alpha * x); break;
                case "Elu": v = x >= 0 ? x : (float) (alpha * (Math.exp(x) - 1)); break;
                case "Clip": v = (float) Math.max(lo, Math.min(hi, x)); break;
                default: v = x;
            }
            out.data[i] = v;
        }
        return out;
    }

    static Tensor matmul(Tensor a, Tensor b) throws IOException {
        // 2D×2D、バッチ付き（先頭次元ブロードキャスト）対応
        if (a.rank() < 2 || b.rank() < 2)
            throw new UnsupportedOpException("ONNX: MatMulの形状 "
                + a.shapeStr() + " x " + b.shapeStr() + " は未対応です");
        int m = a.shape[a.rank() - 2], k = a.shape[a.rank() - 1];
        int k2 = b.shape[b.rank() - 2], nn = b.shape[b.rank() - 1];
        if (k != k2) throw new IOException("ONNX: MatMulの内側次元が合いません");
        int[] batchA = Arrays.copyOf(a.shape, a.rank() - 2);
        int[] batchB = Arrays.copyOf(b.shape, b.rank() - 2);
        int[] batch = broadcastShape(batchA, batchB);
        int[] outShape = Arrays.copyOf(batch, batch.length + 2);
        outShape[batch.length] = m; outShape[batch.length + 1] = nn;
        Tensor out = new Tensor(outShape);
        int batches = 1; for (int d : batch) batches *= d;
        int[] idx = new int[batch.length];
        for (int bi = 0; bi < batches; bi++) {
            int rem = bi;
            for (int d = batch.length - 1; d >= 0; d--) {
                idx[d] = rem % batch[d]; rem /= batch[d];
            }
            int aOff = batchOffset(batchA, batch, idx) * m * k;
            int bOff = batchOffset(batchB, batch, idx) * k * nn;
            int oOff = bi * m * nn;
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < nn; j++) {
                    double sum = 0;
                    for (int t = 0; t < k; t++)
                        sum += (double) a.data[aOff + i * k + t]
                             * b.data[bOff + t * nn + j];
                    out.data[oOff + i * nn + j] = (float) sum;
                }
            }
        }
        return out;
    }
    static int batchOffset(int[] shape, int[] batch, int[] idx) {
        int off = batch.length - shape.length;
        int pos = 0; int[] st = strides(shape);
        for (int i = 0; i < shape.length; i++)
            pos += (shape[i] == 1 ? 0 : idx[off + i]) * st[i];
        return pos;
    }
    static Tensor gemm(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0), b = get(env, n, 1), c = get(env, n, 2);
        if (attrI(n, "transA", 0) != 0) a = transposeRaw(a, new int[]{1, 0});
        if (attrI(n, "transB", 0) != 0) b = transposeRaw(b, new int[]{1, 0});
        Tensor out = matmul(a, b);
        double alpha = attrF(n, "alpha", 1), beta = attrF(n, "beta", 1);
        for (int i = 0; i < out.data.length; i++) out.data[i] *= alpha;
        if (c != null) {
            Tensor scaled = c.copy();
            for (int i = 0; i < scaled.data.length; i++) scaled.data[i] *= beta;
            out = binary("Add", out, scaled);
        }
        return out;
    }
    static Tensor transposeRaw(Tensor a, int[] perm) {
        int[] shape = new int[perm.length];
        for (int i = 0; i < perm.length; i++) shape[i] = a.shape[perm[i]];
        Tensor out = new Tensor(shape);
        int[] st = strides(a.shape);
        int[] idx = new int[perm.length];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = shape.length - 1; d >= 0; d--) {
                idx[d] = rem % shape[d]; rem /= shape[d];
            }
            int pos = 0;
            for (int d = 0; d < perm.length; d++) pos += idx[d] * st[perm[d]];
            out.data[i] = a.data[pos];
            if (a.ldata != null) {
                if (out.ldata == null) out.ldata = new long[out.data.length];
                out.ldata[i] = a.ldata[pos];
            }
        }
        return out;
    }
    static Tensor transpose(Node n, Tensor a) {
        long[] permAttr = attrInts(n, "perm");
        int[] perm = new int[a.rank()];
        if (permAttr == null) {
            for (int i = 0; i < perm.length; i++) perm[i] = perm.length - 1 - i;
        } else {
            for (int i = 0; i < perm.length; i++) perm[i] = (int) permAttr[i];
        }
        return transposeRaw(a, perm);
    }
    static long[] longData(Tensor t) {
        if (t == null) return null;
        if (t.ldata != null) return t.ldata;
        long[] out = new long[t.data.length];
        for (int i = 0; i < out.length; i++) out[i] = (long) t.data[i];
        return out;
    }
    static Tensor reshape(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] shapeAttr = null;
        Tensor shapeT = get(env, n, 1);
        if (shapeT != null) shapeAttr = longData(shapeT);
        else shapeAttr = attrInts(n, "shape");
        if (shapeAttr == null)
            throw new UnsupportedOpException("ONNX: Reshapeに形状がありません");
        int[] shape = new int[shapeAttr.length];
        int neg = -1; long known = 1;
        for (int i = 0; i < shape.length; i++) {
            long v = shapeAttr[i];
            if (v == 0 && i < a.rank()) v = a.shape[i];
            shape[i] = (int) v;
            if (v == -1) neg = i; else known *= Math.max(1, v);
        }
        if (neg >= 0) shape[neg] = (int) (a.data.length / Math.max(1, known));
        Tensor out = new Tensor(shape, a.data.clone());
        if (a.ldata != null) out.ldata = a.ldata.clone();
        return out;
    }
    static Tensor concat(Node n, Map<String, Tensor> env) throws IOException {
        int axis = (int) attrI(n, "axis", 0);
        List<Tensor> ts = new ArrayList<Tensor>();
        for (int i = 0; i < n.inputs.size(); i++) {
            Tensor t = get(env, n, i);
            if (t != null) ts.add(t);
        }
        if (ts.isEmpty()) throw new IOException("ONNX: Concat入力がありません");
        if (axis < 0) axis += ts.get(0).rank();
        int[] shape = ts.get(0).shape.clone();
        int total = 0;
        for (Tensor t : ts) total += t.shape[axis];
        shape[axis] = total;
        Tensor out = new Tensor(shape);
        int outer = 1, inner = 1;
        for (int i = 0; i < axis; i++) outer *= shape[i];
        for (int i = axis + 1; i < shape.length; i++) inner *= shape[i];
        int offset = 0;
        for (Tensor t : ts) {
            int dim = t.shape[axis];
            for (int o = 0; o < outer; o++)
                System.arraycopy(t.data, o * dim * inner,
                    out.data, (o * total + offset) * inner, dim * inner);
            offset += dim;
        }
        return out;
    }
    static Tensor slice(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] starts, ends, axes, steps;
        if (n.inputs.size() >= 3 && get(env, n, 1) != null) {
            starts = longData(get(env, n, 1));
            ends = longData(get(env, n, 2));
            axes = n.inputs.size() > 3 && get(env, n, 3) != null
                ? longData(get(env, n, 3)) : null;
            steps = n.inputs.size() > 4 && get(env, n, 4) != null
                ? longData(get(env, n, 4)) : null;
        } else {
            starts = attrInts(n, "starts"); ends = attrInts(n, "ends");
            axes = attrInts(n, "axes"); steps = null;
        }
        if (starts == null || ends == null)
            throw new UnsupportedOpException("ONNX: Sliceの範囲がありません");
        int rank = a.rank();
        int[] from = new int[rank], to = a.shape.clone(), step = new int[rank];
        Arrays.fill(step, 1);
        for (int i = 0; i < starts.length; i++) {
            int axis = axes != null ? (int) axes[i] : i;
            if (axis < 0) axis += rank;
            int dim = a.shape[axis];
            int s = (int) starts[i], e = (int) ends[i];
            if (s < 0) s += dim;
            if (e < 0) e += dim;
            from[axis] = Math.max(0, Math.min(dim, s));
            to[axis] = Math.max(0, Math.min(dim, e));
            if (steps != null) step[axis] = Math.max(1, (int) steps[i]);
        }
        int[] shape = new int[rank];
        for (int i = 0; i < rank; i++)
            shape[i] = Math.max(0, (to[i] - from[i] + step[i] - 1) / step[i]);
        Tensor out = new Tensor(shape);
        int[] st = strides(a.shape);
        int[] idx = new int[rank];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = rank - 1; d >= 0; d--) {
                idx[d] = shape[d] == 0 ? 0 : rem % shape[d];
                rem /= Math.max(1, shape[d]);
            }
            int pos = 0;
            for (int d = 0; d < rank; d++) pos += (from[d] + idx[d] * step[d]) * st[d];
            out.data[i] = a.data[pos];
        }
        return out;
    }
    static Tensor gather(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0), idxT = get(env, n, 1);
        int axis = (int) attrI(n, "axis", 0);
        if (axis < 0) axis += a.rank();
        long[] indices = longData(idxT);
        int[] shape = new int[a.rank() - 1 + idxT.rank()];
        int p = 0;
        for (int i = 0; i < axis; i++) shape[p++] = a.shape[i];
        for (int d : idxT.shape) shape[p++] = d;
        for (int i = axis + 1; i < a.rank(); i++) shape[p++] = a.shape[i];
        Tensor out = new Tensor(shape);
        int outer = 1, inner = 1;
        for (int i = 0; i < axis; i++) outer *= a.shape[i];
        for (int i = axis + 1; i < a.rank(); i++) inner *= a.shape[i];
        int dim = a.shape[axis];
        for (int o = 0; o < outer; o++)
            for (int ii = 0; ii < indices.length; ii++) {
                int src = (int) indices[ii];
                if (src < 0) src += dim;
                src = Math.max(0, Math.min(dim - 1, src));
                System.arraycopy(a.data, (o * dim + src) * inner,
                    out.data, (o * indices.length + ii) * inner, inner);
            }
        return out;
    }
    static Tensor unsqueeze(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] axes = n.inputs.size() > 1 && get(env, n, 1) != null
            ? longData(get(env, n, 1)) : attrInts(n, "axes");
        if (axes == null) throw new UnsupportedOpException("ONNX: Unsqueeze axesなし");
        int rank = a.rank() + axes.length;
        boolean[] isNew = new boolean[rank];
        for (long ax : axes) {
            int v = (int) ax; if (v < 0) v += rank;
            if (v >= 0 && v < rank) isNew[v] = true;
        }
        int[] shape = new int[rank];
        int p = 0;
        for (int i = 0; i < rank; i++) shape[i] = isNew[i] ? 1 : a.shape[p++];
        Tensor out = new Tensor(shape, a.data.clone());
        if (a.ldata != null) out.ldata = a.ldata.clone();
        return out;
    }
    static Tensor squeeze(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] axes = n.inputs.size() > 1 && get(env, n, 1) != null
            ? longData(get(env, n, 1)) : attrInts(n, "axes");
        List<Integer> shape = new ArrayList<Integer>();
        if (axes == null) {
            for (int d : a.shape) if (d != 1) shape.add(d);
        } else {
            Set<Integer> drop = new HashSet<Integer>();
            for (long ax : axes) {
                int v = (int) ax; if (v < 0) v += a.rank();
                drop.add(v);
            }
            for (int i = 0; i < a.rank(); i++)
                if (!drop.contains(i)) shape.add(a.shape[i]);
        }
        int[] s = new int[shape.size()];
        for (int i = 0; i < s.length; i++) s[i] = shape.get(i);
        Tensor out = new Tensor(s, a.data.clone());
        if (a.ldata != null) out.ldata = a.ldata.clone();
        return out;
    }
    static Tensor expand(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] shapeAttr = longData(get(env, n, 1));
        int[] shape = new int[shapeAttr.length];
        for (int i = 0; i < shape.length; i++) shape[i] = (int) shapeAttr[i];
        Tensor out = new Tensor(shape);
        int[] idx = new int[shape.length];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = shape.length - 1; d >= 0; d--) {
                idx[d] = rem % shape[d]; rem /= shape[d];
            }
            out.data[i] = broadcastAt(a, shape, idx);
        }
        return out;
    }
    static Tensor tile(Node n, Map<String, Tensor> env) throws IOException {
        Tensor a = get(env, n, 0);
        long[] reps = longData(get(env, n, 1));
        int[] shape = new int[a.rank()];
        for (int i = 0; i < shape.length; i++)
            shape[i] = a.shape[i] * (int) reps[i];
        Tensor out = new Tensor(shape);
        int[] st = strides(a.shape);
        int[] idx = new int[shape.length];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = shape.length - 1; d >= 0; d--) {
                idx[d] = rem % shape[d]; rem /= shape[d];
            }
            int pos = 0;
            for (int d = 0; d < shape.length; d++)
                pos += (idx[d] % a.shape[d]) * st[d];
            out.data[i] = a.data[pos];
        }
        return out;
    }
    static Tensor conv(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0), w = get(env, n, 1), bias = get(env, n, 2);
        long[] stridesAttr = attrInts(n, "strides");
        long[] padsAttr = attrInts(n, "pads");
        long[] dilAttr = attrInts(n, "dilations");
        int group = (int) attrI(n, "group", 1);
        if (x.rank() == 3) { // [N,C,L] × [M,C/group,K]
            int batch = x.shape[0], cin = x.shape[1], len = x.shape[2];
            int cout = w.shape[0], k = w.shape[2];
            int stride = stridesAttr != null ? (int) stridesAttr[0] : 1;
            int padL = padsAttr != null ? (int) padsAttr[0] : 0;
            int padR = padsAttr != null && padsAttr.length > 1 ? (int) padsAttr[1] : padL;
            int dil = dilAttr != null ? (int) dilAttr[0] : 1;
            int outLen = (len + padL + padR - dil * (k - 1) - 1) / stride + 1;
            if (outLen <= 0) throw new IOException("ONNX: Conv出力長が不正です");
            Tensor out = new Tensor(new int[]{batch, cout, outLen});
            int cinG = cin / group, coutG = cout / group;
            for (int b = 0; b < batch; b++)
                for (int oc = 0; oc < cout; oc++) {
                    int g = oc / coutG;
                    for (int ol = 0; ol < outLen; ol++) {
                        double sum = bias != null ? bias.data[oc] : 0;
                        for (int ic = 0; ic < cinG; ic++) {
                            int ch = g * cinG + ic;
                            for (int kk = 0; kk < k; kk++) {
                                int il = ol * stride - padL + kk * dil;
                                if (il < 0 || il >= len) continue;
                                sum += (double) x.data[(b * cin + ch) * len + il]
                                    * w.data[(oc * cinG + ic) * k + kk];
                            }
                        }
                        out.data[(b * cout + oc) * outLen + ol] = (float) sum;
                    }
                }
            return out;
        }
        if (x.rank() == 4 && group == 1) { // [N,C,H,W]
            int batch = x.shape[0], cin = x.shape[1], h = x.shape[2], wd = x.shape[3];
            int cout = w.shape[0], kh = w.shape[2], kw = w.shape[3];
            int sh = stridesAttr != null ? (int) stridesAttr[0] : 1;
            int sw = stridesAttr != null && stridesAttr.length > 1 ? (int) stridesAttr[1] : sh;
            int ph = padsAttr != null ? (int) padsAttr[0] : 0;
            int pw = padsAttr != null && padsAttr.length > 1 ? (int) padsAttr[1] : ph;
            int oh = (h + 2 * ph - kh) / sh + 1;
            int ow = (wd + 2 * pw - kw) / sw + 1;
            Tensor out = new Tensor(new int[]{batch, cout, oh, ow});
            for (int b = 0; b < batch; b++)
                for (int oc = 0; oc < cout; oc++)
                    for (int oy = 0; oy < oh; oy++)
                        for (int ox = 0; ox < ow; ox++) {
                            double sum = bias != null ? bias.data[oc] : 0;
                            for (int ic = 0; ic < cin; ic++)
                                for (int ky = 0; ky < kh; ky++) {
                                    int iy = oy * sh - ph + ky;
                                    if (iy < 0 || iy >= h) continue;
                                    for (int kx = 0; kx < kw; kx++) {
                                        int ix = ox * sw - pw + kx;
                                        if (ix < 0 || ix >= wd) continue;
                                        sum += (double) x.data[((b * cin + ic) * h + iy) * wd + ix]
                                            * w.data[((oc * cin + ic) * kh + ky) * kw + kx];
                                    }
                                }
                            out.data[((b * cout + oc) * oh + oy) * ow + ox] = (float) sum;
                        }
            return out;
        }
        throw new UnsupportedOpException("ONNX: Conv形状 " + x.shapeStr()
            + " group=" + group + " は未対応です");
    }
    static Tensor pool(String op, Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0);
        long[] kernel = attrInts(n, "kernel_shape");
        long[] stridesAttr = attrInts(n, "strides");
        long[] padsAttr = attrInts(n, "pads");
        if (kernel == null) throw new UnsupportedOpException("ONNX: Pool kernelなし");
        boolean max = "MaxPool".equals(op);
        if (x.rank() == 3) {
            int batch = x.shape[0], c = x.shape[1], len = x.shape[2];
            int k = (int) kernel[0];
            int stride = stridesAttr != null ? (int) stridesAttr[0] : k;
            int pad = padsAttr != null ? (int) padsAttr[0] : 0;
            int outLen = (len + 2 * pad - k) / stride + 1;
            Tensor out = new Tensor(new int[]{batch, c, outLen});
            for (int b = 0; b < batch; b++) for (int ch = 0; ch < c; ch++)
                for (int ol = 0; ol < outLen; ol++) {
                    double acc = max ? -Double.MAX_VALUE : 0; int cnt = 0;
                    for (int kk = 0; kk < k; kk++) {
                        int il = ol * stride - pad + kk;
                        if (il < 0 || il >= len) continue;
                        float v = x.data[(b * c + ch) * len + il];
                        acc = max ? Math.max(acc, v) : acc + v; cnt++;
                    }
                    out.data[(b * c + ch) * outLen + ol] =
                        (float) (max ? acc : acc / Math.max(1, cnt));
                }
            return out;
        }
        throw new UnsupportedOpException("ONNX: Pool形状 " + x.shapeStr() + " は未対応です");
    }
    static void rnn(String op, Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0), w = get(env, n, 1), r = get(env, n, 2);
        Tensor bias = get(env, n, 3);
        Tensor initH = get(env, n, 5);
        Tensor initC = "LSTM".equals(op) ? get(env, n, 6) : null;
        String dir = n.attrs.get("direction") instanceof String
            ? (String) n.attrs.get("direction") : "forward";
        boolean bidirectional = "bidirectional".equals(dir);
        boolean reverseOnly = "reverse".equals(dir);
        if (!bidirectional && !reverseOnly && !"forward".equals(dir))
            throw new UnsupportedOpException("ONNX: " + op + " direction=" + dir
                + " は未対応です");
        if (x.rank() != 3)
            throw new UnsupportedOpException("ONNX: " + op + " 入力形状 "
                + x.shapeStr() + " は未対応です");
        int seq = x.shape[0], batch = x.shape[1], input = x.shape[2];
        int gates = "LSTM".equals(op) ? 4 : "GRU".equals(op) ? 3 : 1;
        int hidden = (int) attrI(n, "hidden_size", 0);
        if (hidden <= 0) hidden = w.shape[1] / gates;
        int numDir = bidirectional ? 2 : 1;
        Tensor y = new Tensor(new int[]{seq, batch, numDir, hidden});
        float[] finalH = new float[numDir * batch * hidden];
        float[] finalC = new float[numDir * batch * hidden];
        for (int d = 0; d < numDir; d++) {
            boolean reverse = reverseOnly || (bidirectional && d == 1);
            int wOff = d * gates * hidden * input;
            int rOff = d * gates * hidden * hidden;
            int bOff = d * gates * hidden * 2;
            float[] h = new float[batch * hidden];
            float[] c = new float[batch * hidden];
            if (initH != null) {
                int srcOff = d * batch * hidden;
                if (srcOff < initH.data.length)
                    System.arraycopy(initH.data, srcOff, h, 0,
                        Math.min(h.length, initH.data.length - srcOff));
            }
            if (initC != null) {
                int srcOff = d * batch * hidden;
                if (srcOff < initC.data.length)
                    System.arraycopy(initC.data, srcOff, c, 0,
                        Math.min(c.length, initC.data.length - srcOff));
            }
            boolean linearBeforeReset = attrI(n, "linear_before_reset", 0) != 0;
            for (int step = 0; step < seq; step++) {
                int t = reverse ? seq - 1 - step : step;
                for (int b = 0; b < batch; b++) {
                    float[] xg = new float[gates * hidden];
                    float[] hg = new float[gates * hidden];
                    for (int g = 0; g < gates * hidden; g++) {
                        double sx = bias != null && bias.data.length > bOff + g
                            ? bias.data[bOff + g] : 0;
                        for (int i = 0; i < input; i++)
                            sx += (double) x.data[(t * batch + b) * input + i]
                                * w.data[wOff + g * input + i];
                        xg[g] = (float) sx;
                        double sh = bias != null
                            && bias.data.length > bOff + gates * hidden + g
                            ? bias.data[bOff + gates * hidden + g] : 0;
                        for (int i = 0; i < hidden; i++)
                            sh += (double) h[b * hidden + i]
                                * r.data[rOff + g * hidden + i];
                        hg[g] = (float) sh;
                    }
                    float[] newH = new float[hidden];
                    if ("GRU".equals(op)) {
                        for (int i = 0; i < hidden; i++) {
                            double z = sigmoid(xg[i] + hg[i]);
                            double rr = sigmoid(xg[hidden + i] + hg[hidden + i]);
                            double cand;
                            if (linearBeforeReset) {
                                cand = Math.tanh(xg[2 * hidden + i]
                                    + rr * hg[2 * hidden + i]);
                            } else {
                                double rh = 0;
                                for (int j = 0; j < hidden; j++)
                                    rh += rr * h[b * hidden + j]
                                        * r.data[rOff + (2 * hidden + i) * hidden + j];
                                double bh = bias != null && bias.data.length
                                    > bOff + gates * hidden + 2 * hidden + i
                                    ? bias.data[bOff + gates * hidden
                                        + 2 * hidden + i] : 0;
                                cand = Math.tanh(xg[2 * hidden + i] + rh + bh);
                            }
                            newH[i] = (float) ((1 - z) * cand
                                + z * h[b * hidden + i]);
                        }
                    } else if ("LSTM".equals(op)) {
                        for (int i = 0; i < hidden; i++) {
                            double ii = sigmoid(xg[i] + hg[i]);
                            double oo = sigmoid(xg[hidden + i] + hg[hidden + i]);
                            double ff = sigmoid(xg[2 * hidden + i]
                                + hg[2 * hidden + i]);
                            double gg = Math.tanh(xg[3 * hidden + i]
                                + hg[3 * hidden + i]);
                            c[b * hidden + i] = (float) (ff * c[b * hidden + i]
                                + ii * gg);
                            newH[i] = (float) (oo
                                * Math.tanh(c[b * hidden + i]));
                        }
                    } else {
                        boolean relu = n.attrs.get("activation") instanceof String
                            && "Relu".equals(n.attrs.get("activation"));
                        for (int i = 0; i < hidden; i++) {
                            double v = xg[i] + hg[i];
                            newH[i] = (float) (relu ? Math.max(0, v)
                                : Math.tanh(v));
                        }
                    }
                    System.arraycopy(newH, 0, h, b * hidden, hidden);
                    System.arraycopy(newH, 0, y.data,
                        ((t * batch + b) * numDir + d) * hidden, hidden);
                }
            }
            System.arraycopy(h, 0, finalH, d * batch * hidden, h.length);
            System.arraycopy(c, 0, finalC, d * batch * hidden, c.length);
        }
        put(env, n, 0, y);
        put(env, n, 1, new Tensor(new int[]{numDir, batch, hidden}, finalH));
        if ("LSTM".equals(op))
            put(env, n, 2, new Tensor(new int[]{numDir, batch, hidden}, finalC));
    }
    /** Resize: nearest/linear、scales入力またはsizes入力、axes属性対応 */
    static Tensor resize(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0);
        String mode = n.attrs.get("mode") instanceof String
            ? (String) n.attrs.get("mode") : "nearest";
        long[] axesAttr = attrInts(n, "axes");
        int rank = x.rank();
        int[] axes;
        if (axesAttr != null) {
            axes = new int[axesAttr.length];
            for (int i = 0; i < axes.length; i++) {
                axes[i] = (int) axesAttr[i];
                if (axes[i] < 0) axes[i] += rank;
            }
        } else {
            axes = new int[rank];
            for (int i = 0; i < rank; i++) axes[i] = i;
        }
        // 入力: [X, roi, scales, sizes]（opsetにより位置が違う）
        Tensor scales = null, sizes = null;
        for (int i = 1; i < n.inputs.size(); i++) {
            Tensor t = get(env, n, i);
            if (t == null) continue;
            if (t.ldata != null && t.ldata.length > 0) sizes = t;
            else if (t.data.length > 0 && i >= 2) scales = t;
        }
        int[] outShape = x.shape.clone();
        if (sizes != null) {
            for (int i = 0; i < axes.length && i < sizes.ldata.length; i++)
                outShape[axes[i]] = (int) sizes.ldata[i];
        } else if (scales != null) {
            for (int i = 0; i < axes.length && i < scales.data.length; i++)
                outShape[axes[i]] = Math.max(1,
                    (int) Math.floor(x.shape[axes[i]] * scales.data[i]));
        } else {
            throw new UnsupportedOpException("ONNX: Resize scales/sizesなし");
        }
        Tensor out = new Tensor(outShape);
        int[] inStrides = strides(x.shape);
        int[] outStrides = strides(outShape);
        boolean linear = "linear".equals(mode);
        for (int idx = 0; idx < out.data.length; idx++) {
            int rem = idx;
            int[] coord = new int[rank];
            for (int d = 0; d < rank; d++) {
                coord[d] = outStrides[d] == 0 ? 0 : rem / outStrides[d];
                rem -= coord[d] * outStrides[d];
            }
            if (!linear) {
                int pos = 0;
                for (int d = 0; d < rank; d++) {
                    int src = outShape[d] == x.shape[d] ? coord[d]
                        : Math.min(x.shape[d] - 1,
                            (int) ((long) coord[d] * x.shape[d] / outShape[d]));
                    pos += src * inStrides[d];
                }
                out.data[idx] = x.data[pos];
            } else {
                // 各軸で線形補間（最大2^rank点）
                double[] srcCoord = new double[rank];
                int[] lo = new int[rank];
                double[] frac = new double[rank];
                for (int d = 0; d < rank; d++) {
                    if (outShape[d] == x.shape[d] || x.shape[d] == 1) {
                        srcCoord[d] = Math.min(coord[d], x.shape[d] - 1);
                    } else {
                        srcCoord[d] = (coord[d] + 0.5)
                            * (double) x.shape[d] / outShape[d] - 0.5;
                        srcCoord[d] = Math.max(0,
                            Math.min(x.shape[d] - 1, srcCoord[d]));
                    }
                    lo[d] = (int) Math.floor(srcCoord[d]);
                    frac[d] = srcCoord[d] - lo[d];
                }
                double sum = 0;
                int corners = 1 << rank;
                for (int mask = 0; mask < corners; mask++) {
                    double weight = 1;
                    int pos = 0;
                    for (int d = 0; d < rank; d++) {
                        boolean hi = (mask & (1 << d)) != 0;
                        int c = Math.min(x.shape[d] - 1, lo[d] + (hi ? 1 : 0));
                        weight *= hi ? frac[d] : 1 - frac[d];
                        pos += c * inStrides[d];
                    }
                    sum += weight * x.data[pos];
                }
                out.data[idx] = (float) sum;
            }
        }
        return out;
    }
    static double sigmoid(double x) { return 1 / (1 + Math.exp(-x)); }
    static Tensor layerNorm(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0), scale = get(env, n, 1), bias = get(env, n, 2);
        int axis = (int) attrI(n, "axis", -1);
        if (axis < 0) axis += x.rank();
        double eps = attrF(n, "epsilon", 1e-5);
        int outer = 1, inner = 1;
        for (int i = 0; i < axis; i++) outer *= x.shape[i];
        for (int i = axis; i < x.rank(); i++) inner *= x.shape[i];
        Tensor out = new Tensor(x.shape.clone());
        for (int o = 0; o < outer; o++) {
            double mean = 0;
            for (int i = 0; i < inner; i++) mean += x.data[o * inner + i];
            mean /= inner;
            double var = 0;
            for (int i = 0; i < inner; i++) {
                double d = x.data[o * inner + i] - mean;
                var += d * d;
            }
            var /= inner;
            double inv = 1 / Math.sqrt(var + eps);
            for (int i = 0; i < inner; i++) {
                double v = (x.data[o * inner + i] - mean) * inv;
                if (scale != null) v *= scale.data[i % scale.data.length];
                if (bias != null) v += bias.data[i % bias.data.length];
                out.data[o * inner + i] = (float) v;
            }
        }
        return out;
    }
    static Tensor batchNorm(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0), scale = get(env, n, 1), bias = get(env, n, 2);
        Tensor mean = get(env, n, 3), var = get(env, n, 4);
        double eps = attrF(n, "epsilon", 1e-5);
        if (x.rank() < 2) throw new UnsupportedOpException("ONNX: BatchNorm形状未対応");
        int channels = x.shape[1];
        int inner = 1;
        for (int i = 2; i < x.rank(); i++) inner *= x.shape[i];
        Tensor out = new Tensor(x.shape.clone());
        for (int b = 0; b < x.shape[0]; b++)
            for (int ch = 0; ch < channels; ch++) {
                double inv = 1 / Math.sqrt(var.data[ch] + eps);
                double s = scale != null ? scale.data[ch] : 1;
                double bb = bias != null ? bias.data[ch] : 0;
                for (int i = 0; i < inner; i++) {
                    int pos = (b * channels + ch) * inner + i;
                    out.data[pos] = (float) ((x.data[pos] - mean.data[ch]) * inv * s + bb);
                }
            }
        return out;
    }
    static Tensor reduceMean(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0);
        long[] axes = n.inputs.size() > 1 && get(env, n, 1) != null
            ? longData(get(env, n, 1)) : attrInts(n, "axes");
        boolean keep = attrI(n, "keepdims", 1) != 0;
        if ("Mean".equals(n.op)) {
            // Meanは複数入力の平均
            Tensor acc = x.copy();
            int cnt = 1;
            for (int i = 1; i < n.inputs.size(); i++) {
                Tensor t = get(env, n, i);
                if (t == null) continue;
                acc = binary("Add", acc, t); cnt++;
            }
            for (int i = 0; i < acc.data.length; i++) acc.data[i] /= cnt;
            return acc;
        }
        if (axes == null) {
            double sum = 0;
            for (float v : x.data) sum += v;
            Tensor out = new Tensor(keep ? ones(x.rank()) : new int[0]);
            if (out.data.length == 0) out = new Tensor(new int[]{1});
            out.data[0] = (float) (sum / Math.max(1, x.data.length));
            return out;
        }
        Set<Integer> ax = new HashSet<Integer>();
        for (long a : axes) {
            int v = (int) a; if (v < 0) v += x.rank();
            ax.add(v);
        }
        int[] shape = new int[x.rank()];
        int count = 1;
        for (int i = 0; i < x.rank(); i++) {
            shape[i] = ax.contains(i) ? 1 : x.shape[i];
            if (ax.contains(i)) count *= x.shape[i];
        }
        Tensor out = new Tensor(shape);
        int[] st = strides(shape);
        int[] idx = new int[x.rank()];
        for (int i = 0; i < x.data.length; i++) {
            int rem = i;
            for (int d = x.rank() - 1; d >= 0; d--) {
                idx[d] = rem % x.shape[d]; rem /= x.shape[d];
            }
            int pos = 0;
            for (int d = 0; d < x.rank(); d++)
                pos += (ax.contains(d) ? 0 : idx[d]) * st[d];
            out.data[pos] += x.data[i] / count;
        }
        if (!keep) {
            List<Integer> s = new ArrayList<Integer>();
            for (int i = 0; i < x.rank(); i++) if (!ax.contains(i)) s.add(shape[i]);
            int[] ns = new int[s.size()];
            for (int i = 0; i < ns.length; i++) ns[i] = s.get(i);
            out = new Tensor(ns, out.data);
        }
        return out;
    }
    static int[] ones(int n) { int[] a = new int[n]; Arrays.fill(a, 1); return a; }
    static Tensor pad(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0);
        long[] pads = n.inputs.size() > 1 && get(env, n, 1) != null
            ? longData(get(env, n, 1)) : attrInts(n, "pads");
        if (pads == null) throw new UnsupportedOpException("ONNX: Pad padsなし");
        String mode = n.attrs.get("mode") instanceof String
            ? (String) n.attrs.get("mode") : "constant";
        if (!"constant".equals(mode))
            throw new UnsupportedOpException("ONNX: Pad mode=" + mode + " は未対応です");
        int rank = x.rank();
        int[] shape = new int[rank];
        int[] before = new int[rank];
        for (int i = 0; i < rank; i++) {
            before[i] = (int) pads[i];
            shape[i] = x.shape[i] + (int) pads[i] + (int) pads[rank + i];
        }
        Tensor out = new Tensor(shape);
        Tensor valT = n.inputs.size() > 2 ? get(env, n, 2) : null;
        if (valT != null && valT.data.length > 0)
            Arrays.fill(out.data, valT.data[0]);
        int[] st = strides(shape);
        int[] idx = new int[rank];
        for (int i = 0; i < x.data.length; i++) {
            int rem = i;
            for (int d = rank - 1; d >= 0; d--) {
                idx[d] = rem % x.shape[d]; rem /= x.shape[d];
            }
            int pos = 0;
            for (int d = 0; d < rank; d++) pos += (idx[d] + before[d]) * st[d];
            out.data[pos] = x.data[i];
        }
        return out;
    }
    static void split(Node n, Map<String, Tensor> env) throws IOException {
        Tensor x = get(env, n, 0);
        int axis = (int) attrI(n, "axis", 0);
        if (axis < 0) axis += x.rank();
        long[] splitAttr = n.inputs.size() > 1 && get(env, n, 1) != null
            ? longData(get(env, n, 1)) : attrInts(n, "split");
        int parts = n.outputs.size();
        int[] sizes = new int[parts];
        if (splitAttr != null) {
            for (int i = 0; i < parts; i++) sizes[i] = (int) splitAttr[i];
        } else {
            int each = x.shape[axis] / parts;
            Arrays.fill(sizes, each);
        }
        int outer = 1, inner = 1;
        for (int i = 0; i < axis; i++) outer *= x.shape[i];
        for (int i = axis + 1; i < x.rank(); i++) inner *= x.shape[i];
        int offset = 0;
        for (int p = 0; p < parts; p++) {
            int[] shape = x.shape.clone();
            shape[axis] = sizes[p];
            Tensor out = new Tensor(shape);
            for (int o = 0; o < outer; o++)
                System.arraycopy(x.data, (o * x.shape[axis] + offset) * inner,
                    out.data, o * sizes[p] * inner, sizes[p] * inner);
            put(env, n, p, out);
            offset += sizes[p];
        }
    }
    static Tensor where(Node n, Map<String, Tensor> env) throws IOException {
        Tensor cond = get(env, n, 0), a = get(env, n, 1), b = get(env, n, 2);
        int[] shape = broadcastShape(broadcastShape(cond.shape, a.shape), b.shape);
        Tensor out = new Tensor(shape);
        int[] idx = new int[shape.length];
        for (int i = 0; i < out.data.length; i++) {
            int rem = i;
            for (int d = shape.length - 1; d >= 0; d--) {
                idx[d] = rem % shape[d]; rem /= shape[d];
            }
            out.data[i] = broadcastAt(cond, shape, idx) != 0
                ? broadcastAt(a, shape, idx) : broadcastAt(b, shape, idx);
        }
        return out;
    }
}
