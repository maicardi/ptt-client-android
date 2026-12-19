package com.github.devapro.pttdroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import com.github.devapro.pttdroid.MainActivity
import com.github.devapro.pttdroid.R
import com.github.devapro.pttdroid.domain.PttState
import com.github.devapro.pttdroid.domain.PhoneState
import com.github.devapro.pttdroid.domain.PhonePhase
import com.github.devapro.pttdroid.shared.resources.*
import com.github.devapro.pttdroid.ui.PttUiStatus
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/**
 * Builds the foreground-service notification and its actions.
 *
 * [ensureChannel] and [build] are `suspend`: their strings are now Compose Multiplatform
 * [org.jetbrains.compose.resources.StringResource]s, and the only non-composable accessor,
 * `getString`/`getPluralString`, suspends. Callers run them from a coroutine already — see
 * `PttForegroundService` — rather than blocking the service's main thread.
 */
object PttNotifications {

    const val CHANNEL_ID = "ptt_session"
    const val NOTIFICATION_ID = 1001
    const val PHONE_NOTIFICATION_ID = 1002
    private const val PHONE_CHANNEL_ID = "wt_phone_calls"
    suspend fun ensurePhoneChannel(context:Context){
        if(Build.VERSION.SDK_INT<26)return
        val manager=context.getSystemService<NotificationManager>() ?: return
        if(manager.getNotificationChannel(PHONE_CHANNEL_ID)!=null)return
        manager.createNotificationChannel(NotificationChannel(PHONE_CHANNEL_ID,getString(Res.string.phone_mode),NotificationManager.IMPORTANCE_HIGH).apply {setSound(null,null);enableVibration(false);lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
    }
    suspend fun buildPhone(context:Context,phone:PhoneState):Notification {
        val open=PendingIntent.getActivity(context,1002,Intent(context,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val ringing=phone.phase==PhonePhase.RINGING
        val builder=NotificationCompat.Builder(context,PHONE_CHANNEL_ID).setSmallIcon(R.drawable.ic_ptt_notification)
            .setContentTitle(phone.peer).setContentText(getString(when(phone.phase){PhonePhase.RINGING->Res.string.phone_incoming;PhonePhase.DIALING->Res.string.phone_dialing;PhonePhase.CONNECTED->Res.string.phone_connected;PhonePhase.RECONNECTING->Res.string.phone_reconnecting;PhonePhase.ENDING->Res.string.phone_ending;else->Res.string.phone_connecting}))
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_HIGH).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        if(ringing)builder.addAction(0,getString(Res.string.phone_answer),PttServiceCommands.phonePendingIntent(context,PttServiceCommands.ACTION_PHONE_ACCEPT,phone.id))
        builder.addAction(0,getString(if(ringing)Res.string.phone_decline else Res.string.phone_hangup),PttServiceCommands.phonePendingIntent(context,PttServiceCommands.ACTION_PHONE_END,phone.id))
        phone.connectedAt?.let{builder.setWhen(it).setUsesChronometer(true)}
        return builder.build()
    }

    suspend fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService<NotificationManager>() ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(Res.string.notification_channel_name),
            // LOW: this notification is a persistent status surface, not an alert.
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(Res.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    suspend fun build(context: Context, state: PttState, childMode: Boolean = false): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = getString(Res.string.notification_title, state.channel)
        // Same vocabulary as the app screen and the widget — this notification is often the
        // only visible surface, and it should not invent its own wording for the same state.
        val status = PttUiStatus.of(state)
        val text = when (status) {
            PttUiStatus.RECEIVING -> getString(
                Res.string.status_receiving_from,
                state.floorHolderName ?: getString(Res.string.someone),
            )

            PttUiStatus.READY -> getPluralString(
                Res.plurals.peers_online,
                state.peers,
                state.peers,
            )

            else -> getString(status.labelRes)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ptt_notification)
            .setContentTitle(title)
            .setContentText(if (state.voxListening) text + " · " + getString(
                if (state.isTransmitting) Res.string.vox_transmitting else Res.string.vox_listening,
            ) else text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        // A notification action is a discrete tap, so transmit is a toggle here — the same
        // constraint as the widget. Press-and-hold only works in the app and the overlay.
        if (!state.phone.busy && !state.phoneMode && (state.isConnected || state.directTarget!=null || state.isRecordingDirect)) {
            val toggleLabel = if (state.isTransmitting || state.isRecordingDirect) {
                Res.string.action_stop_talking
            } else {
                Res.string.action_start_talking
            }
            builder.addAction(
                0,
                getString(toggleLabel),
                PttServiceCommands.pendingIntent(context, PttServiceCommands.ACTION_TOGGLE_TALK),
            )
        }
        if (!childMode) builder.addAction(
            0,
            getString(Res.string.action_stop_service),
            PttServiceCommands.pendingIntent(context, PttServiceCommands.ACTION_STOP),
        )

        return builder.build()
    }
}
