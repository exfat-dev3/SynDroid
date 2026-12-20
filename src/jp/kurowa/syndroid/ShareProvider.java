package jp.kurowa.syndroid;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * 共有用プロバイダ: cache/share/ 配下のファイルだけを読み取り専用で渡す。
 * androidx FileProvider を使わずに ACTION_SEND 共有をするための最小実装。
 */
public class ShareProvider extends ContentProvider {
    public boolean onCreate() { return true; }

    File resolve(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return null;
        name = new File(name).getName(); // パストラバーサル防止
        if (name.isEmpty() || name.equals(".") || name.equals(".."))
            return null;
        File dir = new File(getContext().getCacheDir(), "share");
        File f = new File(dir, name);
        try {
            // シンボリックリンク等でも share/ の外へ出さない
            String dirPath = dir.getCanonicalPath();
            if (!dirPath.equals(f.getCanonicalFile().getParent()))
                return null;
        } catch (java.io.IOException e) {
            return null;
        }
        return f;
    }

    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null || !f.isFile())
            throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    public String getType(Uri uri) {
        String n = uri.getLastPathSegment();
        if (n != null && n.toLowerCase(java.util.Locale.ROOT).endsWith(".wav"))
            return "audio/wav";
        if (n != null && n.toLowerCase(java.util.Locale.ROOT).endsWith(".apk"))
            return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    public Uri insert(Uri u, ContentValues v) { return null; }
    public int delete(Uri u, String s, String[] a) { return 0; }
    public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
