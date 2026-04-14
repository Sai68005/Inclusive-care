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
import com.example.inclusivecare.dashboard.DashboardActivity
import com.google.firebase.auth.FirebaseAuth
import java.util.*
import com.example.inclusivecare.auth.RegisterActivity

class LoginActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var auth: FirebaseAuth
    private lateinit var tts: TextToSpeech

    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnLogin: Button

    private var currentField = 0

    companion object {
        const val VOICE_REQUEST = 100
        const val PERMISSION_REQUEST = 200
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        auth = FirebaseAuth.getInstance()

        etEmail = findViewById(R.id.etEmail)
        etPassword = findViewById(R.id.etPassword)
        btnLogin = findViewById(R.id.btnLogin)

        tts = TextToSpeech(this, this)

        // Ask microphone permission
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {

            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                PERMISSION_REQUEST
            )
        }

        btnLogin.setOnClickListener {
            loginUser()
        }

        findViewById<TextView>(R.id.tvGoToRegister).setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            speak("Login page. Please say your email.")
            startVoiceInput()
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    private fun startVoiceInput() {

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)

        intent.putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )

        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")

        startActivityForResult(intent, VOICE_REQUEST)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {

        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == VOICE_REQUEST && resultCode == RESULT_OK) {

            val results = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)

            val spokenText = results?.get(0)?.lowercase() ?: return

            if (spokenText == "finish") {

                when (currentField) {

                    0 -> {
                        speak("Email entered is ${etEmail.text}. Please say your password.")
                        currentField = 1
                        startVoiceInput()
                    }

                    1 -> {
                        speak("Password entered. Do you want to login? Say yes or no.")
                        currentField = 2
                        startVoiceInput()
                    }
                }

            } else if (currentField == 2) {

                if (spokenText.contains("yes")) {
                    loginUser()
                } else {
                    speak("Login cancelled.")
                }

            } else {

                if (currentField == 0) {
                    etEmail.append("$spokenText ")
                } else if (currentField == 1) {
                    etPassword.append("$spokenText ")
                }

                startVoiceInput()
            }
        }
    }

    private fun loginUser() {

        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString().trim()

        if (email.isEmpty() || password.isEmpty()) {

            Toast.makeText(this, "Enter email and password", Toast.LENGTH_SHORT).show()
            speak("Email or password is empty.")
            return
        }

        auth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener {

                Toast.makeText(this, "Login Successful", Toast.LENGTH_SHORT).show()
                speak("Login successful. Opening dashboard.")

                startActivity(Intent(this, DashboardActivity::class.java))
                finish()
            }
            .addOnFailureListener {

                Toast.makeText(this, "Login Failed: ${it.message}", Toast.LENGTH_LONG).show()
                speak("Login failed. Please try again.")
            }
    }

    override fun onDestroy() {
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }
}