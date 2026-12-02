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
                    """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#111827"><title>MOBILE TOWER Desktop</title>
<style>
:root{color-scheme:dark;--glass:rgba(20,27,43,.68);--line:rgba(255,255,255,.16);--text:#f7f8fc;--muted:#b9c2d4}
*{box-sizing:border-box}html,body{width:100%;height:100%;margin:0;overflow:hidden;font:14px -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;color:var(--text)}
body{background:#18233a;background-image:radial-gradient(ellipse at 18% 20%,#4776a6 0,transparent 42%),radial-gradient(ellipse at 85% 78%,#634f83 0,transparent 40%),linear-gradient(135deg,#142238,#263d58 55%,#302c4b)}
button{font:inherit;color:inherit;border:0;cursor:pointer}
.menu{height:34px;position:absolute;z-index:20;top:0;left:0;right:0;display:flex;align-items:center;gap:19px;padding:0 17px;background:rgba(10,15,26,.34);backdrop-filter:blur(24px);border-bottom:1px solid #ffffff17;font-size:12px}
.apple{font-size:17px;font-weight:700}.menu strong{font-weight:700}.menuright{margin-left:auto;display:flex;gap:15px;color:#f4f6fb}
.desktop{position:absolute;inset:34px 0 0;padding:26px;display:flex;flex-direction:column;align-items:flex-end;gap:18px}
.desktop-icon{width:82px;text-align:center;text-shadow:0 1px 5px #0008;font-size:12px;cursor:pointer}
.desktop-icon .glyph{display:grid;place-items:center;margin:0 auto 7px;width:48px;height:48px;border-radius:13px;background:#ffffff25;border:1px solid #ffffff45;backdrop-filter:blur(12px);font-size:25px}
.welcome{position:absolute;left:7%;top:25%;max-width:460px;text-shadow:0 2px 18px #101b2b88}
.welcome .tag{font-size:11px;letter-spacing:3px;color:#e0e9f7;font-weight:700}.welcome h1{font-size:clamp(34px,5vw,62px);line-height:1.02;letter-spacing:-2px;margin:13px 0}.welcome p{color:#e2e9f4;line-height:1.6;max-width:390px}
.pill{display:inline-flex;align-items:center;gap:8px;padding:8px 12px;border:1px solid #ffffff38;border-radius:99px;background:#ffffff19;font-size:11px;backdrop-filter:blur(12px)}
.dot{width:7px;height:7px;border-radius:50%;background:#f2bd68}.dot.good{background:#7ee0ae}
.dock-wrap{position:absolute;bottom:15px;left:50%;transform:translateX(-50%);max-width:calc(100vw - 20px)}
.dock{display:flex;align-items:flex-end;gap:9px;padding:9px 12px;border-radius:20px;border:1px solid #ffffff4a;background:rgba(235,241,251,.2);backdrop-filter:blur(28px) saturate(150%);box-shadow:0 12px 40px #07101d55}
.dock button{width:48px;height:48px;border-radius:13px;background:linear-gradient(145deg,#ffffff55,#ffffff18);border:1px solid #ffffff50;font-size:24px;transition:transform .16s}
.dock button:hover{transform:translateY(-8px) scale(1.08)}.dock button:active{transform:scale(.94)}
.window{display:none;position:absolute;z-index:10;left:50%;top:50%;transform:translate(-50%,-50%);width:min(720px,calc(100vw - 28px));height:min(470px,calc(100vh - 115px));border:1px solid #ffffff55;border-radius:14px;overflow:hidden;background:rgba(18,24,37,.88);backdrop-filter:blur(28px);box-shadow:0 24px 80px #0007}
.window.open{display:flex;flex-direction:column}.titlebar{height:43px;display:flex;align-items:center;gap:8px;padding:0 14px;background:#ffffff0d;border-bottom:1px solid #ffffff19;cursor:grab;touch-action:none}
.traffic{display:flex;gap:7px}.traffic i{width:11px;height:11px;border-radius:50%;background:#ff625b}.traffic i:nth-child(2){background:#ffbd44}.traffic i:nth-child(3){background:#36c96b}
.wintitle{margin-left:8px;font-size:12px;color:#e4e9f2}.close{margin-left:auto;background:transparent;font-size:19px;color:#bfc9d9}
.content{padding:22px;overflow:auto;flex:1}.content h2{margin:0 0 8px;font-size:23px}.muted{color:var(--muted);line-height:1.55}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-top:20px}.card{padding:16px;border:1px solid var(--line);border-radius:12px;background:#ffffff0b}.card b{display:block;margin-bottom:7px}.action{padding:9px 13px;border-radius:9px;background:#dce8fb;color:#172236;font-weight:700;margin-top:12px}
.terminal{font:13px ui-monospace,monospace;color:#a9edc5;background:#080d14;padding:16px;border-radius:10px;min-height:190px;white-space:pre-wrap}
.finder{display:grid;grid-template-columns:145px 1fr;min-height:250px;border:1px solid var(--line);border-radius:10px;overflow:hidden}.side{padding:14px;background:#ffffff0a;color:#c5cede}.files{padding:18px}.file{padding:12px;border-bottom:1px solid #ffffff14}
.control{display:none;position:absolute;z-index:30;right:13px;top:42px;width:240px;padding:17px;border-radius:16px;border:1px solid var(--line);background:rgba(18,24,37,.9);backdrop-filter:blur(28px);box-shadow:0 15px 45px #0006}.control.show{display:block}
@media(max-width:600px){.menu{gap:10px;padding:0 10px}.menu .hide-mobile{display:none}.desktop{padding:14px}.welcome{left:7%;top:27%;right:22%}.welcome h1{font-size:37px}.dock{gap:6px;padding:8px}.dock button{width:42px;height:42px;font-size:21px}.window{height:min(440px,calc(100vh - 105px))}.finder{grid-template-columns:105px 1fr}}
</style></head>
<body>
<div class="menu"><span class="apple">●</span><strong>MOBILE TOWER</strong><span class="hide-mobile">Desktop</span><span class="hide-mobile">File</span><span class="hide-mobile">Edit</span><span class="hide-mobile">View</span><span class="menuright"><span id="runtime">Linux runtime: pending</span><span id="clock">--:--</span><button id="controlBtn" aria-label="Control Center">◉</button></span></div>
<div class="desktop">
<div class="desktop-icon" data-open="finder"><span class="glyph">📁</span>Files</div>
<div class="desktop-icon" data-open="about"><span class="glyph">💻</span>About Tower</div>
</div>
<section class="welcome"><div class="tag">PHONE-POWERED COMPUTING</div><h1>Your space.<br>Beyond mobile.</h1><p>A desktop-style workspace streamed from your Android phone. Open an app from the Dock to explore the interface.</p><span class="pill"><i class="dot good"></i> PHONE HOST CONNECTED</span><span class="pill"><i class="dot"></i> LINUX ENGINE NOT READY</span></section>
<div class="dock-wrap"><nav class="dock" aria-label="Dock">
<button data-open="finder" title="Finder">📁</button><button data-open="terminal" title="Terminal">⌘</button><button data-open="browser" title="Browser">🌐</button><button data-open="notes" title="Notes">📝</button><button data-open="settings" title="Settings">⚙️</button>
</nav></div>
<div class="window" id="finder"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">Finder</span><button class="close">×</button></div><div class="content"><h2>Finder</h2><p class="muted">Your MOBILE TOWER files will appear here when the Linux runtime is connected.</p><div class="finder"><div class="side">Favorites<br><br>Recents<br><br>Applications<br><br>Downloads</div><div class="files"><div class="file">📁 Applications</div><div class="file">📁 Documents</div><div class="file">📁 Downloads</div><div class="file">📁 Home</div></div></div></div></div>
<div class="window" id="terminal"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">Terminal</span><button class="close">×</button></div><div class="content"><h2>Terminal</h2><p class="muted">Terminal preview — commands are disabled until the PRoot runtime is integrated and tested.</p><div class="terminal">MOBILE TOWER · ARM64\n\n$ linux-runtime status\nError: compatible Linux runtime is not installed.\n\nNext milestone: launch Alpine /bin/sh safely.</div></div></div>
<div class="window" id="browser"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">Browser</span><button class="close">×</button></div><div class="content"><h2>Web Browser</h2><p class="muted">A browser app slot for the desktop environment. A full browser engine will be added as a separate component.</p></div></div>
<div class="window" id="notes"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">Notes</span><button class="close">×</button></div><div class="content"><h2>Welcome to MOBILE TOWER</h2><p class="muted">A phone-powered desktop workspace. Your notes app preview is ready for the next integration step.</p></div></div>
<div class="window" id="settings"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">System Settings</span><button class="close">×</button></div><div class="content"><h2>System Settings</h2><div class="cards"><div class="card"><b>Display</b><span class="muted">Glass desktop · Adaptive layout</span></div><div class="card"><b>Connection</b><span class="muted">Local phone host · Pairing required</span></div><div class="card"><b>System</b><span class="muted">Alpine ARM64 base · Runtime pending</span></div></div></div></div>
<div class="window" id="about"><div class="titlebar"><span class="traffic"><i></i><i></i><i></i></span><span class="wintitle">About MOBILE TOWER</span><button class="close">×</button></div><div class="content"><h2>MOBILE TOWER</h2><p class="muted">A desktop-style environment powered by your Android phone. This release contains the connected desktop shell preview; it is not a full macOS or Windows system.</p><div class="cards"><div class="card"><b>Host</b>Connected</div><div class="card"><b>Linux</b>Runtime pending</div><div class="card"><b>Remote display</b>Browser shell preview</div></div></div></div>
<div class="control" id="control"><b>Control Center</b><p class="muted">MOBILE TOWER · Local session</p><div class="card">Connection<br><b>Phone host connected</b></div><div class="card" style="margin-top:9px">Desktop appearance<br><b>Glass · Blue dusk</b></div></div>
<script>
(function(){
function openApp(id){var w=document.getElementById(id);if(!w)return;document.querySelectorAll('.window').forEach(function(x){x.classList.remove('open')});w.classList.add('open')}
document.querySelectorAll('[data-open]').forEach(function(b){b.addEventListener('click',function(){openApp(b.getAttribute('data-open'))})});
document.querySelectorAll('.close').forEach(function(b){b.addEventListener('click',function(){b.closest('.window').classList.remove('open')})});
var cb=document.getElementById('controlBtn');cb.addEventListener('click',function(){document.getElementById('control').classList.toggle('show')});
function tick(){var d=new Date();document.getElementById('clock').textContent=d.toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'})}tick();setInterval(tick,30000);
document.querySelectorAll('.titlebar').forEach(function(bar){var win=bar.parentElement,drag=false,sx=0,sy=0,ox=0,oy=0;bar.addEventListener('pointerdown',function(e){if(e.target.classList.contains('close'))return;drag=true;var r=win.getBoundingClientRect();sx=e.clientX;sy=e.clientY;ox=r.left;oy=r.top;win.style.transform='none';win.style.left=r.left+'px';win.style.top=r.top+'px';bar.setPointerCapture(e.pointerId)});bar.addEventListener('pointermove',function(e){if(!drag)return;win.style.left=Math.max(0,Math.min(innerWidth-win.offsetWidth,ox+e.clientX-sx))+'px';win.style.top=Math.max(34,Math.min(innerHeight-win.offsetHeight-8,oy+e.clientY-sy))+'px'});bar.addEventListener('pointerup',function(){drag=false})});
})();
</script></body></html>"""
                } else {
                    """<!doctype html><html lang="en"><meta name="viewport" content="width=device-width,initial-scale=1"><title>MOBILE TOWER</title><body style="background:#111827;color:#fff;font:16px system-ui;padding:32px"><h2>MOBILE TOWER</h2><p>Pairing code required. Open the address with ?code=YOUR_CODE</p></body></html>"""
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
