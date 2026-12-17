package jp.kurowa.syndroid;

import java.util.List;

/**
 * ノート配置の重なり判定（単旋律: 時間軸で重なるノートは音程によらず不可）。
 * Android依存なし、テスト対象。各spanは {開始拍, 長さ拍}。
 */
public class NoteLayout {
    static final double EPS = 1e-9;

    /** [start, start+len) が既存spanと時間的に重なるか（隣接=終了と開始が一致はOK） */
    public static boolean overlaps(double start, double len,
            List<double[]> spans, int excludeIndex) {
        double end = start + len;
        for (int i = 0; i < spans.size(); i++) {
            if (i == excludeIndex) continue;
            double s = spans.get(i)[0], e = s + spans.get(i)[1];
            if (start < e - EPS && s < end - EPS) return true;
        }
        return false;
    }

    /**
     * startから伸ばせる最大長（次のノート開始位置まで）。
     * start自体が既存ノートと重なっている場合は0。
     */
    public static double maxLength(double start, List<double[]> spans, int excludeIndex) {
        double limit = Double.POSITIVE_INFINITY;
        for (int i = 0; i < spans.size(); i++) {
            if (i == excludeIndex) continue;
            double s = spans.get(i)[0], e = s + spans.get(i)[1];
            if (s <= start + EPS && start < e - EPS) return 0;   // 開始位置が占有済み
            if (s > start + EPS) limit = Math.min(limit, s - start);
        }
        return limit;
    }

    /** 希望長を重ならない範囲にクランプ（最小長は守るが、次ノートが近ければそちら優先） */
    public static double clampLength(double start, double desired,
            List<double[]> spans, int excludeIndex, double min) {
        double limit = maxLength(start, spans, excludeIndex);
        double len = Math.min(desired, limit);
        return Math.max(Math.min(min, limit), len);
    }
}
