package com.example.netlinkpro

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : AppCompatActivity() {

    private val job = Job()
    private val ioScope = CoroutineScope(Dispatchers.IO + job)

    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var isRecording = false
    private var isPlaying = false

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var etHost: TextInputEditText
    private lateinit var etPort: TextInputEditText
    private lateinit var btnPlay: Button
    private lateinit var audioFile: File

    private val prefs by lazy {
        getSharedPreferences("netlinkpro_prefs", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLog = findViewById(R.id.tvLog)
        etHost = findViewById(R.id.etHost)
        etPort = findViewById(R.id.etPort)
        btnPlay = findViewById(R.id.btnPlay)
        audioFile = File(cacheDir, "note.m4a")

        etHost.setText(prefs.getString("host", "10.166.158.130"))
        etPort.setText(prefs.getInt("port", 4001).toString())

        findViewById<Button>(R.id.btnSendHello).setOnClickListener {
            val host = etHost.text?.toString()?.trim().orEmpty()
            val port = etPort.text?.toString()?.trim()?.toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) {
                addLog("Invalid host or port")
                return@setOnClickListener
            }
            prefs.edit().putString("host", host).putInt("port", port).apply()
            sendSocketHello(host, port, "HELLO|DEVICE=${Build.MODEL}|SDK=${Build.VERSION.SDK_INT}")
        }

        findViewById<Button>(R.id.btnRecord).setOnClickListener {
            requestMicAndRecord()
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopRecording()
        }

        btnPlay.setOnClickListener {
            if (!isPlaying) startPlaying() else stopPlaying()
        }

        findViewById<Button>(R.id.btnSaveMusic).setOnClickListener {
            saveAudioToMusic()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 401 && hasMicPermission()) {
            startRecording()
        } else {
            setStatus("Mic permission denied")
            addLog("RECORD_AUDIO denied")
        }
    }

    override fun onStop() {
        super.onStop()
        stopRecording()
        stopPlaying()
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }

    private fun requestMicAndRecord() {
        if (hasMicPermission()) {
            startRecording()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                401
            )
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun setStatus(msg: String) {
        tvStatus.text = "Status: $msg"
    }

    private fun addLog(msg: String) {
        val current = tvLog.text.toString().lines().takeLast(12).toMutableList()
        current.add("- $msg")
        tvLog.text = current.joinToString("\n")
    }

    private fun sendSocketHello(host: String, port: Int, payload: String) {
        setStatus("Connecting...")
        addLog("Socket -> $host:$port")
        ioScope.launch {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.soTimeout = 0
                socket.connect(InetSocketAddress(host, port), 4000)

                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                writer.write(payload)
                writer.newLine()
                writer.write("OS=Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                writer.newLine()
                writer.flush()

                withContext(Dispatchers.Main) {
                    setStatus("Connected (Listening)")
                    addLog("Sent HELLO & OS")
                }

                while (isActive && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    val cmd = line.trim()
                    if (cmd.isEmpty()) continue

                    withContext(Dispatchers.Main) {
                        addLog("Cmd: $cmd")
                        when {
                            cmd.equals("PING", ignoreCase = true) -> {
                                ioScope.launch {
                                    try {
                                        writer.write("PONG")
                                        writer.newLine()
                                        writer.flush()
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                            cmd.equals("START_REC", ignoreCase = true) -> {
                                requestMicAndRecord()
                            }
                            cmd.equals("STOP_REC", ignoreCase = true) -> {
                                stopRecording()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setStatus("Disconnected")
                    addLog("Socket closed: ${e.message ?: "EOF"}")
                }
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                withContext(Dispatchers.Main) {
                    setStatus("Disconnected")
                }
            }
        }
    }

    private fun createRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
    }

    private fun startRecording() {
        if (isRecording) return
        stopPlaying()
        try {
            recorder = createRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(audioFile.absolutePath)
                prepare()
                start()
            }
            isRecording = true
            setStatus("Recording...")
            addLog("Started recording")
        } catch (e: Exception) {
            recorder?.release()
            recorder = null
            isRecording = false
            setStatus("Record failed")
            addLog("Error: ${e.message}")
        }
    }

    private fun stopRecording() {
        if (!isRecording) return
        try {
            recorder?.apply {
                stop()
                release()
            }
            setStatus("Recorded")
            addLog("Saved cache (${audioFile.length()} B)")
        } catch (e: Exception) {
            recorder?.release()
            setStatus("Stop failed")
            addLog("Error: ${e.message}")
        } finally {
            recorder = null
            isRecording = false
        }
    }

    private fun startPlaying() {
        if (isRecording) {
            addLog("Stop recording first")
            return
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            addLog("No audio to play")
            return
        }
        try {
            stopPlaying()
            player = MediaPlayer().apply {
                setDataSource(audioFile.absolutePath)
                prepare()
                start()
                setOnCompletionListener {
                    stopPlaying()
                    setStatus("Done playing")
                }
            }
            isPlaying = true
            btnPlay.text = "Stop Audio"
            setStatus("Playing...")
        } catch (e: Exception) {
            setStatus("Play failed")
            addLog("Error: ${e.message}")
        }
    }

    private fun stopPlaying() {
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {
            player?.release()
        } finally {
            player = null
            isPlaying = false
            btnPlay.text = "Play / Stop Audio"
        }
    }

    private fun saveAudioToMusic() {
        if (!audioFile.exists() || audioFile.length() == 0L) {
            addLog("Nothing to save")
            return
        }
        try {
            val fileName = "NetLink_${System.currentTimeMillis()}.m4a"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/NetLinkPro")
                }
            }

            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(audioFile).use { input ->
                        input.copyTo(out)
                    }
                }
                setStatus("Saved to Music")
                addLog("Exported $fileName")
            } else {
                addLog("Failed to save to MediaStore")
            }
        } catch (e: Exception) {
            addLog("Save error: ${e.message}")
        }
    }
}
