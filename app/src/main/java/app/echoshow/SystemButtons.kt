package app.echoshow

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

private fun online(cm: ConnectivityManager): Boolean {
    val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/** Writes "reboot" or "poweroff" for the root helper (device/powerctl.sh); warns if nothing picks it up. */
private fun requestPower(ctx: Context, action: String) {
    val dir = ctx.getExternalFilesDir(null) ?: return
    val tmp = File(dir, "powerctl.tmp"); val f = File(dir, "powerctl")
    tmp.writeText(action); tmp.renameTo(f)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        if (f.exists()) { f.delete(); Toast.makeText(ctx, "Needs the root helper powerctl (see the README)", Toast.LENGTH_LONG).show() }
    }, 4000)
}

/** Small corner buttons on the clock screen: Wi-Fi (opens Wi-Fi settings) and power (restart / power off). */
@Composable
fun SystemButtons(color: Color, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val cm = remember { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager }
    var connected by remember { mutableStateOf(online(cm)) }
    DisposableEffect(Unit) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { connected = true }
            override fun onLost(network: Network) { connected = online(cm) }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        onDispose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }
    var menu by remember { mutableStateOf(false) }

    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).clickable {
            ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp).alpha(if (connected) 0.6f else 0.9f)) {
                val c = if (connected) color else Color(0xFFFF6B5B)
                val sw = size.minDimension * 0.09f
                val cx = size.width / 2; val base = size.height * 0.88f
                for (r in listOf(0.30f, 0.58f, 0.86f)) {
                    val rad = size.width * r
                    drawArc(c, 225f, 90f, false, Offset(cx - rad, base - rad), Size(rad * 2, rad * 2), style = Stroke(sw, cap = StrokeCap.Round))
                }
                drawCircle(c, sw * 1.15f, Offset(cx, base))
                if (!connected) drawLine(c, Offset(size.width * 0.12f, size.height * 0.1f), Offset(size.width * 0.88f, size.height * 0.92f), sw, StrokeCap.Round)
            }
        }
        Box(Modifier.size(44.dp).clip(CircleShape).clickable { menu = true }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp).alpha(0.6f)) {
                val sw = size.minDimension * 0.1f
                val inset = size.width * 0.14f
                drawArc(color, -60f, 300f, false, Offset(inset, size.height * 0.18f), Size(size.width - 2 * inset, size.height - size.height * 0.18f - inset * 0.6f), style = Stroke(sw, cap = StrokeCap.Round))
                drawLine(color, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height * 0.5f), sw, StrokeCap.Round)
            }
        }
    }

    if (menu) AlertDialog(
        onDismissRequest = { menu = false },
        title = { Text("Power") },
        text = { Text("Restart or turn off this Echo?") },
        confirmButton = {
            Row {
                TextButton(onClick = { menu = false; requestPower(ctx, "reboot") }) { Text("Restart") }
                TextButton(onClick = { menu = false; requestPower(ctx, "poweroff") }) { Text("Power off") }
            }
        },
        dismissButton = { TextButton(onClick = { menu = false }) { Text("Cancel") } },
    )
}
