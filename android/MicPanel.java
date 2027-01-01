package local.phonemic;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.HashMap;

/** Native accessible controls over a power-optimized one-handed Glacier Platinum surface. */
final class MicPanel extends FrameLayout implements MicLayout.Paint {
    private static final long ACTIVE_FRAME_NS = 33_333_333L; // ~30 fps cap on 60-120 Hz screens
    private static final long QUIET_FRAME_NS  = 83_333_333L; // ~12 fps when meter and history are quiet
    private static final long LONG_RESET_MS   = 500L;        // 0.5 s long-press resets green -> blue

    final Button primary,secondary,update,updatePrimary,updateSecondary;
    private final float dp,scale;
    private final MicState state;
    private MicLayout.UpdateUi updateUi=MicLayout.UpdateUi.DEFAULT;
    private boolean updateVisible=true,updateEnabled=true;
    private final android.graphics.Paint brush=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds=new RectF();
    private final Path clipPath=new Path(), polyPath=new Path();
    private final Typeface fontRegular,fontBold,fontThin,fontMono,fontMonoBold;
    private MicLayout layout;
    private Canvas canvas;
    private boolean confirm,notification,held,animatingWave,wasVoice,backdropDrawn,longPressHandled;
    private String spoken="";
    private long lastTicket,lastFrameNs,lastDrawNs;
    private MicState.Phase phase;
    private final ValueAnimator pressure=new ValueAnimator(),signal=new ValueAnimator(),armDrain=new ValueAnimator();
    private float press,echo,armProgress,smoothEnergy,phaseTime=1.2f;
    private float voiceBlend;
    private int insetTop,insetBottom,insetLeft,insetRight;

    // Cached static backdrop bitmap & reusable shaders to eliminate per-frame onDraw allocations
    private Bitmap backdropCache;
    private int backdropW,backdropH;
    private final HashMap<Long,Shader> shaderCache=new HashMap<>(32);
    private final int[] colors3=new int[3], colors4=new int[4];
    private final float[] stops3={0f,0.48f,1f}, stopsBar={0f,0.5f,1f}, stops4={0f,0.18f,0.82f,1f};

    private final Runnable longResetTask;

    private final Choreographer.FrameCallback frameTick=new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!animatingWave) return;
            if (!shouldAnimateWave()) {
                animatingWave=false;
                return;
            }
            float targetBlend=MicLayout.sent(state)?1f:0f;
            boolean blending=Math.abs(voiceBlend-targetBlend)>0.005f;
            boolean quiet=(state.live() && !blending && state.peak==0
                && smoothEnergy<0.015f && state.isWaveQuiet());
            long interval=quiet?QUIET_FRAME_NS:ACTIVE_FRAME_NS;
            if (lastDrawNs!=0 && frameTimeNanos-lastDrawNs<interval) {
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            float dt=lastFrameNs==0?0.033f:Math.min(0.08f,(frameTimeNanos-lastFrameNs)/1e9f);
            lastFrameNs=lastDrawNs=frameTimeNanos;
            phaseTime+=dt;

            // Smooth Blue <-> Emerald Green transition (~260 ms)
            if (blending) {
                float step=dt/0.26f;
                if (voiceBlend<targetBlend) voiceBlend=Math.min(targetBlend,voiceBlend+step);
                else voiceBlend=Math.max(targetBlend,voiceBlend-step);
            } else {
                voiceBlend=targetBlend;
            }

            float target=state.live()?(float)Math.sqrt(Math.max(0,state.peak)/100.0):0f;
            float rate=target>smoothEnergy?0.34f:0.14f;
            smoothEnergy+=(target-smoothEnergy)*Math.min(1f,rate*(dt/0.016f));
            if (smoothEnergy<0.002f && target==0f) smoothEnergy=0f;

            invalidate();
            if (shouldAnimateWave()) Choreographer.getInstance().postFrameCallback(this);
            else animatingWave=false;
        }
    };

    MicPanel(Context context,MicState model) {
        super(context);
        dp=getResources().getDisplayMetrics().density;
        scale=getResources().getConfiguration().fontScale;
        state=model;
        try {
            state.version=context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            state.version="";
        }
        setWillNotDraw(false);
        setBackgroundColor(MicLayout.BG_TOP);

        fontRegular=Typeface.create("sans-serif",Typeface.NORMAL);
        fontBold=Typeface.create("sans-serif-medium",Typeface.BOLD);
        Typeface thin;
        if (Build.VERSION.SDK_INT>=28) thin=Typeface.create(Typeface.SANS_SERIF,300,false);
        else thin=Typeface.create("sans-serif-light",Typeface.NORMAL);
        fontThin=thin!=null?thin:Typeface.create("sans-serif",Typeface.NORMAL);
        fontMono=Typeface.MONOSPACE;
        fontMonoBold=Typeface.create(Typeface.MONOSPACE,Typeface.BOLD);

        primary=control(28,0x1a2563eb);
        longResetTask = () -> {
            if (!held || longPressHandled || !canLongReset()) return;
            longPressHandled=true;
            primary.cancelLongPress();
            animatePress(false);
            primary.performLongClick();
        };
        pressure.addUpdateListener(a -> {press=(Float)a.getAnimatedValue();invalidate();});
        signal.setFloatValues(0f,1f);
        signal.setDuration(850);
        signal.setInterpolator(new android.view.animation.LinearInterpolator());
        signal.addUpdateListener(a -> {echo=(Float)a.getAnimatedValue();invalidate();});
        armDrain.setFloatValues(1f,0f);
        armDrain.setDuration(3200);
        armDrain.setInterpolator(new android.view.animation.LinearInterpolator());
        armDrain.addUpdateListener(a -> {armProgress=(Float)a.getAnimatedValue();invalidate();});

        primary.setOnTouchListener((v,event) -> {
            if (!v.isEnabled()) return false;
            int action=event.getActionMasked();
            if (action==MotionEvent.ACTION_DOWN) {
                longPressHandled=false;
                removeCallbacks(longResetTask);
                animatePress(true);
                if (canLongReset()) postDelayed(longResetTask,LONG_RESET_MS);
                return false;
            }
            boolean outside=event.getX()<0 || event.getY()<0 || event.getX()>=v.getWidth() || event.getY()>=v.getHeight();
            if (action==MotionEvent.ACTION_MOVE && outside) {
                removeCallbacks(longResetTask);
                if (held) animatePress(false);
                return false;
            }
            if (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                removeCallbacks(longResetTask);
                if (held) animatePress(false);
                if (longPressHandled) {
                    longPressHandled=false;
                    v.setPressed(false);
                    return true; // Swallow release so onClick can NEVER misfire after long-press reset!
                }
            }
            return false;
        });

        secondary=control(24,0x22e13d3d);
        update=control(24,0x182563eb);
        update.setContentDescription("检查更新");
        updatePrimary=control(14,0x33ffffff);
        updatePrimary.setVisibility(GONE);
        updateSecondary=control(14,0x180f172a);
        updateSecondary.setVisibility(GONE);
    }

    private boolean canLongReset() {
        return state.live() && state.voiceInputActive;
    }

    void markLongPressHandled() {
        longPressHandled=true;
        removeCallbacks(longResetTask);
        if (held) animatePress(false);
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        int top,bottom,left,right;
        if (Build.VERSION.SDK_INT>=30) {
            Insets bars=insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top=bars.top;bottom=bars.bottom;left=bars.left;right=bars.right;
        } else {
            top=insets.getSystemWindowInsetTop();
            bottom=insets.getSystemWindowInsetBottom();
            left=insets.getSystemWindowInsetLeft();
            right=insets.getSystemWindowInsetRight();
        }
        if (top!=insetTop || bottom!=insetBottom || left!=insetLeft || right!=insetRight) {
            insetTop=top;insetBottom=bottom;insetLeft=left;insetRight=right;
            requestLayout();
        }
        return super.onApplyWindowInsets(insets);
    }

    private boolean shouldAnimateWave() {
        if (!isAttachedToWindow() || getWindowVisibility()!=VISIBLE || !ValueAnimator.areAnimatorsEnabled())
            return false;
        return state.live() || (state.busy() && !state.live() && state.phase!=MicState.Phase.STOPPING);
    }

    private void syncWaveLoop() {
        if (shouldAnimateWave()) {
            if (!animatingWave) {
                animatingWave=true;
                lastFrameNs=lastDrawNs=0;
                Choreographer.getInstance().postFrameCallback(frameTick);
            }
        } else {
            if (animatingWave) {
                animatingWave=false;
                Choreographer.getInstance().removeFrameCallback(frameTick);
            }
            voiceBlend=MicLayout.sent(state)?1f:0f;
            smoothEnergy=state.live()?(float)Math.sqrt(Math.max(0,state.peak)/100.0):0f;
        }
    }

    private void animatePress(boolean down) {
        held=down;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            press=down?1f:0f;
            invalidate();
            return;
        }
        pressure.cancel();
        pressure.setDuration(down?85:320);
        pressure.setInterpolator(down?new android.view.animation.DecelerateInterpolator():
            new android.view.animation.OvershootInterpolator(1.7f));
        pressure.setFloatValues(press,down?1f:0f);
        pressure.start();
    }

    void pulse() {
        if (held) animatePress(false);
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        signal.cancel();
        signal.start();
    }

    private void resetMotion() {
        removeCallbacks(longResetTask);
        pressure.cancel();
        signal.cancel();
        armDrain.cancel();
        held=false;
        longPressHandled=false;
        press=echo=armProgress=0f;
    }

    private void releaseCaches() {
        if (backdropCache!=null) {
            backdropCache.recycle();
            backdropCache=null;
            backdropW=backdropH=0;
        }
        shaderCache.clear();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncWaveLoop();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility!=VISIBLE) state.clearWave();
        syncWaveLoop();
    }

    @Override protected void onDetachedFromWindow() {
        animatingWave=false;
        Choreographer.getInstance().removeFrameCallback(frameTick);
        resetMotion();
        releaseCaches();
        super.onDetachedFromWindow();
    }

    private Button control(float radius,int color) {
        Button b=new Button(getContext());
        GradientDrawable mask=new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(radius*dp);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(color),null,mask));
        b.setStateListAnimator(null);
        b.setPadding(0,0,0,0);
        b.setMinHeight(0);
        b.setMinWidth(0);
        addView(b);
        return b;
    }

    private void syncUpdateButtons() {
        boolean show=updateVisible && !state.busy();
        boolean card=show && updateUi.isCard();
        boolean downloading=card && updateUi.stage==MicLayout.UpdateUi.STAGE_DOWNLOADING;
        update.setVisibility(show && !card?VISIBLE:GONE);
        update.setEnabled(show && !card && updateEnabled && !updateUi.busy);
        update.setContentDescription(updateUi.title);

        boolean showPrimary=card && !downloading && !updateUi.actionText.isEmpty();
        updatePrimary.setVisibility(showPrimary?VISIBLE:GONE);
        updatePrimary.setEnabled(showPrimary && updateEnabled);
        updatePrimary.setContentDescription(updateUi.title+"，"+updateUi.actionText);

        boolean showSecondary=card && !updateUi.cancelText.isEmpty();
        updateSecondary.setVisibility(showSecondary?VISIBLE:GONE);
        updateSecondary.setEnabled(showSecondary);
        updateSecondary.setContentDescription(updateUi.cancelText);
    }

    void setUpdateUi(MicLayout.UpdateUi ui,boolean visible,boolean enabled) {
        boolean wasCard=updateVisible && !state.busy() && updateUi.isCard();
        boolean wasDownloading=wasCard && updateUi.stage==MicLayout.UpdateUi.STAGE_DOWNLOADING;
        updateUi=ui!=null?ui:MicLayout.UpdateUi.DEFAULT;
        updateVisible=visible;
        updateEnabled=enabled;
        boolean nowCard=updateVisible && !state.busy() && updateUi.isCard();
        boolean nowDownloading=nowCard && updateUi.stage==MicLayout.UpdateUi.STAGE_DOWNLOADING;
        syncUpdateButtons();
        if (!state.live()) {
            boolean showSecond=state.address!=null && !state.busy() && !nowCard;
            secondary.setVisibility(showSecond?VISIBLE:GONE);
        }
        if (wasCard!=nowCard || wasDownloading!=nowDownloading) requestLayout();
        invalidate();
    }

    void render(boolean armed,boolean notice,boolean idleAllowed) {
        boolean changed=phase!=state.phase || lastTicket!=state.ticket;
        boolean wasConfirm=confirm;
        boolean nowVoice=MicLayout.sent(state);
        phase=state.phase;
        lastTicket=state.ticket;
        notification=notice;
        confirm=armed;

        if (!wasConfirm && confirm) {
            if (ValueAnimator.areAnimatorsEnabled()) {
                armDrain.cancel();
                armDrain.start();
            } else {
                armProgress=1f;
            }
        } else if (!confirm && wasConfirm) {
            armDrain.cancel();
            armProgress=0f;
        }

        boolean updateCardActive=updateVisible && !state.busy() && updateUi.isCard();
        boolean showSecond=state.live() || (state.address!=null && !state.busy() && !updateCardActive);
        secondary.setVisibility(showSecond?VISIBLE:GONE);
        secondary.setEnabled(phase!=MicState.Phase.STOPPING && (state.busy() || idleAllowed));
        syncUpdateButtons();
        primary.setEnabled(!state.busy()?idleAllowed
            :state.live()?state.mode=='R'
            :phase!=MicState.Phase.STOPPING);
        if (changed || (held && !primary.isEnabled())) resetMotion();
        if (wasVoice!=nowVoice) {
            if (nowVoice) pulse();
            if (!ValueAnimator.areAnimatorsEnabled()) voiceBlend=nowVoice?1f:0f;
        }
        wasVoice=nowVoice;
        syncWaveLoop();
        String target=!state.busy() && state.address!=null?
            (state.knownComputer()?"已记住的电脑":"已扫码的电脑")+"，蓝牙尾号 "+state.address.substring(12)+"。":"";
        String desc="当前版本 "+state.version+"。"+target+(state.live()?state.transport()+"。"+state.inputHint()+(nowVoice?"正在语音输入。":"手机麦克风正在传声。")+MicLayout.status(state,notice)+"。"
            :state.note)+MicLayout.title(state)+"。"+MicLayout.helper(state);
        if (!spoken.equals(desc)) {
            primary.setContentDescription(desc);
            spoken=desc;
        }
        String stop=MicLayout.stopLabel(state,armed);
        if (!stop.contentEquals(secondary.getContentDescription()==null?"":secondary.getContentDescription()))
            secondary.setContentDescription(stop);
        if (changed) requestLayout();
        invalidate();
    }

    boolean current() {return phase==state.phase && lastTicket==state.ticket;}

    @Override protected void onMeasure(int w,int h) {
        int width=MeasureSpec.getSize(w);
        int usableW=Math.max(1,width-insetLeft-insetRight);
        boolean showUpdateCard=updateVisible && !state.busy() && updateUi.isCard();
        boolean downloadingCard=showUpdateCard && updateUi.stage==MicLayout.UpdateUi.STAGE_DOWNLOADING;
        int min=(int)Math.ceil(MicLayout.minHeight(scale,showUpdateCard)*dp)+insetTop+insetBottom;
        int height=MeasureSpec.getMode(h)==MeasureSpec.UNSPECIFIED?min:Math.max(min,MeasureSpec.getSize(h));
        int usableH=Math.max(1,height-insetTop-insetBottom);
        layout=new MicLayout(usableW/dp,usableH/dp,scale,state.live(),state.address!=null,
            showUpdateCard,downloadingCard);
        shaderCache.clear();
        setMeasuredDimension(width,height);
        measureAt(primary,layout.primary);
        measureAt(secondary,layout.secondary);
        measureAt(update,layout.update);
        measureAt(updatePrimary,layout.updatePrimary);
        measureAt(updateSecondary,layout.updateSecondary);
    }

    private void measureAt(View v,MicLayout.Area a) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(1,Math.round(a.w*dp)),MeasureSpec.EXACTLY),
                  MeasureSpec.makeMeasureSpec(Math.max(1,Math.round(a.h*dp)),MeasureSpec.EXACTLY));
    }

    private void place(View v,MicLayout.Area a) {
        int x=insetLeft+Math.round(a.x*dp),y=insetTop+Math.round(a.y*dp);
        v.layout(x,y,x+v.getMeasuredWidth(),y+v.getMeasuredHeight());
    }

    @Override protected void onLayout(boolean changed,int l,int t,int r,int b) {
        place(primary,layout.primary);
        place(secondary,layout.secondary);
        place(update,layout.update);
        place(updatePrimary,layout.updatePrimary);
        place(updateSecondary,layout.updateSecondary);
    }

    private void ensureBackdropCache(int pxW,int pxH) {
        if (pxW<=0 || pxH<=0) return;
        if (backdropCache!=null && backdropW==pxW && backdropH==pxH) return;
        if (backdropCache!=null) backdropCache.recycle();
        backdropCache=Bitmap.createBitmap(pxW,pxH,Bitmap.Config.ARGB_8888);
        backdropW=pxW;
        backdropH=pxH;
        Canvas prev=canvas;
        canvas=new Canvas(backdropCache);
        canvas.scale(dp,dp);
        float w=pxW/dp, h=pxH/dp;
        ink(MicLayout.BG_TOP,false,0);
        brush.setShader(new LinearGradient(0,0,0,h,MicLayout.BG_TOP,MicLayout.BG_BOT,Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,w,h,brush);
        radialGlow(w*0.20f,-h*0.04f,w*0.90f,h*0.44f,0xffffffff,0x38ffffff);
        radialGlow(w*0.86f,h*0.14f,w*0.72f,h*0.40f,0x1438bdf8,0x0638bdf8);
        canvas=prev;
    }

    @Override protected void onDraw(Canvas target) {
        ensureBackdropCache(getWidth(),getHeight());
        if (backdropCache!=null) {
            target.drawBitmap(backdropCache,0,0,null);
        }
        canvas=target;
        int save=canvas.save();
        canvas.scale(dp,dp);
        backdropDrawn=(backdropCache!=null);
        if (!backdropDrawn) {
            backdrop(getWidth()/dp,getHeight()/dp);
            backdropDrawn=true;
        }
        canvas.translate(insetLeft/dp,insetTop/dp);
        float energy=animatingWave?smoothEnergy:(state.live()?(float)Math.sqrt(Math.max(0,state.peak)/100.0):0f);
        long elapsed=state.live()?Math.max(0L,SystemClock.elapsedRealtime()-state.liveAt):state.lastElapsed;
        float scrollFrac=animatingWave?state.waveOffset():0f;
        MicLayout.UpdateUi ui=(updateVisible && !state.busy())?updateUi:MicLayout.UpdateUi.DEFAULT;
        layout.draw(this,state,elapsed,notification,confirm,press,echo,armProgress,energy,phaseTime,
            voiceBlend,scrollFrac,ui);
        canvas.restoreToCount(save);
        backdropDrawn=false;
        canvas=null;
    }

    private void ink(int color,boolean stroke,float weight) {
        brush.setShader(null);
        brush.setAlpha(255);
        brush.setColor(color);
        brush.setStyle(stroke?android.graphics.Paint.Style.STROKE:android.graphics.Paint.Style.FILL);
        brush.setStrokeWidth(weight);
        brush.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        brush.setStrokeJoin(android.graphics.Paint.Join.ROUND);
    }

    private Typeface typeface(int font) {
        switch(font) {
            case MicLayout.FONT_BOLD: return fontBold;
            case MicLayout.FONT_THIN: return fontThin;
            case MicLayout.FONT_MONO: return fontMono;
            case MicLayout.FONT_MONO_BOLD: return fontMonoBold;
            default: return fontRegular;
        }
    }

    private Shader cachedLinearV(float y,float h,int top,int bottom) {
        long key=(((long)Math.round(y*2f)&0xffffL)<<48) | (((long)Math.round(h*2f)&0xffffL)<<32)
            | ((top^((long)bottom*31L))&0xffffffffL);
        Shader s=shaderCache.get(key);
        if (s==null) {
            if (shaderCache.size()>48) shaderCache.clear();
            s=new LinearGradient(0,y,0,y+h,top,bottom,Shader.TileMode.CLAMP);
            shaderCache.put(key,s);
        }
        return s;
    }

    public void backdrop(float w,float h) {
        if (backdropDrawn) return;
        ink(MicLayout.BG_TOP,false,0);
        brush.setShader(cachedLinearV(0,h,MicLayout.BG_TOP,MicLayout.BG_BOT));
        canvas.drawRect(0,0,w,h,brush);
        radialGlow(w*0.20f,-h*0.04f,w*0.90f,h*0.44f,0xffffffff,0x38ffffff);
        radialGlow(w*0.86f,h*0.14f,w*0.72f,h*0.40f,0x1438bdf8,0x0638bdf8);
    }

    public void box(float x,float y,float w,float h,float r,int top,int bottom) {
        ink(top,false,0);
        if (top!=bottom) brush.setShader(cachedLinearV(y,h,top,bottom));
        bounds.set(x,y,x+w,y+h);
        canvas.drawRoundRect(bounds,r,r,brush);
    }

    public void line(float x,float y,float xx,float yy,float width,int color) {
        ink(color,true,width);
        canvas.drawLine(x,y,xx,yy,brush);
    }

    public void fadeLine(float x,float y,float xx,float yy,float width,int color,float maxAlpha) {
        ink(color,true,width);
        long key=0x1000000000000000L ^ (((long)Math.round(x*2f)&0xffffL)<<32)
            ^ (((long)Math.round(xx*2f)&0xffffL)<<16) ^ (color&0xffffff) ^ Math.round(maxAlpha*1000f);
        Shader s=shaderCache.get(key);
        if (s==null) {
            int edge=color&0xffffff;
            int mid=MicLayout.alpha(color,maxAlpha);
            colors4[0]=edge;colors4[1]=mid;colors4[2]=mid;colors4[3]=edge;
            s=new LinearGradient(x,y,xx,yy,colors4,stops4,Shader.TileMode.CLAMP);
            shaderCache.put(key,s);
        }
        brush.setShader(s);
        canvas.drawLine(x,y,xx,yy,brush);
    }

    public void ring(float x,float y,float r,float width,int color) {
        ink(color,true,width);
        canvas.drawCircle(x,y,r,brush);
    }

    public void fillCircle(float x,float y,float r,int top,int bottom) {
        ink(top,false,0);
        if (top!=bottom) brush.setShader(cachedLinearV(y-r,r*2f,top,bottom));
        canvas.drawCircle(x,y,r,brush);
    }

    public void arc(float x,float y,float r,float start,float sweep,float width,int color) {
        ink(color,true,width);
        bounds.set(x-r,y-r,x+r,y+r);
        canvas.drawArc(bounds,start,sweep,false,brush);
    }

    public void outline(float x,float y,float w,float h,float r,float width,int color) {
        ink(color,true,width);
        bounds.set(x,y,x+w,y+h);
        canvas.drawRoundRect(bounds,r,r,brush);
    }

    public void radialGlow(float cx,float cy,float rx,float ry,int centerColor,int midColor) {
        if (rx<=1f || ry<=1f) return;
        int save=canvas.save();
        canvas.translate(cx,cy);
        canvas.scale(1f,ry/rx);
        ink(0xffffffff,false,0);
        int qRx=Math.max(4,Math.round(rx/4f)*4);
        long key=0x2000000000000000L ^ (((long)qRx)<<32) ^ (centerColor*31L+midColor);
        Shader s=shaderCache.get(key);
        if (s==null) {
            if (shaderCache.size()>48) shaderCache.clear();
            colors3[0]=centerColor;colors3[1]=midColor;colors3[2]=midColor&0xffffff;
            s=new RadialGradient(0,0,qRx,colors3,stops3,Shader.TileMode.CLAMP);
            shaderCache.put(key,s);
        }
        brush.setShader(s);
        canvas.drawCircle(0,0,rx,brush);
        canvas.restoreToCount(save);
    }

    /** Zero-allocation symmetric vertical gradient bar with per-bar horizontal fade alpha. */
    public void waveBar(float cx,float midY,float halfH,float maxHalfH,float width,
                        int mainColor,int brightColor,float alpha) {
        int a=Math.round(255f*Math.max(0f,Math.min(1f,alpha)));
        if (a<=1) return;
        ink(mainColor,false,0);
        long key=0x5000000000000000L ^ (((long)Math.round(midY*2f)&0xffffL)<<36)
            ^ (((long)Math.round(maxHalfH*2f)&0xffffL)<<20) ^ ((mainColor&0xffffffL)*17L ^ (brightColor&0xffffffL));
        Shader s=shaderCache.get(key);
        if (s==null) {
            if (shaderCache.size()>48) shaderCache.clear();
            colors3[0]=brightColor;colors3[1]=mainColor;colors3[2]=brightColor;
            s=new LinearGradient(0,midY-maxHalfH,0,midY+maxHalfH,colors3,stopsBar,Shader.TileMode.CLAMP);
            shaderCache.put(key,s);
        }
        brush.setShader(s);
        brush.setAlpha(a);
        float hw=width*0.5f;
        bounds.set(cx-hw,midY-halfH,cx+hw,midY+halfH);
        canvas.drawRoundRect(bounds,hw,hw,brush);
        brush.setAlpha(255);
    }

    public void polygon(float[] xs,float[] ys,int count,int color) {
        if (count<3) return;
        polyPath.rewind();
        polyPath.moveTo(xs[0],ys[0]);
        for (int i=1;i<count;i++) polyPath.lineTo(xs[i],ys[i]);
        polyPath.close();
        ink(color,false,0);
        canvas.drawPath(polyPath,brush);
    }

    public void beginThumbButton(float cx,float cy,float press) {
        canvas.save();
        float zoom=1f-0.065f*press;
        canvas.translate(0,1.4f*press);
        canvas.scale(zoom,zoom,cx,cy);
    }

    public void endThumbButton() {
        canvas.restore();
    }

    public void stopButton(MicLayout.Area b,boolean armed,float armProgress,boolean enabled) {
        if (armed) {
            box(b.x,b.y+3.0f,b.w,b.h,b.r,0x36e13d3d,0x10e13d3d);
            int save=canvas.save();
            clipPath.rewind();
            clipPath.addRoundRect(b.x,b.y,b.x+b.w,b.y+b.h,b.r,b.r,Path.Direction.CW);
            canvas.clipPath(clipPath);
            box(b.x,b.y,b.w,b.h,0,MicLayout.STOP_MAIN,0xffd12f2f);
            float p=Math.max(0f,Math.min(1f,armProgress));
            if (p>0.005f) {
                box(b.x,b.y+b.h-3.0f,b.w*p,3.0f,0,0xd8ffffff,0xd8ffffff);
            }
            canvas.restoreToCount(save);
        } else {
            box(b.x,b.y+1.2f,b.w,b.h,b.r,0x0b0f172a,0x040f172a);
            box(b.x,b.y,b.w,b.h,b.r,MicLayout.STOP_TOP,MicLayout.STOP_BOT);
            outline(b.x+0.8f,b.y+0.8f,b.w-1.6f,b.h-1.6f,Math.max(2f,b.r-0.8f),0.9f,MicLayout.CARD_RING);
            outline(b.x,b.y,b.w,b.h,b.r,0.9f,MicLayout.PILL_BORDER);
        }
    }

    public float measureText(String s,float size,int font) {
        brush.setTypeface(typeface(font));
        brush.setTextSize(size);
        return brush.measureText(s);
    }

    public void text(String s,float x,float y,float size,float maxWidth,int color,int font,int align) {
        ink(color,false,0);
        brush.setTypeface(typeface(font));
        brush.setTextAlign(align==0?android.graphics.Paint.Align.CENTER:
            align<0?android.graphics.Paint.Align.LEFT:android.graphics.Paint.Align.RIGHT);
        brush.setTextSize(size);
        float width=brush.measureText(s);
        if (width>maxWidth && maxWidth>0) brush.setTextSize(size*maxWidth/width);
        canvas.drawText(s,x,y-(brush.ascent()+brush.descent())*0.5f,brush);
    }

    public void textBaseline(String s,float x,float baselineY,float size,float maxWidth,int color,int font,int align) {
        ink(color,false,0);
        brush.setTypeface(typeface(font));
        brush.setTextAlign(align==0?android.graphics.Paint.Align.CENTER:
            align<0?android.graphics.Paint.Align.LEFT:android.graphics.Paint.Align.RIGHT);
        brush.setTextSize(size);
        float width=brush.measureText(s);
        if (width>maxWidth && maxWidth>0) brush.setTextSize(size*maxWidth/width);
        canvas.drawText(s,x,baselineY,brush);
    }
}
