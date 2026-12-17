package jp.kurowa.syndroid;

import java.util.*;

/**
 * 歌詞テキスト処理（純Java、デスクトップテスト対象）。
 * ローマ字→ひらがな変換（歌詞変換モード「a→あ」）と、
 * 歌詞一括流し込み用のモーラ分割。
 */
public class Lyrics {

    // ---------- ローマ字 → ひらがな ----------
    private static final Map<String, String> ROMAJI = buildRomajiTable();

    private static Map<String, String> buildRomajiTable() {
        Map<String, String> m = new HashMap<String, String>();
        // 母音
        m.put("a", "あ"); m.put("i", "い"); m.put("u", "う");
        m.put("e", "え"); m.put("o", "お");
        // 基本行（子音 + a i u e o）
        String[][] rows = {
            {"k", "かきくけこ"}, {"g", "がぎぐげご"},
            {"s", "さしすせそ"}, {"z", "ざじずぜぞ"},
            {"t", "たちつてと"}, {"d", "だぢづでど"},
            {"n", "なにぬねの"}, {"h", "はひふへほ"},
            {"b", "ばびぶべぼ"}, {"p", "ぱぴぷぺぽ"},
            {"m", "まみむめも"}, {"r", "らりるれろ"},
        };
        String vowels = "aiueo";
        for (String[] row : rows)
            for (int i = 0; i < 5; i++)
                m.put(row[0] + vowels.charAt(i), row[1].substring(i, i + 1));
        // や行・わ行
        m.put("ya", "や"); m.put("yu", "ゆ"); m.put("yo", "よ");
        m.put("wa", "わ"); m.put("wi", "ゐ"); m.put("we", "ゑ"); m.put("wo", "を");
        m.put("yi", "い"); m.put("ye", "え");
        // 特殊表記
        m.put("shi", "し"); m.put("chi", "ち"); m.put("tsu", "つ");
        m.put("ji", "じ"); m.put("zu", "ず"); m.put("fu", "ふ"); m.put("hu", "ふ");
        m.put("si", "し"); m.put("ti", "てぃ"); m.put("tu", "つ");
        m.put("di", "でぃ"); m.put("du", "づ"); m.put("zi", "じ");
        m.put("she", "しぇ"); m.put("che", "ちぇ"); m.put("je", "じぇ");
        m.put("fa", "ふぁ"); m.put("fi", "ふぃ"); m.put("fe", "ふぇ"); m.put("fo", "ふぉ");
        m.put("va", "ゔぁ"); m.put("vi", "ゔぃ"); m.put("vu", "ゔ");
        m.put("ve", "ゔぇ"); m.put("vo", "ゔぉ");
        m.put("whi", "うぃ"); m.put("whe", "うぇ");
        m.put("tsa", "つぁ"); m.put("tsi", "つぃ"); m.put("tse", "つぇ"); m.put("tso", "つぉ");
        m.put("tha", "てゃ"); m.put("thi", "てぃ"); m.put("thu", "てゅ");
        m.put("the", "てぇ"); m.put("tho", "てょ");
        m.put("dha", "でゃ"); m.put("dhi", "でぃ"); m.put("dhu", "でゅ");
        m.put("dhe", "でぇ"); m.put("dho", "でょ");
        m.put("xa", "ぁ"); m.put("xi", "ぃ"); m.put("xu", "ぅ");
        m.put("xe", "ぇ"); m.put("xo", "ぉ");
        m.put("la", "ぁ"); m.put("li", "ぃ"); m.put("lu", "ぅ");
        m.put("le", "ぇ"); m.put("lo", "ぉ");
        m.put("xtu", "っ"); m.put("ltu", "っ"); m.put("xtsu", "っ");
        // 拗音（子音 + y + a/u/o）: きゃ しゃ ちゃ にゃ ひゃ みゃ りゃ ぎゃ じゃ びゃ ぴゃ
        String[][] yoon = {
            {"ky", "きゃきゅきょ"}, {"sh", "しゃしゅしょ"}, {"ch", "ちゃちゅちょ"},
            {"ny", "にゃにゅにょ"}, {"hy", "ひゃひゅひょ"}, {"my", "みゃみゅみょ"},
            {"ry", "りゃりゅりょ"}, {"gy", "ぎゃぎゅぎょ"}, {"j", "じゃじゅじょ"},
            {"by", "びゃびゅびょ"}, {"py", "ぴゃぴゅぴょ"},
            {"sy", "しゃしゅしょ"}, {"ty", "ちゃちゅちょ"}, {"jy", "じゃじゅじょ"},
            {"zy", "じゃじゅじょ"}, {"dy", "ぢゃぢゅぢょ"},
        };
        String yv = "auo";
        for (String[] row : yoon)
            for (int i = 0; i < 3; i++)
                m.put(row[0] + yv.charAt(i), row[1].substring(i * 2, i * 2 + 2));
        // 拗音の i/e 形（きぃ等は稀だが入力途中の変換用）
        m.put("kyi", "きぃ"); m.put("kye", "きぇ");
        return m;
    }

    static boolean isVowel(char c) { return "aiueo".indexOf(c) >= 0; }
    static boolean isConsonant(char c) {
        return c >= 'a' && c <= 'z' && !isVowel(c);
    }

    /**
     * ローマ字（小文字化して処理）をひらがなに変換する。
     * かな・漢字などローマ字以外の文字はそのまま残す。
     * 例: kaeru→かえる, gakkou→がっこう, kyou→きょう, nn→ん,
     *     shi→し, chi→ち, tsu→つ, fa→ふぁ, ti→てぃ, di→でぃ
     */
    public static String romajiToHiragana(String input) {
        if (input == null) return "";
        String s = input.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') {
                if (c == '-') out.append('ー');
                else out.append(c);
                i++;
                continue;
            }
            // 促音: 同じ子音の重なり（kk, tt, ss...）と tch
            if (isConsonant(c) && c != 'n' && i + 1 < s.length()
                    && s.charAt(i + 1) == c) {
                out.append('っ');
                i++;
                continue;
            }
            if (c == 't' && s.startsWith("tch", i)) {
                out.append('っ');
                i++;
                continue;
            }
            // ん: nn / n' / 子音・語末の前
            if (c == 'n') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                    out.append('ん'); i += 2; continue;
                }
                if (i + 1 < s.length() && s.charAt(i + 1) == 'n'
                        && (i + 2 >= s.length() || !isVowel(s.charAt(i + 2))
                            && s.charAt(i + 2) != 'y')) {
                    out.append('ん'); i += 2; continue;
                }
                if (i + 1 >= s.length()
                        || (isConsonant(s.charAt(i + 1)) && s.charAt(i + 1) != 'y')) {
                    // ただし na/ni/nu/ne/no/nya 等は通常変換へ
                    if (i + 1 >= s.length() || "aiueoy".indexOf(s.charAt(i + 1)) < 0) {
                        out.append('ん'); i++; continue;
                    }
                }
            }
            // m の前の b/p/m は「ん」（shimbun 等）
            if (c == 'm' && i + 1 < s.length()
                    && "bpm".indexOf(s.charAt(i + 1)) >= 0) {
                out.append('ん'); i++; continue;
            }
            // 最長一致（4→1文字）
            String kana = null;
            int matched = 0;
            for (int len = Math.min(4, s.length() - i); len >= 1; len--) {
                String sub = s.substring(i, i + len);
                if (ROMAJI.containsKey(sub)) { kana = ROMAJI.get(sub); matched = len; break; }
            }
            if (kana != null) {
                out.append(kana);
                i += matched;
            } else {
                // 変換できない子音はそのまま残す（入力途中など）
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** 歌詞1件分の変換。romajiMode=false（Normal）なら入力そのまま。 */
    public static String convertLyric(String input, boolean romajiMode) {
        if (input == null) return "";
        String t = input.trim();
        if (!romajiMode || t.isEmpty()) return t;
        return romajiToHiragana(t);
    }

    // ---------- モーラ分割（歌詞一括流し込み用） ----------
    static boolean isSeparator(char c) {
        return Character.isWhitespace(c) || "、，。．・/／|｜,.!?！？:：;；".indexOf(c) >= 0;
    }
    static boolean isSmallKana(char c) {
        return "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ".indexOf(c) >= 0;
    }
    static char katakanaToHiragana(char c) {
        if (c >= 'ァ' && c <= 'ヶ') return (char)(c - 'ァ' + 'ぁ');
        return c;
    }

    /**
     * 歌詞テキストを1モーラずつに分割する。
     * 区切り（空白・読点・改行等）で分け、拗音（きゃ等）は1モーラ、
     * 「ん」「っ」は独立した1モーラとして扱う。カタカナはひらがな化。
     * romajiMode=true ならローマ字部分をひらがな変換してから分割する。
     */
    public static List<String> splitMora(String input, boolean romajiMode) {
        List<String> out = new ArrayList<String>();
        if (input == null) return out;
        String s = romajiMode ? romajiToHiragana(input) : input;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isSeparator(c)) { i++; continue; }
            // 英数字の連続は1トークンとして扱う（Normalモードのローマ字歌詞など）
            if (c < 128 && Character.isLetterOrDigit(c)) {
                int j = i;
                while (j < s.length() && s.charAt(j) < 128
                        && Character.isLetterOrDigit(s.charAt(j))) j++;
                out.add(s.substring(i, j));
                i = j;
                continue;
            }
            StringBuilder mora = new StringBuilder();
            mora.append(katakanaToHiragana(c));
            i++;
            // 小書きかな（ゃゅょ等）は前の文字に付けて1モーラ
            while (i < s.length() && isSmallKana(s.charAt(i))) {
                mora.append(katakanaToHiragana(s.charAt(i)));
                i++;
            }
            out.add(mora.toString());
        }
        return out;
    }
}
