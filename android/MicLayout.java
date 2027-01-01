package local.phonemic;

/** Native one-handed mobile Glacier Platinum layout shared by Android MicPanel and offline MicPreview. */
final class MicLayout {
    // 01 · Glacier Platinum — daylight native acoustic surface
    static final int BG_TOP=0xfff7f9fd, BG_BOT=0xffedf2f9, PAPER=BG_TOP;
    static final int INK=0xff0d121c, INK_2=0xff526074, MUTED=INK_2, INK_3=0xff7b889c;
    static final int HAIRLINE=0x140f172a, PILL_BG=0xd8ffffff, PILL_BORDER=0x180f172a;
    static final int CARD_BG_TOP=0xf0ffffff, CARD_BG_BOT=0xe2ffffff;
    static final int CARD_EDGE=0xfaffffff, CARD_BORDER=0x160f172a, CARD_RING=0xa6ffffff;
    static final int STOP_TOP=0xefffffff, STOP_BOT=0xe2f3f6fb, STOP_FG=0xff243042;
    static final int CUE_TOP=0xff1f2937, CUE_BOT=0xff0f172a, CUE_FG=0xfff8fafc;
    static final int AC_MAIN=0xff2563eb, AC_BRIGHT=0xff38bdf8, AC_DEEP=0xff1d4ed8;
    static final int OK_MAIN=0xff0ea572, OK_BRIGHT=0xff34d399, OK_DEEP=0xff059669;
    static final int STOP_MAIN=0xffe13d3d, WARN_MAIN=0xffb45309;
    static final int WHITE=0xffffffff, PAIR=AC_MAIN, GREEN=OK_MAIN, RED=STOP_MAIN;

    static final int FONT_REGULAR=0, FONT_BOLD=1, FONT_THIN=2, FONT_MONO=3, FONT_MONO_BOLD=4;

    interface Paint {
        void backdrop(float w,float h);
        void box(float x,float y,float w,float h,float r,int top,int bottom);
        void line(float x,float y,float xx,float yy,float width,int color);
        void fadeLine(float x,float y,float xx,float yy,float width,int color,float maxAlpha);
        void ring(float x,float y,float r,float width,int color);
        void fillCircle(float x,float y,float r,int top,int bottom);
        void arc(float x,float y,float r,float start,float sweep,float width,int color);
        void outline(float x,float y,float w,float h,float r,float width,int color);
        void radialGlow(float cx,float cy,float rx,float ry,int centerColor,int midColor);
        void waveBar(float cx,float midY,float halfH,float maxHalfH,float width,
                     int mainColor,int brightColor,float alpha);
        void polygon(float[] xs,float[] ys,int count,int color);
        void beginThumbButton(float cx,float cy,float press);
        void endThumbButton();
        void stopButton(Area b,boolean armed,float armProgress,boolean enabled);
        float measureText(String s,float size,int font);
        void text(String s,float x,float y,float size,float maxWidth,int color,int font,int align);
        void textBaseline(String s,float x,float baselineY,float size,float maxWidth,int color,int font,int align);
    }

    static final class Area {
        final float x,y,w,h,r;
        Area(float x,float y,float w,float h,float r) {this.x=x;this.y=y;this.w=w;this.h=h;this.r=r;}
        float mid() {return y+h/2f;}
    }

    /** Pure-Java update UI state rendered identically in Android MicPanel and offline MicPreview. */
    static final class UpdateUi {
        static final int STAGE_DOCK=0;
        static final int STAGE_CONFIRM=1;
        static final int STAGE_DOWNLOADING=2;
        static final int STAGE_ERROR=3;

        static final UpdateUi DEFAULT=new UpdateUi(STAGE_DOCK,"检查更新","","","暂不","立即更新",0f,false,false,false);

        final int stage;
        final String title,badge,detail,cancelText,actionText;
        final float progress;
        final boolean highlight,warning,busy;

        UpdateUi(int stage,String title,String badge,String detail,String cancelText,String actionText,
                 float progress,boolean highlight,boolean warning,boolean busy) {
            this.stage=stage;
            this.title=title==null?"":title;
            this.badge=badge==null?"":badge;
            this.detail=detail==null?"":detail;
            this.cancelText=cancelText==null?"":cancelText;
            this.actionText=actionText==null?"":actionText;
            this.progress=Math.max(0f,Math.min(1f,progress));
            this.highlight=highlight;
            this.warning=warning;
            this.busy=busy;
        }

        boolean isCard() {
            return stage==STAGE_CONFIRM || stage==STAGE_DOWNLOADING || stage==STAGE_ERROR;
        }

        static String formatSizeApprox(long bytes) {
            if (bytes<102400L) return String.format(java.util.Locale.US,"约 %d KB",Math.max(1L,(bytes+512L)/1024L));
            return String.format(java.util.Locale.US,"约 %.1f MB",bytes/1048576.0);
        }

        static String formatProgress(long downloaded,long total) {
            long safeTotal=Math.max(1L,total);
            long clamped=Math.max(0L,Math.min(downloaded,safeTotal));
            int pct=(int)((clamped*100L)/safeTotal);
            return String.format(java.util.Locale.US,"%d%% · %.2f / %.2f MB",
                pct,clamped/1048576.0,safeTotal/1048576.0);
        }

        static UpdateUi dock(String label,boolean highlight,boolean warning,boolean busy) {
            return new UpdateUi(STAGE_DOCK,label,"","","","",0f,highlight,warning,busy);
        }

        static UpdateUi confirm(String version,long sizeBytes,boolean cached) {
            return new UpdateUi(STAGE_CONFIRM,
                "最新版 "+version,
                cached?"已下载就绪":formatSizeApprox(sizeBytes),
                cached?"安装包已通过签名与证书校验，点击即可安装":"已通过 RSA 签名校验，确认后开始下载",
                "暂不","立即更新",0f,true,false,false);
        }

        static UpdateUi downloading(String version,long downloaded,long total,String hint,boolean verifying) {
            float p=verifying?1f:(total>0?Math.max(0f,Math.min(1f,downloaded/(float)total)):0f);
            String b=verifying?"100% · 校验中…":formatProgress(downloaded,total);
            return new UpdateUi(STAGE_DOWNLOADING,
                verifying?("校验新版 "+version):("正在下载新版 "+version),
                b,hint,"取消","",p,true,false,true);
        }

        static UpdateUi launching(String version) {
            return new UpdateUi(STAGE_DOWNLOADING,
                "下载完成，正在拉起安装",
                "100% · 已校验",
                "新版 "+version+" 已通过签名、证书与哈希校验",
                "","",1f,true,false,true);
        }

        static UpdateUi downloadError(String version,String title,String detail,String actionText) {
            return new UpdateUi(STAGE_ERROR,
                title,
                (version!=null && !version.isEmpty())?("新版 "+version):"更新异常",
                detail,"暂不",actionText,0f,false,true,false);
        }
    }

    final float w,h,scale,wScale,padX,wide,gap,cx,headY,barH,heroTop,heroBottom;
    final float stageTop,stageBot,btnCx,btnCy,btnR,capTitleY,capSubY,capTitleSize,capSubSize;
    final Area primary,secondary,update,updatePrimary,updateSecondary,dock;
    final boolean live,selected,expandedUpdate;
    private final float updateCardPadX,updateCardPadY,updateRow1H,updateGap1,updateRow2H,updateGap2,updateBtnH;

    // All coordinates are true logical dp (excluding system bars, applied by MicPanel via WindowInsets).
    static float minHeight(float fs) {
        return minHeight(fs,false);
    }

    static float minHeight(float fs,boolean expandedUpdateCard) {
        float s=Math.min(Math.max(fs,1f),1.6f);
        return expandedUpdateCard?(568f+112f*(s-1f)):(510f+126f*(s-1f));
    }

    private float sp(float baseSp,float maxFontScale) {
        return baseSp*wScale*Math.min(scale,maxFontScale);
    }

    MicLayout(float width,float height,float fontScale,boolean recording,boolean hasAddress) {
        this(width,height,fontScale,recording,hasAddress,false,false);
    }

    MicLayout(float width,float height,float fontScale,boolean recording,boolean hasAddress,
              boolean showUpdateCard,boolean updateDownloading) {
        scale=Math.min(1.6f,Math.max(1f,fontScale));
        live=recording;
        selected=hasAddress;
        expandedUpdate=!recording && showUpdateCard;
        w=width;
        h=Math.max(minHeight(scale,expandedUpdate),height);
        wScale=Math.min(1f,Math.max(0.84f,w/360f));
        padX=Math.max(16f,Math.min(24f,w*0.052f));
        wide=Math.min(w-2f*padX,448f);
        gap=(w-wide)/2f;
        cx=w/2f;
        float extra=scale-1f;
        boolean compact=h<620f;

        // Zone 1: Crisp native Android top bar + centered timecode / state
        float topPad=compact?12f:Math.min(22f,h*0.024f);
        barH=Math.max(32f,34f*wScale+6f*extra);
        headY=topPad+barH/2f;

        heroTop=headY+barH/2f+(compact?14f:Math.min(34f,h*0.036f));
        float clockRowH=Math.max(48f,56f*wScale+10f*extra);
        float heroSubGap=compact?8f:12f;
        float heroSubH=sp(15f,1.24f)*1.25f;
        heroBottom=heroTop+clockRowH+heroSubGap+heroSubH+6f;

        // Zone 3B: Bottom safe area (disconnect pill when live; low-frequency actions or update sheet when idle)
        float bottomPad=compact?14f:Math.min(26f,h*0.028f);
        updateCardPadX=16f*wScale;
        updateCardPadY=14f*wScale;
        updateRow1H=Math.max(24f,24f*wScale+5f*extra);
        updateGap1=8f;
        updateRow2H=Math.max(20f,20f*wScale+4f*extra);
        updateGap2=11f;
        updateBtnH=Math.max(46f,46f*wScale+5f*extra);

        float footH=expandedUpdate
            ?(updateCardPadY*2f+updateRow1H+updateGap1+updateRow2H+updateGap2+updateBtnH)
            :Math.max(48f,50f*wScale+6f*extra);
        float footY=h-bottomPad-footH;
        float dockR=expandedUpdate?22f:footH/2f;
        dock=new Area(gap,footY,wide,footH,dockR);

        if (live) {
            secondary=dock;
            update=new Area(0,0,1,1,0);
            updatePrimary=new Area(0,0,1,1,0);
            updateSecondary=new Area(0,0,1,1,0);
        } else if (expandedUpdate) {
            secondary=new Area(0,0,1,1,0);
            update=new Area(0,0,1,1,0);
            float innerW=wide-2f*updateCardPadX;
            float row3Y=footY+footH-updateCardPadY-updateBtnH;
            float uBtnR=14f;
            if (updateDownloading) {
                float cancelW=Math.min(innerW*0.36f,Math.max(76f,84f*wScale+14f*extra));
                updateSecondary=new Area(dock.x+dock.w-updateCardPadX-cancelW,row3Y,cancelW,updateBtnH,uBtnR);
                updatePrimary=new Area(0,0,1,1,0);
            } else {
                float btnGap=10f;
                float secW=(innerW-btnGap)*0.38f;
                float priW=innerW-btnGap-secW;
                updateSecondary=new Area(dock.x+updateCardPadX,row3Y,secW,updateBtnH,uBtnR);
                updatePrimary=new Area(dock.x+updateCardPadX+secW+btnGap,row3Y,priW,updateBtnH,uBtnR);
            }
        } else {
            updatePrimary=new Area(0,0,1,1,0);
            updateSecondary=new Area(0,0,1,1,0);
            if (hasAddress) {
                float midGap=12f;
                float halfW=(wide-midGap)/2f;
                secondary=new Area(gap,footY,halfW,footH,footH/2f);
                update=new Area(gap+halfW+midGap,footY,halfW,footH,footH/2f);
            } else {
                float uW=Math.min(wide*0.56f,Math.max(144f,156f*wScale+26f*extra));
                secondary=new Area(0,0,1,1,0);
                update=new Area(cx-uW/2f,footY,uW,footH,footH/2f);
            }
        }

        // Zone 3A: Lower-half one-handed primary thumb button (88 dp shutter circle + 20/14 sp caption)
        float thumbGapBottom=expandedUpdate?(compact?12f:16f):(compact?16f:Math.min(28f,h*0.032f));
        btnR=Math.max(33f,Math.min(45f,(expandedUpdate?36f:(compact?38f:44f))*wScale));
        float haloPad=9f;
        float capGap=compact?12f:16f;
        capTitleSize=sp(20f,1.22f);
        capSubSize=sp(14f,1.20f);
        float textGap=compact?5f:7f;
        float primaryH=haloPad+btnR*2f+capGap+capTitleSize+textGap+capSubSize+6f;
        float primaryW=Math.min(wide,Math.max(btnR*2f+80f,264f));
        float primaryY=footY-thumbGapBottom-primaryH;
        primary=new Area(cx-primaryW/2f,primaryY,primaryW,primaryH,28f);

        btnCx=cx;
        btnCy=primaryY+haloPad+btnR;
        capTitleY=btnCy+btnR+capGap+capTitleSize*0.50f;
        capSubY=capTitleY+capTitleSize*0.50f+textGap+capSubSize*0.50f;

        // Zone 2: Well-proportioned full-width open waveform band between hero & thumb zone
        stageTop=heroBottom+(compact?8f:Math.min(20f,h*0.022f));
        stageBot=primaryY-(compact?8f:Math.min(20f,h*0.022f));
    }

    static int alpha(int color,float opacity) {
        return (color&0xffffff) | (Math.round(255f*Math.max(0f,Math.min(opacity,1f)))<<24);
    }

    static int blendColor(int c0,int c1,float t) {
        float k=Math.max(0f,Math.min(1f,t));
        int a0=(c0>>>24)&0xff, r0=(c0>>>16)&0xff, g0=(c0>>>8)&0xff, b0=c0&0xff;
        int a1=(c1>>>24)&0xff, r1=(c1>>>16)&0xff, g1=(c1>>>8)&0xff, b1=c1&0xff;
        int a=Math.round(a0+(a1-a0)*k);
        int r=Math.round(r0+(r1-r0)*k);
        int g=Math.round(g0+(g1-g0)*k);
        int b=Math.round(b0+(b1-b0)*k);
        return (a<<24)|(r<<16)|(g<<8)|b;
    }

    /** True when the phone is in the persistent Emerald Green active voice-input state. */
    static boolean sent(MicState s) {return s.live() && s.voiceInputActive;}
    static boolean sending(MicState s) {return "正在请求电脑…".equals(s.result);}
    static boolean stoppedStandby(MicState s) {
        return !s.busy() && s.address!=null && ("已停止收音".equals(s.note) || s.lastElapsed>0);
    }

    static String title(MicState s) {
        if (s.live()) {
            if (s.voiceInputActive) return sending(s)?"正在结束输入…":"正在语音输入";
            if (sending(s)) return "正在请求电脑…";
            return "语音输入";
        }
        if (s.phase==MicState.Phase.STOPPING) return "正在停止";
        if (s.busy()) return "取消连接";
        return s.address==null?"扫码连接":"开始收音";
    }

    static String helper(MicState s) {
        if (!s.live()) {
            if (s.phase==MicState.Phase.STOPPING) return "正在释放麦克风与蓝牙连接";
            if (s.phase==MicState.Phase.WAITING) return "等待电脑端允许 · 轻点取消";
            if (s.busy()) return "正在建立连接 · 轻点取消";
            if (s.address==null) return "扫描电脑端二维码配对";
            if (stoppedStandby(s)) return "轻点一键重连上次电脑";
            return s.knownComputer()?"轻点一键连接上次电脑":"连接成功后将记住这台电脑";
        }
        if (s.voiceInputActive) {
            if (sending(s)) return "正在通知电脑结束语音输入";
            if (!s.result.isEmpty()) return s.result;
            return "轻点结束输入 · 长按仅复位";
        }
        if (sending(s)) return "即将唤醒电脑语音输入";
        if (!s.result.isEmpty() && !"已复位状态".equals(s.result) && !s.result.startsWith("静音 15 秒")) return s.result;
        switch(s.mode) {
            case 'R': return "轻点开始说话 · 电脑快捷键同步";
            case 'N': return "请先在电脑端设置语音快捷键";
            case 'L': return "旧版电脑仅支持收音，请更新";
            default: return "正在等待电脑就绪";
        }
    }

    static String stopLabel(MicState s,boolean confirm) {
        return s.live()?(confirm?"再点确认停止":"停止收音"):"重新扫码";
    }

    static String status(MicState s,boolean notice) {
        return notice?"可切换应用或锁屏":"仅前台收音，离开页面将停止";
    }

    private static String formatMainClock(long ms) {
        long secs=Math.max(0L,ms/1000L);
        long mins=secs/60L, rem=secs%60L;
        return (mins<10?"0":"")+mins+":"+(rem<10?"0":"")+rem;
    }

    private static String formatTenth(long ms) {
        long t=(Math.max(0L,ms)%1000L)/100L;
        return "."+t;
    }

    private void drawTopBar(Paint p,MicState s,float voiceBlend,float phaseTime) {
        float leftX=gap;
        float rightX=gap+wide;

        String pillLabel=s.live()?(s.input!=MicState.Input.NORMAL?"已连接电脑":
            s.voiceInputActive?"语音输入中":"正在传声 · 电脑")
            :s.phase==MicState.Phase.STOPPING?"正在停止"
            :s.busy()?"连接中 · 电脑"
            :s.address!=null?("已配对 · "+s.address.substring(12)):"未连接电脑";

        float pillH=barH;
        float pillSize=sp(14f,1.22f);
        float dotR=Math.max(3.6f,4.0f*wScale);
        float padL=12f*wScale;
        float dotGap=8f*wScale;
        float padR=14f*wScale;
        float textW=p.measureText(pillLabel,pillSize,FONT_BOLD);
        float maxPillW=wide*0.64f;
        float pillW=Math.min(maxPillW,padL+dotR*2f+dotGap+textW+padR);
        float pillY=headY-pillH/2f;

        p.box(leftX,pillY,pillW,pillH,pillH/2f,PILL_BG,PILL_BG);
        p.outline(leftX,pillY,pillW,pillH,pillH/2f,1.0f,
            s.live()&&voiceBlend>0.05f?blendColor(PILL_BORDER,alpha(OK_MAIN,0.36f),voiceBlend):PILL_BORDER);

        int dotColor=s.live()?blendColor(AC_MAIN,OK_MAIN,voiceBlend)
            :s.busy()?AC_MAIN
            :(s.address!=null && !stoppedStandby(s))?AC_MAIN:INK_3;
        float dotCx=leftX+padL+dotR;
        if (s.live() || (s.busy() && s.phase!=MicState.Phase.STOPPING)) {
            float cycle=(phaseTime%2.2f)/2.2f;
            p.ring(dotCx,headY,dotR*(0.95f+1.65f*cycle),1.4f,alpha(dotColor,(1f-cycle)*0.46f));
        }
        p.fillCircle(dotCx,headY,dotR,dotColor,dotColor);

        float textX=dotCx+dotR+dotGap;
        float textMaxW=Math.max(32f,leftX+pillW-textX-padR+2f);
        p.text(pillLabel,textX,headY,pillSize,textMaxW,
            s.live()&&s.voiceInputActive?OK_MAIN:INK,FONT_BOLD,-1);

        String version=s.version==null || s.version.isEmpty()?"版本未知":"v"+s.version;
        float metaSize=sp(13f,1.14f);
        float metaMaxW=Math.max(44f,rightX-(leftX+pillW)-12f);
        if (s.live()) {
            p.text(s.transport(),rightX,headY-9f,metaSize,metaMaxW,INK_2,FONT_BOLD,1);
            p.text(version,rightX,headY+9f,sp(12.5f,1.16f),metaMaxW,INK_2,FONT_MONO,1);
        } else {
            p.text("PhoneMic "+version,rightX,headY,metaSize,metaMaxW,INK_2,FONT_BOLD,1);
        }
    }

    private void drawHero(Paint p,MicState s,long elapsed,boolean notifications,float voiceBlend) {
        boolean isVoice=sent(s);
        boolean isPaused=stoppedStandby(s);
        float extra=scale-1f;
        float clockRowH=Math.max(48f,56f*wScale+10f*extra);
        float subSize=sp(15f,1.24f);
        float heroSubGap=h<620f?8f:12f;
        float subY=heroTop+clockRowH+heroSubGap+subSize*0.50f;

        if (s.live() || isPaused) {
            long displayMs=s.live()?elapsed:s.lastElapsed;
            String mainStr=formatMainClock(displayMs);
            String tenthStr=formatTenth(displayMs);
            float clockSize=sp(56f,1.18f);
            float tenthSize=sp(24f,1.18f);
            float gapDot=3f*wScale;
            float rawMainW=p.measureText(mainStr,clockSize,FONT_THIN);
            float tenthW=p.measureText(tenthStr,tenthSize,FONT_THIN);
            float maxTotalW=wide*0.92f;
            if (rawMainW+gapDot+tenthW>maxTotalW) {
                float factor=maxTotalW/Math.max(1f,rawMainW+gapDot+tenthW);
                clockSize*=factor;
                tenthSize*=factor;
                rawMainW*=factor;
                tenthW*=factor;
            }
            // Shared exact typographic baseline for 01:26 and .4!
            float baselineY=heroTop+clockRowH*0.80f;
            float startX=cx-(rawMainW+gapDot+tenthW)/2f;
            int clockInk=s.live()?INK:INK_3;
            p.textBaseline(mainStr,startX,baselineY,clockSize,rawMainW+4f,clockInk,FONT_THIN,-1);
            p.textBaseline(tenthStr,startX+rawMainW+gapDot,baselineY,tenthSize,tenthW+4f,INK_3,FONT_THIN,-1);

            String sub;
            int subColor=INK_2;
            int subFont=FONT_REGULAR;
            if (s.live()) {
                if (s.input!=MicState.Input.NORMAL) {
                    sub=s.inputHint();
                    subColor=s.input==MicState.Input.ZERO?INK_2:WARN_MAIN;
                    subFont=FONT_BOLD;
                } else if (!notifications) {
                    sub=status(s,false);
                    subColor=WARN_MAIN;
                    subFont=FONT_BOLD;
                } else if (isVoice) {
                    // Concise & non-repetitive (top pill & thumb button already show 语音输入中)
                    sub="静音 15 秒后归蓝，继续传声";
                    subColor=OK_MAIN;
                    subFont=FONT_BOLD;
                } else if (s.mode=='N') {
                    sub="麦克风已开启 · 电脑未设语音快捷键";
                } else {
                    sub="麦克风已开启 · 安静时也传声";
                }
            } else {
                if (!s.note.isEmpty() && !"已停止收音".equals(s.note)) {
                    sub=s.note;
                    subColor=AC_MAIN;
                    subFont=FONT_BOLD;
                } else {
                    sub="已停止收音 · 轻点下方一键重连";
                }
            }
            p.text(sub,cx,subY,subSize,wide,subColor,subFont,0);
        } else {
            String headline=s.phase==MicState.Phase.WAITING?"等待电脑允许"
                :s.phase==MicState.Phase.STOPPING?"正在停止收音"
                :s.busy()?"正在连接电脑"
                :s.address==null?"连接电脑麦克风"
                :s.knownComputer()?"上次的电脑已就绪":"准备开始收音";
            float headSize=sp(26f,1.22f);
            p.text(headline,cx,heroTop+clockRowH*0.54f,headSize,wide,INK,FONT_BOLD,0);

            String sub=s.phase==MicState.Phase.WAITING?"请在电脑端点击「允许接收」"
                :s.phase==MicState.Phase.STOPPING?"正在释放麦克风与蓝牙连接"
                :s.busy()?(!s.background?status(s,false):"请核对两端的蓝牙配对码")
                :s.address==null?"打开电脑端 PhoneMic 扫描二维码"
                :(!s.note.isEmpty() && !"已停止收音".equals(s.note))?s.note
                :("电脑蓝牙尾号 "+s.address.substring(12)+" · 轻点下方开始");
            int subColor=(s.busy() && !s.background && s.phase!=MicState.Phase.STOPPING)?WARN_MAIN
                :(!s.note.isEmpty() && !"已停止收音".equals(s.note))?AC_MAIN:INK_2;
            int subFont=(subColor!=INK_2)?FONT_BOLD:FONT_REGULAR;
            p.text(sub,cx,subY,subSize,wide,subColor,subFont,0);
        }
    }

    private void drawPairingArtwork(Paint p,float y,float h) {
        float midX=cx, midY=y+h*0.48f;
        float k=Math.min(wide/82f,h/54f);
        k=Math.min(k,4.2f);
        p.radialGlow(midX,midY,36f*k,24f*k,alpha(AC_MAIN,0.085f),alpha(AC_BRIGHT,0.025f));

        float sw=Math.max(1.8f,0.52f*k);
        float mx=midX-25f*k, my=midY-13.5f*k, mw=36f*k, mh=23f*k;
        p.box(mx,my+1.5f,mw,mh,3.4f*k,0x0e0f172a,0x040f172a);
        p.box(mx,my,mw,mh,3.4f*k,0xffffffff,0xfff1f5fb);
        p.outline(mx,my,mw,mh,3.4f*k,sw,alpha(INK,0.18f));
        p.line(mx+mw*0.5f,my+mh,mx+mw*0.5f,my+mh+4.8f*k,sw*1.15f,alpha(INK,0.24f));
        p.line(mx+mw*0.30f,my+mh+5.2f*k,mx+mw*0.70f,my+mh+5.2f*k,sw*1.15f,alpha(INK,0.24f));
        float qx=mx+mw*0.5f-5.8f*k, qy=my+mh*0.5f-5.8f*k, qs=11.6f*k;
        p.outline(qx,qy,4.6f*k,4.6f*k,1.0f*k,sw,AC_MAIN);
        p.outline(qx+qs-4.6f*k,qy,4.6f*k,4.6f*k,1.0f*k,sw,AC_MAIN);
        p.outline(qx,qy+qs-4.6f*k,4.6f*k,4.6f*k,1.0f*k,sw,AC_MAIN);
        p.box(qx+qs-4.3f*k,qy+qs-4.3f*k,4.0f*k,4.0f*k,0.9f*k,AC_BRIGHT,AC_MAIN);

        float px=midX+13.5f*k, py=midY-7.5f*k, pw=13.5f*k, ph=23f*k;
        p.box(px,py+1.8f,pw,ph,3.4f*k,0x180f172a,0x040f172a);
        p.box(px,py,pw,ph,3.4f*k,CUE_TOP,CUE_BOT);
        p.outline(px,py,pw,ph,3.4f*k,1.0f,0x38ffffff);
        float bx=px+pw*0.5f, by=py+ph*0.48f;
        p.line(bx-2.6f*k,by-1.8f*k,bx-2.6f*k,by+1.8f*k,sw*0.95f,AC_BRIGHT);
        p.line(bx,by-4.0f*k,bx,by+4.0f*k,sw*0.95f,WHITE);
        p.line(bx+2.6f*k,by-1.8f*k,bx+2.6f*k,by+1.8f*k,sw*0.95f,AC_BRIGHT);

        p.arc(px-1.4f*k,py+7.4f*k,5.2f*k,135,90,sw,alpha(AC_MAIN,0.58f));
        p.arc(px-1.4f*k,py+7.4f*k,8.4f*k,140,80,sw*0.85f,alpha(AC_BRIGHT,0.46f));
    }

    private void drawToastPill(Paint p,float cx,float bottomY,float maxW,String msg,int fg,int bg,int border) {
        float size=sp(13.5f,1.18f);
        float textW=p.measureText(msg,size,FONT_BOLD);
        float padX=14f*wScale;
        float pillH=Math.max(28f,size+12f);
        float pillW=Math.min(maxW,textW+padX*2f);
        float px=cx-pillW/2f;
        float py=bottomY-pillH;
        p.box(px,py,pillW,pillH,pillH/2f,bg,bg);
        p.outline(px,py,pillW,pillH,pillH/2f,1.0f,border);
        p.text(msg,cx,py+pillH/2f,size,pillW-padX*1.4f,fg,FONT_BOLD,0);
    }

    /** Edge-to-edge open acoustic waveform strip: newest grows on right, history scrolls smoothly left. */
    private void drawOpenWaveStage(Paint p,MicState s,float energy,float phaseTime,float echo,
                                   float voiceBlend,float scrollFrac) {
        float y=stageTop;
        float h=Math.max(68f,stageBot-stageTop);
        if (s.address==null && !s.busy()) {
            drawPairingArtwork(p,y,h);
            return;
        }

        boolean isLive=s.live();
        boolean isBusy=s.busy() && !isLive;
        boolean fresh=isLive && s.hasFreshMeter();
        int headMain=blendColor(AC_MAIN,OK_MAIN,voiceBlend);
        int headBright=blendColor(AC_BRIGHT,OK_BRIGHT,voiceBlend);

        // Keep waveform band taut & proportional (no awkward oversized vertical canyon!)
        float bandH=Math.min(h,Math.max(112f,Math.min(236f,h*0.88f)));
        float bandTop=y+(h-bandH)*0.48f;
        float bandBot=bandTop+bandH;
        float midY=bandTop+bandH*0.47f;

        if (isLive && voiceBlend>0.02f) {
            p.radialGlow(cx,midY,w*0.58f,bandH*0.64f,
                alpha(OK_BRIGHT,0.13f*voiceBlend),alpha(OK_MAIN,0.035f*voiceBlend));
        }
        p.fadeLine(0f,bandTop,w,bandTop,1.0f,isLive&&voiceBlend>0.2f?OK_MAIN:INK,
            isLive&&voiceBlend>0.2f?0.13f*voiceBlend:0.06f);
        p.fadeLine(0f,bandBot,w,bandBot,1.0f,isLive&&voiceBlend>0.2f?OK_MAIN:INK,
            isLive&&voiceBlend>0.2f?0.13f*voiceBlend:0.06f);

        // Wide open horizontal runway (~91% of screen width!)
        float waveLeft=Math.max(12f,w*0.036f);
        float waveRight=w-Math.max(18f,w*0.052f);
        float waveW=Math.max(60f,waveRight-waveLeft);
        float maxBarH=Math.min(bandH*0.40f,84f);

        // Crisp horizontal center zero-axis
        p.fadeLine(waveLeft,midY,waveRight+4f,midY,1.0f,INK,0.08f);


        if (isLive || isBusy) {
            float eGlow=isLive?0.24f+energy*0.65f:0.22f;
            float gx=waveRight-waveW*0.06f;
            p.radialGlow(gx,midY,waveW*(0.24f+eGlow*0.14f),maxBarH*(1.12f+eGlow*0.36f),
                alpha(headMain,0.12f+voiceBlend*0.05f),alpha(headBright,0.04f+voiceBlend*0.02f));
        }

        // 56 crisp rounded timeline bars (oldest left -> newest right)
        int n=MicState.WAVE_HISTORY;
        float pitch=waveW/(float)(n-1);
        float barW=Math.max(2.2f,Math.min(3.5f,pitch*0.56f));
        float clampedScroll=Math.max(0f,Math.min(1f,scrollFrac));

        for (int i=0;i<n;i++) {
            float bx=waveRight-((n-1-i)+clampedScroll)*pitch;
            if (bx<waveLeft-barW*0.5f || bx>waveRight+barW*0.5f) continue;
            float t=Math.max(0f,Math.min(1f,(bx-waveLeft)/waveW));
            float lf=t<0.24f?(t/0.24f):1f;
            float leftFade=lf*lf*(3f-2f*lf);

            float amp;
            int barMain,barBright;
            if (isLive) {
                amp=fresh?s.waveHistory[i]:0f;
                boolean barGreen=s.waveMode[i]==1;
                barMain=barGreen?OK_MAIN:AC_MAIN;
                barBright=barGreen?OK_BRIGHT:AC_BRIGHT;
            } else if (isBusy) {
                double wave=Math.sin(t*7.5-phaseTime*3.6);
                amp=wave>0.2?(float)((wave-0.2)*0.16):0f;
                barMain=AC_MAIN;
                barBright=AC_BRIGHT;
            } else {
                amp=0f;
                barMain=AC_MAIN;
                barBright=AC_BRIGHT;
            }

            if (amp<=0f) {
                float dotH=Math.max(1.25f,barW*0.48f);
                float dotA=leftFade*(isLive?0.26f:(isBusy?0.24f:0.16f));
                p.waveBar(bx,midY,dotH,maxBarH,barW,barMain,barBright,dotA);
            } else {
                // Position and colour can animate. Height is only the measured level.
                float halfH=Math.max(barW*0.75f,amp*maxBarH);
                float barA=leftFade*Math.min(1f,0.52f+0.42f*amp+0.08f*t);
                p.waveBar(bx,midY,halfH,maxBarH,barW,barMain,barBright,barA);
            }
        }

        // Right-edge live acoustic writing head (声纹笔尖)
        if (isLive) {
            float penX=waveRight+Math.min(3.5f,barW*1.05f);
            float guideH=Math.max(14f,maxBarH*(0.64f+energy*0.30f));
            p.line(penX,midY-guideH,penX,midY+guideH,1.4f,alpha(headMain,0.32f));
            float beadR=Math.max(2.6f,3.0f*wScale);
            p.radialGlow(penX,midY,beadR*5.0f,beadR*5.0f,
                alpha(headBright,0.46f),alpha(headMain,0.06f));
            p.fillCircle(penX,midY,beadR,headBright,headMain);

            // Crisp legible 12.5 sp dB readout tucked neatly at bottom-right of waveform band
            if (bandH>=96f) {
                String dbStr=!fresh?"— dBFS":s.peak<=0?"−∞ dBFS":s.db()+" dBFS";
                float dbSize=sp(12.5f,1.15f);
                p.text(dbStr,waveRight,bandBot-Math.max(11f,dbSize*0.85f),dbSize,96f,INK_3,FONT_MONO,1);
            }
        }

        // Transient confirmation after a voice-input reset.
        if (isLive && !s.voiceInputActive && !s.result.isEmpty() && !sending(s) && bandH>=88f) {
            drawToastPill(p,cx,bandBot-(bandH>=96f?24f:8f),wide*0.86f,s.result,
                AC_MAIN,0xf2ffffff,alpha(AC_MAIN,0.30f));
        }

        if (echo>0f && echo<1f) {
            float ease=1f-(1f-echo)*(1f-echo)*(1f-echo);
            float rx=waveW*(0.06f+ease*0.42f);
            float ry=maxBarH*(0.15f+ease*0.92f);
            p.outline(cx-rx,midY-ry,rx*2f,ry*2f,ry,1.3f,alpha(headMain,(1f-ease)*0.38f));
        }
    }

    /** Lower-half native circular thumb button with unified 2.4 dp icon strokes + crisp 20/14 sp caption. */
    private void drawThumbZone(Paint p,MicState s,float press,float echo,float voiceBlend,float phaseTime) {
        boolean isLive=s.live();
        boolean isVoice=sent(s);
        boolean isBusy=s.busy() && !isLive;
        boolean isScan=!s.busy() && s.address==null;
        boolean ready=!isLive || s.mode=='R';

        p.beginThumbButton(btnCx,btnCy,press);

        float lift=1f-0.5f*press;
        float haloR=btnR+8.0f*wScale;
        float strokeW=Math.max(2.0f,2.45f*(btnR/44f));

        if (isLive) {
            int topC,botC,glowC;
            if (!ready) {
                topC=0xff94a3b8; botC=0xff64748b; glowC=0xff64748b;
            } else {
                topC=blendColor(AC_MAIN,OK_BRIGHT,voiceBlend);
                botC=blendColor(AC_DEEP,OK_MAIN,voiceBlend);
                glowC=blendColor(AC_MAIN,OK_MAIN,voiceBlend);
            }
            if (voiceBlend>0.05f && ready) {
                float pulse=0.5f+0.5f*(float)Math.sin(phaseTime*3.2f);
                float breathR=haloR+(3.5f+4.5f*pulse)*voiceBlend;
                p.radialGlow(btnCx,btnCy,breathR*1.26f,breathR*1.26f,
                    alpha(OK_BRIGHT,0.22f*voiceBlend),alpha(OK_MAIN,0.04f*voiceBlend));
                p.ring(btnCx,btnCy,breathR,1.5f,alpha(OK_MAIN,(0.22f+0.16f*(1f-pulse))*voiceBlend));
            }
            p.fillCircle(btnCx,btnCy+4.8f*lift,btnR*1.03f,alpha(glowC,0.22f*lift),alpha(glowC,0.03f*lift));
            p.ring(btnCx,btnCy,haloR,1.4f,alpha(glowC,0.18f+0.14f*voiceBlend));
            p.fillCircle(btnCx,btnCy,btnR,topC,botC);
            p.ring(btnCx,btnCy,btnR-0.8f,1.1f,0x44ffffff);

            float sIcon=btnR/44f;
            if (isVoice || voiceBlend>0.5f) {
                // Optically balanced 3 rounded voice-wave bars
                float barStroke=Math.max(3.0f,3.8f*sIcon);
                float dx=8.6f*sIcon;
                p.line(btnCx-dx,btnCy-5.5f*sIcon,btnCx-dx,btnCy+5.5f*sIcon,barStroke,WHITE);
                p.line(btnCx,btnCy-11.2f*sIcon,btnCx,btnCy+11.2f*sIcon,barStroke,WHITE);
                p.line(btnCx+dx,btnCy-5.5f*sIcon,btnCx+dx,btnCy+5.5f*sIcon,barStroke,WHITE);
            } else {
                drawMicGlyph(p,btnCx,btnCy,sIcon,strokeW,WHITE);
            }
        } else if (isBusy) {
            p.fillCircle(btnCx,btnCy+3.2f*lift,btnR,0x140f172a,0x030f172a);
            p.ring(btnCx,btnCy,haloR,1.3f,alpha(AC_MAIN,0.18f));
            p.fillCircle(btnCx,btnCy,btnR,0xffffffff,0xffeef2f8);
            p.ring(btnCx,btnCy,btnR,1.1f,PILL_BORDER);
            float arm=8.5f*(btnR/44f);
            p.line(btnCx-arm,btnCy-arm,btnCx+arm,btnCy+arm,strokeW,INK_2);
            p.line(btnCx+arm,btnCy-arm,btnCx-arm,btnCy+arm,strokeW,INK_2);
        } else if (isScan) {
            p.fillCircle(btnCx,btnCy+4.8f*lift,btnR*1.03f,alpha(AC_MAIN,0.22f*lift),alpha(AC_MAIN,0.03f*lift));
            p.ring(btnCx,btnCy,haloR,1.4f,alpha(AC_MAIN,0.18f));
            p.fillCircle(btnCx,btnCy,btnR,AC_MAIN,AC_DEEP);
            p.ring(btnCx,btnCy,btnR-0.8f,1.1f,0x40ffffff);
            float sc=btnR/44f;
            float outer=11.0f*sc, inner=5.2f*sc;
            for (int sx:new int[]{-1,1}) for (int sy:new int[]{-1,1}) {
                p.line(btnCx+outer*sx,btnCy+inner*sy,btnCx+outer*sx,btnCy+outer*sy,strokeW,WHITE);
                p.line(btnCx+outer*sx,btnCy+outer*sy,btnCx+inner*sx,btnCy+outer*sy,strokeW,WHITE);
            }
            p.line(btnCx-7.2f*sc,btnCy,btnCx+7.2f*sc,btnCy,strokeW*0.92f,WHITE);
        } else {
            p.fillCircle(btnCx,btnCy+4.8f*lift,btnR*1.03f,alpha(AC_MAIN,0.20f*lift),alpha(AC_MAIN,0.03f*lift));
            p.ring(btnCx,btnCy,haloR,1.4f,alpha(AC_MAIN,0.16f));
            p.fillCircle(btnCx,btnCy,btnR,AC_MAIN,AC_DEEP);
            p.ring(btnCx,btnCy,btnR-0.8f,1.1f,0x40ffffff);
            drawMicGlyph(p,btnCx,btnCy,btnR/44f,strokeW,WHITE);
        }

        if (echo>0f && echo<1f) {
            float ease=1f-(1f-echo)*(1f-echo);
            int ringC=blendColor(AC_MAIN,OK_MAIN,voiceBlend);
            p.ring(btnCx,btnCy,btnR+(haloR-btnR+18f)*ease,1.6f,alpha(ringC,(1f-ease)*0.48f));
        }

        p.endThumbButton();

        // Crisp 20 sp bold title + 14 sp helper cleanly spaced below the circle
        int titleColor=isVoice?OK_MAIN:INK;
        p.text(title(s),cx,capTitleY,capTitleSize,wide*0.94f,titleColor,FONT_BOLD,0);
        p.text(helper(s),cx,capSubY,capSubSize,wide*0.94f,INK_2,FONT_REGULAR,0);
    }

    private static void drawMicGlyph(Paint p,float cx,float cy,float s,float strokeW,int color) {
        // Optically centered microphone silhouette inside circular button
        float oy=cy-0.6f*s;
        float capW=9.6f*s, capH=15.6f*s;
        p.outline(cx-capW/2f,oy-12.4f*s,capW,capH,capW/2f,strokeW,color);
        p.arc(cx,oy-1.0f*s,9.6f*s,0,180,strokeW,color);
        p.line(cx,oy+8.6f*s,cx,oy+13.4f*s,strokeW,color);
        p.line(cx-5.0f*s,oy+13.4f*s,cx+5.0f*s,oy+13.4f*s,strokeW,color);
    }

    private void drawUpdateCard(Paint p,UpdateUi ui) {
        Area d=dock;
        boolean isError=ui.stage==UpdateUi.STAGE_ERROR;
        boolean isDownloading=ui.stage==UpdateUi.STAGE_DOWNLOADING;
        boolean isLaunching=isDownloading && ui.cancelText.isEmpty() && ui.progress>=0.999f;
        int accent=isError?WARN_MAIN:(isLaunching?OK_MAIN:AC_MAIN);

        p.box(d.x,d.y+2.2f,d.w,d.h,d.r,0x140f172a,0x050f172a);
        p.box(d.x,d.y,d.w,d.h,d.r,CARD_BG_TOP,CARD_BG_BOT);
        p.outline(d.x+0.9f,d.y+0.9f,d.w-1.8f,d.h-1.8f,Math.max(2f,d.r-0.9f),0.9f,CARD_RING);
        p.line(d.x+d.r,d.y+0.8f,d.x+d.w-d.r,d.y+0.8f,1.2f,CARD_EDGE);
        p.outline(d.x+0.5f,d.y+0.5f,d.w-1f,d.h-1f,d.r,1.05f,alpha(accent,isError?0.36f:0.28f));

        float innerX=d.x+updateCardPadX;
        float innerW=d.w-2f*updateCardPadX;
        float row1Top=d.y+updateCardPadY;
        float row1MidY=row1Top+updateRow1H/2f;

        float dotR=3.5f*wScale;
        float dotCx=innerX+dotR;
        p.ring(dotCx,row1MidY,dotR+2.2f,1.4f,alpha(accent,0.20f));
        p.fillCircle(dotCx,row1MidY,dotR,accent,accent);

        float badgeSize=sp(12.5f,1.16f);
        float badgePadX=9f*wScale;
        float badgeH=Math.min(updateRow1H,Math.max(22f,badgeSize+8f));
        float badgeW=0f;
        if (!ui.badge.isEmpty()) {
            float rawBadgeW=p.measureText(ui.badge,badgeSize,FONT_MONO_BOLD);
            float maxBadgeW=innerW*(isDownloading?0.56f:0.44f);
            badgeW=Math.min(maxBadgeW,Math.max(52f,rawBadgeW+badgePadX*2f));
            float badgeX=d.x+d.w-updateCardPadX-badgeW;
            float badgeY=row1MidY-badgeH/2f;
            p.box(badgeX,badgeY,badgeW,badgeH,badgeH/2f,alpha(accent,0.10f),alpha(accent,0.08f));
            p.outline(badgeX,badgeY,badgeW,badgeH,badgeH/2f,0.9f,alpha(accent,0.24f));
            p.text(ui.badge,badgeX+badgeW/2f,row1MidY,badgeSize,Math.max(24f,badgeW-badgePadX*1.3f),
                accent,FONT_MONO_BOLD,0);
        }

        float titleX=dotCx+dotR+8f*wScale;
        float titleRight=badgeW>0f?(d.x+d.w-updateCardPadX-badgeW-10f):(d.x+d.w-updateCardPadX);
        float titleMaxW=Math.max(48f,titleRight-titleX);
        float titleSize=sp(16f,1.20f);
        p.text(ui.title,titleX,row1MidY,titleSize,titleMaxW,isError?WARN_MAIN:INK,FONT_BOLD,-1);

        float row2Top=row1Top+updateRow1H+updateGap1;
        float row2MidY=row2Top+updateRow2H/2f;
        if (isDownloading) {
            float barH=7.5f;
            float barY=row2MidY-barH/2f;
            float barR=barH/2f;
            p.box(innerX,barY,innerW,barH,barR,0x160f172a,0x120f172a);
            p.outline(innerX,barY,innerW,barH,barR,0.75f,HAIRLINE);
            if (ui.progress>0.002f) {
                float fillW=Math.min(innerW,Math.max(barH,innerW*ui.progress));
                int topC=isLaunching?OK_BRIGHT:AC_BRIGHT;
                int botC=isLaunching?OK_MAIN:AC_MAIN;
                p.box(innerX,barY,fillW,barH,barR,topC,botC);
            }
        } else if (!ui.detail.isEmpty()) {
            float detailSize=sp(13.5f,1.16f);
            p.text(ui.detail,innerX,row2MidY,detailSize,innerW,INK_2,FONT_REGULAR,-1);
        }

        float btnTextSize=sp(15f,1.18f);
        if (isDownloading) {
            boolean hasCancel=!ui.cancelText.isEmpty() && updateSecondary.w>10f;
            float row3MidY=d.y+d.h-updateCardPadY-updateBtnH/2f;
            if (hasCancel) {
                Area c=updateSecondary;
                p.box(c.x,c.y+1.0f,c.w,c.h,c.r,0x0c0f172a,0x040f172a);
                p.box(c.x,c.y,c.w,c.h,c.r,STOP_TOP,STOP_BOT);
                p.outline(c.x,c.y,c.w,c.h,c.r,1.0f,PILL_BORDER);
                p.text(ui.cancelText,c.x+c.w/2f,c.mid(),btnTextSize,Math.max(24f,c.w-12f),INK_2,FONT_BOLD,0);
            }
            if (!ui.detail.isEmpty()) {
                float hintSize=sp(13f,1.16f);
                float hintRight=hasCancel?(updateSecondary.x-10f):(d.x+d.w-updateCardPadX);
                float hintMaxW=Math.max(44f,hintRight-innerX);
                p.text(ui.detail,innerX,row3MidY,hintSize,hintMaxW,isLaunching?OK_MAIN:INK_3,
                    isLaunching?FONT_BOLD:FONT_REGULAR,-1);
            }
        } else {
            Area sec=updateSecondary;
            p.box(sec.x,sec.y+1.0f,sec.w,sec.h,sec.r,0x0c0f172a,0x040f172a);
            p.box(sec.x,sec.y,sec.w,sec.h,sec.r,STOP_TOP,STOP_BOT);
            p.outline(sec.x,sec.y,sec.w,sec.h,sec.r,1.0f,PILL_BORDER);
            p.text(ui.cancelText,sec.x+sec.w/2f,sec.mid(),btnTextSize,Math.max(24f,sec.w-12f),INK_2,FONT_BOLD,0);

            Area pri=updatePrimary;
            p.box(pri.x,pri.y+2.0f,pri.w,pri.h,pri.r,alpha(AC_MAIN,0.24f),alpha(AC_MAIN,0.06f));
            p.box(pri.x,pri.y,pri.w,pri.h,pri.r,AC_MAIN,AC_DEEP);
            p.outline(pri.x+0.8f,pri.y+0.8f,pri.w-1.6f,pri.h-1.6f,Math.max(2f,pri.r-0.8f),0.85f,0x38ffffff);
            p.text(ui.actionText,pri.x+pri.w/2f,pri.mid(),btnTextSize,Math.max(24f,pri.w-14f),WHITE,FONT_BOLD,0);
        }
    }

    private void drawBottomActions(Paint p,MicState s,boolean confirm,float armProgress,UpdateUi updateUi) {
        if (!live && !s.busy() && expandedUpdate && updateUi!=null && updateUi.isCard()) {
            drawUpdateCard(p,updateUi);
            return;
        }
        if (live) {
            Area b=secondary;
            p.stopButton(b,confirm,armProgress,true);
            float lblSize=sp(15.5f,1.20f);
            String label=stopLabel(s,confirm);
            float sq=8.6f*wScale;
            float gapIcon=8.5f*wScale;
            float textW=Math.min(b.w-sq-gapIcon-24f,p.measureText(label,lblSize,FONT_BOLD));
            float groupW=sq+gapIcon+textW;
            float gx=b.x+(b.w-groupW)/2f;
            int sqColor=confirm?WHITE:STOP_MAIN;
            p.box(gx,b.mid()-sq/2f,sq,sq,2.2f*wScale,sqColor,sqColor);
            p.text(label,gx+sq+gapIcon,b.mid(),lblSize,Math.max(28f,b.w-sq-gapIcon-20f),
                confirm?WHITE:STOP_FG,FONT_BOLD,-1);
            return;
        }
        if (s.busy()) {
            float stSize=sp(13.5f,1.18f);
            String note=s.phase==MicState.Phase.STOPPING?"正在安全释放麦克风…":"正在建立安全蓝牙音频链路…";
            p.text(note,cx,dock.mid(),stSize,wide,INK_3,FONT_REGULAR,0);
            return;
        }
        if (s.address!=null) {
            Area sec=secondary;
            p.box(sec.x,sec.y,sec.w,sec.h,sec.r,PILL_BG,PILL_BG);
            p.outline(sec.x,sec.y,sec.w,sec.h,sec.r,1.0f,PILL_BORDER);
            float secSize=sp(15f,1.20f);
            p.text("重新扫码",sec.x+sec.w/2f,sec.mid(),secSize,sec.w-18f,INK_2,FONT_BOLD,0);
        }
        UpdateUi ui=updateUi!=null?updateUi:UpdateUi.DEFAULT;
        Area ub=update;
        if (ub.w>10f && !ui.title.isEmpty()) {
            float uSize=sp(15f,1.20f);
            if (ui.warning) {
                p.box(ub.x,ub.y,ub.w,ub.h,ub.r,0x14b45309,0x0eb45309);
                p.outline(ub.x,ub.y,ub.w,ub.h,ub.r,1.0f,0x3eb45309);
                p.text(ui.title,ub.x+ub.w/2f,ub.mid(),uSize,Math.max(28f,ub.w-18f),WARN_MAIN,FONT_BOLD,0);
            } else if (ui.highlight) {
                p.box(ub.x,ub.y,ub.w,ub.h,ub.r,alpha(AC_MAIN,0.08f),alpha(AC_MAIN,0.06f));
                p.outline(ub.x,ub.y,ub.w,ub.h,ub.r,1.0f,alpha(AC_MAIN,0.28f));
                float dotR=3.2f*wScale;
                float dotGap=7f*wScale;
                float maxTW=Math.max(28f,ub.w-dotR*2f-dotGap-20f);
                float tw=Math.min(maxTW,p.measureText(ui.title,uSize,FONT_BOLD));
                float gx=ub.x+(ub.w-(dotR*2f+dotGap+tw))/2f;
                p.fillCircle(gx+dotR,ub.mid(),dotR,AC_MAIN,AC_MAIN);
                p.text(ui.title,gx+dotR*2f+dotGap,ub.mid(),uSize,maxTW,AC_MAIN,FONT_BOLD,-1);
            } else {
                p.box(ub.x,ub.y,ub.w,ub.h,ub.r,PILL_BG,PILL_BG);
                p.outline(ub.x,ub.y,ub.w,ub.h,ub.r,1.0f,PILL_BORDER);
                p.text(ui.title,ub.x+ub.w/2f,ub.mid(),uSize,Math.max(28f,ub.w-18f),
                    ui.busy?INK_3:INK_2,FONT_REGULAR,0);
            }
        }
    }

    void draw(Paint p,MicState s,long elapsed,boolean notifications,boolean confirm) {
        float energy=s.live()?(float)Math.sqrt(Math.max(0,s.peak)/100.0):0f;
        draw(p,s,elapsed,notifications,confirm,0f,0f,confirm?0.68f:0f,energy,1.2f,
            sent(s)?1f:0f,0f,UpdateUi.DEFAULT);
    }

    void draw(Paint p,MicState s,long elapsed,boolean notifications,boolean confirm,float press,float echo) {
        float energy=s.live()?(float)Math.sqrt(Math.max(0,s.peak)/100.0):0f;
        draw(p,s,elapsed,notifications,confirm,press,echo,confirm?0.68f:0f,energy,1.2f,
            sent(s)?1f:0f,0f,UpdateUi.DEFAULT);
    }

    void draw(Paint p,MicState s,long elapsed,boolean notifications,boolean confirm,
              float press,float echo,float armProgress,float energy,float phaseTime,
              float voiceBlend,float scrollFrac,UpdateUi updateUi) {
        p.backdrop(w,h);
        drawTopBar(p,s,voiceBlend,phaseTime);
        drawHero(p,s,elapsed,notifications,voiceBlend);
        drawOpenWaveStage(p,s,energy,phaseTime,echo,voiceBlend,scrollFrac);
        drawThumbZone(p,s,press,echo,voiceBlend,phaseTime);
        drawBottomActions(p,s,confirm,armProgress,updateUi);
    }
}
