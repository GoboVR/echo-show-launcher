package app.echoshow

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Full-screen "ringing" screen, shown over everything until dismissed. */
class RingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        setContent {
            val info by RingService.ringing.collectAsState()
            LaunchedEffect(info) { if (info == null) finish() }
            Column(
                Modifier.fillMaxSize().background(Color(0xFF101418)),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text("⏰", fontSize = 64.sp)
                Text(info?.text ?: "", color = Color.White, fontSize = 40.sp)
                Row(Modifier.height(96.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    if ((info?.snoozeSeconds ?: 0) > 0) {
                        OutlinedButton(onClick = { RingService.send(this@RingActivity, RingService.ACTION_SNOOZE) }, modifier = Modifier.width(200.dp).height(64.dp)) {
                            Text("Snooze 9 min", fontSize = 20.sp)
                        }
                    }
                    Button(
                        onClick = { RingService.send(this@RingActivity, RingService.ACTION_STOP) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD94F4F)),
                        modifier = Modifier.width(200.dp).height(64.dp),
                    ) { Text("Stop", fontSize = 24.sp) }
                }
            }
        }
    }
}
