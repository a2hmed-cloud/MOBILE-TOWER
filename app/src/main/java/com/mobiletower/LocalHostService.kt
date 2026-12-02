package com.mobiletower

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.compose.runtime.mutableStateOf
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread

object HostState {
    val running = mutableStateOf(false)
    val address = mutableStateOf("Not running")
    val pairingCode = mutableStateOf("--------")
    val message = mutableStateOf("Host is stopped")
    val linuxInstalled = mutableStateOf(false)
    val installingLinux = mutableStateOf(false)
}

class LocalHostService : Service() {
    private var serverSocket: ServerSocket? = null
    @Volatile private var serving = false
    private val port = 8765

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "MOBILE TOWER host", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopHost()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (!serving) {
            startForeground(NOTIFICATION_ID, makeNotification("Starting local host…"))
            val code = newPairingCode()
            HostState.pairingCode.value = code
            HostState.message.value = "Starting local status server"
            thread(name = "mobile-tower-host") {
                try {
                    val socket = ServerSocket(port, 12, InetAddress.getByName("0.0.0.0"))
                    serverSocket = socket
                    serving = true
                    HostState.running.value = true
                    val ip = findLanAddress()
                    HostState.address.value = if (ip == null) "IP unavailable" else "http://$ip:$port"
                    HostState.message.value = "Host online. Use the pairing code on the tablet."
                    getSystemService(NotificationManager::class.java).notify(
                        NOTIFICATION_ID, makeNotification("Local host active on port $port")
                    )
                    while (serving) {
                        val client = try { socket.accept() } catch (_: Exception) { break }
                        thread(name = "mobile-tower-client") { handleClient(client, code) }
                    }
                } catch (e: Exception) {
                    HostState.message.value = "Host failed: ${e.message ?: "port unavailable"}"
                    stopHost()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun handleClient(client: Socket, code: String) {
        client.use { socket ->
            try {
                socket.soTimeout = 4000
                val reader = socket.getInputStream().bufferedReader()
                val request = reader.readLine() ?: return
                while (reader.readLine()?.isNotEmpty() == true) { }
                val path = request.split(" ").getOrNull(1) ?: "/"
                val supplied = path.substringAfter("code=", "").substringBefore("&")
                val accepted = supplied == code
                val page = if (accepted) {
                    """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><title>MOBILE TOWER</title><style>body{margin:0;background:#080d18;color:#eef5ff;font:16px system-ui;display:grid;min-height:100vh;place-items:center}main{max-width:520px;margin:24px;padding:28px;border:1px solid #26364b;border-radius:22px;background:#121c2d}h1{letter-spacing:2px}.ok{color:#70d6a4}p{color:#a8b8cc;line-height:1.6}</style></head><body><main><h1>MOBILE TOWER</h1><p class="ok">● PHONE HOST CONNECTED</p><p>Local connection established. The Linux desktop engine and remote display are not installed in this build yet.</p></main></body></html>"""
                } else {
                    """<!doctype html><html><body style="background:#080d18;color:white;font:16px system-ui;padding:32px"><h2>MOBILE TOWER</h2><p>Pairing code required. Open this address with ?code=YOUR_CODE</p></body></html>"""
                }
                val bytes = page.toByteArray(Charsets.UTF_8)
                val status = if (accepted) "200 OK" else "401 Unauthorized"
                val output = socket.getOutputStream()
                output.write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.write(bytes)
                output.flush()
            } catch (_: Exception) { }
        }
    }

    private fun stopHost() {
        serving = false
        try { serverSocket?.close() } catch (_: Exception) { }
        serverSocket = null
        HostState.running.value = false
        HostState.address.value = "Not running"
        HostState.pairingCode.value = "--------"
        HostState.message.value = "Host is stopped"
    }

    override fun onDestroy() {
        stopHost()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun findLanAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
    } catch (_: Exception) { null }

    private fun newPairingCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return (1..8).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }

    private fun makeNotification(message: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MOBILE TOWER")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()

    companion object {
        const val ACTION_START = "com.mobiletower.action.START"
        const val ACTION_STOP = "com.mobiletower.action.STOP"
        private const val CHANNEL_ID = "mobile_tower_host"
        private const val NOTIFICATION_ID = 8765
    }
}
