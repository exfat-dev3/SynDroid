package jp.kurowa.syndroid;

/**
 * エラー通知とシンガー維持の純ロジック（Android依存なし・テスト対象）。
 *
 * 方針: シンガー解決やレンダリングに失敗しても、無言で内蔵ボイスへ
 * 切り替えない。選択中のシンガーを保持したままエラーを通知する。
 */
public class Notice {
    /** 同一エラーの連打抑制ウィンドウ（ms） */
    public static final long SUPPRESS_MS = 4000;

    public static boolean shouldSuppress(String lastMsg, long lastAt,
                                         String msg, long now) {
        return msg != null && msg.equals(lastMsg)
            && now - lastAt >= 0 && now - lastAt < SUPPRESS_MS;
    }

    // プロジェクト適用時のシンガー解決結果
    public static final int KEEP_CURRENT = 0; // 現在のシンガーを維持
    public static final int LOAD_FOUND = 1;   // 見つかったシンガーを読む
    public static final int NOT_FOUND_KEEP = 2; // 見つからないが指定を保持し通知

    /**
     * @param singerSpecified プロジェクトにシンガー指定があるか
     *        （MIDI/UST/USTX読み込みでは false）
     * @param foundId ライブラリで解決できたシンガーID（無ければ null）
     */
    public static int resolveApply(boolean singerSpecified, String foundId) {
        if (!singerSpecified) return KEEP_CURRENT;
        if (foundId != null && !foundId.isEmpty()) return LOAD_FOUND;
        return NOT_FOUND_KEEP;
    }

    /**
     * レンダリング前ガード。内蔵ボイス以外が選択されているのに
     * 音源もLineUnUも使えない場合は、内蔵ボイスで誤魔化さず
     * エラー理由キー（"singer-not-ready"）を返す。問題なければ null。
     */
    public static String renderGuard(String singerId, String builtinId,
                                     boolean bankReady,
                                     boolean lineUnuReady) {
        if (singerId == null || singerId.isEmpty()
                || singerId.equals(builtinId)) return null;
        if (bankReady || lineUnuReady) return null;
        return "singer-not-ready";
    }
}
