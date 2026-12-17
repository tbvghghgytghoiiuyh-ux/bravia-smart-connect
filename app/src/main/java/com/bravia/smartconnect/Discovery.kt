package com.bravia.smartconnect

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.ConsumerIrManager
import android.hardware.usb.UsbManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class Discovery(private val ctx: Context) {

    /** SSDP (UPnP) search on the local Wi-Fi network. */
    suspend fun ssdp(): List<TvDevice> = withContext(Dispatchers.IO) {
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("bsc").apply { setReferenceCounted(false); acquire() }
        val locations = ConcurrentHashMap<String, String>()
        try {
            MulticastSocket().use { sock ->
                sock.soTimeout = 1500
                val group = InetAddress.getByName("239.255.255.250")
                listOf("urn:schemas-sony-com:service:ScalarWebAPI:1", "urn:dial-multiscreen-org:service:dial:1", "ssdp:all").forEach { st ->
                    val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"
                    val b = msg.toByteArray()
                    sock.send(DatagramPacket(b, b.size, group, 1900))
                }
                val end = System.currentTimeMillis() + 4000
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val text = String(p.data, 0, p.length)
                        val loc = text.lines().firstOrNull { it.lowercase().startsWith("location:") }?.substringAfter(":")?.trim()
                        val ip = p.address.hostAddress ?: continue
                        if (loc != null && !locations.containsKey(ip)) locations[ip] = loc
                    } catch (e: SocketTimeoutException) { }
                }
            }
        } catch (e: Exception) { } finally { lock.release() }
        coroutineScope {
            locations.map { (ip, loc) -> async { describe(ip, loc) } }.awaitAll().filterNotNull()
        }
    }

    private fun tag(xml: String, t: String) = Regex("<$t>(.*?)</$t>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim() ?: ""

    private fun describe(ip: String, location: String): TvDevice? = try {
        val c = URL(location).openConnection().apply { connectTimeout = 2500; readTimeout = 2500 }
        val xml = c.getInputStream().bufferedReader().readText()
        val maker = tag(xml, "manufacturer")
        val name = tag(xml, "friendlyName").ifBlank { ip }
        val model = tag(xml, "modelName")
        val type = tag(xml, "deviceType").lowercase()
        val isSony = maker.contains("sony", true)
        val isTv = isSony || type.contains("tv") || type.contains("mediarenderer") || xml.contains("dial", true)
        if (!isTv) null
        else TvDevice(ip, name, model, if (isSony) "Sony" else maker.ifBlank { "Smart TV" }, "Wi-Fi", controllable = isSony)
    } catch (e: Exception) { null }

    /** mDNS / Bonjour: Android TV and Google Cast devices. */
    suspend fun mdns(): List<TvDevice> {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        val found = ConcurrentHashMap<String, TvDevice>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        listOf("_androidtvremote2._tcp.", "_googlecast._tcp.").forEach { type ->
            val l = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onStartDiscoveryFailed(t: String, e: Int) {}
                override fun onStopDiscoveryFailed(t: String, e: Int) {}
                override fun onServiceLost(s: NsdServiceInfo) {}
                @Suppress("DEPRECATION")
                override fun onServiceFound(s: NsdServiceInfo) {
                    try {
                        nsd.resolveService(s, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo, e: Int) {}
                            override fun onServiceResolved(si: NsdServiceInfo) {
                                val ip = si.host?.hostAddress ?: return
                                found.putIfAbsent(ip, TvDevice(ip, si.serviceName, "", "Android / Google TV", "mDNS", controllable = false))
                            }
                        })
                    } catch (e: Exception) { }
                }
            }
            try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l); listeners += l } catch (e: Exception) { }
        }
        delay(4000)
        listeners.forEach { try { nsd.stopServiceDiscovery(it) } catch (e: Exception) { } }
        return found.values.toList()
    }

    /** Paired Bluetooth devices that look like TVs (detection only). */
    @SuppressLint("MissingPermission")
    fun bluetooth(): List<TvDevice> = try {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bm.adapter?.bondedDevices.orEmpty()
            .filter { val n = (it.name ?: "").lowercase(); n.contains("tv") || n.contains("bravia") || n.contains("sony") }
            .map { TvDevice(it.address, it.name ?: it.address, "", "Bluetooth device", "Bluetooth", controllable = false) }
    } catch (e: Exception) { emptyList() }

    fun usbDevices(): List<String> = try {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        um.deviceList.values.map { "${it.productName ?: "USB device"} (VID ${"%04X".format(it.vendorId)} / PID ${"%04X".format(it.productId)})" }
    } catch (e: Exception) { emptyList() }

    fun hasIrBlaster(): Boolean = (ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager)?.hasIrEmitter() == true
}

/** Sony SIRC 12-bit infrared codes for phones with a built-in IR blaster. */
object SonyIr {
    private val cmd = mapOf(
        "Power" to 21, "VolumeUp" to 18, "VolumeDown" to 19, "Mute" to 20, "ChannelUp" to 16, "ChannelDown" to 17,
        "Up" to 116, "Down" to 117, "Left" to 52, "Right" to 51, "Confirm" to 101, "Home" to 96, "Input" to 37,
        "Num1" to 0, "Num2" to 1, "Num3" to 2, "Num4" to 3, "Num5" to 4, "Num6" to 5, "Num7" to 6, "Num8" to 7, "Num9" to 8, "Num0" to 9,
        "PowerOff" to 47, "WakeUp" to 46
    )

    fun supports(key: String) = cmd.containsKey(key)

    fun send(ctx: Context, key: String): Boolean {
        val ir = ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager ?: return false
        if (!ir.hasIrEmitter()) return false
        val c = cmd[key] ?: return false
        val frame = mutableListOf(2400, 600)
        val bits = (0 until 7).map { (c shr it) and 1 } + (0 until 5).map { (1 shr it) and 1 }
        bits.forEach { frame += if (it == 1) 1200 else 600; frame += 600 }
        val used = frame.sum()
        frame[frame.size - 1] = frame.last() + (45000 - used).coerceAtLeast(600)
        val pattern = (frame + frame + frame).toIntArray()
        return try { ir.transmit(40000, pattern); true } catch (e: Exception) { false }
    }
}
