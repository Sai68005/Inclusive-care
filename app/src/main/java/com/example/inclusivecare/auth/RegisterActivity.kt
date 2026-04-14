package com.example.inclusivecare.auth

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.inclusivecare.R
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import java.util.*

class RegisterActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private lateinit var tts: TextToSpeech

    private lateinit var etName: EditText
    private lateinit var etPhone: EditText
    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var etEmergencyContact: EditText
    private lateinit var spinnerDisability: Spinner
    private lateinit var btnRegister: Button

    private var currentField = 0

    companion object {
        const val VOICE_REQUEST = 100
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_register)

        auth = FirebaseAuth.getInstance()
        db   = FirebaseFirestore.getInstance()

        etName             = findViewById(R.id.etName)
        etPhone            = findViewById(R.id.etPhone)
        etEmail            = findViewById(R.id.etEmail)
        etPassword         = findViewById(R.id.etPassword)
        etEmergencyContact = findViewById(R.id.etEmergencyContact)
        spinnerDisability  = findViewById(R.id.spinnerDisability)
        btnRegister        = findViewById(R.id.btnRegister)

        tts = TextToSpeech(this, this)

        setupSpinner()

        // ── FIX: Button click → registerUser() ──────────────────
        btnRegister.setOnClickListener {
            registerUser()
        }

        // ── Go to Login ──────────────────────────────────────────
        findViewById<TextView>(R.id.tvGoToLogin).setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        // ── Microphone permission ────────────────────────────────
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.RECORD_AUDIO), 1
            )
        }
    }

    // ════════════════════════════════════════════════════════════
    //  REGISTER USER — Firebase Auth + Firestore
    // ════════════════════════════════════════════════════════════
    private fun registerUser() {

        val name             = etName.text.toString().trim()
        val phone            = etPhone.text.toString().trim()
        val email            = etEmail.text.toString().trim()
        val password         = etPassword.text.toString().trim()
        val emergencyContact = etEmergencyContact.text.toString().trim()
        val disability       = spinnerDisability.selectedItem.toString()

        // ── Validation ───────────────────────────────────────────
        if (name.isEmpty()) {
            etName.error = "Name is required"
            etName.requestFocus()
            speak("Please enter your name.")
            return
        }
        if (phone.isEmpty()) {
            etPhone.error = "Phone is required"
            etPhone.requestFocus()
            speak("Please enter your phone number.")
            return
        }
        if (email.isEmpty()) {
            etEmail.error = "Email is required"
            etEmail.requestFocus()
            speak("Please enter your email.")
            return
        }
        if (password.isEmpty() || password.length < 6) {
            etPassword.error = "Password must be at least 6 characters"
            etPassword.requestFocus()
            speak("Password must be at least 6 characters.")
            return
        }
        if (emergencyContact.isEmpty()) {
            etEmergencyContact.error = "Emergency contact is required"
            etEmergencyContact.requestFocus()
            speak("Please enter emergency contact.")
            return
        }

        // ── Disable button to prevent double tap ─────────────────
        btnRegister.isEnabled = false
        btnRegister.text = "Registering…"

        // ── Firebase Auth ────────────────────────────────────────
        auth.createUserWithEmailAndPassword(email, password)
            .addOnSuccessListener { result ->

                val uid = result.user?.uid ?: return@addOnSuccessListener

                // ── Save extra data to Firestore ─────────────────
                val userMap = hashMapOf(
                    "name"             to name,
                    "phone"            to phone,
                    "email"            to email,
                    "emergencyContact" to emergencyContact,
                    "disability"       to disability
                )

                db.collection("users").document(uid)
                    .set(userMap)
                    .addOnSuccessListener {
                        Toast.makeText(this, "Registration Successful! 🎉", Toast.LENGTH_SHORT).show()
                        speak("Registration successful. Please login.")
                        startActivity(Intent(this, LoginActivity::class.java))
                        finish()
                    }
                    .addOnFailureListener { e ->
                        // Auth succeeded but Firestore failed — still go to login
                        Toast.makeText(this, "Account created!", Toast.LENGTH_SHORT).show()
                        speak("Registration successful. Please login.")
                        startActivity(Intent(this, LoginActivity::class.java))
                        finish()
                    }
            }
            .addOnFailureListener { e ->
                btnRegister.isEnabled = true
                btnRegister.text = "Register"
                Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
                speak("Registration failed. ${e.message}")
            }
    }

    // ════════════════════════════════════════════════════════════
    //  SPINNER SETUP
    // ════════════════════════════════════════════════════════════
    private fun setupSpinner() {
        val disabilities = arrayOf(
            "Visual Impairment",
            "Hearing Impairment",
            "Speech Disability",
            "Mobility Disability"
        )
        spinnerDisability.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            disabilities
        )
    }

    // ════════════════════════════════════════════════════════════
    //  TTS
    // ════════════════════════════════════════════════════════════
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            speak("Registration page. Fill in the form and tap Register.")
        }
    }

    private fun speak(text: String) {
        if (::tts.isInitialized) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    // ════════════════════════════════════════════════════════════
    //  VOICE INPUT (optional — kept for accessibility)
    // ════════════════════════════════════════════════════════════
    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        startActivityForResult(intent, VOICE_REQUEST)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VOICE_REQUEST && resultCode == RESULT_OK) {
            val spokenText = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.get(0)?.lowercase() ?: return

            if (spokenText.contains("finish")) {
                moveNextField()
            } else if (currentField == 5) {
                if (spokenText.contains("yes")) registerUser()
                else speak("Registration cancelled.")
            } else {
                fillField(spokenText)
                startVoiceInput()
            }
        }
    }

    private fun fillField(text: String) {
        when (currentField) {
            0 -> etName.append("$text ")
            1 -> etPhone.append("$text ")
            2 -> etEmail.append("$text ")
            3 -> etPassword.append("$text ")
            4 -> etEmergencyContact.append("$text ")
        }
    }

    private fun moveNextField() {
        currentField++
        when (currentField) {
            1 -> { speak("Name saved. Please say your phone number."); startVoiceInput() }
            2 -> { speak("Phone saved. Please say your email."); startVoiceInput() }
            3 -> { speak("Email saved. Please say your password."); startVoiceInput() }
            4 -> { speak("Password saved. Please say your emergency contact."); startVoiceInput() }
            5 -> { speak("Emergency contact saved. Say finish when done selecting disability."); startVoiceInput() }
            6 -> { speak("Form completed. Do you want to register? Say yes or no."); startVoiceInput() }
        }
    }

    override fun onDestroy() {
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }
}