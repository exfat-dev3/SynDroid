package jp.kurowa.syndroid;

import java.util.List;

/**
 * ツール（選択/ピッチペン/消しゴム）の判定ロジック。
 * Android依存なし（デスクトップテスト対象）。
 * ノートは {開始拍, 長さ拍, MIDI} の double[] で表す。
 */
public class ToolMath {

    /** 矩形範囲（拍×MIDI、順序は問わない）に交差するノートか */
    public static boolean inRect(double beat, double len, int midi,
            double beatA, double beatB, double midiA, double midiB) {
        double b0 = Math.min(beatA, beatB), b1 = Math.max(beatA, beatB);
        double m0 = Math.min(midiA, midiB), m1 = Math.max(midiA, midiB);
        // ノート区間 [beat, beat+len) と矩形が時間的に交差し、音程が範囲内
        return beat < b1 && beat + len > b0 && midi >= m0 - 0.5 && midi <= m1 + 0.5;
    }

    /** 矩形選択: 交差するノートのインデックス一覧 */
    public static java.util.List<Integer> rectSelect(List<double[]> notes,
            double beatA, double beatB, double midiA, double midiB) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (int i = 0; i < notes.size(); i++) {
            double[] n = notes.get(i);
            if (inRect(n[0], n[1], (int) Math.round(n[2]), beatA, beatB, midiA, midiB))
                out.add(i);
        }
        return out;
    }

    /**
     * ピッチペン: なぞった位置の連続MIDI値から、対象ノート音程に対する
     * ベンド cents を求める（±1200centでクランプ）。
     */
    public static double penCents(double continuousMidi, int noteMidi) {
        double cents = (continuousMidi - noteMidi) * 100.0;
        return Math.max(-1200, Math.min(1200, cents));
    }

    /** Y座標（ルーラー下端からのオフセット）→ 連続MIDI値（行中心基準） */
    public static double continuousMidiAtY(double topMidi, double yOffsetPx, double cellH) {
        // 行mの中心は midiRowTop(m)+cellH/2 = (topMidi-m+0.5)*cellH
        return topMidi + 0.5 - yOffsetPx / cellH;
    }

    /** 点（拍, MIDI連続値）がノート矩形に触れているか（消しゴム判定） */
    public static boolean eraserHits(double beat, double len, int midi,
            double pointBeat, double pointMidi) {
        return pointBeat >= beat && pointBeat < beat + len
            && Math.abs(pointMidi - midi) <= 0.5;
    }

    /** 線分（前回点→今回点）がノートに触れるか。サンプリングで判定。 */
    public static boolean eraserStrokeHits(double beat, double len, int midi,
            double beatA, double midiA, double beatB, double midiB) {
        int steps = 16;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            if (eraserHits(beat, len, midi,
                    beatA + (beatB - beatA) * t, midiA + (midiB - midiA) * t))
                return true;
        }
        return false;
    }

    /**
     * 複数ノート移動が重なり禁止ルールに反しないか。
     * moving は移動対象インデックス集合、dBeat/dMidi は移動量（スナップ済み）。
     * 移動対象同士の相対位置は保たれるので、対象外ノートとの重なりだけ見る。
     */
    public static boolean groupMoveValid(List<double[]> notes,
            java.util.Set<Integer> moving, double dBeat, int dMidi) {
        for (int i = 0; i < notes.size(); i++) {
            if (!moving.contains(i)) continue;
            double[] n = notes.get(i);
            double nb = n[0] + dBeat;
            int nm = (int) Math.round(n[2]) + dMidi;
            if (nb < -1e-9 || nm < 24 || nm > 108) return false;
            for (int j = 0; j < notes.size(); j++) {
                if (moving.contains(j)) continue;
                double[] o = notes.get(j);
                if (nb < o[0] + o[1] - 1e-9 && o[0] < nb + n[1] - 1e-9)
                    return false;
            }
        }
        return true;
    }

    /**
     * 移調が可能か。全ノートが [minMidi, maxMidi] に収まる場合のみ true
     * （クランプはしない。1つでも外れたら全体を中止する）。
     * midis は対象ノートのMIDI一覧、semis は半音数（負可）。
     */
    public static boolean canTranspose(List<Integer> midis, int semis,
            int minMidi, int maxMidi) {
        if (midis.isEmpty() || semis == 0) return false;
        for (int m : midis) {
            int nm = m + semis;
            if (nm < minMidi || nm > maxMidi) return false;
        }
        return true;
    }

    /** 貼り付け位置（開始拍を baseBeat に合わせる）で重ならないか */
    public static boolean pasteValid(List<double[]> existing,
            List<double[]> clip, double baseBeat) {
        if (clip.isEmpty()) return false;
        double minBeat = Double.POSITIVE_INFINITY;
        for (double[] c : clip) minBeat = Math.min(minBeat, c[0]);
        double shift = baseBeat - minBeat;
        for (double[] c : clip) {
            double nb = c[0] + shift;
            if (nb < -1e-9) return false;
            for (double[] o : existing) {
                if (nb < o[0] + o[1] - 1e-9 && o[0] < nb + c[1] - 1e-9)
                    return false;
            }
        }
        return true;
    }
}
