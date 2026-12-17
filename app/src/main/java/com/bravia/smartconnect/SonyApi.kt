package com.bravia.smartconnect

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

object Ircc {
    val codes = mapOf(
        "Power" to "AAAAAQAAAAEAAAAVAw==", "PowerOff" to "AAAAAQAAAAEAAAAvAw==", "WakeUp" to "AAAAAQAAAAEAAAAuAw==",
        "Input" to "AAAAAQAAAAEAAAAlAw==", "Home" to "AAAAAQAAAAEAAABgAw==", "Up" to "AAAAAQAAAAEAAAB0Aw==",
        "Down" to "AAAAAQAAAAEAAAB1Aw==", "Left" to "AAAAAQAAAAEAAAA0Aw==", "Right" to "AAAAAQAAAAEAAAAzAw==",
        "Confirm" to "AAAAAQAAAAEAAABlAw==", "Return" to "AAAAAgAAAJcAAAAjAw==", "VolumeUp" to "AAAAAQAAAAEAAAASAw==",
        "VolumeDown" to "AAAAAQAAAAEAAAATAw==", "Mute" to "AAAAAQAAAAEAAAAUAw==", "ChannelUp" to "AAAAAQAAAAEAAAAQAw==",
        "ChannelDown" to "AAAAAQAAAAEAAAARAw==", "Options" to "AAAAAgAAAJcAAAA2Aw==", "Netflix" to "AAAAAgAAABoAAAB8Aw==",
        "YouTube" to "AAAAAgAAAMQAAABHAw==", "Play" to "AAAAAgAAAJcAAAAaAw==", "Pause" to "AAAAAgAAAJcAAAAZAw==",
        "Stop" to "AAAAAgAAAJcAAAAYAw==", "Rewind" to "AAAAAgAAAJcAAAAbAw==", "Forward" to "AAAAAgAAAJcAAAAcAw==",
        "Guide" to "AAAAAgAAAKQAAABbAw==", "Num1" to "AAAAAQAAAAEAAAAAAw==", "Num2" to "AAAAAQAAAAEAAAABAw==",
        "Num3" to "AAAAAQAAAAEAAAACAw==", "Num4" to "AAAAAQAAAAEAAAADAw==", "Num5" to "AAAAAQAAAAEAAAAEAw==",
        "Num6" to "AAAAAQAAAAEAAAAFAw==", "Num7" to "AAAAAQAAAAEAAAAGAw==", "Num8" to "AAAAAQAAAAEAAAAHAw==",
        "Num9" to "AAAAAQAAAAEAAAAIAw==", "Num0" to "AAAAAQAAAAEAAAAJAw=="
    )
}

class ApiResult(val code: Int, val body: String, val cookie: String? = null) {
    val ok get() = code in 200..299
    fun json(): JSONObject? = try { JSONObject(body) } catch (e: Exception) { null }
}

object SonyApi {
    private fun http(url: String, body: String, headers: Map<String, String>, timeout: Int = 4000): ApiResult {
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = timeout; c.readTimeout = timeout; c.doOutput = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            val cookie = c.headerFields["Set-Cookie"]?.firstOrNull { it.startsWith("auth=") }?.substringBefore(";")
            c.disconnect()
            ApiResult(code, text, cookie)
        } catch (e: Exception) { ApiResult(-1, e.message ?: "Connection failed") }
    }

    private fun authHeaders(d: TvDevice): Map<String, String> {
        val h = mutableMapOf("Content-Type" to "application/json; charset=UTF-8")
        if (d.psk.isNotBlank()) h["X-Auth-PSK"] = d.psk
        if (d.cookie.isNotBlank()) h["Cookie"] = d.cookie
        return h
    }

    suspend fun call(d: TvDevice, service: String, method: String, params: JSONArray = JSONArray(), version: String = "1.0"): ApiResult =
        withContext(Dispatchers.IO) {
            val req = JSONObject().put("method", method).put("params", params).put("id", 1).put("version", version)
            http("http://${d.ip}/sony/$service", req.toString(), authHeaders(d))
        }

    suspend fun ircc(d: TvDevice, name: String): ApiResult = withContext(Dispatchers.IO) {
        val code = Ircc.codes[name] ?: return@withContext ApiResult(-1, "Unknown key")
        val xml = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:X_SendIRCC xmlns:u="urn:schemas-sony-com:service:IRCC:1"><IRCCCode>$code</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>"""
        val h = authHeaders(d).toMutableMap()
        h["Content-Type"] = "text/xml; charset=UTF-8"
        h["SOAPACTION"] = "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\""
        http("http://${d.ip}/sony/IRCC", xml, h)
    }

    /** Starts or completes PIN pairing. Pass pin=null to make the TV show a PIN. */
    suspend fun register(d: TvDevice, clientId: String, pin: String?): ApiResult = withContext(Dispatchers.IO) {
        val params = JSONArray()
            .put(JSONObject().put("clientid", clientId).put("nickname", "Bravia Smart Connect").put("level", "private"))
            .put(JSONArray().put(JSONObject().put("value", "yes").put("function", "WOL")))
        val req = JSONObject().put("method", "actRegister").put("params", params).put("id", 8).put("version", "1.0")
        val h = mutableMapOf("Content-Type" to "application/json")
        if (pin != null) h["Authorization"] = "Basic " + Base64.encodeToString(":$pin".toByteArray(), Base64.NO_WRAP)
        http("http://${d.ip}/sony/accessControl", req.toString(), h)
    }

    suspend fun sendText(d: TvDevice, text: String) = call(d, "appControl", "setTextForm", JSONArray().put(text))
    suspend fun setPower(d: TvDevice, on: Boolean) = call(d, "system", "setPowerStatus", JSONArray().put(JSONObject().put("status", on)))
    suspend fun powerStatus(d: TvDevice) = call(d, "system", "getPowerStatus")
    suspend fun systemInfo(d: TvDevice) = call(d, "system", "getSystemInformation")
    suspend fun playing(d: TvDevice) = call(d, "avContent", "getPlayingContentInfo")
    suspend fun volume(d: TvDevice) = call(d, "audio", "getVolumeInformation")

    suspend fun wakeOnLan(mac: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val m = mac.split(":", "-").map { it.toInt(16).toByte() }
            if (m.size != 6) return@withContext false
            val bytes = ByteArray(6) { 0xFF.toByte() } + (0 until 16).flatMap { m }.toByteArray()
            DatagramSocket().use { s ->
                s.broadcast = true
                val addr = InetAddress.getByName("255.255.255.255")
                repeat(3) { s.send(DatagramPacket(bytes, bytes.size, addr, 9)) }
            }
            true
        } catch (e: Exception) { false }
    }
}
