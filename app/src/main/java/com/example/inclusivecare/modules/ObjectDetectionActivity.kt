package com.example.inclusivecare.modules

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.os.*
import android.speech.tts.TextToSpeech
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.inclusivecare.R
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class ObjectDetectionActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var previewView: PreviewView

    private val handler = Handler(Looper.getMainLooper())
    private var isProcessing = false

    // 🔥 OBJECT DETECTOR (HIGH ACCURACY)
    private val objectDetector by lazy {
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()

        ObjectDetection.getClient(options)
    }

    private lateinit var tvResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_object_detection)

        previewView = findViewById(R.id.cameraPreview)
        tvResult = findViewById(R.id.tvDetectionResult)

        tts = TextToSpeech(this, this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), 101
            )
        } else {
            startCamera()
        }
    }

    // ════════════════════════════════
    // CAMERA START
    // ════════════════════════════════
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)

        future.addListener({
            val provider = future.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val imageAnalysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(1280, 720)) // 🔥 better accuracy
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                analyzeImage(imageProxy)
            }

            provider.unbindAll()
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageAnalysis
            )

        }, ContextCompat.getMainExecutor(this))
    }

    // ════════════════════════════════
    // IMAGE ANALYSIS
    // ════════════════════════════════
    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyzeImage(imageProxy: ImageProxy) {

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

        objectDetector.process(image)
            .addOnSuccessListener { objects ->

                isProcessing = false
                imageProxy.close()

                if (objects.isEmpty()) return@addOnSuccessListener

                val detectedItems = mutableListOf<String>()

                for (obj in objects) {
                    val label = obj.labels.firstOrNull()?.text?.lowercase()
                    if (label != null) {
                        detectedItems.add(label)
                    }
                }

                if (detectedItems.isEmpty()) return@addOnSuccessListener

                // 🔥 IMPORTANT FILTER (better accuracy)
                val important = listOf(
                    "person", "car", "bus", "truck",
                    "dog", "stairs", "pole", "bicycle"
                )

                val filtered = detectedItems.filter { item ->
                    important.any { item.contains(it) }
                }

                val finalList = if (filtered.isNotEmpty()) filtered else detectedItems.take(2)

                val speech = when {
                    finalList.size == 1 ->
                        "Caution! ${finalList[0]} ahead."

                    finalList.size == 2 ->
                        "Caution! ${finalList[0]} and ${finalList[1]} ahead."

                    else -> {
                        val last = finalList.last()
                        val rest = finalList.dropLast(1).joinToString(", ")
                        "Caution! $rest and $last ahead."
                    }
                }

                handler.post {
                    tvResult.text = speech
                    speak(speech)
                }
            }
            .addOnFailureListener {
                isProcessing = false
                imageProxy.close()
                Log.e("MLKIT", "Detection error: ${it.message}")
            }
    }

    // ════════════════════════════════
    // TTS
    // ════════════════════════════════
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setSpeechRate(0.9f)
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    // ════════════════════════════════
    // PERMISSIONS
    // ════════════════════════════════
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        if (requestCode == 101 &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        }
    }

    // ════════════════════════════════
    // CLEANUP
    // ════════════════════════════════
    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        objectDetector.close()
        tts.shutdown()
    }
}