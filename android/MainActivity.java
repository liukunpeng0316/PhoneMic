package local.phonemic;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.*;
import android.widget.ScrollView;
import java.util.ArrayList;

public final class MainActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final MicState state=MicService.state;
    private AppUpdate updates;
    MicPanel panel;
    private boolean started,resumed,requesting,granted,askedNotifications,previousIdle,first=true;
    private long stopUntil,stopTicket;

    boolean updateIdle() {return started && !state.busy() && !requesting;}

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        SavedComputer.restore(this,state);
        getWindow().setStatusBarColor(MicLayout.BG_TOP);
        getWindow().setNavigationBarColor(MicLayout.BG_BOT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(MicLayout.BG_TOP);
        scroll.setFillViewport(true);
        panel=new MicPanel(this,state);
        scroll.addView(panel,new ScrollView.LayoutParams(-1,-2));
        setContentView(scroll);
        updates=new AppUpdate(this,panel.update);
        panel.primary.setOnClickListener(v -> {
            if (!resumed || updates.installing() || requesting || !panel.current()) return;
            if (state.live()) {
                stopUntil=0;
                MicService.voice();
                panel.pulse();
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            } else if (state.busy()) MicService.stop(state.ticket,"已取消连接");
            else if (state.address==null) scan();
            else begin();
            render();
        });
        panel.primary.setOnLongClickListener(v -> {
            if (!resumed || updates.installing() || requesting || !panel.current()) return false;
            if (state.live() && state.voiceInputActive) {
                panel.markLongPressHandled();
                stopUntil=0;
                MicService.resetVoiceState();
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                render();
                return true;
            }
            return false;
        });
        panel.secondary.setOnClickListener(v -> {
            if (!resumed || updates.installing() || requesting || !panel.current()) return;
            if (!state.busy()) scan();
            else if (state.live()) {
                if (confirming()) {
                    MicService.stop(state.ticket,"已停止收音");
                    stopUntil=0;
                } else {
                    stopUntil=SystemClock.elapsedRealtime()+3200;
                    stopTicket=state.ticket;
                    v.announceForAccessibility("再点一次停止收音");
                }
            }
            render();
        });
    }

    private boolean confirming() {
        return state.live() && state.ticket==stopTicket && SystemClock.elapsedRealtime()<stopUntil;
    }
    private void render() {
        boolean idle=updateIdle();
        if (first || previousIdle!=idle) {
            first=false;
            previousIdle=idle;
            updates.render();
        }
        panel.render(confirming(),state.background,!requesting && !updates.installing());
    }
    private final Runnable refresh=new Runnable() {
        public void run() {
            if (!started) return;
            render();
            main.postDelayed(this,state.busy()?100:400);
        }
    };
    @Override protected void onStart() {
        super.onStart();
        started=true;
        MicService.visible(true);
        updates.foreground(true);
        refresh.run();
    }
    @Override protected void onResume() {
        super.onResume();
        resumed=true;
        continueStart();
    }
    @Override protected void onPause() {
        resumed=false;
        super.onPause();
    }
    @Override protected void onStop() {
        started=granted=requesting=false;
        stopUntil=0;
        main.removeCallbacks(refresh);
        updates.foreground(false);
        MicService.visible(false);
        super.onStop();
    }
    private boolean need(String permission) {
        return checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED;
    }
    private void scan() {
        if (state.busy() || updates.installing()) return;
        if (need(Manifest.permission.CAMERA)) requestPermissions(new String[]{Manifest.permission.CAMERA},10);
        else startActivityForResult(new Intent(this,Scanner.class),11);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (state.busy() || request!=11 || result!=RESULT_OK || data==null) return;
        String address=data.getStringExtra("address");
        if (!Pairing.validAddress(address) || !BluetoothAdapter.checkBluetoothAddress(address)) return;
        state.address=address;
        state.note="";
        panel.requestLayout();
        render();
    }
    private void begin() {
        if (state.address==null || state.busy() || !resumed || updates.installing()) return;
        ArrayList<String> permissions=new ArrayList<>();
        if (need(Manifest.permission.RECORD_AUDIO)) permissions.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT>=31 && need(Manifest.permission.BLUETOOTH_CONNECT))
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT>=33 && !askedNotifications && need(Manifest.permission.POST_NOTIFICATIONS)) {
            askedNotifications=true;
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!permissions.isEmpty()) {
            requesting=true;
            requestPermissions(permissions.toArray(new String[0]),12);
            return;
        }
        granted=true;
        continueStart();
    }
    @Override public void onRequestPermissionsResult(int id,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(id,permissions,results);
        if (id==10) {
            if (started && !need(Manifest.permission.CAMERA)) scan();
            else state.note="扫码需要相机权限";
            return;
        }
        if (id!=12 || !requesting) return;
        requesting=false;
        if (results.length==0 || !MicService.permitted(this)) {
            state.note="请允许麦克风和附近设备权限";
            render();
            return;
        }
        // Notification permission is optional. In its absence no background audio is allowed.
        granted=true;
        continueStart();
    }
    private void continueStart() {
        if (!granted || !resumed) return;
        granted=false;
        if (!started || state.busy() || updates.installing() || !MicService.permitted(this)) return;
        try {
            BluetoothAdapter adapter=getSystemService(BluetoothManager.class).getAdapter();
            if (adapter==null || !adapter.isEnabled()) state.note="请先打开手机蓝牙";
            else MicService.begin(this);
        } catch(RuntimeException ex) {
            state.note="请检查手机蓝牙与麦克风权限";
        }
        render();
    }
}
