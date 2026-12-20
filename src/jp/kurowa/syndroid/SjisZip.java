package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;

/**
 * Shift_JISファイル名のZIPも読めるZIPリーダー。
 *
 * UTAU音源ZIP（重音テト等）はエントリ名がShift_JISで格納され
 * UTF-8フラグ（汎用ビット11）が立っていないことが多く、
 * UTF-8前提の java.util.zip.ZipFile は MALFORMED 例外を投げる。
 * Charset指定版の ZipFile は Android API 24+ で minSdk 21 では使えないため、
 * セントラルディレクトリを自前パースし、フラグが立っていればUTF-8、
 * 立っていなければZIP全体で判定する（UTF-8として読めない名前が
 * 多数派ならShift_JIS、全て読めればUTF-8。Linux系ツールで作られた
 * 「UTF-8名・フラグなし」音源と、Windows系の「Shift_JIS名・フラグなし」
 * 音源の両方に対応するため）。
 * データは stored / deflate に対応し、必要時にだけ読む（遅延読み込み維持）。
 * ZIP64（大容量音源）にも対応する。
 */
public class SjisZip implements Closeable {
    public static class Entry {
        public String name;
        public int method;
        public int flags;
        public long compSize;
        public long size;
        public long localOffset;
        byte[] rawName; // デコード前のエントリ名（文字コード判定用）
        public boolean isDirectory() { return name.endsWith("/"); }
    }

    private final RandomAccessFile raf;
    private final File file;
    public final List<Entry> entries = new ArrayList<Entry>();

    private static IOException badZip() {
        return new IOException("ZIPファイルとして読めません"
            + "（壊れているか対応外の形式です）"
            + " / not a readable ZIP file (corrupted or unsupported)");
    }

    public SjisZip(File file) throws IOException {
        this.file = file;
        raf = new RandomAccessFile(file, "r");
        try {
            parse();
        } catch (IOException e) {
            try { raf.close(); } catch (IOException ignored) {}
            throw e;
        } catch (RuntimeException e) {
            try { raf.close(); } catch (IOException ignored) {}
            throw badZip();
        }
    }

    // ---- little-endian helpers ----
    private static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }
    private static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8)
             | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
    }
    private static long u64(byte[] b, int o) {
        return u32(b, o) | (u32(b, o + 4) << 32);
    }
    private byte[] readAt(long pos, int len) throws IOException {
        if (pos < 0 || len < 0 || pos + len > raf.length()) throw badZip();
        byte[] b = new byte[len];
        raf.seek(pos);
        raf.readFully(b);
        return b;
    }

    private void parse() throws IOException {
        long fileLen = raf.length();
        if (fileLen < 22) throw badZip();
        int tailLen = (int) Math.min(fileLen, 22 + 65535);
        byte[] tail = readAt(fileLen - tailLen, tailLen);
        int eocd = -1;
        for (int i = tailLen - 22; i >= 0; i--) {
            if (u32(tail, i) == 0x06054b50L
                    && i + 22 + u16(tail, i + 20) == tailLen) { eocd = i; break; }
        }
        if (eocd < 0) throw badZip();
        long disk = u16(tail, eocd + 4);
        long cdDisk = u16(tail, eocd + 6);
        long count = u16(tail, eocd + 10);
        long cdSize = u32(tail, eocd + 12);
        long cdOffset = u32(tail, eocd + 16);
        if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL
                || disk == 0xFFFF || cdDisk == 0xFFFF) {
            // ZIP64: EOCDの直前にあるロケータからZIP64 EOCDを読む
            long eocdPos = fileLen - tailLen + eocd;
            if (eocdPos < 20) throw badZip();
            byte[] loc = readAt(eocdPos - 20, 20);
            if (u32(loc, 0) != 0x07064b50L) throw badZip();
            long z64Pos = u64(loc, 8);
            byte[] z64 = readAt(z64Pos, 56);
            if (u32(z64, 0) != 0x06064b50L) throw badZip();
            disk = u32(z64, 16);
            cdDisk = u32(z64, 20);
            count = u64(z64, 32);
            cdSize = u64(z64, 40);
            cdOffset = u64(z64, 48);
        }
        if (disk != 0 || cdDisk != 0)
            throw new IOException("分割ZIPには対応していません"
                + " / multi-disk ZIP is not supported");
        if (count < 0 || count > 262144) throw badZip();

        Charset sjis = Charset.isSupported("windows-31j")
            ? Charset.forName("windows-31j") : Charset.forName("Shift_JIS");
        Charset utf8 = Charset.forName("UTF-8");

        long pos = cdOffset;
        for (long i = 0; i < count; i++) {
            byte[] h = readAt(pos, 46);
            if (u32(h, 0) != 0x02014b50L) throw badZip();
            Entry e = new Entry();
            e.flags = u16(h, 8);
            e.method = u16(h, 10);
            e.compSize = u32(h, 20);
            e.size = u32(h, 24);
            int nameLen = u16(h, 28);
            int extraLen = u16(h, 30);
            int commentLen = u16(h, 32);
            e.localOffset = u32(h, 42);
            e.rawName = readAt(pos + 46, nameLen);
            if (extraLen > 0) {
                byte[] extra = readAt(pos + 46 + nameLen, extraLen);
                int p = 0;
                while (p + 4 <= extra.length) {
                    int tag = u16(extra, p);
                    int len = u16(extra, p + 2);
                    if (tag == 0x0001) { // ZIP64
                        int q = p + 4;
                        if (e.size == 0xFFFFFFFFL) { e.size = u64(extra, q); q += 8; }
                        if (e.compSize == 0xFFFFFFFFL) { e.compSize = u64(extra, q); q += 8; }
                        if (e.localOffset == 0xFFFFFFFFL) { e.localOffset = u64(extra, q); q += 8; }
                    }
                    p += 4 + len;
                }
            }
            entries.add(e);
            pos += 46 + nameLen + extraLen + commentLen;
        }
        decodeNames(sjis, utf8);
    }

    /**
     * エントリ名のデコード。UTF-8フラグ付きはUTF-8。
     * フラグなしはZIP全体で判定: 非ASCII名のうちUTF-8として
     * 厳密に読めないものが多数派（同数含む）ならShift_JIS、
     * そうでなければUTF-8として全エントリを統一して読む。
     */
    private void decodeNames(Charset sjis, Charset utf8) {
        int validUtf8 = 0, invalidUtf8 = 0;
        for (Entry e : entries) {
            if ((e.flags & 0x800) != 0 || isAscii(e.rawName)) continue;
            if (isValidUtf8(e.rawName)) validUtf8++; else invalidUtf8++;
        }
        Charset noFlag = invalidUtf8 >= validUtf8 && invalidUtf8 > 0 ? sjis : utf8;
        for (Entry e : entries) {
            e.name = new String(e.rawName, (e.flags & 0x800) != 0 ? utf8 : noFlag)
                .replace('\\', '/');
            e.rawName = null;
        }
    }
    private static boolean isAscii(byte[] b) {
        for (byte v : b) if ((v & 0x80) != 0) return false;
        return true;
    }
    private static boolean isValidUtf8(byte[] b) {
        try {
            Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(b));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    /** エントリを上限付きで読む。 */
    public synchronized byte[] read(Entry e, int maxBytes) throws IOException {
        if ((e.flags & 1) != 0)
            throw new IOException("パスワード付きZIPには対応していません: " + e.name
                + " / encrypted ZIP is not supported");
        // 宣言サイズの偽装（負数・上限超過）で確保量をすり抜けさせない
        if (e.size < 0 || e.size > maxBytes || e.compSize < 0)
            throw new IOException("ファイルが大きすぎます: " + e.name
                + " / file too large");
        byte[] lh = readAt(e.localOffset, 30);
        if (u32(lh, 0) != 0x04034b50L) throw badZip();
        long dataPos = e.localOffset + 30 + u16(lh, 26) + u16(lh, 28);
        if (dataPos + e.compSize > raf.length()) throw badZip();
        if (e.method == 0) { // stored: compSize側も上限で縛る
            if (e.compSize > maxBytes)
                throw new IOException("ファイルが大きすぎます: " + e.name
                    + " / file too large");
            return readAt(dataPos, (int) e.compSize);
        }
        if (e.method != 8)
            throw new IOException("対応外の圧縮形式です: " + e.name
                + " / unsupported compression method " + e.method);
        // deflate（raw）
        Inflater inf = new Inflater(true);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                (int) Math.min(Math.max(e.size, 0), maxBytes));
            byte[] inBuf = new byte[32768];
            byte[] outBuf = new byte[32768];
            long remaining = e.compSize;
            raf.seek(dataPos);
            while (!inf.finished()) {
                if (inf.needsInput()) {
                    if (remaining <= 0) throw badZip();
                    int n = raf.read(inBuf, 0, (int) Math.min(inBuf.length, remaining));
                    if (n < 0) throw badZip();
                    remaining -= n;
                    inf.setInput(inBuf, 0, n);
                }
                int n;
                try {
                    n = inf.inflate(outBuf);
                } catch (DataFormatException ex) {
                    throw new IOException("ZIPの展開に失敗しました: " + e.name
                        + " / failed to decompress ZIP entry");
                }
                if (n == 0 && !inf.finished() && !inf.needsInput()
                        && !inf.needsDictionary()) throw badZip();
                bos.write(outBuf, 0, n);
                if (bos.size() > maxBytes)
                    throw new IOException("ファイルが大きすぎます: " + e.name
                        + " / file too large");
            }
            return bos.toByteArray();
        } finally {
            inf.end();
        }
    }

    /**
     * エントリをストリームで読む（大きいファイル用。全体をメモリに載せない）。
     * 呼び出し側で必ず閉じること。
     */
    public InputStream openStream(Entry e) throws IOException {
        if ((e.flags & 1) != 0)
            throw new IOException("パスワード付きZIPには対応していません: " + e.name
                + " / encrypted ZIP is not supported");
        byte[] lh;
        synchronized (this) { lh = readAt(e.localOffset, 30); }
        if (u32(lh, 0) != 0x04034b50L) throw badZip();
        final long dataPos = e.localOffset + 30 + u16(lh, 26) + u16(lh, 28);
        final RandomAccessFile in = new RandomAccessFile(file, "r");
        in.seek(dataPos);
        InputStream bounded = new InputStream() {
            private long remaining = e.compSize;
            public int read() throws IOException {
                if (remaining <= 0) return -1;
                int v = in.read();
                if (v >= 0) remaining--;
                return v;
            }
            public int read(byte[] b, int off, int len) throws IOException {
                if (remaining <= 0) return -1;
                int n = in.read(b, off, (int) Math.min(len, remaining));
                if (n > 0) remaining -= n;
                return n;
            }
            public void close() throws IOException { in.close(); }
        };
        if (e.method == 0) return bounded;
        if (e.method != 8) {
            bounded.close();
            throw new IOException("対応外の圧縮形式です: " + e.name
                + " / unsupported compression method " + e.method);
        }
        return new java.util.zip.InflaterInputStream(
            bounded, new Inflater(true), 32768);
    }

    public void close() {
        try { raf.close(); } catch (IOException ignored) {}
    }
}
