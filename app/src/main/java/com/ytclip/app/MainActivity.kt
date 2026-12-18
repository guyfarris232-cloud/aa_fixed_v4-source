package com.ytclip.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val sharedUrlState = mutableStateOf<String?>(null)
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            MaterialTheme(colorScheme = AppScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainScreen(sharedUrl = sharedUrlState.value)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val raw = when (i?.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> i.dataString
            else -> null
        }
        val url = raw?.let { extractUrl(it) }
        if (url != null) sharedUrlState.value = url
    }
}

private val AppScheme = darkColorScheme(
    primary = Color(0xFFFF6D5A),
    secondary = Color(0xFFFFB4A8),
    background = Color(0xFF141212),
    surface = Color(0xFF1D1B1B),
    onPrimary = Color(0xFF1A0F0D),
    onBackground = Color(0xFFF1DFDC),
    onSurface = Color(0xFFF1DFDC),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(sharedUrl: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val ui by ClipBus.state.collectAsState()
    val engine by ClipBus.engine.collectAsState()

    var url by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(Mode.VIDEO.name) }
    var videoHeight by rememberSaveable { mutableStateOf("720") }
    var audioFormat by rememberSaveable { mutableStateOf("m4a") }
    var audioQuality by rememberSaveable { mutableStateOf("5") }
    var subLang by rememberSaveable { mutableStateOf("en") }
    var timestamps by rememberSaveable { mutableStateOf(true) }
    var exactCut by rememberSaveable { mutableStateOf(false) }
    var extraArgs by rememberSaveable { mutableStateOf("") }
    var cookies by rememberSaveable { mutableStateOf("") }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }
    var signedIn by remember { mutableStateOf(YtSession.isSignedIn(context)) }
    val signInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        signedIn = res.resultCode == Activity.RESULT_OK
    }

    LaunchedEffect(sharedUrl) {
        if (!sharedUrl.isNullOrBlank()) {
            url = sharedUrl
            localError = null
            if (isMusicLink(sharedUrl)) {
                mode = Mode.AUDIO.name
                audioFormat = "m4a"
            }
        }
    }

    val selectedMode = runCatching { Mode.valueOf(mode) }.getOrDefault(Mode.VIDEO)

    fun parseTime(input: String): Long? {
        val t = input.trim()
        if (t.isEmpty()) return null
        val parts = t.split(":")
        return try {
            when (parts.size) {
                1 -> parts[0].toLong()
                2 -> parts[0].toLong() * 60 + parts[1].toLong()
                3 -> parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun startJob() {
        localError = null
        val cleanUrl = normalizeYoutube(url)
        if (cleanUrl.isEmpty()) {
            localError = "Paste a YouTube link first."
            return
        }
        val startSec = parseTime(start) ?: 0L
        val endSec = if (end.trim().isEmpty()) null else parseTime(end)
        if (end.trim().isNotEmpty() && endSec == null) {
            localError = "End time must be after the start time."
            return
        }
        if (endSec != null && endSec <= startSec) {
            localError = "End time must be after the start time."
            return
        }

        val job = ClipJob(
            url = cleanUrl,
            startSec = startSec,
            endSec = endSec,
            mode = selectedMode,
            videoHeight = videoHeight.toIntOrNull() ?: 0,
            audioFormat = audioFormat,
            audioQuality = audioQuality,
            subLang = subLang.trim().ifEmpty { "en" },
            timestamps = timestamps,
            exactCut = exactCut,
            extraArgs = extraArgs,
            cookies = cookies,
        )
        ClipBus.pending = job
        ContextCompat.startForegroundService(context, Intent(context, ClipService::class.java))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("YT Clip", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Save just the part you need", style = MaterialTheme.typography.bodyMedium)

        Section(title = "YouTube link") {
            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    localError = null
                    if (isMusicLink(it)) {
                        mode = Mode.AUDIO.name
                        audioFormat = "m4a"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("YouTube link") },
                singleLine = false,
                minLines = 1,
            )
        }

        Section(title = "YouTube sign-in") {
            Text(
                if (signedIn) {
                    "Signed in. Fresh cookies are pulled from this session before every save."
                } else {
                    "Sign in once. The app reuses that session and refreshes its cookies before each save."
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { signInLauncher.launch(Intent(context, SignInActivity::class.java)) }) {
                    Text(if (signedIn) "Re-sign in" else "Sign in to YouTube")
                }
                if (signedIn) {
                    OutlinedButton(onClick = {
                        YtSession.signOut(context)
                        signedIn = false
                    }) {
                        Text("Sign out")
                    }
                }
            }
        }

        Section(title = "Section to save") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = start,
                    onValueChange = { start = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Start") },
                    placeholder = { Text("0:00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = end,
                    onValueChange = { end = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("End") },
                    placeholder = { Text("optional") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    singleLine = true,
                )
            }
        }

        Section(title = "Save as") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeChip("Video", selectedMode == Mode.VIDEO) { mode = Mode.VIDEO.name }
                ModeChip("Audio", selectedMode == Mode.AUDIO) { mode = Mode.AUDIO.name }
                ModeChip("Transcript", selectedMode == Mode.TRANSCRIPT) { mode = Mode.TRANSCRIPT.name }
            }

            Spacer(Modifier.height(10.dp))

            when (selectedMode) {
                Mode.VIDEO -> {
                    Text("Quality", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("0" to "Best", "360" to "360p", "480" to "480p", "720" to "720p", "1080" to "1080p").forEach { (v, label) ->
                            ModeChip(label, videoHeight == v) { videoHeight = v }
                        }
                    }
                }

                Mode.AUDIO -> {
                    Text("Format", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("m4a", "mp3").forEach { f ->
                            ModeChip(f, audioFormat == f) { audioFormat = f }
                        }
                    }
                    if (audioFormat == "mp3") {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = audioQuality,
                            onValueChange = { audioQuality = it.filter { ch -> ch.isDigit() }.take(2) },
                            modifier = Modifier.width(140.dp),
                            label = { Text("MP3 quality") },
                            supportingText = { Text("0 best, 9 small") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                }

                Mode.TRANSCRIPT -> {
                    OutlinedTextField(
                        value = subLang,
                        onValueChange = { subLang = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Subtitle language") },
                        placeholder = { Text("en") },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    ToggleRow(
                        title = "Include timestamps",
                        checked = timestamps,
                        onCheckedChange = { timestamps = it }
                    )
                }
            }
        }

        TextButton(onClick = { showAdvanced = !showAdvanced }) {
            Text(if (showAdvanced) "Advanced ▲" else "Advanced ▼")
        }

        if (showAdvanced) {
            Section(title = "Advanced") {
                ToggleRow(
                    title = "Exact cut (slower, re-encodes)",
                    checked = exactCut,
                    onCheckedChange = { exactCut = it }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = extraArgs,
                    onValueChange = { extraArgs = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Extra yt-dlp args") },
                    singleLine = false,
                    minLines = 1,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = cookies,
                    onValueChange = { cookies = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Manual cookies.txt (overrides sign-in)") },
                    singleLine = false,
                    minLines = 3,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            localError = null
                            val msg = withContext(Dispatchers.IO) { Engine.update(context) }
                            ClipBus.engine.value = msg
                        }
                    }
                ) {
                    Text("Update yt-dlp")
                }
            }
        }

        val buttonText = when (selectedMode) {
            Mode.VIDEO -> "Save video clip"
            Mode.AUDIO -> "Save audio clip"
            Mode.TRANSCRIPT -> "Save transcript"
        }

        Button(
            onClick = { startJob() },
            enabled = !ui.running,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (ui.running) "Working…" else buttonText)
        }

        if (ui.running) {
            OutlinedButton(
                onClick = {
                    context.startService(Intent(context, ClipService::class.java).setAction(ClipService.ACTION_CANCEL))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Cancel")
            }
        }

        if (engine.isNotBlank() && engine != "ready") {
            Text(engine, style = MaterialTheme.typography.bodySmall)
        }

        val err = localError ?: ui.error
        if (!err.isNullOrBlank()) {
            Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        if (ui.status.isNotBlank() || ui.running) {
            Section(title = "Status") {
                if (ui.status.isNotBlank()) {
                    Text(ui.status, style = MaterialTheme.typography.bodyMedium)
                }
                if (ui.progress >= 0f) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { ui.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (ui.log.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(ui.log.takeLast(6).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        val savedUri = ui.resultUri
        if (!savedUri.isNullOrBlank()) {
            Section(title = "Saved") {
                Text(ui.resultName ?: "File saved", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    val open = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(Uri.parse(savedUri), ui.resultMime ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(open) }
                }) {
                    Text("Open file")
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
