package local.phonemic;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class Scanner extends Activity implements SurfaceHolder.Callback {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private SurfaceView view;
    private Camera camera;
    private boolean active;
    private int width, height;

    private static final class Reticle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp;
        Reticle(Context context) {
            super(context);
            dp = getResources().getDisplayMetrics().density;
        }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float size = Math.min(w, h) * 0.62f;
            float l = (w - size) / 2f, t = (h - size) / 2f, r = l + size, b = t + size;
            float corner = 24f * dp;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.2f * dp);
            paint.setColor(0x38ffffff);
            canvas.drawRoundRect(l, t, r, b, 18f * dp, 18f * dp, paint);
            paint.setStrokeWidth(3.2f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(MicLayout.AC_BRIGHT);
            canvas.drawLine(l, t + corner, l, t, paint);
            canvas.drawLine(l, t, l + corner, t, paint);
            canvas.drawLine(r - corner, t, r, t, paint);
            canvas.drawLine(r, t, r, t + corner, paint);
            canvas.drawLine(l, b - corner, l, b, paint);
            canvas.drawLine(l, b, l + corner, b, paint);
            canvas.drawLine(r - corner, b, r, b, paint);
            canvas.drawLine(r, b, r, b - corner, paint);
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(MicLayout.INK);
        getWindow().setNavigationBarColor(MicLayout.INK);
        float dp = getResources().getDisplayMetrics().density;
        int inset = Math.round(20 * dp);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(MicLayout.INK);
        view = new SurfaceView(this);
        root.addView(view, new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        view.getHolder().addCallback(this);
        root.addView(new Reticle(this), new FrameLayout.LayoutParams(-1,-1));

        TextView hint = new TextView(this);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(0xd90d121c);
        hint.setTextColor(0xfff6f8fc);
        hint.setTextSize(16);
        hint.setPadding(inset, inset, inset, inset);
        hint.setText("对准电脑上的连接二维码");
        root.addView(hint, new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));

        Button cancel = new Button(this);
        cancel.setText("取消扫码");
        cancel.setTextColor(MicLayout.WHITE);
        cancel.setTextSize(16);
        cancel.setAllCaps(false);
        cancel.setMinHeight(Math.round(52 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(MicLayout.AC_MAIN);
        bg.setCornerRadius(16 * dp);
        cancel.setBackground(bg);
        cancel.setStateListAnimator(null);
        cancel.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        lp.setMargins(inset, inset, inset, inset);
        root.addView(cancel, lp);
        setContentView(root);
    }

    private void open() {
        if (!active || camera != null || !view.getHolder().getSurface().isValid()) return;
        try {
            camera = Camera.open();
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size s: p.getSupportedPreviewSizes()) {
                if (best == null || Math.abs(s.width - 1280) < Math.abs(best.width - 1280)
                    || (s.width == best.width && Math.abs(s.height-720) < Math.abs(best.height-720))) best=s;
            }
            width=best.width;
            height=best.height;
            p.setPreviewSize(width,height);
            p.setPreviewFormat(ImageFormat.NV21);
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);
            camera.setDisplayOrientation(90);
            View parent = (View)view.getParent();
            int w = Math.min(parent.getWidth(), parent.getHeight()*height/width);
            view.setLayoutParams(new FrameLayout.LayoutParams(w,w*width/height,Gravity.CENTER));
            camera.setPreviewDisplay(view.getHolder());
            camera.startPreview();
            next();
        } catch (Exception e) {
            Toast.makeText(this,"相机不可用，请检查权限或关闭占用相机的应用",Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void next() {
        if (camera == null || !active) return;
        camera.setOneShotPreviewCallback((data, source) -> {
            if (data == null || source != camera || !active) return;
            int w=width, h=height;
            worker.execute(() -> {
                String address = Pairing.scan(data,w,h);
                runOnUiThread(() -> {
                    if (!active || camera != source) return;
                    if (address == null) {
                        view.postDelayed(this::next, 100);
                    } else {
                        setResult(RESULT_OK,new Intent().putExtra("address",address));
                        active=false;
                        finish();
                    }
                });
            });
        });
    }

    private void release() {
        if (camera != null) {
            camera.release();
            camera=null;
        }
    }

    public void surfaceCreated(SurfaceHolder h) { open(); }
    public void surfaceDestroyed(SurfaceHolder h) { release(); }
    public void surfaceChanged(SurfaceHolder h,int format,int w,int height) {}
    @Override protected void onResume() { super.onResume(); active=true; open(); }
    @Override protected void onPause() { active=false; release(); super.onPause(); }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
