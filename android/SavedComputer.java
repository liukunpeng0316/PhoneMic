package local.phonemic;

import android.content.Context;
import android.content.SharedPreferences;

/** Store only the last receiver that confirmed audio. */
final class SavedComputer {
    private static final String FILE = "receiver", KEY = "last_audio_peer";

    static void restore(Context context, MicState state) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
            if (!state.busy() && state.address == null) {
                String address = prefs.getString(KEY, null);
                if (Pairing.validAddress(address)) state.remembered = state.address = address;
            }
        } catch (ClassCastException invalidPreference) {
            // A damaged preference must not prevent scanning a fresh QR code.
        }
    }

    static void confirmed(Context context, MicState state, long ticket) {
        if (!state.live() || ticket != state.ticket || state.knownComputer() ||
            !Pairing.validAddress(state.address)) return;
        SharedPreferences prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY, state.address).apply();
        state.remembered = state.address;
    }
}
