package com.example.kobra

import android.util.Base64
import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private const val KOBRA_X_CAMERA_LIGHT_TYPE = 3

/** Anycubic LAN mode: HTTP handshake on 18910, then MQTT over TLS. All calls block. */
class Printer(private val onReport: (JSONObject) -> Unit, private val onLost: () -> Unit) {
    private var mqtt: MqttClient? = null
    private var topic = ""
    var streamUrl = ""; private set

    private fun http(url: String, method: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 10000
        return try { JSONObject(c.inputStream.bufferedReader().readText()) } finally { c.disconnect() }
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun random(n: Int, chars: String): String {
        val r = SecureRandom()
        return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    fun connect(ip: String) {
        close()
        val info = http("http://$ip:18910/info", "GET")
        check(info.optString("ctrlType") == "lan") { "Turn on LAN mode on the printer" }
        val token = info.getString("token")
        val model = info.getString("modelId")
        streamUrl = info.optString("rtspUrl").ifEmpty { "http://$ip:18088/flv" }

        val ts = System.currentTimeMillis()
        val upper = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val nonce = random(6, upper)
        val sign = md5(md5(token.substring(0, 16)) + ts + nonce)
        val reply = http("${info.getString("ctrlInfoUrl")}?ts=$ts&nonce=$nonce&sign=$sign&did=${random(32, upper)}", "POST")
        check(reply.optInt("code") == 200) { "Printer refused: ${reply.optString("message")}" }
        val data = reply.getJSONObject("data")

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE,
            SecretKeySpec(token.substring(16, 32).toByteArray(), "AES"),
            IvParameterSpec(data.getString("token").toByteArray().copyOf(16)))
        val cred = JSONObject(String(cipher.doFinal(Base64.decode(data.getString("info"), Base64.DEFAULT))))

        // The printer's certificate is self-signed. This trust setting is used for this connection only.
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val broker = cred.getString("broker").replace("mqtts://", "ssl://").replace("mqtt://", "tcp://")
        val client = MqttClient(broker, "app-" + UUID.randomUUID().toString().take(12), MemoryPersistence())
        client.timeToWait = 15000
        client.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) = onLost()
            override fun deliveryComplete(t: IMqttDeliveryToken?) {}
            override fun messageArrived(t: String, m: MqttMessage) {
                runCatching { onReport(JSONObject(String(m.payload))) }
            }
        })
        mqtt = client
        client.connect(MqttConnectOptions().apply {
            userName = cred.getString("username")
            password = cred.getString("password").toCharArray()
            connectionTimeout = 15
            if (broker.startsWith("ssl")) { socketFactory = ssl.socketFactory; isHttpsHostnameVerificationEnabled = false }
        })
        val id = "$model/${cred.getString("deviceId")}"
        topic = "anycubic/anycubicCloud/v1/web/printer/$id"
        client.subscribe("anycubic/anycubicCloud/v1/printer/public/$id/#")
    }

    fun send(type: String, action: String, data: JSONObject = JSONObject()) {
        val msg = JSONObject().put("type", type).put("action", action).put("data", data)
            .put("timestamp", System.currentTimeMillis()).put("msgid", UUID.randomUUID().toString())
        checkNotNull(mqtt) { "Not connected" }.publish("$topic/$type", msg.toString().toByteArray(), 0, false)
    }

    fun setCameraLight(on: Boolean) {
        send(
            "light",
            "control",
            JSONObject()
                .put("type", KOBRA_X_CAMERA_LIGHT_TYPE)
                .put("status", if (on) 1 else 0)
                .put("brightness", if (on) 100 else 0)
        )
    }

    fun close() {
        runCatching { mqtt?.disconnectForcibly(500, 500); mqtt?.close(true) }
        mqtt = null
    }
}
