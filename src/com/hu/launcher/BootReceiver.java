package com.hu.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a reboot: brings back the firewall, distance counter and "Keep Spotify ready", if on. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        // The PC link stays off after a reboot (even if Home already brought it up) and gets a fresh PIN.
        if (PcLink.running()) PcLink.stop(c); else PcLink.forget(c);
        Firewall.ensure(c);
        SpotifyKeeper.ensure(c);
        Odometer.ensure(c);
    }
}
