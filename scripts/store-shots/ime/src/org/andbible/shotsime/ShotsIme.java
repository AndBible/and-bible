package org.andbible.shotsime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.inputmethodservice.InputMethodService;

/** Store-screenshot helper: types Unicode text into the focused field.
 *  adb shell am broadcast -a org.andbible.shotsime.TEXT --es text '愛' -p org.andbible.shotsime (needs this IME selected). */
public class ShotsIme extends InputMethodService {
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String t = i.getStringExtra("text");
            if (t != null && getCurrentInputConnection() != null) getCurrentInputConnection().commitText(t, 1);
        }
    };
    @Override public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter("org.andbible.shotsime.TEXT");
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED); // adb broadcasts come from outside the app
        } else {
            registerReceiver(receiver, filter); // before API 33 a receiver is exported by default
        }
    }
    @Override public void onDestroy() { unregisterReceiver(receiver); super.onDestroy(); }
    @Override public boolean onEvaluateInputViewShown() { return false; }
}
