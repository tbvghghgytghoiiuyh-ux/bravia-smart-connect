package com.bravia.smartconnect

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class TvDevice(
    val ip: String,
    val name: String,
    val model: String = "",
    val brand: String = "Sony",
    val via: String = "Wi-Fi",
    val mac: String = "",
    val psk: String = "",
    val cookie: String = "",
    val controllable: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ip", ip).put("name", name).put("model", model).put("brand", brand)
        .put("via", via).put("mac", mac).put("psk", psk).put("cookie", cookie)
        .put("controllable", controllable)

    companion object {
        fun fromJson(o: JSONObject) = TvDevice(
            o.optString("ip"), o.optString("name"), o.optString("model"),
            o.optString("brand", "Sony"), o.optString("via", "Wi-Fi"), o.optString("mac"),
            o.optString("psk"), o.optString("cookie"), o.optBoolean("controllable", true)
        )
    }
}

class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("bsc", Context.MODE_PRIVATE)

    fun devices(): List<TvDevice> {
        val arr = JSONArray(p.getString("devices", "[]"))
        return (0 until arr.length()).map { TvDevice.fromJson(arr.getJSONObject(it)) }
    }

    fun save(d: TvDevice) {
        val list = devices().filter { it.ip != d.ip } + d
        p.edit().putString("devices", JSONArray(list.map { it.toJson() }).toString()).apply()
        p.edit().putString("last", d.ip).apply()
    }

    fun remove(ip: String) {
        val list = devices().filter { it.ip != ip }
        p.edit().putString("devices", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    fun last(): TvDevice? = p.getString("last", null)?.let { ip -> devices().firstOrNull { it.ip == ip } }

    var autoReconnect: Boolean
        get() = p.getBoolean("auto", true)
        set(v) { p.edit().putBoolean("auto", v).apply() }
    var haptics: Boolean
        get() = p.getBoolean("haptics", true)
        set(v) { p.edit().putBoolean("haptics", v).apply() }
    var preferIr: Boolean
        get() = p.getBoolean("preferIr", false)
        set(v) { p.edit().putBoolean("preferIr", v).apply() }
    val clientId: String
        get() {
            var id = p.getString("cid", null)
            if (id == null) { id = "BSC:" + java.util.UUID.randomUUID().toString(); p.edit().putString("cid", id).apply() }
            return id
        }
}
