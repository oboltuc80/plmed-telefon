package pl.plmed.telefon.modules.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * PL-Med T1: PHONE_STATE -> [CallsService]. Bez logowania numerow. Klucz EXTRA_INCOMING_NUMBER rozroznia wersje
 * rozgloszenia (z numerem - dla READ_CALL_LOG); decyzje podejmuje [CallTracker].
 */
class CallsReceiver : BroadcastReceiver(), KoinComponent {
    private val callsService: CallsService by inject()

    override fun onReceive(context: Context, intent: Intent) {
        if (TelephonyManager.ACTION_PHONE_STATE_CHANGED != intent.action) return
        val time = System.currentTimeMillis()

        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> PhoneState.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> PhoneState.OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> PhoneState.IDLE
            else -> return
        }

        @Suppress("DEPRECATION")
        val hasNumberKey = intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)

        @Suppress("DEPRECATION")
        val number = if (hasNumberKey) intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) else null

        val job = callsService.onPhoneState(state, number, hasNumberKey, time) ?: return
        // koniec rozmowy: odczyt rejestru polaczen (do 3 s) - proces ma zyc, dopoki `ended` nie powstanie
        val pending = goAsync()
        job.invokeOnCompletion { pending.finish() }
    }
}
