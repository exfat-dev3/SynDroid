package jp.kurowa.syndroid;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.zip.*;

/**
 * 自動保存データの直列化。実体は .sdp（ZIP + project.json）に
 * autosave.json（保存時刻）を足したもので、そのまま .sdp としても読める。
 * Android依存なし（デスクトップテスト対象）。ファイル入出力は AppUi 側。
 */
public class AutoSave {
    public static class Data {
        public Sdp.ProjectData project;
        public long savedAt;   // epoch millis。不明なら0
    }

    public static byte[] encode(Sdp.ProjectData p, long savedAt)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        zos.putNextEntry(new ZipEntry("project.json"));
        zos.write(Sdp.toJson(p).getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("autosave.json"));
        zos.write(("{\"savedAt\": " + savedAt + "}\n")
            .getBytes(Charset.forName("UTF-8")));
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    /** 壊れている場合は例外。autosave.json が無くても project は読める。 */
    public static Data decode(byte[] bytes) throws IOException {
        Data d = new Data();
        d.project = Sdp.parse(bytes);
        d.savedAt = 0;
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes));
        ZipEntry e;
        byte[] buf = new byte[4096];
        while ((e = zis.getNextEntry()) != null) {
            String base = e.getName().replace('\\', '/');
            base = base.substring(base.lastIndexOf('/') + 1);
            if (!base.equals("autosave.json")) continue;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int n; while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
            try {
                Object root = new Sde.JsonParser(
                    new String(bos.toByteArray(), Charset.forName("UTF-8"))).parse();
                if (root instanceof Map)
                    d.savedAt = (long) Sde.num(((Map<?, ?>) root).get("savedAt"), 0);
            } catch (Exception ignored) {
                // 時刻が読めなくてもプロジェクト自体は復元できる
            }
        }
        zis.close();
        return d;
    }

    /** 復元候補として出す価値があるか（ノートが1つ以上ある） */
    public static boolean worthRestoring(Data d) {
        return d != null && d.project != null && !d.project.notes.isEmpty();
    }
}
