package com.mobiletower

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MobileTowerApp() }
    }
}

private val TowerBackground = Color(0xFF080D18)
private val TowerPanel = Color(0xFF121C2D)
private val TowerBlue = Color(0xFF62B5FF)
private val Muted = Color(0xFF91A2B9)

@Composable
private fun MobileTowerApp() {
    MaterialTheme(colorScheme = darkColorScheme(
        background = TowerBackground,
        surface = TowerPanel,
        primary = TowerBlue
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = TowerBackground) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Text("MOBILE TOWER", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black)
                Text("YOUR PHONE. A DESKTOP EXPERIENCE.", color = Muted, fontSize = 11.sp, letterSpacing = 2.sp)
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().background(TowerPanel, RoundedCornerShape(22.dp)).padding(20.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("HOST STATUS", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text("NOT RUNNING", color = Color(0xFFFFC36B), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text("Linux engine not installed", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text("The Android controller is ready as a first app shell. The Linux host service is the next milestone.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(disabledContainerColor = Color(0xFF26364B))
                        ) {
                            Text("START DESKTOP  ·  COMING NEXT")
                        }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().background(TowerPanel, RoundedCornerShape(22.dp)).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("CONNECT FROM TABLET", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("No host address yet", color = Color.White, fontSize = 17.sp)
                    Text("When the local server is implemented, its Wi-Fi address and pairing code will appear here.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                }
                Spacer(Modifier.weight(1f))
                Text("ANDROID NATIVE  •  BUILD 0.1.0", color = Muted, fontSize = 10.sp, letterSpacing = 1.5.sp)
            }
        }
    }
}
