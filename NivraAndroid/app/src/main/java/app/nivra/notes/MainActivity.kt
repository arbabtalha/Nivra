package app.nivra.notes

import android.os.Bundle
import android.app.Activity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalContext
import app.nivra.notes.data.OfflineNote
import app.nivra.notes.data.OfflineNoteStore
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.time.LocalTime

private val destinations = listOf(
    Destination("notes", "All notes", Icons.AutoMirrored.Filled.List, true),
    Destination("starred", "Starred", Icons.Default.Star, false),
    Destination("notebooks", "Notebooks", Icons.Default.Home, true),
    Destination("tags", "Tags", Icons.Default.Info, true),
    Destination("reminders", "Reminders", Icons.Default.Notifications, true),
    Destination("vault", "Vault", Icons.Default.Lock, true),
    Destination("templates", "Templates", Icons.Default.Create, false),
    Destination("archive", "Archive", Icons.Default.Home, false),
    Destination("trash", "Trash", Icons.Default.Close, false),
    Destination("settings", "Settings", Icons.Default.Settings, false),
)
private val primary = destinations.filter { it.primary }
private data class Destination(val id: String, val label: String, val icon: ImageVector, val primary: Boolean)
private data class NoteItem(val id: String, val title: String, val body: String, val date: String, val pinned: Boolean = false, val starred: Boolean = false)

private fun OfflineNote.toNoteItem(): NoteItem = NoteItem(
    id = id,
    title = title,
    body = body,
    date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(updatedAt)),
    pinned = pinned,
    starred = starred
)

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onStop() {
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(247, 245, 239)
        window.navigationBarColor = android.graphics.Color.rgb(247, 245, 239)
        setContent {
            val prefs = remember { getSharedPreferences("nivra_profile", MODE_PRIVATE) }
            var username by remember { mutableStateOf(prefs.getString("username", "").orEmpty()) }
            NivraTheme {
                NivraApp(
                    username = username,
                    onUsernameSave = { value ->
                        username = value.trim().take(32)
                        prefs.edit().putString("username", username).apply()
                    }
                )
            }
        }
    }
}

@Composable
private fun NivraTheme(content: @Composable () -> Unit) {
    val colors = lightColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF287A68),
        onPrimary = androidx.compose.ui.graphics.Color.White,
        background = androidx.compose.ui.graphics.Color(0xFFF7F5EF),
        surface = androidx.compose.ui.graphics.Color(0xFFFFFFFF),
        onSurface = androidx.compose.ui.graphics.Color(0xFF202A27),
        onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFF68736F),
        secondaryContainer = androidx.compose.ui.graphics.Color(0xFFDCEBE4),
    )
    MaterialTheme(colorScheme = colors, content = content)
}

private enum class PassphraseGate { SETUP, LOCKED, UNLOCKED }

@Composable
private fun NivraApp(username: String, onUsernameSave: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val keyStore = remember { app.nivra.notes.security.PassphraseKeyEnvelopeStore(context) }
    var gate by remember { mutableStateOf(if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP) }
    var busy by remember { mutableStateOf(false) }
    var gateError by remember { mutableStateOf<String?>(null) }
    var authorizationInProgress by remember { mutableStateOf(false) }
    var lockAfterAuthorization by remember { mutableStateOf(false) }
    var passphraseEpoch by remember { mutableIntStateOf(0) }
    var pendingRecoveryPassphrase by remember { mutableStateOf<String?>(null) }
    val activity = LocalContext.current as? ComponentActivity
    val scope = rememberCoroutineScope()
    val recoveryAuthorizationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            pendingRecoveryPassphrase = null
            lockAfterAuthorization = false
            busy = false
            gateError = "ڈرائیو سے اجازت نہیں ملی۔ آپ کی فائلیں تبدیل نہیں ہوئیں۔"
        } else {
            val token = runCatching {
                activity?.let { Identity.getAuthorizationClient(it).getAuthorizationResultFromIntent(result.data)?.accessToken }
            }.getOrNull()
            val recoverySecret = pendingRecoveryPassphrase
            pendingRecoveryPassphrase = null
            lockAfterAuthorization = false
            if (token.isNullOrBlank() || recoverySecret == null) {
                busy = false
                gateError = "ڈرائیو کی اجازت کی تصدیق نہیں ہو سکی۔"
            } else {
                context.getSharedPreferences("nivra_drive", android.content.Context.MODE_PRIVATE).edit().putBoolean("authorized", true).apply()
                scope.launch {
                    val secret = recoverySecret.toCharArray()
                    val outcome = runCatching {
                        withContext(Dispatchers.IO) {
                            app.nivra.notes.data.DriveRecovery.installPassphraseEnvelope(
                                app.nivra.notes.data.DriveRestClient(context, token), keyStore
                            )
                            val opened = keyStore.unlock(secret)
                            if (!opened) {
                                keyStore.discardUnopenedImportedEnvelope()
                                throw java.io.IOException("پاس ورڈ درست نہیں یا ڈرائیو کی محفوظ کلید خراب ہے")
                            }
                            app.nivra.notes.data.DriveRecovery.restoreNoteSnapshots(
                                app.nivra.notes.data.DriveRestClient(context, token), keyStore,
                                app.nivra.notes.data.OfflineNoteStore.get(context)
                            )
                        }
                    }
                    secret.fill('\u0000')
                    outcome.onSuccess {
                        gate = PassphraseGate.UNLOCKED
                        app.nivra.notes.data.DriveSyncWorker.enqueue(context)
                    }
                        .onFailure {
                            gate = if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP
                            gateError = "بحالی مکمل نہیں ہوئی۔ محفوظ فائلیں برقرار ہیں؛ دوبارہ کوشش کریں۔"
                        }
                    busy = false
                }
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, keyStore) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                if (authorizationInProgress || pendingRecoveryPassphrase != null) lockAfterAuthorization = true
                else {
                    passphraseEpoch += 1
                    busy = false
                    gate = if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP
                }
            } else if (event == Lifecycle.Event.ON_START) {
                if (lockAfterAuthorization && !authorizationInProgress) {
                    gate = if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP
                    lockAfterAuthorization = false
                } else if (keyStore.hasEnvelope() && gate != PassphraseGate.UNLOCKED) {
                    gate = PassphraseGate.LOCKED
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val onAuthFlowState: (Boolean) -> Unit = { active ->
        authorizationInProgress = active
        if (!active && lockAfterAuthorization) {
            gate = if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP
            lockAfterAuthorization = false
        }
    }

    when (gate) {
        PassphraseGate.SETUP -> PassphraseSetupScreen(busy, gateError,
            onRecover = { recoveryPassphrase ->
                if (recoveryPassphrase.codePointCount(0, recoveryPassphrase.length) < 12) {
                    gateError = "اپنا پہلے سے بنایا ہوا پاس ورڈ درج کریں۔"
                } else {
                    val authActivity = activity
                    if (authActivity == null) gateError = "ڈرائیو کھولنے کے لیے ایپ کی سرگرمی دستیاب نہیں۔"
                    else {
                        busy = true
                        pendingRecoveryPassphrase = recoveryPassphrase
                        val request = AuthorizationRequest.builder()
                            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata")))
                            .build()
                        Identity.getAuthorizationClient(authActivity).authorize(request)
                            .addOnSuccessListener { authorizationResult ->
                                if (authorizationResult.hasResolution() && authorizationResult.pendingIntent != null) {
                                    recoveryAuthorizationLauncher.launch(IntentSenderRequest.Builder(authorizationResult.pendingIntent!!.intentSender).build())
                                } else {
                                    pendingRecoveryPassphrase = recoveryPassphrase
                                    val token = authorizationResult.accessToken
                                    if (token.isNullOrBlank()) {
                                        pendingRecoveryPassphrase = null
                                        busy = false
                                        gateError = "ڈرائیو کی اجازت نہیں ملی۔"
                                    } else {
                                        context.getSharedPreferences("nivra_drive", android.content.Context.MODE_PRIVATE).edit().putBoolean("authorized", true).apply()
                                        pendingRecoveryPassphrase = null
                                        scope.launch {
                                            val secret = recoveryPassphrase.toCharArray()
                                            val result = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    val drive = app.nivra.notes.data.DriveRestClient(context, token)
                                                    app.nivra.notes.data.DriveRecovery.installPassphraseEnvelope(drive, keyStore)
                                                    if (!keyStore.unlock(secret)) {
                                                        keyStore.discardUnopenedImportedEnvelope()
                                                        throw java.io.IOException("پاس ورڈ درست نہیں")
                                                    }
                                                    app.nivra.notes.data.DriveRecovery.restoreNoteSnapshots(
                                                        drive, keyStore, app.nivra.notes.data.OfflineNoteStore.get(context)
                                                    )
                                                }
                                            }
                                            secret.fill('\u0000')
                                            result.onSuccess {
                                                gate = PassphraseGate.UNLOCKED
                                                app.nivra.notes.data.DriveSyncWorker.enqueue(context)
                                            }
                                                .onFailure {
                                                    gate = if (keyStore.hasEnvelope()) PassphraseGate.LOCKED else PassphraseGate.SETUP
                                                    gateError = "بحالی مکمل نہیں ہوئی۔ محفوظ فائلیں برقرار ہیں؛ پاس ورڈ یا ڈرائیو اکاؤنٹ جانچیں۔"
                                                }
                                            busy = false
                                        }
                                    }
                                }
                            }
                            .addOnFailureListener {
                                pendingRecoveryPassphrase = null
                                busy = false
                                gateError = "ڈرائیو کی اجازت نہیں مل سکی۔ دوبارہ کوشش کریں۔"
                            }
                    }
                }
            },
            onCreate = { passphrase, confirmation ->
            gateError = null
            if (passphrase.codePointCount(0, passphrase.length) < 12) {
                gateError = "کم از کم 12 حروف کا پاس ورڈ رکھیں۔"
            } else if (passphrase != confirmation) {
                gateError = "دونوں پاس ورڈ ایک جیسے نہیں ہیں۔ دوبارہ درج کریں۔"
            } else {
                busy = true
                val attemptEpoch = passphraseEpoch
                scope.launch {
                    val secret = passphrase.toCharArray()
                    val result = runCatching { withContext(Dispatchers.IO) { keyStore.create(secret) } }
                    secret.fill('\u0000')
                    if (attemptEpoch == passphraseEpoch && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        result.onSuccess { gate = PassphraseGate.UNLOCKED }
                            .onFailure { gateError = "پاس ورڈ محفوظ نہیں ہو سکا۔ دوبارہ کوشش کریں۔"; if (keyStore.hasEnvelope()) gate = PassphraseGate.LOCKED }
                        busy = false
                    }
                }
            }
        })
        PassphraseGate.LOCKED -> PassphraseUnlockScreen(busy, gateError, onUnlock = { passphrase ->
            gateError = null
            if (passphrase.codePointCount(0, passphrase.length) < 12) {
                gateError = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
            } else {
                busy = true
                val attemptEpoch = passphraseEpoch
                scope.launch {
                    val secret = passphrase.toCharArray()
                    val result = runCatching { withContext(Dispatchers.IO) { keyStore.unlock(secret) } }
                    secret.fill('\u0000')
                    if (attemptEpoch == passphraseEpoch && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        result.onSuccess { unlocked ->
                            if (unlocked) {
                                gate = PassphraseGate.UNLOCKED
                                if (context.getSharedPreferences("nivra_drive", android.content.Context.MODE_PRIVATE).getBoolean("authorized", false)) {
                                    app.nivra.notes.data.DriveSyncWorker.enqueue(context)
                                }
                            } else gateError = "پاس ورڈ درست نہیں۔ دوبارہ کوشش کریں۔"
                        }.onFailure { gateError = "کلید نہیں کھل سکی۔ محفوظ فائلیں برقرار ہیں۔" }
                        busy = false
                    }
                }
            }
        })
        PassphraseGate.UNLOCKED -> NivraMainApp(username, onUsernameSave, onAuthFlowState)
    }
}

@Composable
private fun PassphraseSetupScreen(busy: Boolean, error: String?, onRecover: (String) -> Unit, onCreate: (String, String) -> Unit) {
    var first by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(26.dp), verticalArrangement = Arrangement.Center) {
        BrandMark()
        Spacer(Modifier.height(16.dp))
        Text("اپنا Nivra پاس ورڈ بنائیں", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("کم از کم 12 حروف رکھیں۔ یہی پاس ورڈ ایپ کھولنے اور نئے فون پر ڈرائیو کے نوٹس واپس لینے کے لیے ہوگا۔", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(first, { first = it }, modifier = Modifier.fillMaxWidth(), label = { Text("پاس ورڈ") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(confirmation, { confirmation = it }, modifier = Modifier.fillMaxWidth(), label = { Text("پاس ورڈ دوبارہ درج کریں") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(14.dp))
        Button(onClick = { onCreate(first, confirmation) }, enabled = !busy && first.isNotEmpty() && confirmation.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "محفوظ کیا جا رہا ہے…" else "پاس ورڈ بنائیں")
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { onRecover(first) }, enabled = !busy && first.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "ڈرائیو سے واپس لایا جا رہا ہے…" else "پہلے سے موجود نوٹس ڈرائیو سے واپس لائیں")
        }
        Text("نئے فون پر یہی پاس ورڈ اور وہی گوگل اکاؤنٹ استعمال کریں۔", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PassphraseUnlockScreen(busy: Boolean, error: String?, onUnlock: (String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(26.dp), verticalArrangement = Arrangement.Center) {
        BrandMark()
        Spacer(Modifier.height(16.dp))
        Text("اپنا پاس ورڈ درج کریں", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("نوٹس دیکھنے کے لیے آپ کا Nivra پاس ورڈ درکار ہے۔", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(passphrase, { passphrase = it }, modifier = Modifier.fillMaxWidth(), label = { Text("پاس ورڈ") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(14.dp))
        Button(onClick = { onUnlock(passphrase) }, enabled = !busy && passphrase.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "پاس ورڈ جانچا جا رہا ہے…" else "کھولیں")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NivraMainApp(username: String, onUsernameSave: (String) -> Unit, onAuthFlowState: (Boolean) -> Unit) {
    var page by remember { mutableStateOf("notes") }
    var query by remember { mutableStateOf("") }
    var editorTitle by remember { mutableStateOf("") }
    var editorBody by remember { mutableStateOf("") }
    var nameDraft by remember(username) { mutableStateOf(username) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val currentContext = LocalContext.current
    val activity = currentContext as? ComponentActivity
    val context = currentContext.applicationContext
    var driveStatus by remember { mutableStateOf("Drive access has not been requested") }
    val drivePrefs = remember { context.getSharedPreferences("nivra_drive", android.content.Context.MODE_PRIVATE) }
    var driveAuthorized by remember { mutableStateOf(drivePrefs.getBoolean("authorized", false)) }
    val authorizationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            driveStatus = "Drive permission was cancelled"
            onAuthFlowState(false)
        } else {
            try {
                val authorizationResult = activity?.let { Identity.getAuthorizationClient(it).getAuthorizationResultFromIntent(result.data) }
                driveAuthorized = !authorizationResult?.accessToken.isNullOrBlank()
                drivePrefs.edit().putBoolean("authorized", driveAuthorized).apply()
                driveStatus = if (driveAuthorized) "Drive access granted; syncing will run in the background" else "Drive access was not granted"
                if (driveAuthorized) app.nivra.notes.data.DriveSyncWorker.enqueue(context)
                onAuthFlowState(false)
            } catch (error: Exception) {
                driveAuthorized = false
                driveStatus = "Could not confirm Drive permission. Try again."
                onAuthFlowState(false)
            }
        }
    }
    val requestDriveAccess: () -> Unit = {
        val client = activity?.let { Identity.getAuthorizationClient(it) }
        if (client == null) {
            driveStatus = "Drive permission needs an Android activity"
        } else {
            onAuthFlowState(true)
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata")))
                .build()
            client.authorize(request)
                .addOnSuccessListener { authorizationResult ->
                    if (authorizationResult.hasResolution() && authorizationResult.pendingIntent != null) {
                        authorizationLauncher.launch(IntentSenderRequest.Builder(authorizationResult.pendingIntent!!.intentSender).build())
                    } else {
                        driveAuthorized = !authorizationResult.accessToken.isNullOrBlank()
                        drivePrefs.edit().putBoolean("authorized", driveAuthorized).apply()
                        driveStatus = if (driveAuthorized) "Drive access granted; syncing will run in the background" else "Drive access was not granted"
                        if (driveAuthorized) app.nivra.notes.data.DriveSyncWorker.enqueue(context)
                        onAuthFlowState(false)
                    }
                }
                .addOnFailureListener {
                    driveAuthorized = false
                    driveStatus = "Could not request Drive permission. Check the app's Google Cloud setup."
                    onAuthFlowState(false)
                }
        }
    }
    val offlineStore = remember { OfflineNoteStore.get(context) }
    var storedNotes by remember { mutableStateOf<List<OfflineNote>>(emptyList()) }
    var storageError by remember { mutableStateOf<String?>(null) }
    var dismissedPendingSignature by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(offlineStore) {
        runCatching { withContext(Dispatchers.IO) { offlineStore.list() } }
            .onSuccess { storedNotes = it }
            .onFailure { storageError = it.message ?: "Offline notes could not be opened" }
    }
    DisposableEffect(lifecycleOwner, offlineStore) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { offlineStore.list() } }
                        .onSuccess { storedNotes = it; storageError = null }
                        .onFailure { storageError = it.message ?: "Offline notes could not be opened" }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val sampleNotes = storedNotes.map { it.toNoteItem() }
    val filtered = sampleNotes.filter { (it.title + " " + it.body).contains(query, ignoreCase = true) }
    val pendingSignature = storedNotes.filter { it.localRevision > it.lastSyncedRevision }
        .joinToString("|") { "${it.id}:${it.localRevision}" }
    var editingId by remember { mutableStateOf<String?>(null) }
    suspend fun persistNote(id: String, title: String, body: String): List<OfflineNote> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = offlineStore.read(id)
        val note = OfflineNote(
            id = id,
            title = title.trim(),
            body = body,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            starred = existing?.starred ?: false,
            pinned = existing?.pinned ?: false
        )
        offlineStore.save(note)
        if (driveAuthorized) app.nivra.notes.data.DriveSyncWorker.enqueue(context)
        offlineStore.list()
    }
    LaunchedEffect(page, editingId, editorTitle, editorBody) {
        val id = editingId ?: return@LaunchedEffect
        if (page != "editor") return@LaunchedEffect
        delay(600)
        runCatching { persistNote(id, editorTitle, editorBody) }
.onSuccess { storedNotes = it; storageError = null; if (driveAuthorized) app.nivra.notes.data.DriveSyncWorker.enqueue(context) }
            .onFailure { storageError = it.message ?: "Could not save offline draft" }
    }
    val isEditor = page == "editor"
    val showSearch = page == "notes"
    val greeting = when (LocalTime.now().hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..20 -> "Good evening"
        else -> "Good night"
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !isEditor,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 360.dp),
                drawerContainerColor = MaterialTheme.colorScheme.background
            ) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandMark()
                    Spacer(Modifier.width(10.dp))
                    Text("Nivra", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { scope.launch { drawerState.close() } }) { Icon(Icons.Default.Close, "Close menu") }
                }
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatar(username)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(username.ifBlank { "Your profile" }, fontWeight = FontWeight.SemiBold)
                        Text("Local profile", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                Text("YOUR NOTES", modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                destinations.take(6).forEach { item -> DrawerItem(item, page == item.id) {
                    page = item.id; query = ""; scope.launch { drawerState.close() }
                } }
                Text("MANAGE", modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                destinations.drop(6).forEach { item -> DrawerItem(item, page == item.id) {
                    page = item.id; query = ""; scope.launch { drawerState.close() }
                } }
                Spacer(Modifier.weight(1f))
                Text("Local-first · Sync when you choose", modifier = Modifier.padding(start = 28.dp, bottom = 18.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (isEditor) {
                            IconButton(onClick = { scope.launch { val id = editingId; if (id != null) runCatching { persistNote(id, editorTitle, editorBody) }.onSuccess { storedNotes = it; storageError = null }.onFailure { storageError = it.message }; page = "notes" } }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to notes") }
                            Text("Edit note", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        } else {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) { Icon(Icons.Default.Menu, "Open navigation") }
                            Column(Modifier.weight(1f)) {
                                Text(if (username.isBlank()) greeting else "$greeting, $username", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${sampleNotes.size} ${if (sampleNotes.size == 1) "note" else "notes"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Surface(shape = RoundedCornerShape(50), color = androidx.compose.ui.graphics.Color(0xFFEEE9DD), modifier = Modifier.clickable { page = "sync" }) {
                                Row(Modifier.padding(horizontal = 11.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CloudOff, null, tint = androidx.compose.ui.graphics.Color(0xFF586582), modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Not synced", fontSize = 11.sp, color = androidx.compose.ui.graphics.Color(0xFF586582), fontWeight = FontWeight.Medium)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.size(38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer).clickable { page = "settings" }, contentAlignment = Alignment.Center) {
                                Text(username.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    if (showSearch) {
                        Spacer(Modifier.height(5.dp))
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            placeholder = { Text("Search notes, scans and tags") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                            singleLine = true, shape = RoundedCornerShape(15.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                }
            },
            bottomBar = {
                if (!isEditor) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f), tonalElevation = 2.dp, windowInsets = WindowInsets.navigationBars) {
                        primary.forEach { item ->
                            val selected = page == item.id || (item.id == "notes" && page == "starred")
                            val iconTint by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, animationSpec = tween(180), label = "nav-color")
                            NavigationBarItem(
                                selected = selected,
                                onClick = { page = item.id; query = "" },
                                icon = {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.height(32.dp).width(58.dp)) {
                                        val pillWidth by animateDpAsState(if (selected) 58.dp else 30.dp, tween(240), label = "nav-pill")
                                        Surface(modifier = Modifier.width(pillWidth).height(32.dp), shape = CircleShape, color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {}
                                        Icon(item.icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(21.dp))
                                    }
                                },
                                label = { Text(item.label, maxLines = 1) },
                                alwaysShowLabel = true,
                                colors = NavigationBarItemDefaults.colors(indicatorColor = androidx.compose.ui.graphics.Color.Transparent, selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary, unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                if (page == "notes") FloatingActionButton(onClick = { editingId = java.util.UUID.randomUUID().toString(); editorTitle = ""; editorBody = ""; page = "editor" }) {
                    Icon(Icons.Default.Add, contentDescription = "Create note")
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (pendingSignature.isNotBlank() && dismissedPendingSignature != pendingSignature) {
                    UnsyncedWarning(onDismiss = { dismissedPendingSignature = pendingSignature })
                }
                AnimatedContent(
                    targetState = page,
                    transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                    label = "screen-fade",
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) { destination ->
                when (destination) {
                    "notes", "starred" -> Column {
                        storageError?.let { error ->
                            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(12.dp)) {
                                Text(error, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                        NotesScreen(
                            notes = if (destination == "starred") filtered.filter { it.starred } else filtered,
                            driveAuthorized = driveAuthorized,
                            onCreate = { editingId = java.util.UUID.randomUUID().toString(); editorTitle = ""; editorBody = ""; page = "editor" },
                            onOpen = { note -> editingId = note.id; editorTitle = note.title; editorBody = note.body; page = "editor" }
                        )
                    }
                    "editor" -> EditorScreen(editorTitle, { editorTitle = it }, editorBody, { editorBody = it }, onSave = {
                        scope.launch {
                            val id = editingId ?: java.util.UUID.randomUUID().toString()
                            runCatching { persistNote(id, editorTitle, editorBody) }
                                .onSuccess { notes ->
                                    storageError = null
                                    storedNotes = notes
                                    page = "notes"
                                }
                                .onFailure { storageError = it.message ?: "Note could not be saved" }
                        }
                    })
                    "settings" -> SettingsScreen(nameDraft, { nameDraft = it }, { onUsernameSave(nameDraft); page = "settings" })
                    "sync" -> SyncScreen(driveAuthorized, driveStatus, requestDriveAccess)
                    else -> PlaceholderScreen(destinations.firstOrNull { it.id == destination }?.label ?: "Sync center", destination)
                }
                }
            }
        }
    }
}

@Composable
private fun DrawerItem(item: Destination, selected: Boolean, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(item.label) }, icon = { Icon(item.icon, null) }, selected = selected,
        onClick = onClick, modifier = Modifier.padding(horizontal = 12.dp).height(48.dp),
        colors = NavigationDrawerItemDefaults.colors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer, selectedTextColor = MaterialTheme.colorScheme.primary, selectedIconColor = MaterialTheme.colorScheme.primary)
    )
}

@Composable
private fun UnsyncedWarning(onDismiss: () -> Unit) {
    Surface(
        color = androidx.compose.ui.graphics.Color(0xFFFFF0D6),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CloudOff, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF76500C), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(9.dp))
            Text(
                "یہ نوٹس ابھی گوگل ڈرائیو پر اپلوڈ نہیں ہوئے۔ ایپ ہٹانے یا فون ری سیٹ کرنے سے یہ ضائع ہو سکتے ہیں۔",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = androidx.compose.ui.graphics.Color(0xFF4F3C1D)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Close, contentDescription = "انتباہ بند کریں", tint = androidx.compose.ui.graphics.Color(0xFF76500C))
            }
        }
    }
}

@Composable
private fun NotesScreen(notes: List<NoteItem>, driveAuthorized: Boolean, onCreate: () -> Unit, onOpen: (NoteItem) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your notes", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Capture a thought now. Sort it out later.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(onClick = onCreate) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("New") }
            }
        }
        item { Text("QUICK CAPTURE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Note" to Icons.Default.Create, "Checklist" to Icons.AutoMirrored.Filled.List, "Scan" to Icons.Default.Search).forEach { (label, icon) ->
                AssistChip(onClick = onCreate, label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(17.dp)) })
            }
        } }
        if (notes.isNotEmpty()) item { Text(if (notes.any { it.pinned }) "Pinned and recent" else "Recent", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
        if (notes.isEmpty()) item {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.SearchOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp)); Text("No notes found", fontWeight = FontWeight.SemiBold)
                    Text("Try another search or create a note.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(notes) { note ->
            ElevatedCard(onClick = { onOpen(note) }, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(note.title.ifBlank { "Untitled note" }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(5.dp)); Text(note.body, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(9.dp)); Text(note.date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (note.pinned) Icon(Icons.Default.PushPin, "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
            }
        }
        item { Text(if (driveAuthorized) "Encrypted local files · Drive background sync enabled" else "Encrypted local files · Connect Drive to enable sync", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp)) }
    }
}

@Composable
private fun EditorScreen(title: String, onTitle: (String) -> Unit, body: String, onBody: (String) -> Unit, onSave: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Encrypted offline copy · autosaves on this device", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            TextButton(onClick = onSave) { Text("Done") }
        }
        OutlinedTextField(title, onTitle, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Untitled note") }, textStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), singleLine = true)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(body, onBody, modifier = Modifier.fillMaxSize(), placeholder = { Text("Start writing…") }, minLines = 12)
    }
}

@Composable
private fun SettingsScreen(name: String, onName: (String) -> Unit, onSave: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Personalize your local profile.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ElevatedCard(shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Your name", fontWeight = FontWeight.SemiBold)
                Text("Used in your time-based greeting. Stored on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = name, onValueChange = onName, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp)); Button(onClick = onSave) { Text("Save name") }
            }
        }
        InfoCard("Privacy", "The app works offline by design. Cloud sync and on-device AI are not connected in this starter.")
        InfoCard("Storage", "Notes stay in encrypted local files for offline use; acknowledged encrypted snapshots are stored in your Google Drive app area.")
    }
}

@Composable
private fun SyncScreen(authorized: Boolean, status: String, onConnect: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Sync center", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Connect the Google account that should hold your encrypted Nivra notes. Uploads and recovery use the app-specific Drive area.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Google Drive", fontWeight = FontWeight.SemiBold)
                        Text(if (authorized) "Permission granted" else "Not connected", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onConnect) { Text(if (authorized) "Check Drive permission" else "Connect Drive") }
            }
        }
        InfoCard("Important", "Pending notes remain encrypted on this phone until Drive confirms upload. Background transfer depends on Google authorization, network access and Android background-work limits.")
        InfoCard("Privacy", "Only encrypted note snapshots and a passphrase-protected key envelope are sent to the app-specific Drive area. Concurrent edits are preserved as separate recovered copies; they are not merged automatically.")
    }
}

@Composable
private fun PlaceholderScreen(title: String, route: String) {
    Column(Modifier.fillMaxSize().padding(22.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("This destination is part of the app plan; its data flow is not implemented yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        InfoCard("Starter screen", "No network request or remote account is active. Route: $route")
    }
}

@Composable
private fun InfoCard(title: String, description: String) {
    ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) { Text(title, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(5.dp)); Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun ProfileAvatar(username: String) {
    Box(Modifier.size(46.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Text(username.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BrandMark() {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Home, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
    }
}
