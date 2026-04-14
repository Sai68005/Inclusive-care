package com.example.inclusivecare.modules

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.inclusivecare.R
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.util.*
import java.util.concurrent.Executors

class HomeModeActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: DetectionOverlayView
    private lateinit var tts: TextToSpeech

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var isProcessing = false
    private var lastSpeakTime = 0L

    // 🔥 IMAGE LABELER (GIVES REAL OBJECT NAMES)
    private val labeler by lazy {
        ImageLabeling.getClient(
            ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.7f)
                .build()
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home_mode)

        previewView = findViewById(R.id.previewView)
        overlay = findViewById(R.id.overlayView)

        // 🔊 TTS
        tts = TextToSpeech(this) {
            if (it == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                tts.setSpeechRate(1.0f)
                tts.speak("Home mode activated", TextToSpeech.QUEUE_FLUSH, null, null)
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 100)
        } else {
            startCamera()
        }
    }

    // 🎥 CAMERA
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)

        future.addListener({
            val provider = future.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                processImage(imageProxy)
            }

            provider.unbindAll()
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )

        }, ContextCompat.getMainExecutor(this))
    }

    // 🧠 PROCESS IMAGE
    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun processImage(imageProxy: ImageProxy) {

        if (isProcessing) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image ?: run {
            imageProxy.close()
            return
        }

        isProcessing = true

        val image = InputImage.fromMediaImage(
            mediaImage,
            imageProxy.imageInfo.rotationDegrees
        )

        labeler.process(image)
            .addOnSuccessListener { labels ->

                isProcessing = false
                imageProxy.close()

                val results = mutableListOf<Pair<RectF, String>>()

                var y = 50f

                for (label in labels.take(3)) {

                    val text = label.text   // 🔥 REAL NAME

                    // fake bounding box (for UI)
                    val rect = RectF(50f, y, 700f, y + 100f)
                    y += 120f

                    results.add(Pair(rect, text))

                    speakObjectDirection(rect, text)
                }

                runOnUiThread {
                    overlay.setResults(results)
                }
            }
            .addOnFailureListener {
                isProcessing = false
                imageProxy.close()
            }
    }

    // 🔊 SPEAK OBJECT + DIRECTION
    private fun speakObjectDirection(box: RectF, label: String) {

        val currentTime = System.currentTimeMillis()

        if (currentTime - lastSpeakTime < 3000) return

        val screenWidth = previewView.width.toFloat()
        val centerX = box.centerX()

        val direction = when {
            centerX < screenWidth / 3 -> "left"
            centerX > screenWidth * 2 / 3 -> "right"
            else -> "center"
        }

        val message = "$label $direction"

        runOnUiThread {
            tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, null)
        }

        lastSpeakTime = currentTime
    }

    override fun onDestroy() {
        super.onDestroy()
        tts.shutdown()
        cameraExecutor.shutdown()
    }
}