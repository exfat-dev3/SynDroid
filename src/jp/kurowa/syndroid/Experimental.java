package jp.kurowa.syndroid;

/**
 * 開発者モード「試験運用機能」のフラグ管理（純Java）。
 * フラグは SharedPreferences のキーとしてそのまま使う。
 * 新しい試験機能はここに定数を足し、ALL に追加する。
 */
public class Experimental {
    /** ランダム歌詞＆ノート生成（ツールメニューに項目が現れる） */
    public static final String FLAG_RANDOM_NOTES = "exp_random_notes";

    public static final String[] ALL = { FLAG_RANDOM_NOTES };
}
