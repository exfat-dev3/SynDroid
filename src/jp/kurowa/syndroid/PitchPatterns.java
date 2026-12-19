package jp.kurowa.syndroid;

import java.util.*;

/**
 * ノート開始/終了ピッチパターン（しゃくり・フォール等のベンド形状プリセット）。
 * Android依存なし（デスクトップテスト対象）。
 *
 * 開始パターンは ratio 0..0.5、終了パターンは ratio 0.5..1 の範囲だけを
 * 書き換えるので、組み合わせても互いを壊さない。短いノートでは
 * パターンの幅を圧縮して中間で干渉しないようにする。
 */
public class PitchPatterns {

    public static final int START_COUNT = 5;
    public static final int END_COUNT = 5;

    // 開始パターン: {ratio, cents} の列（最後は cents=0 で中心へ到達）
    private static final double[][][] START = {
        // 1 下からしゃくり上げ
        {{0, -200}, {0.12, -120}, {0.25, -30}, {0.35, 0}},
        // 2 上から落とし込み
        {{0, 150}, {0.12, 80}, {0.25, 20}, {0.35, 0}},
        // 3 深いしゃくり（ゆっくり）
        {{0, -400}, {0.20, -260}, {0.35, -90}, {0.48, 0}},
        // 4 軽いしゃくり（速く）
        {{0, -80}, {0.06, -35}, {0.15, 0}},
        // 5 一度沈んでから上がる（ディップ）
        {{0, 0}, {0.10, -150}, {0.22, -60}, {0.35, 0}},
    };

    // 終了パターン: {ratio, cents} の列（最初は cents=0）
    private static final double[][][] END = {
        // 1 下へ落とすフォール
        {{0.65, 0}, {0.80, -60}, {0.92, -150}, {1, -200}},
        // 2 上へ跳ね上げ
        {{0.65, 0}, {0.80, 50}, {0.92, 110}, {1, 150}},
        // 3 深いフォール（ゆっくり）
        {{0.52, 0}, {0.70, -120}, {0.88, -280}, {1, -400}},
        // 4 軽いフォール（速く）
        {{0.85, 0}, {0.94, -40}, {1, -80}},
        // 5 一度上がってから落とす（山型）
        {{0.65, 0}, {0.80, 150}, {0.92, 40}, {1, -150}},
    };

    /** ノート長（拍）に応じた開始パターンの幅上限。短いほど圧縮する。 */
    static double startWidthCap(double lenBeats) {
        if (lenBeats >= 1.0) return 0.48;
        if (lenBeats >= 0.5) return 0.42;
        return 0.35;
    }

    /** 開始パターンのベンド点（ノート長でスケール済み、ratio 0..0.48）。 */
    public static List<PitchCurve.BendPoint> startPoints(int index,
            double lenBeats) {
        double[][] pat = START[clampIndex(index, START_COUNT)];
        double width = pat[pat.length - 1][0];
        double cap = startWidthCap(lenBeats);
        double scale = width > cap ? cap / width : 1.0;
        List<PitchCurve.BendPoint> out =
            new ArrayList<PitchCurve.BendPoint>();
        for (double[] p : pat)
            out.add(new PitchCurve.BendPoint(p[0] * scale, p[1]));
        return out;
    }

    /** 終了パターンのベンド点（ノート長でスケール済み、ratio 0.52..1）。 */
    public static List<PitchCurve.BendPoint> endPoints(int index,
            double lenBeats) {
        double[][] pat = END[clampIndex(index, END_COUNT)];
        double width = 1.0 - pat[0][0];
        double cap = startWidthCap(lenBeats);
        double scale = width > cap ? cap / width : 1.0;
        List<PitchCurve.BendPoint> out =
            new ArrayList<PitchCurve.BendPoint>();
        for (double[] p : pat)
            out.add(new PitchCurve.BendPoint(1.0 - (1.0 - p[0]) * scale, p[1]));
        return out;
    }

    /**
     * 開始パターンを既存ベンドへ適用した新しいリストを返す。
     * ratio 0.5 より後ろ（終了側・中間）の点は保持する。
     */
    public static List<PitchCurve.BendPoint> applyStart(
            List<PitchCurve.BendPoint> existing, int index, double lenBeats) {
        List<PitchCurve.BendPoint> out = startPoints(index, lenBeats);
        if (existing != null)
            for (PitchCurve.BendPoint b : existing)
                if (b.ratio >= 0.5)
                    out.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        sort(out);
        return out;
    }

    /**
     * 終了パターンを既存ベンドへ適用した新しいリストを返す。
     * ratio 0.5 より前（開始側・中間）の点は保持する。
     */
    public static List<PitchCurve.BendPoint> applyEnd(
            List<PitchCurve.BendPoint> existing, int index, double lenBeats) {
        List<PitchCurve.BendPoint> out =
            new ArrayList<PitchCurve.BendPoint>();
        if (existing != null)
            for (PitchCurve.BendPoint b : existing)
                if (b.ratio <= 0.5)
                    out.add(new PitchCurve.BendPoint(b.ratio, b.cents));
        out.addAll(endPoints(index, lenBeats));
        sort(out);
        return out;
    }

    private static int clampIndex(int index, int count) {
        return Math.max(0, Math.min(count - 1, index));
    }

    private static void sort(List<PitchCurve.BendPoint> pts) {
        Collections.sort(pts, new Comparator<PitchCurve.BendPoint>() {
            public int compare(PitchCurve.BendPoint a,
                    PitchCurve.BendPoint b) {
                return Double.compare(a.ratio, b.ratio);
            }
        });
    }
}
