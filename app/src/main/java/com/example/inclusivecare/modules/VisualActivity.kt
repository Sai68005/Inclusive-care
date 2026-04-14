package com.example.inclusivecare.modules

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.location.*
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.*
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.inclusivecare.R
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.util.*
import java.util.concurrent.Executors

class VisualActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    // ══════════════════════════════════════════════════════════
    //  STATE MACHINE
    // ══════════════════════════════════════════════════════════
    enum class AppState {
        IDLE,
        LISTENING_DESTINATION,
        CONFIRMING_DESTINATION,
        LISTENING_CONFIRM,
        MAPS_OPENED,
        ASKING_READY,
        LISTENING_READY,
        NAVIGATING,
        ALERT
    }
    private var state = AppState.IDLE

    // ══════════════════════════════════════════════════════════
    //  CORE FIELDS
    // ══════════════════════════════════════════════════════════
    private lateinit var tts: TextToSpeech
    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private var destination: String = ""

    private lateinit var previewView: androidx.camera.view.PreviewView
    private lateinit var overlayView: DetectionOverlayView

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    // ══════════════════════════════════════════════════════════
    //  ML KIT
    // ══════════════════════════════════════════════════════════
    private val imageLabeler by lazy {
        ImageLabeling.getClient(
            ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.50f)
                .build()
        )
    }

    private val DANGEROUS_LABELS = setOf(
        "person", "people", "human", "man", "woman", "child", "pedestrian",
        "car", "truck", "bus", "motorcycle", "bicycle", "vehicle",
        "automobile", "van", "auto rickshaw", "rickshaw", "taxi",
        "ambulance", "scooter", "tractor",
        "traffic", "dog", "cat", "cow", "horse", "animal",
        "wall", "pole", "pillar", "fence", "gate", "barrier",
        "stairs", "step", "curb", "hole", "pit",
        "fire", "flame", "smoke", "water", "puddle"
    )

    private var lastObstacleSpeak = 0L
    @Volatile private var isDetecting = false

    // ══════════════════════════════════════════════════════════
    //  AUDIO FOCUS
    // ══════════════════════════════════════════════════════════
    private var audioFocusReq: AudioFocusRequest? = null

    // ══════════════════════════════════════════════════════════
    //  CONSTANTS
    // ══════════════════════════════════════════════════════════
    companion object {
        const val REQ_VOICE         = 100
        const val REQ_CONFIRM_DEST  = 101
        const val REQ_READY         = 102
        const val UTT_CONFIRM       = "UTT_CONFIRM_PROMPT"
        const val UTT_ALERT         = "UTT_OBSTACLE_ALERT"
        const val MAPS_PREVIEW_MS = 5_000L
        const val ALARM_REQUEST     = 7777
        const val NOTIF_CHANNEL_ID  = "return_channel"
        const val NOTIF_ID          = 8888
        // Shared pref key to pass destination to the receiver
        const val PREF_DESTINATION  = "pref_destination"
    }

    // ══════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ══════════════════════════════════════════════════════════

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_visual)

        previewView     = findViewById(R.id.previewView)
        overlayView     = findViewById(R.id.overlayView)
        tts             = TextToSpeech(this, this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager    = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        createNotificationChannel()
        requestPermissions()
        requestExactAlarmPermissionIfNeeded()

        findViewById<Button>(R.id.btnNavigate).setOnClickListener    { startRoadMode() }
        findViewById<Button>(R.id.btnGoText)?.setOnClickListener     { onTextDestinationSubmitted() }
        findViewById<Button>(R.id.btnStartWalking)?.setOnClickListener { onStartWalkingClicked() }

        showStartWalkingButton(false)
        showTextFallback(false)
        // 🏠 HOME MODE
        findViewById<Button>(R.id.btnHomeMode).setOnClickListener {
            Toast.makeText(this, "Home clicked", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, HomeModeActivity::class.java))
        }

// 🚗 ROAD MODE
        findViewById<Button>(R.id.btnRoadMode).setOnClickListener {
            Toast.makeText(this, "Road clicked", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, RoadmodeActivity::class.java))
        }

// 🔍 DETECT
        findViewById<Button>(R.id.btnCameraDetection).setOnClickListener {
            Toast.makeText(this, "Detect clicked", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, ObjectDetectionActivity::class.java))
        }

// 📖 READ
        findViewById<Button>(R.id.btnTextReading).setOnClickListener {
            Toast.makeText(this, "Read clicked", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, SpeechActivity::class.java))
        }

// ⏹ STOP
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            Toast.makeText(this, "Stopped", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /**
     * onResume fires when:
     * (a) User taps our "Return to App" notification → app opens
     * (b) User presses Back manually from Maps
     * Both cases: if state == MAPS_OPENED → ask if ready
     */
    override fun onResume() {
        super.onResume()
        if (state == AppState.MAPS_OPENED) {
            cancelReturnAlarm()   // Cancel pending alarm — we're already back
            // Dismiss the notification if it was shown
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            askIfReady()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        tts.shutdown()
        imageLabeler.close()
        cameraExecutor.shutdown()
        abandonAudioFocus()
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 1 — Ask for destination
    // ══════════════════════════════════════════════════════════

    private fun startRoadMode() {
        state = AppState.LISTENING_DESTINATION
        speak("Road mode activated. Please say your destination, or type it in the box below.")
        showTextFallback(true)
        handler.postDelayed({ launchVoiceInput() }, 2800)
    }

    private fun launchVoiceInput() {
        if (state != AppState.LISTENING_DESTINATION) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your destination")
        }
        try { startActivityForResult(intent, REQ_VOICE) }
        catch (e: ActivityNotFoundException) {
            speak("Voice input not available. Please type your destination below.")
        }
    }

    fun onTextDestinationSubmitted() {
        val input = findViewById<EditText>(R.id.etDestination)
            ?.text?.toString()?.trim() ?: ""
        if (input.isNotEmpty()) confirmDestination(input)
        else speak("Please enter a destination first.")
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 2 — Read destination back LOUDLY and ask Yes/No
    // ══════════════════════════════════════════════════════════

    private fun confirmDestination(dest: String) {
        destination = dest
        showTextFallback(false)
        state = AppState.CONFIRMING_DESTINATION

        tts.setSpeechRate(0.70f)
        tts.setPitch(1.15f)

        val text = "Your destination is... $dest. " +
                "Is this correct? Say Yes to confirm, or No to try again."
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTT_CONFIRM)
    }

    private fun launchConfirmVoice() {
        if (state != AppState.LISTENING_CONFIRM) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT,
                "Is \"$destination\" correct? Say Yes or No")
        }
        try { startActivityForResult(intent, REQ_CONFIRM_DEST) }
        catch (e: ActivityNotFoundException) {
            openGoogleMaps(destination)
        }
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 3 — Open Google Maps + schedule notification alarm
    //
    //  Why notification instead of directly opening app:
    //  Android 10+ blocks background Activity starts.
    //  BroadcastReceiver CAN show a notification from background.
    //  The notification has a "Return to App" tap action AND
    //  is announced aloud by TalkBack for blind users.
    //
    //  Flow:
    //  openGoogleMaps()
    //    → startActivity(Maps)
    //    → scheduleReturnAlarm()  [AlarmManager, 10s]
    //        → ReturnNotificationReceiver fires
    //            → shows heads-up notification
    //                → user taps notification
    //                    → VisualActivity resumes
    //                        → onResume → askIfReady()
    // ══════════════════════════════════════════════════════════

    private fun openGoogleMaps(dest: String) {
        state = AppState.MAPS_OPENED
        tts.setSpeechRate(0.9f)
        tts.setPitch(1.0f)

        // Save destination so ReturnNotificationReceiver can show it in the notification
        getSharedPreferences("visual_prefs", Context.MODE_PRIVATE)
            .edit().putString(PREF_DESTINATION, dest).apply()

        val uri = Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=w")
        val mapsIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
        }
        if (mapsIntent.resolveActivity(packageManager) != null) {
            startActivity(mapsIntent)
        } else {
            startActivity(
                Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/maps/dir/?api=1" +
                            "&destination=${Uri.encode(dest)}&travelmode=walking"))
            )
        }

        scheduleReturnAlarm()
    }

    // ── AlarmManager schedules ReturnNotificationReceiver ────
    private fun scheduleReturnAlarm() {
        val receiverIntent = Intent(this, ReturnNotificationReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            this, ALARM_REQUEST, receiverIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = SystemClock.elapsedRealtime() + MAPS_PREVIEW_MS

        try {
            when {
                // Android 12+: MUST check canScheduleExactAlarms() — if not granted,
                // setExactAndAllowWhileIdle throws SecurityException silently on some devices
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (alarmManager.canScheduleExactAlarms()) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                    } else {
                        // Falls back to inexact — still fires within ~10-15s, acceptable
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                else ->
                    alarmManager.setExact(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (e: SecurityException) {
            // Final fallback — guaranteed to fire eventually
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
        }
    }

    private fun cancelReturnAlarm() {
        val receiverIntent = Intent(this, ReturnNotificationReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            this, ALARM_REQUEST, receiverIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pendingIntent)
    }

    // ── Notification channel (required for Android 8+) ───────
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "Navigation Return",
                NotificationManager.IMPORTANCE_HIGH   // HIGH = heads-up popup over Maps
            ).apply {
                description = "Prompts user to return to InclusiveCare after Maps preview"
                enableVibration(true)
                setShowBadge(true)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 4 — "Are you ready to walk?"
    // ══════════════════════════════════════════════════════════

    private fun askIfReady() {
        if (state != AppState.MAPS_OPENED) return
        state = AppState.ASKING_READY
        showStartWalkingButton(true)
        speak("You are back in the app. Are you ready to start walking to $destination? " +
                "Say Yes to begin, or press the Start Walking button.")
        handler.postDelayed({ launchReadyVoice() }, 4000)
    }

    private fun launchReadyVoice() {
        if (state != AppState.ASKING_READY && state != AppState.LISTENING_READY) return
        state = AppState.LISTENING_READY
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT,
                "Ready to walk to $destination? Say Yes or No")
        }
        try { startActivityForResult(intent, REQ_READY) }
        catch (e: ActivityNotFoundException) {
            speak("Voice input unavailable. Press the Start Walking button when ready.")
        }
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 5 — Start walking
    // ══════════════════════════════════════════════════════════

    private fun onUserReady() {
        state = AppState.NAVIGATING
        showStartWalkingButton(false)
        abandonAudioFocus()
        tts.setSpeechRate(0.9f)

        speak("Navigation started. Google Maps is running in background. " +
                "I will guide you for obstacles.")

        startCamera()
        startLocationUpdates()

        // ✅ DO NOT OPEN MAPS AGAIN
    }

    private fun openGoogleMapsNavigation() {
        val uri = Uri.parse("google.navigation:q=${Uri.encode(destination)}&mode=w")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        }
    }

    fun onStartWalkingClicked() {
        showStartWalkingButton(false)
        onUserReady()
    }

    // ══════════════════════════════════════════════════════════
    //  ACTIVITY RESULTS
    // ══════════════════════════════════════════════════════════

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val spoken = if (resultCode == RESULT_OK)
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.lowercase(Locale.US) ?: "" else ""

        when (requestCode) {
            REQ_VOICE -> {
                if (spoken.isNotBlank()) confirmDestination(spoken)
                else {
                    speak("Sorry, I didn't catch that. Please say or type your destination.")
                    state = AppState.LISTENING_DESTINATION
                    showTextFallback(true)
                }
            }
            REQ_CONFIRM_DEST -> {
                when {
                    spoken.contains("yes") || spoken.contains("correct") ||
                            spoken.contains("yeah") || spoken.contains("yep") ||
                            spoken.contains("sure") || spoken.contains("ok") -> {
                        tts.setSpeechRate(0.9f)
                        speak("Great. Opening Google Maps to $destination now.")
                        handler.postDelayed({ openGoogleMaps(destination) }, 2000)
                    }
                    spoken.contains("no") || spoken.contains("wrong") ||
                            spoken.contains("nope") || spoken.contains("change") -> {
                        tts.setSpeechRate(0.9f)
                        speak("Okay, let us try again. Please say your destination.")
                        state = AppState.LISTENING_DESTINATION
                        showTextFallback(true)
                        handler.postDelayed({ launchVoiceInput() }, 2200)
                    }
                    else -> {
                        speak("I did not catch that. Your destination is $destination. " +
                                "Say Yes if correct, or No to change it.")
                        state = AppState.LISTENING_CONFIRM
                        handler.postDelayed({ launchConfirmVoice() }, 3000)
                    }
                }
            }
            REQ_READY -> {
                when {
                    spoken.contains("yes") || spoken.contains("ready") ||
                            spoken.contains("yeah") || spoken.contains("go") ||
                            spoken.contains("sure") || spoken.contains("ok") -> onUserReady()
                    spoken.contains("no") || spoken.contains("wait") ||
                            spoken.contains("not") -> {
                        speak("Okay, take your time. I will ask again shortly.")
                        state = AppState.ASKING_READY
                        handler.postDelayed({ launchReadyVoice() }, 7000)
                    }
                    else -> {
                        speak("I did not catch that. Are you ready to walk? Say Yes or No.")
                        state = AppState.ASKING_READY
                        handler.postDelayed({ launchReadyVoice() }, 3000)
                    }
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════
    //  CAMERA
    // ══════════════════════════════════════════════════════════

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            analysis.setAnalyzer(cameraExecutor) { imageProxy -> analyzeFrame(imageProxy) }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) { e.printStackTrace() }
        }, ContextCompat.getMainExecutor(this))
    }

    // ══════════════════════════════════════════════════════════
    //  ML KIT DETECTION
    // ══════════════════════════════════════════════════════════

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyzeFrame(imageProxy: ImageProxy) {
        if (state != AppState.NAVIGATING && state != AppState.ALERT) {
            imageProxy.close(); return
        }
        if (isDetecting) { imageProxy.close(); return }
        val mediaImage = imageProxy.image
        if (mediaImage == null) { imageProxy.close(); return }
        isDetecting = true
        val inputImage = InputImage.fromMediaImage(
            mediaImage, imageProxy.imageInfo.rotationDegrees)
        imageLabeler.process(inputImage)
            .addOnSuccessListener { labels ->
                isDetecting = false
                imageProxy.close()
                if (labels.isEmpty()) return@addOnSuccessListener
                val overlayItems = mutableListOf<Pair<RectF, String>>()
                var y = 20f
                labels.filter { it.confidence > 0.50f }.take(6).forEach { label ->
                    overlayItems.add(Pair(RectF(16f, y, 600f, y + 60f),
                        "${label.text}  ${(label.confidence * 100).toInt()}%"))
                    y += 70f
                }
                runOnUiThread { overlayView.detections = overlayItems }
                val topDanger = labels
                    .filter { it.confidence > 0.55f }
                    .sortedByDescending { it.confidence }
                    .firstOrNull { label ->
                        val lbl = label.text.lowercase()
                        DANGEROUS_LABELS.any { d -> lbl.contains(d) }
                    }
                val now = System.currentTimeMillis()
                if (topDanger != null && now - lastObstacleSpeak > 5000) {
                    lastObstacleSpeak = now
                    val alert = buildAlert(topDanger.text.lowercase())
                    runOnUiThread { speakAlert(alert) }
                }
            }
            .addOnFailureListener { e ->
                isDetecting = false
                imageProxy.close()
                e.printStackTrace()
            }
    }

    private fun buildAlert(label: String): String = when {
        label.contains("person") || label.contains("people") ||
                label.contains("human") || label.contains("pedestrian") ||
                label.contains("man")   || label.contains("woman") ||
                label.contains("child")       -> "Caution! A person is ahead of you. Slow down."
        label.contains("car")         -> "Warning! A car is nearby. Stop and wait."
        label.contains("truck")       -> "Warning! A truck is nearby. Move to the side."
        label.contains("bus")         -> "Warning! A bus is approaching. Stay on the footpath."
        label.contains("motorcycle") ||
                label.contains("scooter")     -> "Caution! A motorcycle is close. Step aside."
        label.contains("bicycle")     -> "Caution! A bicycle is approaching. Move aside."
        label.contains("rickshaw") ||
                label.contains("auto")        -> "Caution! An auto rickshaw is nearby."
        label.contains("vehicle") ||
                label.contains("van") ||
                label.contains("automobile")  -> "Warning! A vehicle is nearby. Please wait."
        label.contains("dog")         -> "Caution! A dog is nearby. Slow down."
        label.contains("cow")         -> "Caution! A cow is on the road. Stop and wait."
        label.contains("animal")      -> "Caution! An animal is ahead."
        label.contains("stairs") ||
                label.contains("step")        -> "Caution! Stairs ahead. Watch your footing."
        label.contains("pole") ||
                label.contains("pillar")      -> "Caution! A pole is directly ahead. Move to the side."
        label.contains("fire") ||
                label.contains("flame")       -> "Warning! Fire detected. Move away immediately."
        label.contains("traffic")     -> "Warning! Traffic ahead. Be very careful."
        else -> "Obstacle detected ahead: $label. Proceed with caution."
    }

    // ══════════════════════════════════════════════════════════
    //  AUDIO FOCUS
    // ══════════════════════════════════════════════════════════

    private fun speakAlert(text: String) {
        state = AppState.ALERT
        requestAudioFocus()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTT_ALERT)
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setOnAudioFocusChangeListener { }
                .build()
            audioFocusReq = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusReq?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }

    private fun releaseAfterAlert() {
        handler.postDelayed({
            abandonAudioFocus()
            if (state == AppState.ALERT) state = AppState.NAVIGATING
        }, 300)
    }

    // ══════════════════════════════════════════════════════════
    //  TTS
    // ══════════════════════════════════════════════════════════

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setSpeechRate(0.9f)
            tts.setPitch(1.0f)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onError(id: String?) {
                    when (id) {
                        UTT_ALERT -> releaseAfterAlert()
                        UTT_CONFIRM -> handler.post {
                            state = AppState.LISTENING_CONFIRM
                            handler.postDelayed({ launchConfirmVoice() }, 500)
                        }
                    }
                }
                override fun onDone(id: String?) {
                    when (id) {
                        UTT_ALERT -> releaseAfterAlert()
                        UTT_CONFIRM -> handler.post {
                            state = AppState.LISTENING_CONFIRM
                            handler.postDelayed({ launchConfirmVoice() }, 800)
                        }
                    }
                }
            })
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
    }

    // ══════════════════════════════════════════════════════════
    //  LOCATION
    // ══════════════════════════════════════════════════════════

    private fun startLocationUpdates() {
        if (ActivityCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED) return
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER, 5000L, 2f) { }
    }

    // ══════════════════════════════════════════════════════════
    //  UI HELPERS
    // ══════════════════════════════════════════════════════════

    private fun showTextFallback(visible: Boolean) {
        findViewById<View>(R.id.layoutTextFallback)?.visibility =
            if (visible) View.VISIBLE else View.GONE
    }

    private fun showStartWalkingButton(visible: Boolean) {
        findViewById<View>(R.id.btnStartWalking)?.visibility =
            if (visible) View.VISIBLE else View.GONE
    }

    // ══════════════════════════════════════════════════════════
    //  PERMISSIONS
    // ══════════════════════════════════════════════════════════

    private fun requestPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        // Android 13+: POST_NOTIFICATIONS must be requested at RUNTIME — manifest alone is not enough
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
    }

    // Android 12+: if exact alarm permission not granted, open the system settings page for it
    private fun requestExactAlarmPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (!am.canScheduleExactAlarms()) {
                // Open "Alarms & Reminders" settings so user can grant it once
                val intent = Intent(
                    android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:$packageName")
                )
                try { startActivity(intent) } catch (e: Exception) { /* ignore */ }
            }
        }
    }
}