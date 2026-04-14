package com.example.inclusivecare.dashboard

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.inclusivecare.R
import com.example.inclusivecare.auth.LoginActivity
import com.example.inclusivecare.modules.*
//import com.example.inclusivecare.emergency.EmergencyActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class DashboardActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)

        // Load user name from Firestore
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        uid?.let {
            FirebaseFirestore.getInstance().collection("users").document(it)
                .get()
                .addOnSuccessListener { doc ->
                    val name = doc.getString("name") ?: "User"
                    findViewById<TextView>(R.id.tvWelcome).text = "Welcome, $name!"
                }
        }

        // Module buttons
        findViewById<Button>(R.id.btnSpeech).setOnClickListener {
            startActivity(Intent(this, SpeechActivity::class.java))
        }
        findViewById<Button>(R.id.btnHearing).setOnClickListener {
            startActivity(Intent(this, HearingActivity::class.java))
        }
        findViewById<Button>(R.id.btnVisual).setOnClickListener {
            startActivity(Intent(this, VisualActivity::class.java))
        }
        findViewById<Button>(R.id.btnJobs).setOnClickListener {
            startActivity(Intent(this, JobPortalActivity::class.java))
        }
       // findViewById<Button>(R.id.btnEmergency).setOnClickListener
       // {
            //startActivity(Intent(this, EmergencyActivity::class.java))
      //  }

        // ✅ Logout button
        findViewById<Button>(R.id.btnLogout).setOnClickListener {
            FirebaseAuth.getInstance().signOut()
            startActivity(Intent(this, LoginActivity::class.java))
            finish() // closes Dashboard so user can't go back
        }
    }
}