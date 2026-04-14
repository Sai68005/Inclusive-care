package com.example.inclusivecare.modules
import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.location.*
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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
import com.google.android.gms.maps.*
import com.google.android.gms.maps.model.*
import okhttp3.*
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.*
import java.util.concurrent.Executors


class RoadmodeActivity : AppCompatActivity(),
    OnMapReadyCallback,
    TextToSpeech.OnInitListener {

    // ───── STATE ─────
    enum class AppState {
        IDLE, LISTENING_DESTINATION, FETCHING_ROUTE,
        LISTENING_READY, NAVIGATING, ALERT
    }
    private var state = AppState.IDLE

    // ───── UI ─────
    private lateinit var mapFragment: SupportMapFragment
    private lateinit var previewView: androidx.camera.view.PreviewView
    private lateinit var overlayView: DetectionOverlayView
    private lateinit var tvStep: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnStart: Button
    private lateinit var layoutTextFallback: LinearLayout
    private lateinit var etDestination: EditText

    // ───── MAP ─────
    private var googleMap: GoogleMap? = null
    private var currentPolyline: Polyline? = null
    private var currentMarker: Marker? = null
    private var destinationMarker: Marker? = null

    // ───── LOCATION ─────
    private lateinit var locationManager: LocationManager
    private var currentLocation: Location? = null

    // ───── NAVIGATION ─────
    private val httpClient = OkHttpClient()
    private var navSteps = mutableListOf<NavStep>()
    private var currentStepIndex = 0
    private var destination = ""

    data class NavStep(
        val instruction: String,
        val distance: String,
        val endLat: Double,
        val endLng: Double
    )

    // ───── TTS ─────
    private lateinit var tts: TextToSpeech
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    // ───── CAMERA / DETECTION ─────
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var tflite: Interpreter? = null
    private var lastAlertTime = 0L

    private val INPUT_SIZE = 300
    private val NUM_DETECTIONS = 10
    private val CONFIDENCE_THRESHOLD = 0.55f

    private val DANGEROUS_CLASSES = mapOf(
        1 to "person",   2 to "bicycle",  3 to "car",
        4 to "motorcycle", 6 to "bus",    8 to "truck"
    )

    // ───── ORS API KEY ─────
    private val ORS_API_KEY = "eyJvcmciOiI1YjNjZTM1OTc4NTExMTAwMDFjZjYyNDgiLCJpZCI6ImMyYzI1NTcyYmViNjQ2M2JhMzU5MWU0OWRlNzBmNzRlIiwiaCI6Im11cm11cjY0In0="

    // ══════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ══════════════════════════════════════════════════════════

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_roadmode)   // ✅ layout name fixed

        bindViews()
        setupMap()

        tts = TextToSpeech(this, this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        loadMobileNetSSD()
        requestPermissions()

        btnStart.setOnClickListener { onStartWalkingClicked() }
        findViewById<Button>(R.id.btnGoText).setOnClickListener { onTextSubmitted() }

    }

    private fun bindViews() {
        previewView        = findViewById(R.id.previewView)
        overlayView        = findViewById(R.id.overlayView)
        tvStep             = findViewById(R.id.tvStep)
        tvStatus           = findViewById(R.id.tvStatus)
        btnStart           = findViewById(R.id.btnStartWalking)
        layoutTextFallback = findViewById(R.id.layoutTextFallback)
        etDestination      = findViewById(R.id.etDestination)
        mapFragment        = supportFragmentManager
            .findFragmentById(R.id.mapFragment) as SupportMapFragment
    }

    private fun setupMap() { mapFragment.getMapAsync(this) }

    override fun onMapReady(map: GoogleMap) {
        googleMap = map
        map.uiSettings.isZoomControlsEnabled = false
        map.uiSettings.isMyLocationButtonEnabled = false
        try {
            if (ActivityCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED) {
                map.isMyLocationEnabled = true
            }
        } catch (e: Exception) { /* permission not yet granted */ }
        handler.postDelayed({ startRoadMode() }, 500)
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 1 — Ask destination
    // ══════════════════════════════════════════════════════════

    private fun startRoadMode() {
        state = AppState.LISTENING_DESTINATION
        setStatus("Listening for destination…")
        speak("Road mode activated. Say your destination, or type it below.")
        showTextFallback(true)
        handler.postDelayed({ launchVoiceInput() }, 2800)
    }

    private fun launchVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your destination")
        }
        try { startActivityForResult(intent, REQ_VOICE) }
        catch (e: ActivityNotFoundException) {
            speak("Voice unavailable. Please type your destination.")
        }
    }

    fun onTextSubmitted() {
        val text = etDestination.text.toString().trim()
        if (text.isNotEmpty()) onDestinationReceived(text)
        else speak("Please enter a destination.")
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 2 — Fetch route from OpenRouteService
    // ══════════════════════════════════════════════════════════

    private fun onDestinationReceived(dest: String) {
        destination = dest
        showTextFallback(false)
        state = AppState.FETCHING_ROUTE
        setStatus("Fetching route to $dest…")
        speak("Got it. Finding walking route to $dest.")
        startLocationUpdates()
        handler.postDelayed({ fetchRoute() }, 3000)
    }

    private fun fetchRoute() {
        val loc = currentLocation
        if (loc == null) {
            speak("Could not get your location. Please ensure GPS is on.")
            handler.postDelayed({ fetchRoute() }, 3000)
            return
        }

        val geocodeUrl = "https://api.openrouteservice.org/geocode/search" +
                "?api_key=$ORS_API_KEY" +
                "&text=${destination.replace(" ", "+")}" +
                "&size=1"

        val geocodeReq = Request.Builder().url(geocodeUrl).build()
        httpClient.newCall(geocodeReq).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    speak("Network error. Please check your internet connection.")
                    setStatus("Network error")
                }
            }
            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string() ?: return
                try {
                    val json     = JSONObject(body)
                    val features = json.getJSONArray("features")
                    if (features.length() == 0) {
                        runOnUiThread {
                            speak("Destination not found. Please try again.")
                            startRoadMode()
                        }
                        return
                    }
                    val coords  = features.getJSONObject(0)
                        .getJSONObject("geometry")
                        .getJSONArray("coordinates")
                    val destLng = coords.getDouble(0)
                    val destLat = coords.getDouble(1)
                    fetchDirections(loc.latitude, loc.longitude, destLat, destLng)
                } catch (e: Exception) {
                    runOnUiThread {
                        speak("Error processing route. Please try again.")
                        setStatus("Route error")
                    }
                }
            }
        })
    }

    private fun fetchDirections(
        startLat: Double, startLng: Double,
        endLat: Double,   endLng: Double
    ) {
        val url = "https://api.openrouteservice.org/v2/directions/foot-walking" +
                "?api_key=$ORS_API_KEY" +
                "&start=$startLng,$startLat" +
                "&end=$endLng,$endLat"

        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    speak("Could not fetch directions. Check internet.")
                    setStatus("Direction error")
                }
            }
            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string() ?: return
                try { parseRouteAndDraw(body, endLat, endLng) }
                catch (e: Exception) {
                    runOnUiThread { speak("Error reading route. Please try again.") }
                }
            }
        })
    }

    private fun parseRouteAndDraw(json: String, destLat: Double, destLng: Double) {
        val root     = JSONObject(json)
        val features = root.getJSONArray("features")
        val feature  = features.getJSONObject(0)
        val geometry = feature.getJSONObject("geometry")
        val coords   = geometry.getJSONArray("coordinates")
        val props    = feature.getJSONObject("properties")
        val segments = props.getJSONArray("segments")
        val steps    = segments.getJSONObject(0).getJSONArray("steps")

        val polyPoints = mutableListOf<LatLng>()
        for (i in 0 until coords.length()) {
            val c = coords.getJSONArray(i)
            polyPoints.add(LatLng(c.getDouble(1), c.getDouble(0)))
        }

        navSteps.clear()
        for (i in 0 until steps.length()) {
            val step        = steps.getJSONObject(i)
            val rawInstr    = step.getString("instruction")
            val distMeters  = step.getDouble("distance").toInt()
            val stepCoords  = step.getJSONArray("way_points")
            val endCoordIdx = stepCoords.getInt(1)
            val endCoord    = coords.getJSONArray(endCoordIdx)
            navSteps.add(NavStep(
                instruction = makeBlindFriendly(rawInstr, distMeters),
                distance    = formatDistance(distMeters),
                endLat      = endCoord.getDouble(1),
                endLng      = endCoord.getDouble(0)
            ))
        }

        runOnUiThread {
            currentPolyline?.remove()
            currentPolyline = googleMap?.addPolyline(
                PolylineOptions()
                    .addAll(polyPoints)
                    .width(12f)
                    .color(Color.parseColor("#1976D2"))
                    .geodesic(true)
            )
            destinationMarker?.remove()
            destinationMarker = googleMap?.addMarker(
                MarkerOptions()
                    .position(LatLng(destLat, destLng))
                    .title(destination)
            )
            val bounds = LatLngBounds.builder()
            polyPoints.forEach { bounds.include(it) }
            googleMap?.animateCamera(
                CameraUpdateFactory.newLatLngBounds(bounds.build(), 80)
            )
            currentStepIndex = 0
            state = AppState.LISTENING_READY
            setStatus("Route found. ${navSteps.size} steps.")
            speak("Route found to $destination. ${navSteps.size} steps. Are you ready to walk?")
            handler.postDelayed({ launchReadyVoiceInput() }, 4000)
        }
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 3 — "Are you ready?"
    // ══════════════════════════════════════════════════════════

    private fun launchReadyVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Are you ready to walk? Say Yes or No")
        }
        try { startActivityForResult(intent, REQ_READY) }
        catch (e: ActivityNotFoundException) {
            btnStart.visibility = View.VISIBLE
            speak("Press Start Walking when you are ready.")
        }
    }

    // ══════════════════════════════════════════════════════════
    //  STEP 4 — Navigate + detect simultaneously
    // ══════════════════════════════════════════════════════════

    private fun onUserReady() {
        state = AppState.NAVIGATING
        btnStart.visibility = View.GONE
        setStatus("Navigating…")
        startCamera()
        speakCurrentStep()
    }

    private fun onStartWalkingClicked() {
        btnStart.visibility = View.GONE
        onUserReady()
    }

    private fun speakCurrentStep() {
        if (currentStepIndex >= navSteps.size) {
            speak("You have reached your destination. $destination.")
            setStatus("Arrived at $destination")
            state = AppState.IDLE
            return
        }
        val step = navSteps[currentStepIndex]
        tvStep.text = "Step ${currentStepIndex + 1}: ${step.instruction}"
        setStatus("Step ${currentStepIndex + 1} of ${navSteps.size}")
        speak(step.instruction)
    }

    private fun checkStepProgress(location: Location) {
        if (state != AppState.NAVIGATING) return
        if (currentStepIndex >= navSteps.size) return

        val step    = navSteps[currentStepIndex]
        val stepEnd = Location("").apply {
            latitude  = step.endLat
            longitude = step.endLng
        }
        if (location.distanceTo(stepEnd) < 15f) {
            currentStepIndex++
            handler.postDelayed({ speakCurrentStep() }, 1000)
        }
        googleMap?.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(location.latitude, location.longitude), 18f
            )
        )
        val pos = LatLng(location.latitude, location.longitude)
        currentMarker?.remove()
        currentMarker = googleMap?.addMarker(
            MarkerOptions().position(pos).title("You")
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_BLUE))
        )
    }

    // ══════════════════════════════════════════════════════════
    //  ACTIVITY RESULT
    // ══════════════════════════════════════════════════════════

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_VOICE -> {
                if (resultCode == RESULT_OK) {
                    val spoken = data
                        ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()
                    if (!spoken.isNullOrBlank()) onDestinationReceived(spoken)
                    else speak("Didn't catch that. Please type your destination.")
                }
            }
            REQ_READY -> {
                if (resultCode == RESULT_OK) {
                    val answer = data
                        ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()?.lowercase(Locale.US) ?: ""
                    when {
                        answer.contains("yes") || answer.contains("ready") ||
                                answer.contains("yeah") || answer.contains("ok") -> onUserReady()
                        answer.contains("no") || answer.contains("wait") -> {
                            speak("Okay. I will ask again shortly.")
                            handler.postDelayed({ launchReadyVoiceInput() }, 6000)
                        }
                        else -> {
                            speak("Didn't catch that. Are you ready to walk?")
                            handler.postDelayed({ launchReadyVoiceInput() }, 2500)
                        }
                    }
                } else {
                    btnStart.visibility = View.VISIBLE
                    speak("Press Start Walking when you are ready.")
                }
            }
        }
    }

    // ══════════════════════════════════════════════════════════
    //  CAMERA + MOBILENET-SSD
    // ══════════════════════════════════════════════════════════

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview  = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor) { image -> runDetection(image) }

            provider.unbindAll()
            provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun loadMobileNetSSD() {
        try {
            val afd   = assets.openFd("ssd_mobilenet_v1.tflite")
            val fis   = FileInputStream(afd.fileDescriptor)
            val model = fis.channel.map(
                FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
            tflite = Interpreter(model, Interpreter.Options().apply { setNumThreads(2) })
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun runDetection(image: ImageProxy) {
        if (state != AppState.NAVIGATING || tflite == null) {
            image.close(); return
        }
        val bitmap = imageProxyToBitmap(image) ?: run { image.close(); return }
        val scaled  = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val input   = bitmapToByteBuffer(scaled)

        val outBoxes   = Array(1) { Array(NUM_DETECTIONS) { FloatArray(4) } }
        val outClasses = Array(1) { FloatArray(NUM_DETECTIONS) }
        val outScores  = Array(1) { FloatArray(NUM_DETECTIONS) }
        val outCount   = Array(1) { FloatArray(1) }

        try {
            tflite!!.runForMultipleInputsOutputs(
                arrayOf(input),
                mapOf(0 to outBoxes, 1 to outClasses, 2 to outScores, 3 to outCount)
            )
        } catch (e: Exception) { image.close(); return }

        val boxes    = mutableListOf<Pair<RectF, String>>()
        var topLabel : String? = null
        var topScore = 0f
        val W = image.width.toFloat()
        val H = image.height.toFloat()
        val count = outCount[0][0].toInt().coerceAtMost(NUM_DETECTIONS)

        for (i in 0 until count) {
            val score   = outScores[0][i]
            if (score < CONFIDENCE_THRESHOLD) continue
            val classId = outClasses[0][i].toInt() + 1
            val label   = DANGEROUS_CLASSES[classId] ?: continue
            val top    = outBoxes[0][i][0] * H
            val left   = outBoxes[0][i][1] * W
            val bottom = outBoxes[0][i][2] * H
            val right  = outBoxes[0][i][3] * W
            boxes.add(Pair(RectF(left, top, right, bottom),
                "$label ${(score * 100).toInt()}%"))
            if (score > topScore) { topScore = score; topLabel = label }
        }

        runOnUiThread { overlayView.setResults(boxes) }

        val now = System.currentTimeMillis()
        if (topLabel != null && now - lastAlertTime > 5000) {
            lastAlertTime = now
            val alert = buildAlert(topLabel!!)
            runOnUiThread { speakAlert(alert) }
        }
        image.close()
    }

    private fun buildAlert(label: String) = when (label) {
        "person"     -> "Caution! A person is ahead of you. Slow down."
        "car"        -> "Warning! A car is nearby. Stop and wait."
        "truck"      -> "Warning! A truck is nearby. Move to the side."
        "bus"        -> "Warning! A bus is approaching. Stay on the footpath."
        "motorcycle" -> "Caution! A motorcycle is close. Step aside carefully."
        "bicycle"    -> "Caution! A bicycle is approaching. Move slightly aside."
        else         -> "Obstacle ahead. Proceed with caution."
    }

    // ══════════════════════════════════════════════════════════
    //  AUDIO FOCUS
    // ══════════════════════════════════════════════════════════

    private fun speakAlert(text: String) {
        state = AppState.ALERT
        requestAudioFocus()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ALERT)
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setOnAudioFocusChangeListener {}
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }

    // ══════════════════════════════════════════════════════════
    //  LOCATION
    // ══════════════════════════════════════════════════════════

    private fun startLocationUpdates() {
        if (ActivityCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED) return
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER, 2000L, 5f
        ) { location ->
            currentLocation = location
            checkStepProgress(location)
        }
    }

    // ══════════════════════════════════════════════════════════
    //  TTS
    // ══════════════════════════════════════════════════════════

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setSpeechRate(0.9f)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onError(id: String?) { resumeAfterAlert(id) }
                override fun onDone(id: String?)  { resumeAfterAlert(id) }
            })
        }
    }

    private fun resumeAfterAlert(id: String?) {
        if (id == UTTERANCE_ALERT) {
            handler.postDelayed({
                abandonAudioFocus()
                if (state == AppState.ALERT) state = AppState.NAVIGATING
            }, 300)
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
    }

    // ══════════════════════════════════════════════════════════
    //  HELPERS
    // ══════════════════════════════════════════════════════════

    private fun makeBlindFriendly(raw: String, distMeters: Int): String {
        val dist = formatDistance(distMeters)
        return when {
            raw.contains("left",  ignoreCase = true) -> "Turn left. Then walk $dist."
            raw.contains("right", ignoreCase = true) -> "Turn right. Then walk $dist."
            raw.contains("straight", ignoreCase = true) ||
                    raw.contains("Continue", ignoreCase = true) -> "Walk straight for $dist."
            raw.contains("roundabout", ignoreCase = true) ->
                "Enter the roundabout and take the exit. Walk $dist."
            raw.contains("destination", ignoreCase = true) ->
                "Your destination is ahead. Walk $dist."
            else -> "$raw. Walk $dist."
        }
    }

    private fun formatDistance(meters: Int): String =
        if (meters < 1000) "$meters meters"
        else "${"%.1f".format(meters / 1000.0)} kilometers"

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val yBuf = image.planes[0].buffer
            val uBuf = image.planes[1].buffer
            val vBuf = image.planes[2].buffer
            val nv21 = ByteArray(yBuf.remaining() + uBuf.remaining() + vBuf.remaining())
            yBuf.get(nv21, 0, yBuf.remaining())
            vBuf.get(nv21, yBuf.capacity(), vBuf.remaining())
            uBuf.get(nv21, yBuf.capacity() + vBuf.capacity(), uBuf.remaining())
            val yuvImg = android.graphics.YuvImage(
                nv21, android.graphics.ImageFormat.NV21, image.width, image.height, null)
            val out = ByteArrayOutputStream()
            yuvImg.compressToJpeg(Rect(0, 0, image.width, image.height), 85, out)
            BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        } catch (e: Exception) { null }
    }

    private fun bitmapToByteBuffer(bitmap: Bitmap): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3)
        buf.order(ByteOrder.nativeOrder())
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        for (px in pixels) {
            buf.put(((px shr 16) and 0xFF).toByte())
            buf.put(((px shr 8)  and 0xFF).toByte())
            buf.put((px          and 0xFF).toByte())
        }
        return buf
    }

    private fun setStatus(text: String) { tvStatus.text = text }

    private fun showTextFallback(show: Boolean) {
        layoutTextFallback.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun requestPermissions() {
        ActivityCompat.requestPermissions(this, arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION
        ), 1)
    }

    override fun onDestroy() {
        super.onDestroy()
        tts.shutdown()
        tflite?.close()
        cameraExecutor.shutdown()
        abandonAudioFocus()
        locationManager.removeUpdates { }
    }

    companion object {
        private const val REQ_VOICE       = 100
        private const val REQ_READY       = 101
        private const val UTTERANCE_ALERT = "OBSTACLE_ALERT"
    }
}

// ══════════════════════════════════════════════════════════
//  Detection Overlay  ← ONLY defined here, nowhere else
// ══════════════════════════════════════════════════════════
//
//class DetectionOverlayView(
//    context: Context, attrs: android.util.AttributeSet? = null
//) : View(context, attrs) {
//
//    private val boxPaint = Paint().apply {
//        color = Color.RED; strokeWidth = 5f; style = Paint.Style.STROKE
//    }
//    private val labelPaint = Paint().apply {
//        color = Color.WHITE; textSize = 36f; typeface = Typeface.DEFAULT_BOLD
//    }
//    private val bgPaint = Paint().apply {
//        color = Color.argb(180, 200, 0, 0); style = Paint.Style.FILL
//    }
//
//    var detections: List<Pair<RectF, String>> = emptyList()
//        set(value) { field = value; invalidate() }
//
//    override fun onDraw(canvas: Canvas) {
//        super.onDraw(canvas)
//        for ((rect, label) in detections) {
//            canvas.drawRect(rect, boxPaint)
//            val tw = labelPaint.measureText(label)
//            canvas.drawRect(rect.left, rect.top - 44f,
//                rect.left + tw + 10f, rect.top, bgPaint)
//            canvas.drawText(label, rect.left + 5f, rect.top - 10f, labelPaint)
//        }
//    }
//}