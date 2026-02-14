package com.ahmed.openeye_app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private val piIpAddress = "192.168.4.1"
    private val serverUrl = "http://$piIpAddress:8080/v1/chat"

    private val client = OkHttpClient.Builder()
        .connectTimeout(360, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(360, TimeUnit.SECONDS)
        .build()

    private val messages = mutableListOf<ChatMessage>()
    private lateinit var adapter: ChatAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var messageInput: EditText
    private lateinit var micBtn: ImageButton
    private lateinit var pulseAnimation: Animation

    private lateinit var speechRecognizer: SpeechRecognizer
    private val RECORD_AUDIO_REQUEST_CODE = 101

    private var isThinking = false
    private var statusIndex = 0
    private val handler = Handler(Looper.getMainLooper())
    private val thinkingStatuses = listOf(
        "Analyzing... 🔍",
        "Analyzing retrieved context... 📄",
        "Synthesizing answer... 🧠",
        "Generating... ⚡"
    )

    private val statusRunnable = object : Runnable {
        override fun run() {
            if (isThinking && messages.isNotEmpty()) {
                val lastMsg = messages.last()
                if (!lastMsg.isUser) {
                    lastMsg.text = thinkingStatuses[statusIndex]
                    statusIndex = (statusIndex + 1) % thinkingStatuses.size
                    adapter.notifyItemChanged(messages.size - 1)
                }
                handler.postDelayed(this, 2000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        recyclerView = findViewById(R.id.chatRecyclerView)
        messageInput = findViewById(R.id.messageInput)
        val sendBtn = findViewById<Button>(R.id.sendButton)
        micBtn = findViewById(R.id.micButton)

        pulseAnimation = AnimationUtils.loadAnimation(this, R.anim.pulse)

        adapter = ChatAdapter(messages)
        val layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter

        setupSpeechRecognizer()

        micBtn.setOnClickListener {
            checkPermissionAndStartListening()
        }

        sendBtn.setOnClickListener {
            val text = messageInput.text.toString()
            if (text.isNotEmpty()) {
                addMessage(text, true)
                messageInput.text.clear()
                sendMessageToPi(text)
            }
        }
    }

    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                micBtn.startAnimation(pulseAnimation)
                Toast.makeText(this@MainActivity, "Listening...", Toast.LENGTH_SHORT).show()
            }
            override fun onResults(results: Bundle?) {
                micBtn.clearAnimation()
                val data = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!data.isNullOrEmpty()) {
                    messageInput.setText(data[0])
                }
            }
            override fun onError(error: Int) {
                micBtn.clearAnimation()
                Log.e("OpenEye", "Speech Error: $error")
            }
            override fun onEndOfSpeech() {
                micBtn.clearAnimation()
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun checkPermissionAndStartListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), RECORD_AUDIO_REQUEST_CODE)
        } else {
            startVoiceInput()
        }
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        speechRecognizer.startListening(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RECORD_AUDIO_REQUEST_CODE && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceInput()
        }
    }

    private fun addMessage(text: String, isUser: Boolean) {
        runOnUiThread {
            messages.add(ChatMessage(text, isUser))
            adapter.notifyItemInserted(messages.size - 1)
            recyclerView.scrollToPosition(messages.size - 1)
        }
    }

    private fun appendToLastMessage(token: String) {
        runOnUiThread {
            if (messages.isNotEmpty() && !messages.last().isUser) {
                val lastMsg = messages.last()
                if (isThinking) {
                    handler.removeCallbacks(statusRunnable)
                    lastMsg.text = token
                    isThinking = false
                } else {
                    lastMsg.text += token
                }
                adapter.notifyItemChanged(messages.size - 1)
                recyclerView.scrollToPosition(messages.size - 1)
            }
        }
    }

    private fun sendMessageToPi(text: String) {
        addMessage(thinkingStatuses[0], false)
        isThinking = true
        statusIndex = 1
        handler.postDelayed(statusRunnable, 2000)

        val jsonRequest = JSONObject().apply {
            put("message", text)
            put("stream", true)
            val options = JSONObject().apply {
                put("max_tokens", 512)
                put("temperature", 0.2)
            }
            put("options", options)
        }

        val body = jsonRequest.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(serverUrl).post(body).build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    handler.removeCallbacks(statusRunnable)
                    if (messages.isNotEmpty() && !messages.last().isUser) {
                        messages.last().text = "Error: Could not reach Pi."
                        adapter.notifyItemChanged(messages.size - 1)
                        isThinking = false
                    }
                }
            }
            override fun onResponse(call: Call, response: Response) {
                if (!response.isSuccessful) {
                    runOnUiThread {
                        handler.removeCallbacks(statusRunnable)
                        if (messages.isNotEmpty() && !messages.last().isUser) {
                            messages.last().text = "Server Error: ${response.code}"
                            adapter.notifyItemChanged(messages.size - 1)
                            isThinking = false
                        }
                    }
                    return
                }
                try {
                    val reader = response.body?.source() ?: return
                    while (!reader.exhausted()) {
                        val line = reader.readUtf8Line() ?: break
                        if (line.startsWith("data: ")) {
                            val jsonData = line.substring(6)
                            if (jsonData == "[DONE]") break
                            val jsonObject = JSONObject(jsonData)
                            if (jsonObject.has("token")) {
                                appendToLastMessage(jsonObject.getString("token"))
                            } else if (jsonObject.optBoolean("done") && jsonObject.has("message")) {
                                val finalMessage = jsonObject.getString("message")
                                runOnUiThread {
                                    if (messages.isNotEmpty()) {
                                        messages.last().text = finalMessage
                                        adapter.notifyItemChanged(messages.size - 1)
                                        recyclerView.scrollToPosition(messages.size - 1)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread { handler.removeCallbacks(statusRunnable) }
                } finally {
                    response.close()
                }
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        speechRecognizer.destroy()
        handler.removeCallbacks(statusRunnable)
    }
}