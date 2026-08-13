package com.example.iptv.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.iptv.MainActivity

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = commandFor(intent.action) ?: return
        context.startActivity(Intent(context, command.target).setFlags(command.flags))
    }

    companion object {
        data class BootLaunch(val target: Class<*>, val flags: Int)

        fun commandFor(action: String?): BootLaunch? = if (action == Intent.ACTION_BOOT_COMPLETED) {
            BootLaunch(
                target = MainActivity::class.java,
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        } else {
            null
        }
    }
}
