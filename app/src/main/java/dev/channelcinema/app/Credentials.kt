package dev.channelcinema.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private val HASH_RE = Regex("^[0-9a-fA-F]{32}$")

/** Collects the app's own Telegram API credentials (not the user's login) before TDLib is started. */
@Composable
fun CredentialsScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    var id by remember { mutableStateOf("") }
    var hash by remember { mutableStateOf("") }
    val idValue = id.trim().toIntOrNull()
    val hashOk = HASH_RE.matches(hash.trim())
    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
        Text("Telegram API credentials", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text("Telegram requires every app to use its own api_id and api_hash. They identify this app, not you. They are stored encrypted on this device and never leave it except to talk to Telegram.")
        TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org"))) }) { Text("Get them at my.telegram.org \u2192 API development tools") }
        OutlinedTextField(id, { id = it.filter(Char::isDigit) }, label = { Text("api_id") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            hash, { hash = it.trim() }, label = { Text("api_hash") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            isError = hash.isNotEmpty() && !hashOk, supportingText = { if (hash.isNotEmpty() && !hashOk) Text("32 hexadecimal characters") },
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = { graph.saveCreds(idValue!!, hash.trim()) }, enabled = idValue != null && idValue > 0 && hashOk) { Text("Save and continue") }
    }
}
