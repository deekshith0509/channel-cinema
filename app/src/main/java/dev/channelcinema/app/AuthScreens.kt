package dev.channelcinema.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.channelcinema.core.telegram.AuthUi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WelcomeScreen(onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Channel Cinema", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(16.dp))
        Text("Unofficial app for watching videos from your Telegram chats. Uses the Telegram API.", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onContinue) { Text("Log in") }
    }
}

private fun qr(text: String): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 512, 512)
    return Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also { b ->
        for (x in 0 until 512) for (y in 0 until 512) b.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
    }
}

@Composable
fun AuthScreen(graph: AppGraph) {
    val ui by graph.auth.ui.collectAsState()
    val scope = rememberCoroutineScope()
    var text by remember(ui::class) { mutableStateOf("") }
    var text2 by remember(ui::class) { mutableStateOf("") }
    var busy by remember(ui) { mutableStateOf(false) }
    fun run(block: suspend () -> Unit) { scope.launch { busy = true; try { block() } finally { busy = false } } }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        when (val s = ui) {
            is AuthUi.Loading, is AuthUi.LoggingOut -> CircularProgressIndicator()
            is AuthUi.Phone -> {
                Text("Your phone number", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, label = { Text("+1 555 123 4567") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (s.error?.contains("API credentials") == true && !graph.credsBuiltIn) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    OutlinedButton(onClick = { graph.forgetCreds(); android.widget.Toast.makeText(ctx, "Saved credentials cleared. Reopen the app to enter new ones.", android.widget.Toast.LENGTH_LONG).show(); android.os.Process.killProcess(android.os.Process.myPid()) }) { Text("Change API credentials") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { run { graph.auth.submitPhone(text) } }, enabled = !busy && text.length > 5) { Text("Next") }
                    OutlinedButton(onClick = { run { graph.auth.requestQr() } }, enabled = !busy) { Text("Log in with QR code") }
                }
            }
            is AuthUi.Qr -> {
                Text("Scan to log in", style = MaterialTheme.typography.titleLarge)
                val bmp = remember(s.link) { qr(s.link) }
                Image(bmp.asImageBitmap(), "Login QR code", Modifier.size(260.dp))
                Text("Telegram app \u2192 Settings \u2192 Devices \u2192 Link Desktop Device")
                TextButton(onClick = { graph.auth.backToPhone() }) { Text("Use phone number instead") }
            }
            is AuthUi.Code -> {
                Text("Enter the code", style = MaterialTheme.typography.titleLarge)
                Text("Sent to ${s.info.phone} as ${s.info.delivery}.")
                if (s.info.unsupportedDelivery) Text("This delivery method needs Google services, which this app doesn't use. Request another method or use QR login.", color = MaterialTheme.colorScheme.error)
                OutlinedTextField(text, { text = it }, label = { Text("Code") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                var left by remember(s.info) { mutableStateOf(s.info.timeoutSec) }
                LaunchedEffect(s.info) { while (left > 0) { delay(1000); left-- } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { run { graph.auth.submitCode(text) } }, enabled = !busy && text.isNotBlank()) { Text("Next") }
                    if (s.info.canResend) OutlinedButton(onClick = { run { graph.auth.resendCode() } }, enabled = left <= 0) {
                        Text(if (left > 0) "Resend (${left}s)" else "Send via ${s.info.nextDelivery}")
                    }
                }
                TextButton(onClick = { graph.auth.backToPhone() }) { Text("Change number") }
            }
            is AuthUi.EmailAddress -> {
                Text("Email address", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(text, { text = it }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = { run { graph.auth.submitEmail(text) } }, enabled = !busy) { Text("Next") }
            }
            is AuthUi.EmailCode -> {
                Text("Email code", style = MaterialTheme.typography.titleLarge)
                Text("Sent to ${s.emailPattern}")
                OutlinedTextField(text, { text = it }, label = { Text("Code") }, modifier = Modifier.fillMaxWidth())
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = { run { graph.auth.submitEmailCode(text) } }, enabled = !busy) { Text("Next") }
            }
            is AuthUi.Password -> {
                Text("Two-step verification", style = MaterialTheme.typography.titleLarge)
                if (s.hint.isNotEmpty()) Text("Hint: ${s.hint}")
                if (!s.recoveryRequested) {
                    OutlinedTextField(text, { text = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { run { graph.auth.submitPassword(text) } }, enabled = !busy && text.isNotEmpty()) { Text("Next") }
                        if (s.hasRecovery) TextButton(onClick = { run { graph.auth.requestPasswordRecovery() } }) { Text("Forgot password") }
                    }
                } else {
                    Text("A recovery code was sent to ${s.recoveryEmailPattern}. Entering it removes the password.")
                    OutlinedTextField(text2, { text2 = it }, label = { Text("Recovery code") }, modifier = Modifier.fillMaxWidth())
                    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { run { graph.auth.submitRecoveryCode(text2) } }, enabled = !busy) { Text("Recover") }
                }
            }
            is AuthUi.Registration -> {
                Text("This number has no Telegram account. Create one in an official Telegram app first.")
                OutlinedButton(onClick = { graph.auth.backToPhone() }) { Text("Back") }
            }
            is AuthUi.PremiumPurchase -> {
                Text("Telegram requires a Premium purchase to log in on this device. Log in from an official app first, or use QR login.")
                OutlinedButton(onClick = { graph.auth.backToPhone() }) { Text("Back") }
            }
            is AuthUi.Closed -> Text("Session closed. Restart the app to log in again.")
            is AuthUi.Unsupported -> Text("Unsupported login step (${s.stateName}). Update the app.")
            is AuthUi.Ready -> Unit
        }
    }
}
