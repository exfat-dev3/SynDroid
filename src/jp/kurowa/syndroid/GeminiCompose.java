package jp.kurowa.syndroid;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Gemini作曲支援の純ロジック（Android依存なし、テスト対象）。
 * 実際の通信は SynSpaceUi.compose、UIは NoteEditActivity。
 *
 * APIキーはアプリには無く、SynSpaceサーバーの api.txt に置かれ、
 * サーバー経由でGeminiが呼ばれる。ここではサーバーへ送る
 * リクエストJSONの生成と、サーバー応答（生成ノート列）の
 * 厳密な検証だけを行う。サーバー側でも同じ検証をするが、
 * 手動設定サーバー等の応答を信頼しないため二重に検証する。
 *
 * サーバーAPI: POST /api/compose
 *   {"messages":[{"role":"user"|"model","text":...}],
 *    "bpm":120,"beats_per_bar":4,
 *    "current_notes":[{"beat":0,"len":1,"midi":60,"lyric":"あ"}]}
 *   -> {"reply":"...","notes":[{beat,len,midi,lyric}...]}
 */
public class GeminiCompose {
    public static final int MAX_MESSAGES = 20;
    public static final int MAX_MESSAGE_CHARS = 1000;
    public static final int MAX_CURRENT_NOTES = 256;
    public static final int MAX_GENERATED_NOTES = 128;
    public static final int MAX_REPLY_CHARS = 500;
    public static final int MAX_LYRIC_CHARS = 8;

    /** 会話1件（role は "user" / "model"） */
    public static class Message {
        public final String role;
        public final String text;
        public Message(String role, String text) {
            this.role = role;
            this.text = text;
        }
    }

    /** 生成ノート1件 */
    public static class GenNote {
        public double beat, len;
        public int midi;
        public String lyric = "あ";
        public GenNote(double beat, double len, int midi, String lyric) {
            this.beat = beat; this.len = len;
            this.midi = midi; this.lyric = lyric;
        }
    }

    /** 検証済み応答 */
    public static class Result {
        public String reply = "";
        public final List<GenNote> notes = new ArrayList<GenNote>();
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    static String num(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v)
                                  : String.valueOf(v);
    }

    /**
     * リクエストJSONを作る。履歴は直近 MAX_MESSAGES 件まで、
     * 各テキストは MAX_MESSAGE_CHARS 字まで、現在ノートは
     * MAX_CURRENT_NOTES 件までに切り詰める。
     */
    public static String buildRequestJson(List<Message> messages,
            double bpm, int beatsPerBar, List<GenNote> currentNotes) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"messages\":[");
        int from = Math.max(0, messages.size() - MAX_MESSAGES);
        for (int i = from; i < messages.size(); i++) {
            Message m = messages.get(i);
            if (i > from) sb.append(',');
            String role = "model".equals(m.role) ? "model" : "user";
            String text = m.text == null ? "" : m.text;
            if (text.length() > MAX_MESSAGE_CHARS)
                text = text.substring(0, MAX_MESSAGE_CHARS);
            sb.append("{\"role\":\"").append(role)
              .append("\",\"text\":\"").append(esc(text)).append("\"}");
        }
        double b = Double.isNaN(bpm) || Double.isInfinite(bpm) ? 120 : bpm;
        b = Math.max(30, Math.min(300, b));
        int bpb = Math.max(2, Math.min(8, beatsPerBar));
        sb.append("],\"bpm\":").append(num(b))
          .append(",\"beats_per_bar\":").append(bpb)
          .append(",\"current_notes\":[");
        int n = currentNotes == null ? 0
            : Math.min(currentNotes.size(), MAX_CURRENT_NOTES);
        for (int i = 0; i < n; i++) {
            GenNote g = currentNotes.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"beat\":").append(num(g.beat))
              .append(",\"len\":").append(num(g.len))
              .append(",\"midi\":").append(g.midi)
              .append(",\"lyric\":\"").append(esc(g.lyric)).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    static boolean hasControl(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
            // サロゲート単独・双方向制御文字も弾く
            if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c)
                        && i + 1 < s.length()
                        && Character.isLowSurrogate(s.charAt(i + 1))) {
                    i++;
                } else return true;
            }
            if ((c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069)) return true;
        }
        return false;
    }

    static String sanitizeReply(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < MAX_REPLY_CHARS; i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\t') sb.append(c);
            else if (c < 0x20 || c == 0x7F) continue;
            else if ((c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069)) continue;
            else sb.append(c);
        }
        return sb.toString().trim();
    }

    static double finiteNum(Object o) throws IOException {
        if (!(o instanceof Number)) throw new IOException("数値ではありません");
        double v = ((Number) o).doubleValue();
        if (Double.isNaN(v) || Double.isInfinite(v))
            throw new IOException("数値が不正です");
        return v;
    }

    /**
     * サーバー応答を検証して返す。不正なら IOException。
     * ノート数・音域・長さ・重なりを厳密に見る。
     */
    public static Result parseResponse(String json) throws IOException {
        Object root = new Sde.JsonParser(json).parse();
        if (!(root instanceof Map))
            throw new IOException("応答の形式が不正です");
        Map<?, ?> map = (Map<?, ?>) root;
        Result r = new Result();
        Object reply = map.get("reply");
        r.reply = sanitizeReply(reply instanceof String ? (String) reply : "");
        Object notesObj = map.get("notes");
        if (!(notesObj instanceof List))
            throw new IOException("生成ノートがありません");
        List<?> list = (List<?>) notesObj;
        if (list.isEmpty() || list.size() > MAX_GENERATED_NOTES)
            throw new IOException("生成ノート数が不正です");
        double prevEnd = -1;
        for (Object o : list) {
            if (!(o instanceof Map))
                throw new IOException("生成ノートの形式が不正です");
            Map<?, ?> nm = (Map<?, ?>) o;
            double beat = finiteNum(nm.get("beat"));
            double len = finiteNum(nm.get("len"));
            double midiD = finiteNum(nm.get("midi"));
            Object lyricObj = nm.get("lyric");
            if (!(lyricObj instanceof String))
                throw new IOException("歌詞がありません");
            String lyric = ((String) lyricObj).trim();
            if (beat < 0 || beat > 256)
                throw new IOException("ノート位置が範囲外です");
            if (len < 0.125 || len > 8)
                throw new IOException("ノート長が範囲外です");
            if (midiD != Math.floor(midiD) || midiD < 36 || midiD > 96)
                throw new IOException("音程が範囲外です");
            if (lyric.isEmpty() || lyric.length() > MAX_LYRIC_CHARS
                    || hasControl(lyric))
                throw new IOException("歌詞が不正です");
            if (beat < prevEnd - 1e-9)
                throw new IOException("ノートが重なっています");
            prevEnd = beat + len;
            r.notes.add(new GenNote(beat, len, (int) midiD, lyric));
        }
        return r;
    }
}
