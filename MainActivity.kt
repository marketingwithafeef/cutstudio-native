package com.cutstudio.nativeapp

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.*
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID

data class VideoClip(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val name: String,
    val durationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val speed: Float = 1.0f,
    val keepPitch: Boolean = true,
    val contrast: Float = 0.0f,     // -0.5 .. 0.8
    val saturation: Float = 0.0f    // -1.0 .. 1.0
)

@UnstableApi
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0C0C0E),
                    surface = Color(0xFF16161B),
                    primary = Color(0xFF2F80ED),
                    secondary = Color(0xFF00D4B6)
                )
            ) {
                CutStudioNativeScreen()
            }
        }
    }
}

@UnstableApi
@Composable
fun CutStudioNativeScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val clips = remember { mutableStateListOf<VideoClip>() }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var activeTool by remember { mutableStateOf("trim") } // trim | speed | filter | export
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableStateOf(0L) }
    var isExporting by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }
    var exportProgress by remember { mutableStateOf(0) }
    var exportHeight by remember { mutableStateOf(1080) }

    val selectedClip = clips.find { it.id == selectedId } ?: clips.firstOrNull()
    val currentSelectedId by rememberUpdatedState(selectedClip?.id)

    // Properly configured AudioAttributes + AudioFocus (FIX #8)
    val exoPlayer = remember {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ALL
            }
    }

    // FIX #1: Read real video duration inside Player.Listener.onPlaybackStateChanged
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val realDur = exoPlayer.duration
                    val id = currentSelectedId ?: return
                    val idx = clips.indexOfFirst { it.id == id }
                    if (idx >= 0 && realDur > 0L && realDur != C.TIME_UNSET && clips[idx].durationMs == 0L) {
                        clips[idx] = clips[idx].copy(
                            durationMs = realDur,
                            trimStartMs = 0L,
                            trimEndMs = realDur
                        )
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(context, "Playback error: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    // FIX #8: Pause player cleanly when app moves to background
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // FIX #4: Reload media only when switching clips (NOT on every slider pixel!)
    fun loadClipIntoPlayer(clip: VideoClip, autoSeekMs: Long = 0L) {
        val builder = MediaItem.Builder().setUri(clip.uri)
        if (clip.durationMs > 0L && clip.trimEndMs > clip.trimStartMs) {
            builder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.trimStartMs.coerceAtLeast(0L))
                    .setEndPositionMs(clip.trimEndMs.coerceAtMost(clip.durationMs))
                    .build()
            )
        }
        exoPlayer.setMediaItem(builder.build())
        exoPlayer.playbackParameters = PlaybackParameters(
            clip.speed.coerceIn(0.25f, 8.0f),
            if (clip.keepPitch) 1.0f else clip.speed.coerceIn(0.25f, 8.0f)
        )
        exoPlayer.prepare()
        if (autoSeekMs > 0L) exoPlayer.seekTo(autoSeekMs)
    }

    LaunchedEffect(selectedClip?.id) {
        val c = selectedClip ?: run {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            currentPosMs = 0L
            return@LaunchedEffect
        }
        loadClipIntoPlayer(c)
    }

    // Update speed + pitch in real time without restarting playback
    LaunchedEffect(selectedClip?.speed, selectedClip?.keepPitch) {
        val c = selectedClip ?: return@LaunchedEffect
        val safeSpd = c.speed.coerceIn(0.25f, 8.0f)
        exoPlayer.playbackParameters = PlaybackParameters(safeSpd, if (c.keepPitch) 1.0f else safeSpd)
    }

    // FIX #3: Live real-time Contrast & Saturation preview via Media3 ExoPlayer.setVideoEffects
    LaunchedEffect(selectedClip?.contrast, selectedClip?.saturation) {
        val c = selectedClip ?: return@LaunchedEffect
        val fx = mutableListOf<Effect>()
        if (c.contrast != 0f) fx.add(Contrast(c.contrast))
        if (c.saturation != 0f) fx.add(HslAdjustment.Builder().adjustSaturation(c.saturation * 100f).build())
        try {
            exoPlayer.setVideoEffects(fx)
        } catch (_: Exception) {
            // Gracefully ignore if device GPU lacks preview effect shader support; export still applies them
        }
    }

    // Smooth playhead ticker
    LaunchedEffect(isPlaying, selectedClip?.id) {
        while (isPlaying) {
            currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(80L)
        }
    }

    // Real file display name resolver
    fun queryFileName(uri: Uri): String {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) { null }
            ?: uri.lastPathSegment?.substringAfterLast("/")
            ?: "Video Clip"
    }

    val pickVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            val name = queryFileName(uri)
            val newClip = VideoClip(uri = uri, name = name)
            clips.add(newClip)
            selectedId = newClip.id
            Toast.makeText(context, "Loaded: $name", Toast.LENGTH_SHORT).show()
        }
    }

    // FIX #7: Split selected clip right at current playhead position
    fun splitSelectedClip() {
        val c = selectedClip ?: return
        val idx = clips.indexOfFirst { it.id == c.id }
        if (idx < 0 || c.durationMs <= 1000L) {
            Toast.makeText(context, "Wait for video duration to load", Toast.LENGTH_SHORT).show()
            return
        }
        val splitPoint = (c.trimStartMs + currentPosMs).coerceIn(c.trimStartMs, c.trimEndMs)
        if (splitPoint <= c.trimStartMs + 400L || splitPoint >= c.trimEndMs - 400L) {
            Toast.makeText(context, "Move playhead inside the clip to split", Toast.LENGTH_SHORT).show()
            return
        }
        val firstHalf = c.copy(trimEndMs = splitPoint)
        val secondHalf = c.copy(id = UUID.randomUUID().toString(), trimStartMs = splitPoint)
        clips[idx] = firstHalf
        clips.add(idx + 1, secondHalf)
        selectedId = secondHalf.id
        Toast.makeText(context, "Clip split", Toast.LENGTH_SHORT).show()
    }

    // FIX #2 & #5: Real Speed + Filter + Safe MediaStore IS_PENDING Export via Media3 Transformer
    fun exportWithMedia3() {
        val list = clips.toList()
        if (list.isEmpty() || isExporting) {
            Toast.makeText(context, "Add a video clip first", Toast.LENGTH_SHORT).show()
            return
        }
        exoPlayer.pause()
        isExporting = true
        exportProgress = 0
        exportStatus = "Preparing ${exportHeight}p MP4..."

        val outFile = File(context.cacheDir, "CutStudio_${System.currentTimeMillis()}.mp4")
        val editedItems = list.map { c ->
            val videoEffects = mutableListOf<Effect>(
                Presentation.createForHeight(exportHeight)
            )
            if (c.contrast != 0f) videoEffects.add(Contrast(c.contrast))
            if (c.saturation != 0f) videoEffects.add(
                HslAdjustment.Builder().adjustSaturation(c.saturation * 100f).build()
            )
            val audioProcessors = mutableListOf<AudioProcessor>()
            val safeSpeed = c.speed.coerceIn(0.25f, 8.0f)
            if (kotlin.math.abs(safeSpeed - 1.0f) > 0.01f) {
                videoEffects.add(SpeedChangeEffect(safeSpeed))
                audioProcessors.add(
                    SonicAudioProcessor().apply {
                        setSpeed(safeSpeed)
                        setPitch(if (c.keepPitch) 1.0f else safeSpeed)
                    }
                )
            }

            val miBuilder = MediaItem.Builder().setUri(c.uri)
            if (c.durationMs > 0L && c.trimEndMs > c.trimStartMs) {
                miBuilder.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(c.trimStartMs.coerceAtLeast(0L))
                        .setEndPositionMs(c.trimEndMs.coerceAtMost(c.durationMs))
                        .build()
                )
            }
            EditedMediaItem.Builder(miBuilder.build())
                .setEffects(Effects(audioProcessors, videoEffects))
                .build()
        }

        val composition = Composition.Builder(listOf(EditedMediaItemSequence(editedItems))).build()

        val transformer = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    try {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.DISPLAY_NAME, outFile.name)
                            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CutStudio")
                                put(MediaStore.Video.Media.IS_PENDING, 1)
                            }
                        }
                        val destUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        if (destUri != null) {
                            context.contentResolver.openOutputStream(destUri)?.use { out ->
                                outFile.inputStream().use { inp -> inp.copyTo(out) }
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val doneVals = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                                context.contentResolver.update(destUri, doneVals, null, null)
                            }
                        }
                        exportStatus = "Saved to Gallery (Movies/CutStudio)"
                        exportProgress = 100
                        Toast.makeText(context, "Export saved to Gallery!", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        exportStatus = "Save error: ${e.message}"
                        Toast.makeText(context, "Gallery save failed: ${e.message}", Toast.LENGTH_LONG).show()
                    } finally {
                        // Clean up cache file to save phone storage (FIX #5)
                        try { outFile.delete() } catch (_: Exception) {}
                        isExporting = false
                    }
                }

                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    exportStatus = "Export failed: ${e.errorCodeName}"
                    try { outFile.delete() } catch (_: Exception) {}
                    isExporting = false
                    Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            })
            .build()

        transformer.start(composition, outFile.absolutePath)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0C0C0E))
    ) {
        // VN-Style Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Text("CS", color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                }
                Spacer(Modifier.width(8.dp))
                Text("CutStudio Native", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }

            Button(
                onClick = { exportWithMedia3() },
                enabled = !isExporting,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2F80ED)),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isExporting) "Exporting..." else "Export", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Hardware ExoPlayer Preview Stage (10-bit HEVC HDR / 4K60 Native!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (selectedClip != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = false
                        }
                    },
                    update = { it.player = exoPlayer },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(onClick = { pickVideoLauncher.launch(arrayOf("video/*")) }) {
                        Icon(
                            Icons.Default.AddCircleOutline,
                            contentDescription = "Add Video",
                            tint = Color(0xFF2F80ED),
                            modifier = Modifier.size(56.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Tap + to import MP4, MOV, HEVC HDR or MKV", color = Color(0xFF8E8E98), fontSize = 12.sp)
                }
            }
            if (exportStatus.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.82f))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(exportStatus, color = Color(0xFF00D4B6), fontSize = 11.sp)
                }
            }
        }

        // Transport Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val clipDur = selectedClip?.let { (it.trimEndMs - it.trimStartMs).coerceAtLeast(0L) } ?: 0L
            Text("${formatMs(currentPosMs)} / ${formatMs(clipDur)}", color = Color(0xFFA1A1AA), fontSize = 11.sp)
            IconButton(
                onClick = {
                    if (selectedClip == null) return@IconButton
                    if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                },
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            ) {
                Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.Black)
            }
            Text(
                if (selectedClip != null) "${selectedClip.speed}x" else "",
                color = Color(0xFF00D4B6),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        // VN Multi-Clip Timeline Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(Color(0xFF121216))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            clips.forEach { clip ->
                val isSel = clip.id == selectedClip?.id
                val shownDur = (clip.trimEndMs - clip.trimStartMs).coerceAtLeast(0L)
                Box(
                    modifier = Modifier
                        .width(126.dp)
                        .fillMaxHeight()
                        .padding(end = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) Color(0xFF2B3548) else Color(0xFF22222A))
                        .border(if (isSel) 2.dp else 1.dp, if (isSel) Color.White else Color(0xFF333340), RoundedCornerShape(8.dp))
                        .clickable { selectedId = clip.id }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Column {
                        Text(clip.name, color = Color.White, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${clip.speed}x • ${if (shownDur > 0) formatMs(shownDur) else "..."}", color = Color(0xFF00D4B6), fontSize = 9.sp)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF22222A))
                    .clickable { pickVideoLauncher.launch(arrayOf("video/*")) },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add", tint = Color.White)
            }
        }

        // Contextual Tool Drawer
        selectedClip?.let { clip ->
            val idx = clips.indexOfFirst { it.id == clip.id }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF16161B))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                when (activeTool) {
                    "trim" -> {
                        val maxDur = clip.durationMs.coerceAtLeast(1000L).toFloat()
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("VN Trim: ${formatMs(clip.trimStartMs)} → ${formatMs(clip.trimEndMs)}", color = Color.White, fontSize = 11.sp)
                            TextButton(onClick = { splitSelectedClip() }) {
                                Text("Split Here", color = Color(0xFF2F80ED), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Slider(
                            value = clip.trimStartMs.toFloat().coerceIn(0f, maxDur),
                            onValueChange = {
                                if (idx >= 0) {
                                    val v = it.toLong().coerceAtMost((clip.trimEndMs - 300L).coerceAtLeast(0L))
                                    clips[idx] = clip.copy(trimStartMs = v)
                                    currentPosMs = 0L
                                }
                            },
                            onValueChangeFinished = { if (idx >= 0) loadClipIntoPlayer(clips[idx]) },
                            valueRange = 0f..maxDur
                        )
                        Slider(
                            value = clip.trimEndMs.toFloat().coerceIn(0f, maxDur),
                            onValueChange = {
                                if (idx >= 0) {
                                    val v = it.toLong().coerceAtLeast(clip.trimStartMs + 300L).coerceAtMost(clip.durationMs.coerceAtLeast(1000L))
                                    clips[idx] = clip.copy(trimEndMs = v)
                                }
                            },
                            onValueChangeFinished = { if (idx >= 0) loadClipIntoPlayer(clips[idx]) },
                            valueRange = 0f..maxDur
                        )
                    }
                    "speed" -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Speed: ${clip.speed}x", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Keep Pitch", color = Color(0xFFA1A1AA), fontSize = 10.sp)
                                Checkbox(
                                    checked = clip.keepPitch,
                                    onCheckedChange = { if (idx >= 0) clips[idx] = clip.copy(keepPitch = it) }
                                )
                                TextButton(onClick = {
                                    for (i in clips.indices) {
                                        clips[i] = clips[i].copy(speed = clip.speed, keepPitch = clip.keepPitch)
                                    }
                                    Toast.makeText(context, "Applied ${clip.speed}x to all clips", Toast.LENGTH_SHORT).show()
                                }) {
                                    Text("Apply All", color = Color(0xFF00D4B6), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 4.0f).forEach { spd ->
                                FilterChip(
                                    selected = clip.speed == spd,
                                    onClick = { if (idx >= 0) clips[idx] = clip.copy(speed = spd) },
                                    label = { Text("${spd}x", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                    "filter" -> {
                        Text("Contrast & Saturation (Live Preview + Export)", color = Color.White, fontSize = 11.sp)
                        Slider(value = clip.contrast, onValueChange = { if (idx >= 0) clips[idx] = clip.copy(contrast = it) }, valueRange = -0.5f..0.8f)
                        Slider(value = clip.saturation, onValueChange = { if (idx >= 0) clips[idx] = clip.copy(saturation = it) }, valueRange = -1.0f..1.0f)
                    }
                    "export" -> {
                        Text("Export Quality (Hardware MP4)", color = Color.White, fontSize = 11.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(720, 1080, 2160).forEach { h ->
                                FilterChip(
                                    selected = exportHeight == h,
                                    onClick = { exportHeight = h },
                                    label = { Text(if (h == 2160) "4K" else "${h}p", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // VN Signature Bottom Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .background(Color(0xFF0C0C0E))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolBarButton(Icons.Default.VideoLibrary, "Media", false) { pickVideoLauncher.launch(arrayOf("video/*")) }
            ToolBarButton(Icons.Default.ContentCut, "Trim", activeTool == "trim") { activeTool = "trim" }
            ToolBarButton(Icons.Default.Speed, "Speed", activeTool == "speed") { activeTool = "speed" }
            ToolBarButton(Icons.Default.AutoAwesome, "Filter", activeTool == "filter") { activeTool = "filter" }
            ToolBarButton(Icons.Default.Settings, "Export", activeTool == "export") { activeTool = "export" }
            ToolBarButton(Icons.Default.ContentCopy, "Duplicate", false) {
                selectedClip?.let { c ->
                    val copy = c.copy(id = UUID.randomUUID().toString())
                    clips.add(copy)
                    selectedId = copy.id
                }
            }
            ToolBarButton(Icons.Default.Delete, "Delete", false) {
                selectedClip?.let { c ->
                    clips.remove(c)
                    selectedId = clips.firstOrNull()?.id
                }
            }
        }
    }
}

@Composable
fun ToolBarButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val tint = if (active) Color(0xFF2F80ED) else Color(0xFFC7C7D1)
    Column(
        modifier = Modifier
            .width(62.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = tint, fontSize = 10.sp)
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(totalSec / 60L, totalSec % 60L)
}
