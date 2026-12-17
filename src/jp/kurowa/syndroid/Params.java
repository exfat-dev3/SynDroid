package jp.kurowa.syndroid;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** LiSyn (Fave) エンジンパラメータ。.sde の params とノートフラグの両方で使う。 */
public class Params {
    public double g = 0;        // ジェンダー（包絡ワープ）-100..100
    public double B = 50;       // 息っぽさ 0..100
    public double O = 0;        // 開口度 -100..100
    public double T = 0;        // 張り -100..100
    public double S = 0;        // 明瞭感 -100..100
    public double b = 0;        // 明るさ -100..100
    public double H = 0;        // 8kHz以上カット 0..100
    public double t = 0;        // 音高 cent -100..100
    public double P = 86;       // ピークコンプレッサ 0..100
    public double w = 0;        // グロウル 0..100
    public double s = 20;       // 包絡ぼかしσ 0..100
    public double velocity = 100;   // 子音速度 0..200
    public double modulation = 0;   // モジュレーション 0..200
    public double formantScale = 1.0; // フォルマント倍率 0.5..2.0（gに乗算）
    public double intensity = 100;  // 音量 0..200
    public boolean noFormant = false; // Nフラグ
    public boolean forceYin = false;  // Gフラグ

    public Params copy() {
        Params p = new Params();
        p.g=g; p.B=B; p.O=O; p.T=T; p.S=S; p.b=b; p.H=H; p.t=t; p.P=P; p.w=w; p.s=s;
        p.velocity=velocity; p.modulation=modulation; p.formantScale=formantScale;
        p.intensity=intensity; p.noFormant=noFormant; p.forceYin=forceYin;
        return p;
    }

    static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    public void clampAll() {
        g=clamp(g,-100,100); B=clamp(B,0,100); O=clamp(O,-100,100); T=clamp(T,-100,100);
        S=clamp(S,-100,100); b=clamp(b,-100,100); H=clamp(H,0,100); t=clamp(t,-100,100);
        P=clamp(P,0,100); w=clamp(w,0,100); s=clamp(s,0,100);
        velocity=clamp(velocity,0,200); modulation=clamp(modulation,0,200);
        formantScale=clamp(formantScale,0.5,2.0); intensity=clamp(intensity,0,200);
    }

    /** UTAU式フラグ文字列（例 "g-20B70H30"）を上書き適用したコピーを返す。 */
    public Params withFlags(String flags) {
        Params p = copy();
        if (flags == null || flags.trim().isEmpty()) return p;
        String rest = flags.replace("+", "");
        // 長い名前（Mo/Mt/MG/ME）を先に消費する
        rest = applyAlias(p, rest, "Mo", "O");
        rest = applyAlias(p, rest, "Mt", "T");
        rest = applyAlias(p, rest, "MG", "w");
        rest = applyAlias(p, rest, "ME", "S");
        if (rest.contains("G")) { p.forceYin = true; rest = rest.replace("G", ""); }
        if (rest.contains("N")) { p.noFormant = true; rest = rest.replace("N", ""); }
        String[] names = {"g","B","O","T","S","b","H","t","P","w","s"};
        for (String name : names) {
            Matcher m = Pattern.compile(Pattern.quote(name) + "(-?[0-9]+)").matcher(rest);
            if (m.find()) {
                double v = Double.parseDouble(m.group(1));
                setByName(p, name, v);
                rest = rest.substring(0, m.start()) + rest.substring(m.end());
            }
        }
        p.clampAll();
        return p;
    }

    private static String applyAlias(Params p, String rest, String alias, String target) {
        Matcher m = Pattern.compile(alias + "(-?[0-9]+)").matcher(rest);
        if (m.find()) {
            setByName(p, target, Double.parseDouble(m.group(1)));
            return rest.substring(0, m.start()) + rest.substring(m.end());
        }
        return rest;
    }

    static void setByName(Params p, String name, double v) {
        if (name.equals("g")) p.g=v; else if (name.equals("B")) p.B=v;
        else if (name.equals("O")) p.O=v; else if (name.equals("T")) p.T=v;
        else if (name.equals("S")) p.S=v; else if (name.equals("b")) p.b=v;
        else if (name.equals("H")) p.H=v; else if (name.equals("t")) p.t=v;
        else if (name.equals("P")) p.P=v; else if (name.equals("w")) p.w=v;
        else if (name.equals("s")) p.s=v;
    }
}
