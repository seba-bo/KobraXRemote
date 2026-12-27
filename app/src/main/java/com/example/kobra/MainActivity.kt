package com.example.kobra

import android.app.Activity
import android.app.AlertDialog
import android.os.*
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var video: PlayerView
    private lateinit var stop: Button
    private lateinit var cameraLightOn: Button
    private lateinit var cameraLightOff: Button
    private var player: ExoPlayer? = null
    private var taskId: String? = null
    private var connected = false
    private var infoData: JSONObject? = null
    private var temperatureData: JSONObject? = null
    private var fanData: JSONObject? = null
    private var currentJob: JSONObject? = null
    private var loadedSpool: String? = null
    private var printSpool: String? = null
    private val printer = Printer({ r -> ui.post { show(r) } }, { ui.post { lost() } })

    private val poll = object : Runnable {
        override fun run() {
            if (connected) run { printer.send("info", "query") }
            ui.postDelayed(this, 5000)
        }
    }
    private val pollTelemetry = object : Runnable {
        override fun run() {
            if (connected) run {
                printer.send("tempature", "query")
                printer.send("fan", "query")
                printer.send("multiColorBox", "getInfo")
            }
            ui.postDelayed(this, 15000)
        }
    }
    private val startPlayback = Runnable { play() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = getPreferences(MODE_PRIVATE)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); fitsSystemWindows = true
        }
        val ip = EditText(this).apply {
            hint = "Printer IP, e.g. 192.168.1.50"; setSingleLine(); setText(prefs.getString("ip", ""))
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label; setOnClickListener { action() }
        }
        root.addView(ip)
        root.addView(button("Connect") {
            val host = ip.text.toString().trim()
            prefs.edit().putString("ip", host).apply()
            connected = false; taskId = null; stop.isEnabled = false
            infoData = null; temperatureData = null; fanData = null; currentJob = null
            loadedSpool = null; printSpool = null
            cameraLightOn.isEnabled = false; cameraLightOff.isEnabled = false
            status.text = "Connecting…"
            run {
                printer.connect(host)
                printer.send("info", "query")
                printer.send("tempature", "query")
                printer.send("fan", "query")
                printer.send("multiColorBox", "getInfo")
                ui.post {
                    connected = true
                    cameraLightOn.isEnabled = true; cameraLightOff.isEnabled = true
                    if (infoData == null) status.text = "Connected. Waiting for printer status…"
                }
            }
        })
        status = TextView(this).apply { text = "Not connected"; textSize = 20f; setPadding(0, pad, 0, pad) }
        root.addView(status)
        video = PlayerView(this).apply { useController = false }
        root.addView(video, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(button("Start camera") {
            if (!connected) toast("Connect first") else run {
                printer.send("video", "startCapture")
                ui.removeCallbacks(startPlayback); ui.postDelayed(startPlayback, 2500)
            }
        })
        root.addView(button("Stop camera") {
            release()
            if (connected) run { printer.send("video", "stopCapture") }
        })
        cameraLightOn = button("Camera light on") { setCameraLight(true) }.apply { isEnabled = false }
        root.addView(cameraLightOn)
        cameraLightOff = button("Camera light off") { setCameraLight(false) }.apply { isEnabled = false }
        root.addView(cameraLightOff)
        stop = button("Stop print") { confirmStop() }.apply { isEnabled = false }
        root.addView(stop)
        setContentView(root)
        ui.post(poll)
        ui.post(pollTelemetry)
    }

    private fun run(block: () -> Unit) = io.execute {
        try { block() } catch (e: Exception) {
            ui.post { status.text = "Failed: ${e.message}" }
        }
    }

    private fun show(r: JSONObject) {
        val d = r.optJSONObject("data") ?: return
        when (r.optString("type")) {
            "info" -> {
                infoData = d
                d.optJSONObject("temp")?.let { temperatureData = it }
                if (d.has("fan_speed_pct")) fanData = d
                d.optJSONObject("urls")?.optString("rtspUrl")
                    ?.takeIf { it.isNotEmpty() }?.let { url = it }
                if (d.has("project")) {
                    val job = d.optJSONObject("project")
                    val nextTaskId = job?.opt("task_id")?.toString()
                    if (job == null || nextTaskId != taskId) printSpool = null
                    currentJob = job
                    job?.let { spoolFromChannel(it) }?.let { printSpool = it }
                    taskId = nextTaskId
                }
                stop.isEnabled = taskId != null
            }
            "tempature" -> temperatureData = d
            "fan" -> fanData = d
            "multiColorBox" -> loadedSpool = spoolFromBoxes(d)
            "print" -> spoolFromChannel(d)?.let { printSpool = it }
            else -> return
        }
        renderStatus()
    }

    private fun renderStatus() {
        val job = currentJob
        val printerState = infoData?.optString("state")?.takeIf { it.isNotBlank() } ?: "unknown"
        val jobStatus = if (job == null) "Printer is $printerState, no print job"
        else "${job.optString("filename").substringAfterLast('/')}\n" +
            "${job.optString("state")}, ${job.optInt("progress")}%\n" +
            printTimeEstimate(job)
        val temperatures = temperatureData
        val fan = fanData ?: infoData
        status.text = "$jobStatus\n" +
            "Nozzle: ${metric(temperatures, "curr_nozzle_temp", "°C")} | " +
            "Hotbed: ${metric(temperatures, "curr_hotbed_temp", "°C")}\n" +
            "Fan speed: ${metric(fan, "fan_speed_pct", "%")}\n" +
            "Selected spool: ${printSpool ?: loadedSpool ?: "not reported"}"
    }

    private fun metric(data: JSONObject?, key: String, unit: String): String {
        val value = data?.opt(key)
        val number = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        } ?: return "unavailable"
        if (number.isNaN() || number.isInfinite()) return "unavailable"
        val formatted = if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
        return "$formatted$unit"
    }

    private fun spoolFromChannel(data: JSONObject): String? {
        val channel = data.optInt("channel_no", 0)
        return if (channel > 0) "channel $channel" else null
    }

    private fun spoolFromBoxes(data: JSONObject): String {
        val boxes = data.optJSONArray("multi_color_box") ?: return "not reported"
        for (boxIndex in 0 until boxes.length()) {
            val box = boxes.optJSONObject(boxIndex) ?: continue
            val slots = box.optJSONArray("slots")
            var slotIndex = box.optInt("loaded_slot", -1)
            if (slotIndex !in 0 until (slots?.length() ?: 0)) {
                slotIndex = -1
                if (slots != null) {
                    for (index in 0 until slots.length()) {
                        if (slots.optJSONObject(index)?.optInt("status", -1) == 5) {
                            slotIndex = index
                            break
                        }
                    }
                }
            }
            if (slotIndex >= 0) {
                val material = slots?.optJSONObject(slotIndex)?.optString("type")
                    ?.takeIf { it.isNotBlank() }
                val description = "box ${boxIndex + 1}, spool ${slotIndex + 1}"
                return if (material == null) description else "$description ($material)"
            }
        }
        return "not reported"
    }

    private var url = ""

    private fun printTimeEstimate(job: JSONObject): String {
        val remaining = job.optInt("remain_time", -1)
        val elapsed = job.optInt("print_time", -1)
        val progress = job.optInt("progress", -1)
        val total = when {
            remaining < 0 -> -1
            elapsed >= 0 -> elapsed + remaining
            progress in 0..99 -> (remaining * 100.0 / (100 - progress)).roundToInt()
            else -> -1
        }
        val remainingText = if (remaining >= 0) formatMinutes(remaining) else "unavailable"
        val totalText = if (total >= 0) formatMinutes(total) else "unavailable"
        return "Remaining: $remainingText\nEstimated total: $totalText"
    }

    private fun formatMinutes(minutes: Int): String {
        val hours = minutes / 60
        val remainder = minutes % 60
        return when {
            hours == 0 -> "$minutes min"
            remainder == 0 -> "$hours hr"
            else -> "$hours hr $remainder min"
        }
    }

    private fun setCameraLight(on: Boolean) {
        if (!connected) {
            toast("Connect first")
            return
        }
        run { printer.setCameraLight(on) }
    }

    private fun confirmStop() {
        val id = taskId ?: return
        AlertDialog.Builder(this).setTitle("Stop print?")
            .setMessage("This cancels the job. It can't be resumed.")
            .setNegativeButton("Keep printing", null)
            .setPositiveButton("Stop print") { _, _ ->
                run { printer.send("print", "stop", JSONObject().put("taskid", id)) }
            }.show()
    }

    private fun play() {
        release()
        player = ExoPlayer.Builder(this).build().also {
            video.player = it
            it.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = toast("Camera error: ${error.errorCodeName}")
            })
            it.setMediaItem(MediaItem.fromUri(url.ifEmpty { printer.streamUrl }))
            it.prepare(); it.play()
        }
    }

    private fun release() {
        ui.removeCallbacks(startPlayback)
        player?.release(); player = null; video.player = null
    }

    private fun lost() {
        connected = false; taskId = null; stop.isEnabled = false; release()
        cameraLightOn.isEnabled = false; cameraLightOff.isEnabled = false
        status.text = "Connection lost. Tap Connect."
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onStop() { super.onStop(); release() }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        io.execute { printer.close() }; io.shutdown()
        super.onDestroy()
    }
}
