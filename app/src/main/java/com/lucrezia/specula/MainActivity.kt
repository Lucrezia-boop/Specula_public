package com.lucrezia.specula

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class Screen {
    data object Home : Screen()
    data class Review(val path: String) : Screen()
    data class FramePick(val path: String) : Screen()
    data class SavedPlayer(val uri: String, val title: String) : Screen()
}

class MainActivity : ComponentActivity() {

    private val pendingReview = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            SpeculaTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    App(pendingReview)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        i?.getStringExtra("temp_path")?.let { pendingReview.value = it }
    }
}

@Composable
fun App(pendingReview: MutableState<String?>) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }

    LaunchedEffect(pendingReview.value) {
        pendingReview.value?.let { p ->
            if (File(p).exists()) screen = Screen.Review(p)
            pendingReview.value = null
        }
    }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    when (val s = screen) {
        Screen.Home -> HomeScreen(
            onOpenReview = { screen = Screen.Review(it) },
            onOpenVideo = { u, t -> screen = Screen.SavedPlayer(u, t) }
        )
        is Screen.Review -> ReviewScreen(
            path = s.path,
            onDeleted = { screen = Screen.Home },
            onKeep = { screen = Screen.FramePick(s.path) }
        )
        is Screen.FramePick -> FramePickScreen(
            path = s.path,
            onDone = { screen = Screen.Home },
            onBack = { screen = Screen.Review(s.path) }
        )
        is Screen.SavedPlayer -> SavedPlayerScreen(
            uri = s.uri,
            title = s.title,
            onBack = { screen = Screen.Home }
        )
    }
}

@Composable
fun HomeScreen(
    onOpenReview: (String) -> Unit,
    onOpenVideo: (String, String) -> Unit
) {
    val ctx = LocalContext.current
    val activity = ctx as ComponentActivity
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<SpeculaLibrary.ResolvedEntry>>(emptyList()) }
    var pending by remember { mutableStateOf<List<File>>(emptyList()) }
    var expanded by remember { mutableStateOf(true) }
    var showOverlayDialog by remember { mutableStateOf(false) }
    var infoMsg by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { SpeculaLibrary.resolve(ctx) }.getOrDefault(emptyList())
            }
            entries = r
            pending = SpeculaLibrary.pendingTemps(ctx)
        }
    }

    // Gallery read access: needed to relink and play videos created before a
    // reinstall (Android drops an app's ownership of its old MediaStore rows).
    val readPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }
    LaunchedEffect(Unit) {
        if (!SpeculaLibrary.hasReadPermission(ctx)) {
            readPermLauncher.launch(SpeculaLibrary.readPermission())
        }
    }

    LaunchedEffect(Unit) { refresh() }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) refresh()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val i = Intent(ctx, RecordService::class.java).apply {
                putExtra(RecordService.EXTRA_RESULT_CODE, res.resultCode)
                putExtra(RecordService.EXTRA_RESULT_DATA, res.data)
            }
            ContextCompat.startForegroundService(ctx, i)
            activity.moveTaskToBack(true)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            val mpm = ctx.getSystemService(MediaProjectionManager::class.java)
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            infoMsg = "Audio permission is required to capture the phone's internal sound. " +
                "Specula records what the phone plays, not the microphone."
        }
    }

    fun playInternal(r: SpeculaLibrary.ResolvedEntry) {
        when (r.state) {
            SpeculaLibrary.EntryState.DIRECT ->
                onOpenVideo(r.entry.uri, r.entry.name)
            SpeculaLibrary.EntryState.VAULTED ->
                onOpenVideo(FotolocaleBridge.itemUri(r.vaultLid ?: return).toString(), r.entry.name)
            SpeculaLibrary.EntryState.UNKNOWN ->
                infoMsg = "This recording is locked inside Fotolocale, and the installed " +
                    "Fotolocale has no bridge yet. Update Fotolocale to 1.4 or newer."
        }
    }

    fun openInFotolocale(r: SpeculaLibrary.ResolvedEntry) {
        val route = when (r.state) {
            SpeculaLibrary.EntryState.DIRECT -> {
                val id = runCatching { ContentUris.parseId(Uri.parse(r.entry.uri)) }.getOrNull()
                if (id != null) "media_item:$id" else null
            }
            SpeculaLibrary.EntryState.VAULTED ->
                r.vaultLid?.let { "vault_item:$it" }
            SpeculaLibrary.EntryState.UNKNOWN ->
                "vault_name:${r.entry.name}.mp4"
        }
        if (route == null) {
            playInternal(r)
            return
        }
        val i = Intent()
            .setClassName(FotolocaleBridge.PACKAGE, FotolocaleBridge.ACTIVITY)
            .putExtra("route", route)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            // Fotolocale not installed: fall back to the internal player.
            playInternal(r)
        }
    }

    fun begin() {
        if (RecordService.isRunning) {
            infoMsg = "Specula is already armed. Use the floating dot."
            return
        }
        if (!Settings.canDrawOverlays(ctx)) {
            showOverlayDialog = true
            return
        }
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        permissionLauncher.launch(perms.toTypedArray())
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 36.dp, bottom = 20.dp)
            ) {
                Text(
                    "Specula",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "offline screen recorder",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(36.dp))
                Button(
                    onClick = { begin() },
                    shape = CircleShape,
                    modifier = Modifier.size(180.dp)
                ) {
                    Text(
                        "Begin\nSpecula",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            }
        }

        if (pending.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    pending.forEach { f ->
                        Card(
                            onClick = { onOpenReview(f.absolutePath) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Icon(Icons.Default.Videocam, contentDescription = null)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        "Unreviewed recording",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        SimpleDateFormat(
                                            "d MMM yyyy, HH:mm",
                                            Locale.getDefault()
                                        ).format(Date(f.lastModified())),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            val rot by animateFloatAsState(if (expanded) 180f else 0f, label = "arrow")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 10.dp)
            ) {
                Text("Specula gallery", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${entries.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    modifier = Modifier.rotate(rot)
                )
            }
        }

        if (expanded) {
            if (entries.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Approved recordings appear here, and their videos in the " +
                            "Specula folder where Fotolocale picks them up. Tap a " +
                            "thumbnail to open it in Fotolocale, long-press to play " +
                            "it here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp)
                    )
                }
            } else {
                items(entries, key = { it.entry.id }) { r ->
                    GalleryItem(
                        r = r,
                        onOpen = { openInFotolocale(r) },
                        onPlayHere = { playInternal(r) }
                    )
                }
            }
        }
    }

    if (showOverlayDialog) {
        AlertDialog(
            onDismissRequest = { showOverlayDialog = false },
            title = { Text("Floating controls") },
            text = {
                Text(
                    "Specula needs the display-over-other-apps permission for the " +
                        "floating record dot. Android will open the setting; enable " +
                        "it for Specula and come back."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showOverlayDialog = false
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${ctx.packageName}")
                        )
                    )
                }) { Text("Open settings") }
            },
            dismissButton = {
                TextButton(onClick = { showOverlayDialog = false }) { Text("Cancel") }
            }
        )
    }

    infoMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { infoMsg = null },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { infoMsg = null }) { Text("OK") }
            }
        )
    }
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryItem(
    r: SpeculaLibrary.ResolvedEntry,
    onOpen: () -> Unit,
    onPlayHere: () -> Unit
) {
    val e = r.entry
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onOpen, onLongClick = onPlayHere)
    ) {
        AsyncImage(
            model = File(e.thumbPath),
            contentDescription = e.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (r.state != SpeculaLibrary.EntryState.DIRECT) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(4.dp)
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = "Hidden in Fotolocale",
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                    )
                )
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                e.name,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ReviewScreen(path: String, onDeleted: () -> Unit, onKeep: () -> Unit) {
    val file = File(path)
    if (!file.exists()) {
        LaunchedEffect(Unit) { onDeleted() }
        return
    }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Text(
            "Keep this recording?",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(16.dp)
        )
        VideoScrubber(
            uri = Uri.fromFile(file),
            autoPlay = true,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            OutlinedButton(
                onClick = { confirmDelete = true },
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.width(6.dp))
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
            Button(onClick = onKeep, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Keep")
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete recording?") },
            text = { Text("It is removed permanently and never reaches the Specula folder.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    file.delete()
                    onDeleted()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun FramePickScreen(path: String, onDone: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val file = File(path)
    if (!file.exists()) {
        LaunchedEffect(Unit) { onDone() }
        return
    }
    var posMs by remember { mutableLongStateOf(0L) }
    var askName by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Set after a successful save when Fotolocale reports the Specula album
    // as locked: the new video should be offered for hiding immediately.
    var askHideEntry by remember { mutableStateOf<SpeculaLibrary.Entry?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        Text(
            "Scrub to the frame that should represent this recording",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(16.dp)
        )
        VideoScrubber(
            uri = Uri.fromFile(file),
            autoPlay = false,
            exactSeek = true,
            onPosition = { p, _ -> posMs = p },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                Text("Back")
            }
            Button(
                onClick = {
                    name = "Specula " + SimpleDateFormat(
                        "yyyy-MM-dd HH.mm", Locale.getDefault()
                    ).format(Date())
                    askName = true
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Use this frame")
            }
        }
    }

    if (askName) {
        AlertDialog(
            onDismissRequest = { if (!saving) askName = false },
            title = { Text("Name the recording") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            val entry = withContext(Dispatchers.IO) {
                                SpeculaLibrary.saveToSpecula(ctx, file, name, posMs)
                            }
                            val speculaLocked = if (entry != null) {
                                withContext(Dispatchers.IO) {
                                    // Primary: the albums endpoint (Fotolocale
                                    // 1.4.3+). Fallback: any vaulted item in
                                    // the Specula album proves it is locked;
                                    // this is the same query that powers the
                                    // lock badges, so it is known to work.
                                    FotolocaleBridge.lockedAlbums(ctx)
                                        ?.contains("bucket:Specula")
                                        ?: (FotolocaleBridge.queryVault(ctx)
                                            ?.any { it.albumId == "bucket:Specula" }
                                            == true)
                                }
                            } else false
                            saving = false
                            if (entry != null) {
                                askName = false
                                if (speculaLocked) {
                                    askHideEntry = entry
                                } else {
                                    onDone()
                                }
                            } else {
                                error = "Saving to the Specula folder failed. " +
                                    "The recording is still in review."
                            }
                        }
                    }
                ) { Text(if (saving) "Saving..." else "Save to Specula") }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { askName = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    askHideEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { askHideEntry = null; onDone() },
            title = { Text("Hide the new recording?") },
            text = {
                Text(
                    "The Specula folder is locked in Fotolocale. The recording " +
                        "was saved, but it is not hidden yet. Fotolocale can " +
                        "open now to move it into the vault; you will confirm " +
                        "one system dialog there."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askHideEntry = null
                    val msId = runCatching {
                        android.content.ContentUris.parseId(Uri.parse(entry.uri))
                    }.getOrNull()
                    if (msId != null) {
                        val i = Intent()
                            .setClassName(FotolocaleBridge.PACKAGE, FotolocaleBridge.ACTIVITY)
                            .putExtra("route", "lock_media:$msId")
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        try {
                            ctx.startActivity(i)
                        } catch (e: Exception) {
                        }
                    }
                    onDone()
                }) { Text("Hide in Fotolocale") }
            },
            dismissButton = {
                TextButton(onClick = { askHideEntry = null; onDone() }) {
                    Text("Later")
                }
            }
        )
    }

    error?.let { msg ->
        AlertDialog(
            onDismissRequest = { error = null },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { error = null }) { Text("OK") }
            }
        )
    }
}

@Composable
fun SavedPlayerScreen(uri: String, title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        VideoScrubber(
            uri = Uri.parse(uri),
            autoPlay = true,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
fun VideoScrubber(
    uri: Uri,
    autoPlay: Boolean,
    modifier: Modifier = Modifier,
    exactSeek: Boolean = false,
    onPosition: ((Long, Long) -> Unit)? = null
) {
    val ctx = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(ctx).build().apply {
            if (exactSeek) setSeekParameters(SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = autoPlay
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }

    var duration by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(autoPlay) }
    var scrubbing by remember { mutableStateOf(false) }

    LaunchedEffect(player) {
        while (isActive) {
            if (!scrubbing) position = player.currentPosition.coerceAtLeast(0L)
            val d = player.duration
            if (d > 0) duration = d
            playing = player.isPlaying
            onPosition?.invoke(position, duration)
            delay(80)
        }
    }

    Column(modifier) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    useController = false
                    this.player = player
                }
            },
            update = { it.player = player },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
        ) {
            IconButton(onClick = {
                if (player.isPlaying) {
                    player.pause()
                } else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
            }) {
                Icon(
                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play"
                )
            }
            Slider(
                value = if (duration > 0) position.toFloat() / duration else 0f,
                onValueChange = { v ->
                    scrubbing = true
                    val t = (v * duration).toLong()
                    position = t
                    player.seekTo(t)
                    onPosition?.invoke(t, duration)
                },
                onValueChangeFinished = { scrubbing = false },
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${fmtMs(position)} / ${fmtMs(duration)}",
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

private fun fmtMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}
