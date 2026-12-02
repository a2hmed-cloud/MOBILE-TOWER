package com.mobiletower

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private var webViewContainer: FrameLayout? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        startHostService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        AlpineInstaller.ensureWorkspaceDirs(this)
        BrowserEngineManager.init(this)
        val runtime = LinuxRuntimeManager.fromContext(this)
        val st = runtime.status()
        HostState.linuxInstalled.value = st.alpineInstalled
        HostState.prootBundled.value = st.prootBundled
        HostState.runtimeModeLabel.value = st.mode.label

        val rootLayout = FrameLayout(this)
        val wvHost = FrameLayout(this).apply {
            alpha = 0.01f
            layoutParams = FrameLayout.LayoutParams(1024, 640)
        }
        webViewContainer = wvHost
        rootLayout.addView(wvHost)
        BrowserEngineManager.attachHostContainer(wvHost)

        val composeView = ComposeView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setContent {
                MobileTowerApp(
                    onStart = { requestNotificationAndStart() },
                    onStop = {
                        val intent = Intent(this@MainActivity, LocalHostService::class.java)
                            .setAction(LocalHostService.ACTION_STOP)
                        startService(intent)
                    },
                    onInstallLinux = { startAlpineInstall() },
                    onRunSelfTest = { runSelfTest() },
                    onOpenLocalDesktop = { openLocalDesktop() },
                    onCopyConnection = { copyConnectionInfo() }
                )
            }
        }
        rootLayout.addView(composeView)
        setContentView(rootLayout)
    }

    override fun onDestroy() {
        webViewContainer?.let { BrowserEngineManager.detachHostContainer(it) }
        super.onDestroy()
    }

    private fun requestNotificationAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startHostService()
        }
    }

    private fun startHostService() {
        val intent = Intent(this, LocalHostService::class.java).setAction(LocalHostService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun startAlpineInstall() {
        if (HostState.installingLinux.value || HostState.linuxInstalled.value) return
        HostState.installingLinux.value = true
        Thread {
            try {
                AlpineInstaller.install(this) { status ->
                    runOnUiThread { HostState.message.value = status }
                }
                val st = LinuxRuntimeManager.fromContext(this).status()
                runOnUiThread {
                    HostState.linuxInstalled.value = st.alpineInstalled
                    HostState.prootBundled.value = st.prootBundled
                    HostState.runtimeModeLabel.value = st.mode.label
                    HostState.installingLinux.value = false
                    HostState.message.value = "Alpine ARM64 rootfs installed and verified."
                }
            } catch (e: Exception) {
                runOnUiThread {
                    HostState.installingLinux.value = false
                    HostState.message.value = "Linux install failed: ${e.message ?: "unknown error"}"
                }
            }
        }.start()
    }

    private fun runSelfTest() {
        Thread {
            val res = LinuxRuntimeManager.fromContext(this).runSelfTest()
            runOnUiThread {
                HostState.selfTestPassed.value = res.passed
                HostState.selfTestOutput.value =
                    "[${res.mode.label}] exit=${res.exitCode} (${res.durationMs}ms)\n" +
                        res.stdout.ifBlank { res.stderr }
            }
        }.start()
    }

    private fun openLocalDesktop() {
        val code = HostState.pairingCode.value
        val local = HostState.localAddress.value
        if (!HostState.running.value || local == "Not running") return
        val url = "$local/?code=$code"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun copyConnectionInfo() {
        val cm = getSystemService(ClipboardManager::class.java)
        val text = "${HostState.address.value}/?code=${HostState.pairingCode.value}"
        cm.setPrimaryClip(ClipData.newPlainText("Mobile Tower Connection", text))
        Toast.makeText(this, "Copied URL & pairing code", Toast.LENGTH_SHORT).show()
    }
}

private val TowerBackground = Color(0xFF080D18)
private val TowerPanel = Color(0xFF121C2D)
private val TowerBlue = Color(0xFF62B5FF)
private val Muted = Color(0xFF91A2B9)

@Composable
private fun MobileTowerApp(
    onStart: () -> Unit,
    onStop: () -> Unit,
    onInstallLinux: () -> Unit,
    onRunSelfTest: () -> Unit,
    onOpenLocalDesktop: () -> Unit,
    onCopyConnection: () -> Unit
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = TowerBackground,
            surface = TowerPanel,
            primary = TowerBlue
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = TowerBackground) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding(),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        "MOBILE TOWER",
                        color = Color.White,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        "PHONE-POWERED DESKTOP WORKSPACE",
                        color = Muted,
                        fontSize = 11.sp,
                        letterSpacing = 2.sp
                    )

                    // Host Control Panel
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(TowerPanel, RoundedCornerShape(20.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("HOST STATUS", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (HostState.running.value) "ONLINE" else "OFFLINE",
                                color = if (HostState.running.value) Color(0xFF70D6A4) else Color(0xFFFFC36B),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            if (HostState.running.value) "Desktop host is serving" else "Host is stopped",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(HostState.message.value, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = onStart,
                                enabled = !HostState.running.value,
                                modifier = Modifier.weight(1f).testTag("start_host_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = "Start Host")
                                Text(" START", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = onStop,
                                enabled = HostState.running.value,
                                modifier = Modifier.weight(1f).testTag("stop_host_button"),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF344256))
                            ) {
                                Icon(Icons.Filled.Stop, contentDescription = "Stop Host")
                                Text(" STOP", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (HostState.running.value) {
                            OutlinedButton(
                                onClick = onOpenLocalDesktop,
                                modifier = Modifier.fillMaxWidth().testTag("open_local_desktop_button")
                            ) {
                                Icon(Icons.Filled.OpenInBrowser, contentDescription = "Open Local Desktop")
                                Text("  OPEN DESKTOP ON THIS DEVICE")
                            }
                        }
                    }

                    // Connect From Tablet Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(TowerPanel, RoundedCornerShape(20.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("CONNECT FROM TABLET BROWSER", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            if (HostState.running.value) {
                                IconButton(onClick = onCopyConnection, modifier = Modifier.testTag("copy_connection_button")) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = "Copy Connection Info", tint = TowerBlue)
                                }
                            }
                        }
                        Text(HostState.address.value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("SESSION PAIRING CODE", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(
                            HostState.pairingCode.value,
                            color = TowerBlue,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 3.sp
                        )
                    }

                    // Linux Runtime & PRoot Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(TowerPanel, RoundedCornerShape(20.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Text("LINUX RUNTIME & ALPINE ARM64", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Engine: ${HostState.runtimeModeLabel.value}",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (HostState.linuxInstalled.value) "Alpine ARM64 rootfs: Installed" else "Alpine ARM64 rootfs: Not installed",
                            color = if (HostState.linuxInstalled.value) Color(0xFF70D6A4) else Muted,
                            fontSize = 13.sp
                        )
                        Text(
                            if (HostState.prootBundled.value) "PRoot native binary: Bundled (libproot.so)" else "PRoot binary: Not bundled in local debug build (use CI NDK build for PRoot)",
                            color = Muted,
                            fontSize = 12.sp
                        )

                        Button(
                            onClick = onInstallLinux,
                            enabled = !HostState.linuxInstalled.value && !HostState.installingLinux.value,
                            modifier = Modifier.fillMaxWidth().testTag("install_alpine_button")
                        ) {
                            Text(
                                when {
                                    HostState.linuxInstalled.value -> "ALPINE LINUX BASE INSTALLED"
                                    HostState.installingLinux.value -> "INSTALLING ALPINE…"
                                    else -> "INSTALL ALPINE ARM64 BASE"
                                }
                            )
                        }

                        OutlinedButton(
                            onClick = onRunSelfTest,
                            modifier = Modifier.fillMaxWidth().testTag("run_selftest_button")
                        ) {
                            Icon(Icons.Filled.Terminal, contentDescription = "Run Linux Self Test")
                            Text("  TEST /bin/sh EXECUTION")
                        }

                        if (HostState.selfTestOutput.value.isNotEmpty()) {
                            Text(
                                text = HostState.selfTestOutput.value,
                                color = if (HostState.selfTestPassed.value == true) Color(0xFF9AF0BE) else Color(0xFFFFA5A5),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF070C15), RoundedCornerShape(10.dp))
                                    .padding(10.dp)
                            )
                        }
                    }

                    Text(
                        "MOBILE TOWER · ANDROID HOST + CHROMIUM WEBVIEW + LINUX WORKSPACE",
                        color = Muted,
                        fontSize = 10.sp,
                        letterSpacing = 1.sp
                    )
                }
            }
        }
    }
}
