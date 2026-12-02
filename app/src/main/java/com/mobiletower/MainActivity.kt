package com.mobiletower

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HostState.linuxInstalled.value = AlpineInstaller.isInstalled(this)
        setContent {
            MobileTowerApp(
                onStart = {
                    val intent = Intent(this, LocalHostService::class.java).setAction(LocalHostService.ACTION_START)
                    ContextCompat.startForegroundService(this, intent)
                },
                onStop = {
                    val intent = Intent(this, LocalHostService::class.java).setAction(LocalHostService.ACTION_STOP)
                    startService(intent)
                },
                onInstallLinux = {
                    if (!HostState.installingLinux.value && !HostState.linuxInstalled.value) {
                        HostState.installingLinux.value = true
                        Thread {
                            try {
                                AlpineInstaller.install(this) { status ->
                                    runOnUiThread { HostState.message.value = status }
                                }
                                runOnUiThread {
                                    HostState.linuxInstalled.value = AlpineInstaller.isInstalled(this)
                                    HostState.installingLinux.value = false
                                    HostState.message.value = "Linux base installed. Runtime launcher is the next step."
                                }
                            } catch (e: Exception) {
                                runOnUiThread {
                                    HostState.installingLinux.value = false
                                    HostState.message.value = "Linux install failed: ${e.message ?: "unknown error"}"
                                }
                            }
                        }.start()
                    }
                }
            )
        }
    }
}

private val TowerBackground = Color(0xFF080D18)
private val TowerPanel = Color(0xFF121C2D)
private val TowerBlue = Color(0xFF62B5FF)
private val Muted = Color(0xFF91A2B9)

@Composable
private fun MobileTowerApp(onStart: () -> Unit, onStop: () -> Unit, onInstallLinux: () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(background = TowerBackground, surface = TowerPanel, primary = TowerBlue)) {
        Surface(modifier = Modifier.fillMaxSize(), color = TowerBackground) {
            Column(modifier = Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("MOBILE TOWER", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black)
                Text("YOUR PHONE. A DESKTOP EXPERIENCE.", color = Muted, fontSize = 11.sp, letterSpacing = 2.sp)
                Spacer(Modifier.height(8.dp))
                Box(modifier = Modifier.fillMaxWidth().background(TowerPanel, RoundedCornerShape(22.dp)).padding(20.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("HOST STATUS", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text(if (HostState.running.value) "ONLINE" else "OFFLINE",
                                color = if (HostState.running.value) Color(0xFF70D6A4) else Color(0xFFFFC36B),
                                fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(if (HostState.running.value) "Local host is running" else "Host is stopped",
                            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(HostState.message.value, color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                        Button(onClick = onStart, enabled = !HostState.running.value, modifier = Modifier.fillMaxWidth()) {
                            Text("START HOST")
                        }
                        Button(onClick = onStop, enabled = HostState.running.value, modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF344256))) {
                            Text("STOP HOST")
                        }
                    }
                }
                Column(modifier = Modifier.fillMaxWidth().background(TowerPanel, RoundedCornerShape(22.dp)).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("LINUX ARM64", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(if (HostState.linuxInstalled.value) "Alpine base installed" else "Linux base not installed",
                        color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Button(onClick = onInstallLinux, enabled = !HostState.linuxInstalled.value && !HostState.installingLinux.value,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(when {
                            HostState.linuxInstalled.value -> "LINUX BASE INSTALLED"
                            HostState.installingLinux.value -> "INSTALLING LINUX…"
                            else -> "INSTALL LINUX BASE"
                        })
                    }
                    Text("Downloads and verifies the official Alpine ARM64 minimal filesystem. This is a Linux filesystem only; a compatible runtime and desktop are still required.",
                        color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                }
                Column(modifier = Modifier.fillMaxWidth().background(TowerPanel, RoundedCornerShape(22.dp)).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("CONNECT FROM TABLET", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(HostState.address.value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("PAIRING CODE", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(HostState.pairingCode.value, color = TowerBlue, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
                }
                Spacer(Modifier.weight(1f))
                Text("ANDROID NATIVE • BUILD 0.3.0 • DESKTOP NOT READY",
                    color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
            }
        }
    }
}
