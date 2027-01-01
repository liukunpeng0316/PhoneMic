package local.phonemic;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** A stale notification cannot start the service, or stop a newer stream. */
public final class MicStop extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent) {
        MicService.stop(intent.getLongExtra("ticket",0),"已停止收音");
    }
}
