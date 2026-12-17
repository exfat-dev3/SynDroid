package jp.kurowa.syndroid;

/** スクロール/リサイズ計算（Android依存なし、テスト対象） */
public class UiMath {
    /** ノート長をグリッドにスナップ（最小長あり） */
    public static double snapLength(double len, double grid, double min) {
        double snapped = Math.round(len / grid) * grid;
        return Math.max(min, snapped);
    }
    /** ドラッグ量から新しいノート長（拍） */
    public static double resizedLength(double startLen, double dxPx, double cellW,
            double grid, double min) {
        return snapLength(startLen + dxPx / cellW, grid, min);
    }
    /** ルーラードラッグ後の横スクロールオフセット（拍、0以上） */
    public static double scrollOffset(double startOffset, double dxPx, double cellW) {
        return Math.max(0, startOffset - dxPx / cellW);
    }
    /** 鍵盤ドラッグ後の最上段MIDI（連続値、範囲クランプ） */
    public static double rangeTop(double startTop, double dyPx, double cellH,
            double min, double max) {
        return Math.max(min, Math.min(max, startTop + dyPx / cellH));
    }
    /** ノート移動ドラッグ後の開始拍（グリッドスナップ、0以上） */
    public static double movedBeat(double startBeat, double dxPx, double cellW, double grid) {
        return Math.max(0, Math.round((startBeat + dxPx / cellW) / grid) * grid);
    }
    /** ノート移動ドラッグ後のMIDI（半音単位、範囲クランプ） */
    public static int movedMidi(int startMidi, double dyPx, double cellH, int min, int max) {
        int m = startMidi - (int)Math.round(dyPx / cellH);
        return Math.max(min, Math.min(max, m));
    }
    /** MIDI行の上端Y（ルーラー下端からのオフセットpx）。描画と判定で共通使用 */
    public static double midiRowTop(double topMidi, int midi, double cellH) {
        return (topMidi - midi) * cellH;
    }
    /**
     * Y座標（ルーラー下端からのオフセットpx）→MIDI。
     * 行mは [midiRowTop(m), midiRowTop(m)+cellH) を占めるので逆変換は天井関数
     * （床関数だと行中心で半音下になる）。
     */
    public static int midiAtY(double topMidi, double yOffsetPx, double cellH) {
        return (int)Math.ceil(topMidi - yOffsetPx / cellH - 1e-9);
    }
    public static boolean isBlackKey(int midi) {
        int pc = ((midi % 12) + 12) % 12;
        return pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
    }
}
