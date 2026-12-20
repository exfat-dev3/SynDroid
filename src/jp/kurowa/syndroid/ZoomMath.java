package jp.kurowa.syndroid;

/** ピンチズーム計算（Android依存なし、テスト対象） */
public class ZoomMath {
    public static final double MIN_ZOOM = 0.25, MAX_ZOOM = 4.0;

    /** ズーム倍率を上下限にクランプ。不正値（NaN/0以下）は1倍。 */
    public static double clampZoom(double zoom) {
        if (!(zoom > 0)) return 1.0;
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
    }

    /**
     * 2本指の間隔変化からズーム倍率の変化率を求める。
     * 間隔が小さすぎる軸（ほぼ水平/垂直なピンチの直交軸）は
     * ノイズになるので変化なし（1.0）を返す。
     */
    public static double axisFactor(double prevSpan, double curSpan, double minSpan) {
        if (prevSpan < minSpan || curSpan < minSpan) return 1.0;
        return curSpan / prevSpan;
    }

    /**
     * マウスホイール量からズーム倍率の変化率を求める。
     * ホイール上（負）で拡大、下（正）で縮小。1ノッチで約1.12倍。
     * 異常値（NaN等）は変化なし。
     */
    public static double wheelFactor(double scroll) {
        if (Double.isNaN(scroll) || Double.isInfinite(scroll)) return 1.0;
        double s = Math.max(-10, Math.min(10, scroll));
        return Math.pow(1.12, -s);
    }

    /**
     * ズーム後の横スクロールオフセット（拍）。
     * ピンチ中心 focusPx（鍵盤右端からのpx）の下にある拍が
     * ズーム後も同じ画面位置に残るよう補正する。結果は0以上。
     */
    public static double zoomedBeatOffset(double beatOffset, double focusPx,
            double oldCellW, double newCellW) {
        double beatAtFocus = beatOffset + focusPx / oldCellW;
        return Math.max(0, beatAtFocus - focusPx / newCellW);
    }

    /**
     * ズーム後の最上段MIDI（連続値）。
     * ピンチ中心 focusPx（ルーラー下端からのpx）の下にある音程が
     * ズーム後も同じ画面位置に残るよう補正し、[min,max]にクランプ。
     */
    public static double zoomedTopMidi(double topMidi, double focusPx,
            double oldCellH, double newCellH, double min, double max) {
        double midiAtFocus = topMidi - focusPx / oldCellH;
        double top = midiAtFocus + focusPx / newCellH;
        return Math.max(min, Math.min(max, top));
    }
}
