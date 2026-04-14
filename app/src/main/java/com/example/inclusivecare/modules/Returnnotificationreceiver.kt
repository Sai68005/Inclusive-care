package com.example.inclusivecare.modules

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import java.util.*

class ReturnNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {

        // ✅ FIXED TTS
        val tts = TextToSpeech(context, null)
        tts.language = Locale.US
        tts.setSpeechRate(0.9f)

        tts.speak(
            "Returning to Inclusive Care for assistance.",
            TextToSpeech.QUEUE_FLUSH,
            null,
            "AUTO_RETURN"
        )

        // 📳 vibration
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(
                VibrationEffect.createOneShot(1000, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } else {
            vibrator.vibrate(1000)
        }

        // 🚀 bring app to front
        val openIntent = Intent(context, VisualActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }

        context.startActivity(openIntent)
    }
}