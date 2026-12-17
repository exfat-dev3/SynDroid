package jp.kurowa.syndroid;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * LiSyn エンジン: LineSynth の Fave 実装（元は delta-kimigatame/tsuru の Fave, MIT）
 * を Java へ移植したもの。frq/YIN ピッチ解析 → OLA 伸縮 → FFT フォルマント
 * フィルタ → 振幅補正 → ピークコンプレッサ。Android 依存なし。
 */
public class FaveEngine {
    public static final int SR = 44100;
    static final int SPAN = 256, INPUT_F0_SPAN = 256, AMP_STEP = 256;
    static final double FALLBACK_F0 = 55, INT16_SCALE = 32768;
    static final int FFT_STRIDE = 512, FFT_SIZE = 1024;
    static final int OLA_FADE_FRAMES = 64, OLA_MAX_GHOSTS = 4;
    static final double OLA_JUMP_TOLERANCE = 1e-3;
    // OLA読み出し位置の前倒し補正（サンプル）。読み出しペア（現在位置と
    // 1周期前）の混合＋ゴーストクロスフェード＋フォルマント包絡の平滑化で
    // 母音の頭が約2ms遅れて現れるため、読み出しを80サンプル進めて
    // タイミングを合わせる（合成VCVでの実測: 平均+2.2ms→-0.2ms）。
    static final double OLA_ADVANCE = 80;

    public interface F0Curve { double at(double sec); }

    public static class Frq {
        public double[] frq, amp;
        public double avg;
        public Frq(double[] f, double[] a, double av) { frq=f; amp=a; avg=av; }
    }

    static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }
    static int clampI(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    // ---- 自然三次スプライン（tsuru interp.ts 移植） ----
    static class CubicSpline {
        double[] a, b, c, d, data;
        CubicSpline(double[] data) {
            this.data = data;
            int n = data.length;
            if (n == 1) { a=new double[]{0}; b=new double[]{0}; c=new double[]{0}; d=new double[]{data[0]}; return; }
            double[] sd = secondDerivatives(data);
            a=new double[n-1]; b=new double[n-1]; c=new double[n-1]; d=new double[n-1];
            for (int i=0;i<n-1;i++) {
                a[i]=(sd[i+1]-sd[i])/6; b[i]=sd[i]/2;
                c[i]=data[i+1]-data[i]-(sd[i+1]+2*sd[i])/6; d[i]=data[i];
            }
        }
        double[] secondDerivatives(double[] data) {
            int n=data.length; double[] sd=new double[n];
            if (n==2) return sd;
            double[] diag=new double[n], up=new double[n], lo=new double[n], rhs=new double[n];
            for (int i=0;i<n;i++){diag[i]=4;up[i]=1;lo[i]=1;}
            diag[0]=1; diag[n-1]=1; up[0]=0; lo[n-1]=0;
            for (int i=1;i<n-1;i++) rhs[i]=6*(data[i+1]-2*data[i]+data[i-1]);
            for (int i=1;i<n-1;i++){double f=lo[i]/diag[i-1]; diag[i]-=f*up[i-1]; rhs[i]-=f*rhs[i-1];}
            for (int i=n-2;i>0;i--){double f=up[i]/diag[i+1]; rhs[i]-=f*rhs[i+1];}
            for (int i=0;i<n;i++) sd[i]=rhs[i]/diag[i];
            return sd;
        }
        double interpolate(double index) {
            int last=data.length-1;
            if (index<=0) return data[0];
            if (index>=last) return data[last];
            int i=(int)Math.floor(index); double o=index-i;
            return a[i]*o*o*o + b[i]*o*o + c[i]*o + d[i];
        }
    }

    // ---- FFT ----
    static void fftInPlace(double[] re, double[] im, boolean invert) {
        int n=re.length;
        for (int i=1,j=0;i<n;i++){
            int bit=n>>1;
            for (; (j&bit)!=0; bit>>=1) j^=bit;
            j^=bit;
            if (i<j){double t=re[i];re[i]=re[j];re[j]=t; t=im[i];im[i]=im[j];im[j]=t;}
        }
        for (int len=2;len<=n;len<<=1){
            double ang=2*Math.PI/len*(invert?1:-1);
            double wlenRe=Math.cos(ang), wlenIm=Math.sin(ang);
            for (int i=0;i<n;i+=len){
                double wRe=1,wIm=0;
                for (int j=0;j<len/2;j++){
                    double uRe=re[i+j],uIm=im[i+j];
                    double vRe=re[i+j+len/2]*wRe-im[i+j+len/2]*wIm;
                    double vIm=re[i+j+len/2]*wIm+im[i+j+len/2]*wRe;
                    re[i+j]=uRe+vRe; im[i+j]=uIm+vIm;
                    re[i+j+len/2]=uRe-vRe; im[i+j+len/2]=uIm-vIm;
                    double nr=wRe*wlenRe-wIm*wlenIm; wIm=wRe*wlenIm+wIm*wlenRe; wRe=nr;
                }
            }
        }
        if (invert) for (int i=0;i<n;i++){re[i]/=n; im[i]/=n;}
    }
    static double[] rfft(double[] input){
        double[] re=new double[FFT_SIZE], im=new double[FFT_SIZE];
        for (int i=0;i<FFT_SIZE && i<input.length;i++) re[i]=input[i];
        fftInPlace(re,im,false);
        double[] out=new double[2*(FFT_SIZE/2+1)];
        for (int i=0;i<=FFT_SIZE/2;i++){out[i*2]=re[i]; out[i*2+1]=im[i];}
        return out;
    }
    static double[] irfft(double[] spec){
        double[] re=new double[FFT_SIZE], im=new double[FFT_SIZE];
        for (int i=0;i<=FFT_SIZE/2;i++){re[i]=spec[i*2]; im[i]=spec[i*2+1];}
        for (int i=1;i<FFT_SIZE/2;i++){re[FFT_SIZE-i]=re[i]; im[FFT_SIZE-i]=-im[i];}
        fftInPlace(re,im,true);
        return re;
    }

    /** Catmull-Rom 三次補間でサンプルレート変換 */
    public static double[] resampleCubic(double[] data, int fromSr, int toSr){
        if (fromSr==toSr) return data.clone();
        int outLen=Math.max(1,(int)Math.round((double)data.length*toSr/fromSr));
        double[] out=new double[outLen];
        double ratio=(double)fromSr/toSr; int last=data.length-1;
        for (int i=0;i<outLen;i++){
            double pos=i*ratio; int idx=(int)Math.floor(pos); double f=pos-idx;
            double p0=data[clampI(idx-1,0,last)],p1=data[clampI(idx,0,last)],
                   p2=data[clampI(idx+1,0,last)],p3=data[clampI(idx+2,0,last)];
            out[i]=0.5*((2*p1)+(-p0+p2)*f+(2*p0-5*p1+4*p2-p3)*f*f+(-p0+3*p1-3*p2+p3)*f*f*f);
        }
        return out;
    }

    // ---- .frq ----
    public static Frq parseFrq(byte[] buf){
        if (buf==null||buf.length<40) return null;
        if (!(buf[0]=='F'&&buf[1]=='R'&&buf[2]=='E'&&buf[3]=='Q')) return null;
        ByteBuffer dv=ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int perSamples=(int)dv.getInt(8);
        if (perSamples<1||perSamples>8192) perSamples=256;
        double avg=dv.getDouble(12);
        int count=(int)dv.getInt(36);
        count=Math.min(count,(buf.length-40)/16);
        if (count<=0) return null;
        double[] frq=new double[count], amp=new double[count];
        for (int i=0;i<count;i++){frq[i]=dv.getDouble(40+16*i); amp[i]=dv.getDouble(40+16*i+8);}
        return new Frq(frq,amp,avg);
    }
    /** offsetMs から wavMs 分を切り出す（perSamples=256 前提で換算） */
    public static Frq sliceFrq(Frq f, double offsetMs, double wavMs){
        int off=(int)Math.floor(SR*offsetMs/256/1000);
        int len=(int)Math.ceil(SR*wavMs/256/1000)+1;
        off=clampI(off,0,Math.max(0,f.frq.length-1));
        int end=Math.min(f.frq.length,off+len);
        double[] frq=new double[Math.max(1,end-off)], amp=new double[frq.length];
        System.arraycopy(f.frq,off,frq,0,end-off);
        System.arraycopy(f.amp,off,amp,0,end-off);
        return new Frq(frq,amp,f.avg);
    }

    // ---- YIN（tsuru yin.ts 移植） ----
    static final int YIN_DEC=4, YIN_PER=256;
    static final double YIN_RATE=(double)SR/YIN_DEC, YIN_HOP=(double)YIN_PER/YIN_DEC;
    static final double YIN_MIN=55, YIN_MAX=880, YIN_TH=0.1;
    static double readSafe(double[] w,int i){ return (i<0||i>=w.length)?0:(Double.isFinite(w[i])?w[i]:0); }
    static double[] yinDownsample(double[] wav){
        int taps=63, half=taps/2;
        double[] kernel=new double[taps]; double cutoff=0.23, sum=0;
        for (int i=0;i<taps;i++){
            int n=i-half;
            double sinc=n==0?2*cutoff:Math.sin(2*Math.PI*cutoff*n)/(Math.PI*n);
            double win=0.54-0.46*Math.cos(2*Math.PI*i/(taps-1));
            kernel[i]=sinc*win; sum+=kernel[i];
        }
        for (int i=0;i<taps;i++) kernel[i]/=sum;
        int outLen=(int)Math.ceil((double)wav.length/YIN_DEC);
        double[] out=new double[outLen];
        for (int n=0;n<outLen;n++){
            int center=n*YIN_DEC; double s=0;
            for (int k=0;k<taps;k++) s+=readSafe(wav,center+k-half)*kernel[k];
            out[n]=s;
        }
        return out;
    }
    static double[] yinDiff(double[] wave,int start,int tauMax,int win){
        double[] diff=new double[tauMax+1];
        for (int tau=1;tau<=tauMax;tau++){
            double s=0;
            for (int j=0;j<win;j++){double d=readSafe(wave,start+j)-readSafe(wave,start+j+tau); s+=d*d;}
            diff[tau]=s;
        }
        return diff;
    }
    static double[] yinCmndf(double[] diff){
        double[] c=new double[diff.length]; c[0]=1; double cum=0;
        for (int tau=1;tau<diff.length;tau++){cum+=diff[tau]; c[tau]=cum>0?diff[tau]*tau/cum:1;}
        return c;
    }
    static int yinPickTau(double[] cmndf,int tauMin,int tauMax,double th){
        int best=tauMin; double bestV=Double.POSITIVE_INFINITY;
        for (int tau=tauMin;tau<=tauMax;tau++){
            double v=cmndf[tau];
            if (!Double.isFinite(v)) continue;
            if (v<bestV){bestV=v;best=tau;}
            if (v<th){
                double prev=tau-1>=0?cmndf[tau-1]:Double.POSITIVE_INFINITY;
                double next=tau+1<cmndf.length?cmndf[tau+1]:Double.POSITIVE_INFINITY;
                if (v<=prev&&v<=next) return tau;
            }
        }
        return best;
    }
    static double yinRefine(double[] v,int tau){
        if (tau<=1||tau>=v.length-1) return tau;
        double v1=v[tau-1],v2=v[tau],v3=v[tau+1];
        double denom=2*(v1-2*v2+v3);
        if (Math.abs(denom)<1e-12) return tau;
        double delta=(v1-v3)/denom;
        return Math.abs(delta)>1?tau:tau+delta;
    }
    static double nearestVoiced(double[] v,int idx,int dir){
        for (int i=idx+dir;i>=0&&i<v.length;i+=dir) if (v[i]>0&&Double.isFinite(v[i])) return v[i];
        return 0;
    }
    public static Frq analyzeYin(double[] wav){
        if (wav.length==0) return new Frq(new double[0],new double[0],0);
        double[] aw=yinDownsample(wav);
        int frames=(int)Math.ceil((double)wav.length/YIN_PER)+1;
        int tauMin=(int)Math.floor(YIN_RATE/YIN_MAX);
        int tauMax=(int)Math.ceil(YIN_RATE/YIN_MIN)+1;
        int win=Math.max(16,(int)Math.round(YIN_RATE/YIN_MIN*4));
        double[] f0=new double[frames], conf=new double[frames], cm=new double[frames];
        for (int fr=0;fr<frames;fr++){
            int start=(int)Math.round(fr*YIN_HOP);
            double[] cmndf=yinCmndf(yinDiff(aw,start,tauMax,win));
            int best=yinPickTau(cmndf,tauMin,tauMax,YIN_TH);
            double refined=yinRefine(cmndf,best);
            double raw=refined>0?YIN_RATE/refined:0;
            f0[fr]=(raw>=YIN_MIN&&raw<=YIN_MAX)?raw:0;
            cm[fr]=best<cmndf.length?cmndf[best]:1;
            conf[fr]=clamp(1-cm[fr],0,1);
        }
        double[] corr=f0.clone();
        for (int i=0;i<frames;i++){
            if (conf[i]<0.08||cm[i]>0.45||!(corr[i]>0)){corr[i]=0;continue;}
            double prev=nearestVoiced(corr,i,-1), next=nearestVoiced(corr,i,1);
            if (prev>0&&next>0){
                double med=Math.sqrt(prev*next), ratio=corr[i]/med;
                if (ratio>1.8&&ratio<2.2) corr[i]/=2;
                else if (ratio>0.45&&ratio<0.55) corr[i]*=2;
                if (Math.abs(Math.log(corr[i]/med))>0.35&&conf[i]<0.45) corr[i]=med;
            }
        }
        for (int i=0;i<frames;i++) if (!(corr[i]>=YIN_MIN&&corr[i]<=YIN_MAX)) corr[i]=0;
        double[] refined=corr.clone();
        for (int fr=0;fr<frames;fr++){
            double coarse=corr[fr];
            if (!(coarse>0)){refined[fr]=0;continue;}
            double tauR=YIN_RATE/coarse;
            int tauC=(int)Math.round(tauR);
            int radius=clampI((int)Math.round(tauR*0.2),2,24);
            int sTau=clampI(tauC-radius,tauMin,tauMax), eTau=clampI(tauC+radius,tauMin,tauMax);
            int win2=clampI((int)Math.round(4*tauR),48,800);
            int start=(int)Math.round(fr*YIN_HOP-(win2-1+tauR)/2);
            double[] diff=yinDiff(aw,start,eTau,win2);
            int best=sTau; double bestV=Double.POSITIVE_INFINITY,sum=0; int cnt=0;
            for (int tau=sTau;tau<=eTau;tau++){
                double v=diff[tau]; if(!Double.isFinite(v))continue;
                if (v<bestV){bestV=v;best=tau;} sum+=v;cnt++;
            }
            double mean=cnt>0?sum/cnt:Double.POSITIVE_INFINITY;
            if (!Double.isFinite(bestV)||bestV/mean>0.985){refined[fr]=coarse;continue;}
            double rt=yinRefine(diff,best);
            double nf=rt>0?YIN_RATE/rt:coarse;
            refined[fr]=(nf>=YIN_MIN&&nf<=YIN_MAX)?nf:coarse;
        }
        double[] amp=new double[frames];
        for (int i=0;i<frames;i++){
            int st=i*YIN_PER; if (st>=wav.length){amp[i]=0;continue;}
            int en=Math.min(st+YIN_PER,wav.length); double s=0;
            for (int j=st;j<en;j++) s+=Math.abs(wav[j]);
            amp[i]=s/Math.max(1,en-st)*INT16_SCALE;
        }
        double sum=0; int voiced=0;
        for (double v:refined) if (v>0){sum+=v;voiced++;}
        return new Frq(refined,amp,voiced>0?sum/voiced:0);
    }

    // ---- フラグ用周波数ゲイン ----
    static double breathGain(int bin,double B){
        double sB=clamp(B,0,100); if (sB==50) return 1;
        double rate=(sB-50)/50, freq=(double)bin/FFT_SIZE*SR;
        double lowW=Math.exp(-freq/500);
        double db=rate>0?-(3+9*lowW)*rate:-(3+9*(1-lowW))*(-rate);
        return Math.pow(10,db/20);
    }
    static double breathNoiseRatio(int bin,double B){
        double sB=clamp(B,0,100); if (sB<=50) return 0;
        double rate=(sB-50)/50, freq=(double)bin/FFT_SIZE*SR;
        double hw=1-Math.exp(-freq/1200);
        return rate*(0.005+0.22*hw*hw);
    }
    static double breathToneAtt(int bin,double B){
        double sB=clamp(B,0,100); if (sB<=50) return 1;
        double rate=(sB-50)/50, freq=(double)bin/FFT_SIZE*SR;
        double lowW=Math.exp(-freq/1800), rp=Math.pow(rate,1.35);
        double lowAtt=1-0.95*rp, highAtt=1-0.88*rp;
        return clamp(highAtt+(lowAtt-highAtt)*lowW,0.02,1);
    }
    static double openingGain(int bin,double O){
        if (O==0) return 1;
        double freq=(double)bin/FFT_SIZE*SR;
        return Math.pow(10,6*(clamp(O,-100,100)/100)*Math.exp(-freq/1000)/20);
    }
    static double tensionGain(int bin,double T){
        if (T==0) return 1;
        double freq=(double)bin/FFT_SIZE*SR, d=freq-1500;
        double w=Math.exp(-(d*d)/(2*500*500));
        return Math.pow(10,5*(clamp(T,-100,100)/100)*w/20);
    }
    static double brightnessGain(int bin,double b){
        if (b==0) return 1;
        double f=Math.max((double)bin/FFT_SIZE*SR,50);
        double norm=(Math.log(f)/Math.log(2)-Math.log(50)/Math.log(2))
                   /(Math.log(SR/2.0)/Math.log(2)-Math.log(50)/Math.log(2));
        return Math.pow(10,12*(clamp(b,-100,100)/100)*(2*norm-1)/20);
    }
    static double sharpGain(int bin,double S){
        if (S==0) return 1;
        double freq=(double)bin/FFT_SIZE*SR;
        return Math.pow(10,8*(clamp(S,-100,100)/100)*(1-Math.exp(-freq/1800))/20);
    }
    static double highCutGain(int bin,double H){
        double sH=clamp(H,0,100); if (sH==0) return 1;
        double pass=1-sH/100, freq=(double)bin/FFT_SIZE*SR;
        if (freq<=7500) return 1;
        if (freq>=8500) return pass;
        return 1+(pass-1)*(freq-7500)/1000;
    }
    static double[] warpEnvelope(double[] env,double ratio){
        double sr=clamp(ratio,0.25,4);
        if (Math.abs(sr-1)<1e-8) return env.clone();
        double[] out=new double[env.length]; int max=env.length-1;
        for (int i=0;i<env.length;i++){
            double src=clamp(i/sr,0,max);
            int l=(int)Math.floor(src), r=Math.min(max,l+1); double t=src-l;
            out[i]=env[l]*(1-t)+env[r]*t;
        }
        return out;
    }
    static double hashUnit(double seed){
        double x=Math.sin(seed*12.9898+78.233)*43758.5453;
        return x-Math.floor(x);
    }
    static double interpOutputF0(double[] out,double steps,int frame){
        int last=out.length-1;
        if (last<0) return FALLBACK_F0;
        double pos=Math.max(0,frame/steps);
        int i0=Math.min((int)Math.floor(pos),last), i1=Math.min(i0+1,last);
        if (i0==i1) return out[i0];
        double fa=out[i0], fb=out[i1], frac=pos-i0;
        if (fa>0&&fb>0) return Math.exp(Math.log(fa)*(1-frac)+Math.log(fb)*frac);
        return fa*(1-frac)+fb*frac;
    }

    // ---- OLA伸縮 ----
    static class Ghost{double p1,p2,w2,weight,decrement;}
    static class OlaState{
        boolean hasPrev=false,prevHasPoint2=false;
        double prevC1,prevC2,prevW2,prevStep=1;
        List<Ghost> ghosts=new ArrayList<Ghost>();
    }
    static double[] olaStretch(double[] data,double[] inputF0,double frqAvg,double[] outputF0,
            double f0Steps,int targetFrames,int inputFixed,int outputFixed,
            double velocityRate,double stretchRate,double modulation){
        int inputFrames=data.length;
        CubicSpline csi=new CubicSpline(data);
        double[] out=new double[targetFrames];
        OlaState st=new OlaState();
        boolean fixedOnly=outputFixed>=targetFrames;
        int fixedSections=Math.max(0,(int)Math.ceil((double)inputFixed/SPAN));
        double nextSpan=0;
        for (int span=0;span<fixedSections;span++){
            int spanStartIn=Math.min(inputFixed,span*SPAN);
            int spanEndIn=Math.min(inputFixed,(span+1)*SPAN);
            int start=(int)Math.ceil(spanStartIn*velocityRate);
            if (start>=targetFrames) break;
            int last=Math.min(targetFrames,Math.min(outputFixed,(int)Math.ceil(spanEndIn*velocityRate)));
            if (last<=start) continue;
            int spanLastIn=Math.min(inputFrames,spanEndIn);
            nextSpan=olaCore(data,out,true,velocityRate,nextSpan,start,last,0,0,spanLastIn,
                    inputF0,frqAvg,outputF0,f0Steps,modulation,csi,st);
        }
        if (fixedOnly) return out;
        int inStretch=inputFrames-inputFixed, outStretch=targetFrames-outputFixed;
        int sections=(int)Math.ceil((double)inStretch/SPAN);
        if (sections<=0) return out;
        for (int span=0;span<sections;span++){
            int spanStartIn=Math.min(inStretch,span*SPAN);
            int spanEndIn=Math.min(inStretch,(span+1)*SPAN);
            int start=outputFixed+(int)Math.ceil(spanStartIn*stretchRate);
            if (start>=targetFrames) break;
            int last=Math.min(targetFrames,outputFixed+(int)Math.ceil(spanEndIn*stretchRate));
            if (last<=start) continue;
            int spanLastIn=Math.min(inputFrames,inputFixed+spanEndIn);
            nextSpan=olaCore(data,out,false,stretchRate,nextSpan,start,last,inputFixed,outputFixed,
                    spanLastIn,inputF0,frqAvg,outputF0,f0Steps,modulation,csi,st);
        }
        return out;
    }
    static double olaCore(double[] data,double[] out,boolean fixed,double stretchRate,double nextSpan,
            int startFrame,int lastFrame,int inOffset,int outOffset,int lastIn,
            double[] inputF0,double frqAvg,double[] outputF0,double f0Steps,
            double modulation,CubicSpline csi,OlaState st){
        double sourcePos=nextSpan;
        double spanStartIn=inOffset+(startFrame-outOffset)/stretchRate;
        for (int now=startFrame;now<lastFrame;now++){
            double rateBase=inOffset+(now-outOffset)/stretchRate;
            int f0Idx=(int)Math.floor(rateBase/INPUT_F0_SPAN);
            double rawF0=(f0Idx>=0&&f0Idx<inputF0.length)?inputF0[f0Idx]:0;
            double inF0=(rawF0>0&&Double.isFinite(rawF0))?rawF0:(frqAvg>0?frqAvg:FALLBACK_F0);
            double f0Frames=SR/inF0;
            double interpOut=interpOutputF0(outputF0,f0Steps,now);
            double outF0=(modulation==0||!(frqAvg>0))?interpOut
                    :interpOut*Math.pow(inF0/frqAvg,modulation/100);
            double voicedStep=outF0/inF0;
            boolean unvoicedAtRate=fixed&&!(rawF0>0);
            // stepAt(pos): 固定区間の無声部は等速
            double prevPos=st.hasPrev?st.prevC1:sourcePos;
            int pfIdx=(int)Math.floor(Math.max(0,prevPos)/INPUT_F0_SPAN);
            double pf=(pfIdx>=0&&pfIdx<inputF0.length)?inputF0[pfIdx]:0;
            double sourceStep=(fixed&&(unvoicedAtRate||!(pf>0)))?1:voicedStep;
            if (now>startFrame) sourcePos+=sourceStep;
            double base=sourcePos;
            double idx1=base<lastIn?base:(base-f0Frames<rateBase?base-f0Frames:base-f0Frames*2);
            double idx2=base-f0Frames<lastIn-1?base-f0Frames:idx1-f0Frames;
            double over=idx1-(lastIn-1);
            double c1=(idx1>=lastIn-1&&idx2>=lastIn-1)?idx1-Math.ceil(over/f0Frames)*f0Frames
                    :(idx1>=lastIn-1?idx2:idx1);
            double c2=(idx1>=lastIn-1&&idx2>=lastIn-1)?c1-f0Frames:idx2;
            double r1=c1, r2=c2;
            if (r1<spanStartIn){
                double full=Math.ceil((spanStartIn-r1)/f0Frames);
                double shift=(r1+full*f0Frames<=lastIn-1)?full:full-1;
                if (shift>0){r1+=shift*f0Frames; r2+=shift*f0Frames;}
            }
            if (now==lastFrame-1) nextSpan=r1+sourceStep;
            double diff1=Math.abs(rateBase-idx1), diff2=Math.abs(rateBase-idx2);
            boolean has2=r2>=0&&r1!=r2&&(diff1+diff2)>0;
            double w2=has2?diff1/(diff1+diff2):0;
            if (st.hasPrev){
                double advance=now==startFrame?st.prevStep:sourceStep;
                double exp1=st.prevC1+advance, exp2=st.prevC2+advance;
                boolean jumped=Math.abs(r1-exp1)>OLA_JUMP_TOLERANCE||has2!=st.prevHasPoint2
                        ||(has2&&Math.abs(r2-exp2)>OLA_JUMP_TOLERANCE);
                if (jumped){
                    double gw=0; for (Ghost g:st.ghosts) gw+=g.weight;
                    double cur=1-gw;
                    if (cur>0){
                        int fade=Math.max(8,Math.min(OLA_FADE_FRAMES,(int)Math.round(f0Frames/2)));
                        Ghost g=new Ghost();
                        g.p1=exp1; g.p2=exp2; g.w2=st.prevHasPoint2?st.prevW2:0;
                        g.weight=cur; g.decrement=cur/fade;
                        st.ghosts.add(g);
                        if (st.ghosts.size()>OLA_MAX_GHOSTS){
                            int mi=0;
                            for (int i=1;i<st.ghosts.size();i++)
                                if (st.ghosts.get(i).weight<st.ghosts.get(mi).weight) mi=i;
                            st.ghosts.remove(mi);
                        }
                    }
                }
            }
            double gwSum=0,gVal=0;
            for (Ghost g:st.ghosts){gwSum+=g.weight; gVal+=g.weight*readPair(csi,g.p1+OLA_ADVANCE,g.p2+OLA_ADVANCE,g.w2);}
            out[now]=gVal+Math.max(0,1-gwSum)*readPair(csi,r1+OLA_ADVANCE,r2+OLA_ADVANCE,w2);
            List<Ghost> keep=new ArrayList<Ghost>();
            for (Ghost g:st.ghosts){
                g.weight-=g.decrement;
                if (g.weight<=1e-9) continue;
                int gi=(int)Math.floor(Math.max(0,g.p1)/INPUT_F0_SPAN);
                double gf=(gi>=0&&gi<inputF0.length)?inputF0[gi]:0;
                double gs=(fixed&&(unvoicedAtRate||!(gf>0)))?1:voicedStep;
                g.p1+=gs; g.p2+=gs; keep.add(g);
            }
            st.ghosts=keep;
            st.hasPrev=true; st.prevC1=r1; st.prevC2=r2;
            st.prevHasPoint2=has2; st.prevW2=w2; st.prevStep=sourceStep;
        }
        return nextSpan;
    }
    static double readPair(CubicSpline csi,double p1,double p2,double w2){
        double v1=csi.interpolate(p1);
        if (!(w2>0)||p2<0||!Double.isFinite(p2)) return v1;
        return v1*(1-w2)+csi.interpolate(p2)*w2;
    }

    // ---- FFTフォルマントフィルタ ----
    static double[] specEnvelope(double[] spec,double f0,double sFlag){
        int n=spec.length/2;
        double[] amp=new double[n];
        for (int i=0;i<n;i++) amp[i]=Math.hypot(spec[i*2],spec[i*2+1]);
        if (sFlag<=0) return amp;
        double spacing=f0/((double)SR/FFT_SIZE);
        int width=Math.max(3,(int)Math.round(spacing*1.7));
        double sigma=(width/Math.sqrt(12))*(sFlag/20);
        if (!(sigma>0)) return amp;
        int half=(int)Math.ceil(3*sigma);
        double[] weights=new double[2*half+1];
        for (int d=-half;d<=half;d++) weights[d+half]=Math.exp(-(d*d)/(2*sigma*sigma));
        double[] env=new double[n];
        for (int i=0;i<n;i++){
            double s=0,ws=0;
            for (int d=-half;d<=half;d++){
                int idx=i+d; if (idx<0||idx>=n) continue;
                double w=weights[d+half]; s+=amp[idx]*w; ws+=w;
            }
            env[i]=ws>0?s/ws:amp[i];
        }
        return env;
    }
    static double[] formantFilter(double[] input,double[] olaed,double[] inputF0,double frqAvg,
            double[] outputF0,double f0Steps,int inputFixed,int outputFixed,
            double velocityRate,double stretchRate,Params p){
        double[] acc=new double[olaed.length], winSum=new double[olaed.length];
        double[] window=new double[FFT_SIZE];
        for (int i=0;i<FFT_SIZE;i++) window[i]=0.5-0.5*Math.cos(2*Math.PI*i/FFT_SIZE);
        double warp=Math.pow(2,(-clamp(p.g,-100,100)/100)*0.5)*p.formantScale;
        int frameIndex=0;
        for (int start=-FFT_STRIDE;start<olaed.length;start+=FFT_STRIDE){
            int center=start+FFT_SIZE/2;
            int outF0Idx=clampI((int)Math.floor(center/f0Steps),0,Math.max(0,outputF0.length-1));
            double rate=center<outputFixed?velocityRate:stretchRate;
            double inCenter=center<outputFixed?center/rate:inputFixed+(center-outputFixed)/rate;
            int inF0Idx=(int)Math.floor(inCenter/INPUT_F0_SPAN);
            int inStart=(int)Math.floor(inCenter-FFT_SIZE/2);
            double[] winIn=new double[FFT_SIZE];
            for (int i=0;i<FFT_SIZE;i++){
                int idx=inStart+i;
                winIn[i]=((idx>=0&&idx<input.length)?input[idx]:0)*window[i];
            }
            double[] inSpec=rfft(winIn);
            double rawIn=(inF0Idx>=0&&inF0Idx<inputF0.length)?inputF0[inF0Idx]:0;
            double inF0=rawIn>0?rawIn:(frqAvg>0?frqAvg:FALLBACK_F0);
            double[] inEnv=specEnvelope(inSpec,inF0,p.s);
            double[] warped=warpEnvelope(inEnv,warp);
            double[] winOla=new double[FFT_SIZE];
            for (int i=0;i<FFT_SIZE;i++){
                int idx=start+i;
                winOla[i]=((idx>=0&&idx<olaed.length)?olaed[idx]:0)*window[i];
            }
            double[] olaSpec=rfft(winOla);
            double rawOut=outputF0.length>0?outputF0[outF0Idx]:0;
            double outF0=rawOut>0?rawOut:(frqAvg>0?frqAvg:FALLBACK_F0);
            double[] olaEnv=specEnvelope(olaSpec,outF0,p.s);
            double[] applied=new double[olaSpec.length];
            int envLen=Math.min(inEnv.length,Math.min(olaEnv.length,olaSpec.length/2));
            for (int i=0;i<envLen;i++){
                double baseGain=olaEnv[i]>0?warped[i]/olaEnv[i]:1;
                double gain=baseGain*openingGain(i,p.O)*tensionGain(i,p.T)*sharpGain(i,p.S)
                        *brightnessGain(i,p.b)*highCutGain(i,p.H)
                        *breathGain(i,p.B)*breathToneAtt(i,p.B);
                applied[i*2]=olaSpec[i*2]*gain;
                applied[i*2+1]=olaSpec[i*2+1]*gain;
                double noise=breathNoiseRatio(i,p.B);
                if (noise>0&&i!=0&&i!=FFT_SIZE/2){
                    double mag=Math.max(Math.max(inEnv[i],olaEnv[i]),1e-9)*noise;
                    double phase=2*Math.PI*hashUnit((frameIndex+1)*4099.0+i*131.0);
                    applied[i*2]+=mag*Math.cos(phase);
                    applied[i*2+1]+=mag*Math.sin(phase);
                }
            }
            applied[1]=0;
            if (FFT_SIZE+1<applied.length) applied[FFT_SIZE+1]=0;
            for (int i=0;i<applied.length;i++){
                if (!Double.isFinite(applied[i])) applied[i]=0;
                else applied[i]=clamp(applied[i],-1e6,1e6);
            }
            double[] frame=irfft(applied);
            for (int i=0;i<FFT_SIZE;i++){
                int pos=i+start;
                if (pos>=0&&pos<acc.length){acc[pos]+=frame[i]; winSum[pos]+=window[i];}
            }
            frameIndex++;
        }
        double[] out=new double[acc.length];
        for (int i=0;i<acc.length;i++) out[i]=winSum[i]>0?acc[i]/winSum[i]:0;
        return out;
    }

    // ---- 振幅補正・ピークコンプ ----
    static double interpAmp(double[] v,double pos){
        if (v.length==0) return 0;
        double c=Math.max(0,pos);
        int l=Math.min((int)Math.floor(c),v.length-1), r=Math.min(l+1,v.length-1);
        double f=c-Math.floor(c);
        return v[l]*(1-f)+v[r]*f;
    }
    static double[] ampCorrect(double[] out,double[] inputAmp,int inputFixed,int outputFixed,
            double velocityRate,double stretchRate){
        double[] norm=new double[inputAmp.length];
        for (int i=0;i<norm.length;i++) norm[i]=Double.isFinite(inputAmp[i])?inputAmp[i]/INT16_SCALE:0;
        List<Double> amps=new ArrayList<Double>();
        for (int i=0;i<out.length;i+=AMP_STEP){
            double s=0; int cnt=0, end=Math.min(i+AMP_STEP,out.length);
            for (int j=i;j<end;j++) if (Double.isFinite(out[j])){s+=Math.abs(out[j]);cnt++;}
            amps.add(cnt>0?s/cnt:0);
        }
        double[] outAmps=new double[amps.size()];
        for (int i=0;i<amps.size();i++) outAmps[i]=amps.get(i);
        double[] corrected=new double[out.length];
        for (int i=0;i<out.length;i++){
            double inFrame=i<outputFixed?i/velocityRate:inputFixed+(i-outputFixed)/stretchRate;
            double target=interpAmp(norm,inFrame/AMP_STEP);
            double cur=interpAmp(outAmps,(double)i/AMP_STEP);
            corrected[i]=out[i]*(cur>1e-8?target/cur:1);
        }
        return corrected;
    }
    static double[] peakCompress(double[] data,double P,double intensity){
        double peak=0;
        for (double v:data) if (Double.isFinite(v)) peak=Math.max(peak,Math.abs(v));
        double norm=peak>0?0.5/peak:1;
        double p=clamp(P,0,100)/100;
        double gain=(1-p+p*norm)*(intensity/100);
        double[] out=new double[data.length];
        for (int i=0;i<data.length;i++) out[i]=clamp((Double.isFinite(data[i])?data[i]:0)*gain,-1,1);
        return out;
    }

    /**
     * 1ノート分を合成する。input は oto の offset〜cutoff 区間（44100Hz）、
     * fixedMs は子音部、frq は同区間に切り出したもの（null なら YIN）。
     */
    public static double[] render(double[] input, Frq frq, Params p, double targetMs,
            double fixedMs, double bpm, F0Curve curve){
        p=p.copy(); p.clampAll();
        if (frq==null||p.forceYin) frq=analyzeYin(input);
        double safeBpm=bpm>0?bpm:120;
        int targetFrames=Math.max(1,(int)Math.floor(targetMs/1000*SR));
        double f0Steps=Math.min((60/safeBpm/480*5)*SR, SR*0.00025);
        double velocityRate=Math.pow(2,(100-p.velocity)/100);
        int inputFixed=Math.min(input.length,Math.max(0,(int)Math.round(fixedMs/1000*SR)));
        int outputFixed=(int)Math.ceil(inputFixed*velocityRate);
        int inStretch=input.length-inputFixed, outStretch=targetFrames-outputFixed;
        double stretchRate=inStretch>0?(double)outStretch/inStretch:1;
        double effStretch=stretchRate<1?1:stretchRate;
        int nF0=Math.max(1,(int)Math.ceil(targetFrames/f0Steps));
        double[] outputF0=new double[nF0];
        double f0StepMs=f0Steps/SR*1000;
        for (int i=0;i<nF0;i++){
            double f0=curve.at(i*f0Steps/SR)*Math.pow(2,p.t/1200);
            if (p.w>0) f0*=Math.pow(2,(2*(Math.sin(i*3*f0StepMs/2)*p.w))/100/12);
            outputF0[i]=f0;
        }
        double[] stretched=olaStretch(input,frq.frq,frq.avg,outputF0,f0Steps,targetFrames,
                inputFixed,outputFixed,velocityRate,effStretch,p.modulation);
        double[] filtered=p.noFormant?stretched
                :formantFilter(input,stretched,frq.frq,frq.avg,outputF0,f0Steps,
                        inputFixed,outputFixed,velocityRate,effStretch,p);
        double[] corrected=ampCorrect(filtered,frq.amp,inputFixed,outputFixed,velocityRate,effStretch);
        return peakCompress(corrected,p.P,p.intensity);
    }
}
