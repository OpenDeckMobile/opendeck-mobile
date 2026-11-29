package dev.opendeck.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import dev.opendeck.mobile.ui.isDefaultHome

/**
 * Reopens OpenDeck after an update when it is the phone's home app. Installing an update kills the app, and a
 * keypad phone would then sit on the system's fallback launcher until someone presses Home. Android 10 and newer
 * let an app in the background open an activity only with "Display over other apps" allowed; without it Android
 * blocks the start and nothing changes.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED || !context.isDefaultHome()) return
        Log.i(TAG, "updated while the home app, reopening (display over other apps: ${Settings.canDrawOverlays(context)})")
        context.startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setClass(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private companion object {
        const val TAG = "OpenDeck"
    }
}
