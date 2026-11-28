package com.vandal.camrip.ui.editor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.GaussianBlur
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.ui.PlayerView
import com.vandal.camrip.data.Keyframe
import com.vandal.camrip.data.ShapeKeyframe
import com.vandal.camrip.data.Clip
import com.vandal.camrip.data.EffectItem
import com.vandal.camrip.data.Model3DItem
import com.vandal.camrip.data.Project
import com.vandal.camrip.data.ProjectRepository
import com.vandal.camrip.data.SettingsRepository
import com.vandal.camrip.data.ShapeItem
import io.github.sceneview.Scene
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.node.ModelNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(
    projectId: Long,
    repo: ProjectRepository,
    settings: SettingsRepository,
    appliedEffect: EffectItem?,
    onBack: () -> Unit,
    onOpenEffects: (Long, Boolean) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var project by remember { mutableStateOf(repo.getProject(projectId) ?: Project(projectId, "proj_${System.currentTimeMillis().toString(36)}", System.currentTimeMillis(), System.currentTimeMillis())) }
    var selectedClipId by remember { mutableStateOf(project.clips.firstOrNull()?.id) }
    var showSheet by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var playheadMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var exporting by remember { mutableStateOf(false) }
    var activeTransformer by remember { mutableStateOf<Transformer?>(null) }
    var status by remember { mutableStateOf("") }
    var selectedModel3dId by remember { mutableStateOf<Long?>(null) }
    var selectedItem by remember { mutableStateOf<Pair<String, Long>?>(null) } // type,id
    var groupPick by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var contextMenuItem by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var timelineZoom by remember { mutableStateOf(1f) }
    val latestProject by rememberUpdatedState(project)

    val selectedClip = project.clips.firstOrNull { it.id == selectedClipId } ?: project.clips.firstOrNull()
    val clipEffects = project.effects.filter { it.clipId == selectedClip?.id }
    val clipModels = project.models3d.filter { it.clipId == selectedClip?.id }
    val clipShapes = project.shapes.filter { it.clipId == selectedClip?.id }

    LaunchedEffect(appliedEffect?.id) {
        val e = appliedEffect ?: return@LaunchedEffect
        project = project.copy(effects = project.effects.filterNot { it.clipId == e.clipId && it.type == e.type } + e)
        repo.saveProject(project)
        status = "Эффект применён: ${e.type}"
    }

    val previewEffects = remember(clipEffects) { clipEffects.flatMap { it.toMedia3Effects() } }
    val photoFx = remember(clipEffects) { clipEffects.filter { isPhotoEffectType(it.type) } }
    val photoPreviewUri by androidx.compose.runtime.produceState<Uri?>(
        initialValue = null,
        selectedClip?.uri,
        photoFx.map { it.id to it.type to it.intensity }
    ) {
        val c = selectedClip
        val mime = c?.let { context.contentResolver.getType(Uri.parse(it.uri)) ?: "" } ?: ""
        value = if (c != null && mime.startsWith("image") && photoFx.isNotEmpty()) {
            withContext(Dispatchers.IO) { applyPhotoEffectsToUri(context, Uri.parse(c.uri), photoFx) }
        } else null
    }

    val player = remember(
        selectedClip?.uri,
        selectedClip?.durationMs,
        photoPreviewUri,
        clipEffects.map { it.id to it.type to it.intensity to it.angleZ to it.scale }
    ) {
        selectedClip?.let {
            ExoPlayer.Builder(context).build().apply {
                val mime = context.contentResolver.getType(Uri.parse(it.uri)) ?: ""
                val mediaItem = if (mime.startsWith("image")) {
                    val src = photoPreviewUri ?: Uri.parse(it.uri)
                    MediaItem.Builder().setUri(src).setImageDurationMs(it.durationMs.coerceAtLeast(1000L)).build()
                } else MediaItem.fromUri(Uri.parse(it.uri))
                setMediaItem(mediaItem)
                try { setVideoEffects(previewEffects) } catch (_: Throwable) {}
                prepare()
                playWhenReady = false
            }
        }
    }
    DisposableEffect(player) { onDispose { player?.release() } }

    LaunchedEffect(player, selectedClip?.id, playheadMs) {
        val c = selectedClip?.atTime(playheadMs)
        player?.volume = (c?.volume ?: 1f).coerceIn(0f, 1f)
        player?.setPlaybackSpeed((c?.speed ?: 1f).coerceIn(0.25f, 4f))
    }

    LaunchedEffect(player, isPlaying) {
        player?.playWhenReady = isPlaying
        while (isPlaying) {
            playheadMs = player?.currentPosition ?: 0L
            val d = player?.duration ?: 0L
            if (d > 0) {
                durationMs = d
                val sc = selectedClip
                if (sc != null && sc.durationMs != d) {
                    project = project.copy(clips = project.clips.map { if (it.id == sc.id) it.copy(durationMs = d) else it })
                }
            }
            delay(100)
        }
    }

    fun saveNow() { repo.saveProject(project); project = repo.getProject(projectId) ?: project }

    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val newClips = withContext(Dispatchers.IO) {
                    uris.mapIndexed { idx, uri ->
                        val mime = context.contentResolver.getType(uri) ?: ""
                        val isImage = mime.startsWith("image")
                        var dur = if (isImage) 5000L else 0L
                        if (!isImage) {
                            try {
                                android.media.MediaMetadataRetriever().use { mmr ->
                                    mmr.setDataSource(context, uri)
                                    dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                }
                            } catch (_: Exception) {}
                        }
                        Clip(id = System.currentTimeMillis() + idx, uri = uri.toString(), durationMs = dur, endMs = dur, label = if (isImage) "Фото ${project.clips.size + idx + 1}" else "Клип ${project.clips.size + idx + 1}")
                    }
                }
                project = project.copy(clips = project.clips + newClips)
                selectedClipId = newClips.last().id
                repo.saveProject(project)
                status = "Добавлено: ${newClips.size}"
            }
        }
    }

    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && selectedClip != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) { importModelToFilesDir(context, uri) }
                if (saved != null) {
                    val item = Model3DItem(
                        id = System.currentTimeMillis(), clipId = selectedClip.id,
                        name = saved.name, filePath = saved.absolutePath,
                        posZ = -1.5f, scale = 1.8f
                    )
                    project = project.copy(models3d = project.models3d + item)
                    repo.saveProject(project)
                    status = "3D модель импортирована: ${saved.name}"
                } else status = "Не удалось импортировать 3D модель"
            }
        }
    }

    if (showSheet) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Добавить", style = MaterialTheme.typography.titleLarge)
                Button(onClick = { pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)); showSheet = false }, modifier = Modifier.fillMaxWidth()) { Text("Добавить видео/фото") }
                Button(onClick = {
                    selectedClip?.let {
                        val isImage = (context.contentResolver.getType(android.net.Uri.parse(it.uri)) ?: "").startsWith("image")
                        onOpenEffects(it.id, isImage)
                    }
                    showSheet = false
                }, enabled = selectedClip != null, modifier = Modifier.fillMaxWidth()) { Text("Эффекты") }
                Button(onClick = { pickModel.launch("*/*"); showSheet = false }, enabled = selectedClip != null, modifier = Modifier.fillMaxWidth()) { Text("Импорт 3D-модели (.glb/.gltf)") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val c = selectedClip ?: return@Button
                        project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "rect", 0.2f, 0.2f, 0.35f, 0.2f, 0xFFFF4FD8, 8f, playheadMs, 0L, null, true))
                        repo.saveProject(project); showSheet = false
                    }, enabled = selectedClip != null, modifier = Modifier.weight(1f)) { Text("Прямоуг.") }
                    Button(onClick = {
                        val c = selectedClip ?: return@Button
                        project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "circle", 0.35f, 0.3f, 0.25f, 0.25f, 0xFF7CFFB2, 8f, playheadMs, 0L, null, true))
                        repo.saveProject(project); showSheet = false
                    }, enabled = selectedClip != null, modifier = Modifier.weight(1f)) { Text("Круг") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val c = selectedClip ?: return@Button
                        project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "triangle", 0.25f, 0.2f, 0.3f, 0.25f, 0xFF7AA2FF, 8f, playheadMs, 0L, null, true))
                        repo.saveProject(project); showSheet = false
                    }, enabled = selectedClip != null, modifier = Modifier.weight(1f)) { Text("Треуг.") }
                    Button(onClick = {
                        val c = selectedClip ?: return@Button
                        project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "line", 0.2f, 0.5f, 0.5f, 0.05f, 0xFFFFA94F, 10f, playheadMs, 0L, null, false))
                        repo.saveProject(project); showSheet = false
                    }, enabled = selectedClip != null, modifier = Modifier.weight(1f)) { Text("Линия") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "diamond", 0.3f,0.25f,0.25f,0.25f, 0xFFB388FF,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Ромб") }
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "star", 0.3f,0.25f,0.25f,0.25f, 0xFFFFD54F,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Звезда") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "hexagon", 0.3f,0.25f,0.28f,0.24f, 0xFF4DD0E1,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Шестиуг.") }
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "arrow", 0.2f,0.35f,0.4f,0.2f, 0xFFFF8A65,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Стрелка") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "pill", 0.25f,0.4f,0.4f,0.15f, 0xFFA5D6A7,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Пилюля") }
                    Button(onClick = { val c = selectedClip ?: return@Button; project = project.copy(shapes = project.shapes + ShapeItem(System.currentTimeMillis(), c.id, "pentagon", 0.3f,0.25f,0.26f,0.24f, 0xFF90CAF9,8f,playheadMs,0L,null,true)); repo.saveProject(project); showSheet=false }, enabled = selectedClip!=null, modifier=Modifier.weight(1f)) { Text("Пятиуг.") }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(project.name, maxLines = 1) },
                navigationIcon = { IconButton(onClick = { repo.saveProject(project); onBack() }) { Icon(Icons.Default.ArrowBack, contentDescription = "Назад") } },
                actions = {
                    val qualityOptions = listOf("very_low", "low", "medium", "high", "very_high", "ultra")
                    val qualityLabel = mapOf("very_low" to "Очень низк.", "low" to "Низк.", "medium" to "Средн.", "high" to "Высок.", "very_high" to "Очень высок.", "ultra" to "Макс.").getOrDefault(project.exportQuality, "Высок.")
                    TextButton(onClick = {
                        val next = qualityOptions[(qualityOptions.indexOf(project.exportQuality).let { if (it < 0) 3 else it } + 1) % qualityOptions.size]
                        project = project.copy(exportQuality = next); repo.saveProject(project)
                    }) { Text(qualityLabel) }
                    TextButton(onClick = {
                        val options = listOf("16:9", "9:16", "1:1", "4:3", "4:5")
                        val next = options[(options.indexOf(project.aspectRatio).let { if (it < 0) 0 else it } + 1) % options.size]
                        project = project.copy(aspectRatio = next); repo.saveProject(project)
                    }) { Text(project.aspectRatio) }
                    Button(onClick = {
                        if (exporting) {
                            activeTransformer?.cancel(); status = "Отмена экспорта..."; return@Button
                        }
                        val clip = selectedClip
                        exporting = true; status = "Экспорт..."
                        activeTransformer = exportClip(context, clip, clipEffects, clipShapes, project.aspectRatio, project.exportQuality) { ok, msg ->
                            exporting = false; activeTransformer = null; status = msg
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }) { Text(if (exporting) "Отмена" else "Экспорт") }
                }
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = { showSheet = true }, shape = CircleShape) { Icon(Icons.Default.Add, contentDescription = "Добавить") } }
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
                val previewRatio = when (project.aspectRatio) { "16:9" -> 16f/9f; "9:16" -> 9f/16f; "1:1" -> 1f; "4:3" -> 4f/3f; "4:5" -> 4f/5f; else -> 16f/9f }
                Box(Modifier.aspectRatio(previewRatio).fillMaxSize()) {
                    val clipTransform = selectedClip?.atTime(playheadMs)
                    val agslMod = rememberAgslPreviewModifier(clipEffects.map { it.type }, clipEffects.firstOrNull()?.intensity ?: 0.5f)
                    if (player != null) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .then(agslMod)
                                .graphicsLayer {
                                    translationX = clipTransform?.offsetX ?: 0f
                                    translationY = clipTransform?.offsetY ?: 0f
                                    scaleX = clipTransform?.scale ?: 1f
                                    scaleY = clipTransform?.scale ?: 1f
                                    rotationZ = clipTransform?.rotation ?: 0f
                                }
                                .pointerInput(selectedClip?.id) {
                                    detectDragGestures(
                                        onDragEnd = { repo.saveProject(latestProject) },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            val c = selectedClip ?: return@detectDragGestures
                                            project = project.copy(clips = project.clips.map {
                                                if (it.id == c.id) it.copy(offsetX = it.offsetX + dragAmount.x, offsetY = it.offsetY + dragAmount.y) else it
                                            })
                                        }
                                    )
                                }
                        ) {
                            AndroidView(
                                factory = { PlayerView(it).apply { this.player = player; useController = false } },
                                update = { it.player = player },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Добавьте видео через +", color = Color.White) }
                    }
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            translationX = clipTransform?.offsetX ?: 0f
                            translationY = clipTransform?.offsetY ?: 0f
                            scaleX = clipTransform?.scale ?: 1f
                            scaleY = clipTransform?.scale ?: 1f
                            rotationZ = clipTransform?.rotation ?: 0f
                        }
                    ) {
                        Model3DOverlay(models = project.models3d)
                        ShapeOverlay(shapes = clipShapes, playheadMs = playheadMs,
                            onMove = { id, dx, dy, wPx, hPx ->
                                project = project.copy(shapes = project.shapes.map { s ->
                                    if (s.id != id) s else {
                                        val cur = s.atTime(playheadMs)
                                        val nx = (cur.x + dx / wPx).coerceIn(-0.2f, 1.2f); val ny = (cur.y + dy / hPx).coerceIn(-0.2f, 1.2f)
                                        if (s.keyframes.isEmpty()) s.copy(x = nx, y = ny)
                                        else s.copy(x = nx, y = ny, keyframes = (s.keyframes.filterNot { it.timeMs == playheadMs } + ShapeKeyframe(playheadMs, nx, ny, cur.w, cur.h)).sortedBy { it.timeMs })
                                    }
                                })
                            },
                            onResize = { id, dx, dy, wPx, hPx ->
                                project = project.copy(shapes = project.shapes.map { s ->
                                    if (s.id != id) s else {
                                        val cur = s.atTime(playheadMs)
                                        val nw = (cur.w + dx / wPx).coerceIn(0.05f, 2f); val nh = (cur.h + dy / hPx).coerceIn(0.05f, 2f)
                                        if (s.keyframes.isEmpty()) s.copy(w = nw, h = nh)
                                        else s.copy(w = nw, h = nh, keyframes = (s.keyframes.filterNot { it.timeMs == playheadMs } + ShapeKeyframe(playheadMs, cur.x, cur.y, nw, nh)).sortedBy { it.timeMs })
                                    }
                                })
                            },
                            onMoveEnd = { repo.saveProject(project) })
                    }
                }
            }

            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = { isPlaying = !isPlaying }) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null) }
                IconButton(onClick = {
                    val sel = selectedItem
                    if (sel?.first == "shape") {
                        val s = project.shapes.firstOrNull { it.id == sel.second } ?: return@IconButton
                        val cur = s.atTime(playheadMs)
                        val kf = ShapeKeyframe(playheadMs, cur.x, cur.y, cur.w, cur.h)
                        project = project.copy(shapes = project.shapes.map { sh -> if (sh.id == s.id) sh.copy(keyframes = (sh.keyframes.filterNot { it.timeMs == playheadMs } + kf).sortedBy { it.timeMs }) else sh })
                        repo.saveProject(project); status = "Кейфрейм фигуры ◆ ${formatMs(playheadMs)}"
                    } else {
                        val c = selectedClip ?: return@IconButton
                        val cur = c.atTime(playheadMs)
                        val kf = Keyframe(playheadMs, cur.offsetX, cur.offsetY, cur.scale, cur.rotation, cur.volume, cur.speed)
                        project = project.copy(clips = project.clips.map { cl -> if (cl.id == c.id) cl.copy(keyframes = (cl.keyframes.filterNot { it.timeMs == playheadMs } + kf).sortedBy { it.timeMs }) else cl })
                        repo.saveProject(project); status = "Кейфрейм ◆ ${formatMs(playheadMs)}"
                    }
                }) { Text("◆", color = MaterialTheme.colorScheme.primary) }
                Text(formatMs(playheadMs) + " / " + formatMs(durationMs))
            }
            if (status.isNotBlank()) Text(status, modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

            selectedClip?.let { c ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Видео", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = {
                        project = project.copy(clips = project.clips.map { if (it.id == c.id) it.copy(scale = (it.scale - 0.1f).coerceAtLeast(0.2f)) else it }); repo.saveProject(project)
                    }) { Text("-") }
                    Text("${"%.1f".format(c.scale)}x", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = {
                        project = project.copy(clips = project.clips.map { if (it.id == c.id) it.copy(scale = (it.scale + 0.1f).coerceAtMost(3f)) else it }); repo.saveProject(project)
                    }) { Text("+") }
                    TextButton(onClick = {
                        project = project.copy(clips = project.clips.map { if (it.id == c.id) it.copy(offsetX = 0f, offsetY = 0f, scale = 1f, rotation = 0f) else it }); repo.saveProject(project)
                    }) { Text("Сброс") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Громкость ${"%.0f".format(c.volume)}x", style = MaterialTheme.typography.labelSmall)
                    Slider(value = c.volume.coerceIn(0f, 100f), onValueChange = { v -> project = project.copy(clips = project.clips.map { if (it.id == c.id) it.copy(volume = v) else it }) }, onValueChangeFinished = { repo.saveProject(project) }, valueRange = 0f..100f, modifier = Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Скорость ${"%.2f".format(c.speed)}x", style = MaterialTheme.typography.labelSmall)
                    Slider(value = c.speed.coerceIn(0.25f, 4f), onValueChange = { v -> project = project.copy(clips = project.clips.map { if (it.id == c.id) it.copy(speed = v) else it }) }, onValueChangeFinished = { repo.saveProject(project) }, valueRange = 0.25f..4f, modifier = Modifier.weight(1f))
                }
            }

            Column(
                Modifier.fillMaxWidth().heightIn(min = 260.dp, max = 430.dp).background(MaterialTheme.colorScheme.surfaceVariant).animateContentSize().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text("Видеодорожка (Video Track)", style = MaterialTheme.typography.labelLarge); Text("Playhead ${formatMs(playheadMs)} • Snap 250ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { timelineZoom = (timelineZoom - 0.25f).coerceAtLeast(0.5f) }) { Text("-") }
                        Text("${"%.1f".format(timelineZoom)}x", style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { timelineZoom = (timelineZoom + 0.25f).coerceAtMost(3f) }) { Text("+") }
                    }
                }
                val totalMs = durationMs.coerceAtLeast(10_000L)
                val pxPerMs = 0.12f * timelineZoom
                val timelineWidth = (totalMs * pxPerMs).dp
                val dens = androidx.compose.ui.platform.LocalDensity.current.density

                // ruler
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    Column {
                        Row(Modifier.width(timelineWidth).height(24.dp)) {
                            val marks = (totalMs / 1000L).toInt().coerceAtLeast(1)
                            for (s in 0..marks) {
                                Box(Modifier.width((1000 * pxPerMs).dp).height(24.dp)) {
                                    Text("${s}s", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Box(Modifier.width(timelineWidth).height(250.dp).background(Color(0xFF101018), RoundedCornerShape(12.dp))) {
                            // grid
                            androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                                val step = 1000f * pxPerMs * density
                                var x = 0f
                                while (x < size.width) { drawLine(Color(0xFF2A2A3A), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1f); x += step }
                                val ph = playheadMs * pxPerMs * density
                                drawLine(Color(0xFFFF4FD8), androidx.compose.ui.geometry.Offset(ph, 0f), androidx.compose.ui.geometry.Offset(ph, size.height), 4f)
                                drawCircle(Color(0xFFFF4FD8), radius=6f, center=androidx.compose.ui.geometry.Offset(ph, 8f))
                                fun drawDiamond(cx: Float, cy: Float, r: Float, color: Color) {
                                    val p = androidx.compose.ui.graphics.Path().apply { moveTo(cx, cy-r); lineTo(cx+r, cy); lineTo(cx, cy+r); lineTo(cx-r, cy); close() }
                                    drawPath(p, color)
                                }
                                project.clips.forEach { cl ->
                                    cl.keyframes.forEach { kf ->
                                        val kx = kf.timeMs * pxPerMs * density
                                        drawDiamond(kx, 34f * density, 5f * density, Color(0xFF00E5FF))
                                    }
                                }
                                project.shapes.forEach { sh ->
                                    sh.keyframes.forEach { kf ->
                                        val kx = kf.timeMs * pxPerMs * density
                                        drawDiamond(kx, 126f * density, 4f * density, Color(0xFFFFD54F))
                                    }
                                }
                            }
                            Column(Modifier.matchParentSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                // video track
                                Text("Видео дорожка", color = Color(0xFFB8D8FF), style = MaterialTheme.typography.labelSmall)
                                Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                                    project.clips.forEachIndexed { idx, clip ->
                                        val dur = ((if (clip.endMs > 0) clip.endMs else (clip.durationMs.takeIf { it > 0 } ?: 4000L)) - clip.startMs).coerceAtLeast(500L); val w = (dur * pxPerMs).dp
                                        val sel = selectedItem == ("clip" to clip.id) || selectedClipId == clip.id
                                        Box(
                                            Modifier.padding(end = 4.dp).width(w).fillMaxHeight().background(if (sel) MaterialTheme.colorScheme.primary else Color(0xFF3A6EA5), RoundedCornerShape(8.dp))
                                                .combinedClickable(onClick = { selectedClipId = clip.id; selectedItem = "clip" to clip.id }, onLongClick = { contextMenuItem = "clip" to clip.id })
                                                .pointerInput(clip.id) { detectDragGestures { c, drag -> c.consume(); project = moveTimelineItem(project, "clip", clip.id, (drag.x / (pxPerMs * dens)).toLong(), playheadMs) } },
                                            contentAlignment = Alignment.Center
                                        ) { Text(clip.label, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = Color.White) }
                                    }
                                }
                                // effects track
                                Text("Эффекты", color = Color(0xFFD8B8FF), style = MaterialTheme.typography.labelSmall)
                                Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                                    clipEffects.forEach { e ->
                                        val left = (e.startMs.coerceAtLeast(0L) * pxPerMs).dp
                                        val sel = selectedItem == ("effect" to e.id)
                                        if (left.value > 0f) Spacer(Modifier.width(left))
                                        Box(
                                            Modifier.width(88.dp).fillMaxHeight().background(if (sel) MaterialTheme.colorScheme.secondary else Color(0xFF7A4FA5), RoundedCornerShape(8.dp))
                                                .combinedClickable(onClick = { selectedItem = "effect" to e.id }, onLongClick = { contextMenuItem = "effect" to e.id })
                                                .pointerInput(e.id) { detectDragGestures { c, drag -> c.consume(); project = moveTimelineItem(project, "effect", e.id, (drag.x / (pxPerMs * dens)).toLong(), playheadMs); repo.saveProject(project) } },
                                            contentAlignment = Alignment.Center
                                        ) { Text(e.type, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = Color.White) }
                                    }
                                }
                                // 3d track
                                Text("3D объекты", color = Color(0xFFB8FFE0), style = MaterialTheme.typography.labelSmall)
                                Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                                    clipModels.forEach { m ->
                                        val left = (m.startMs.coerceAtLeast(0L) * pxPerMs).dp
                                        val sel = selectedItem == ("model3d" to m.id)
                                        if (left.value > 0f) Spacer(Modifier.width(left))
                                        Box(
                                            Modifier.width(88.dp).fillMaxHeight().background(if (sel) MaterialTheme.colorScheme.tertiary else Color(0xFF2F8A6B), RoundedCornerShape(8.dp))
                                                .combinedClickable(onClick = { selectedItem = "model3d" to m.id; selectedModel3dId = m.id }, onLongClick = { contextMenuItem = "model3d" to m.id })
                                                .pointerInput(m.id) { detectDragGestures { c, drag -> c.consume(); project = moveTimelineItem(project, "model3d", m.id, (drag.x / (pxPerMs * dens)).toLong(), playheadMs); repo.saveProject(project) } },
                                            contentAlignment = Alignment.Center
                                        ) { Text(m.name.take(8), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = Color.White) }
                                    }
                                }
                                // shapes track
                                Text("Фигуры", color = Color(0xFFFFC8E8), style = MaterialTheme.typography.labelSmall)
                                Row(Modifier.height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                                    clipShapes.forEach { s ->
                                        val left = (s.startMs.coerceAtLeast(0L) * pxPerMs).dp
                                        val sel = selectedItem == ("shape" to s.id)
                                        if (left.value > 0f) Spacer(Modifier.width(left))
                                        Box(
                                            Modifier.width(88.dp).fillMaxHeight().background(if (sel) MaterialTheme.colorScheme.primary else Color(0xFFB04F8A), RoundedCornerShape(8.dp))
                                                .combinedClickable(onClick = { selectedItem = "shape" to s.id }, onLongClick = { contextMenuItem = "shape" to s.id })
                                                .pointerInput(s.id) { detectDragGestures { c, drag -> c.consume(); project = moveTimelineItem(project, "shape", s.id, (drag.x / (pxPerMs * dens)).toLong(), playheadMs); repo.saveProject(project) } },
                                            contentAlignment = Alignment.Center
                                        ) { Text(s.type, maxLines = 1, style = MaterialTheme.typography.labelSmall, color = Color.White) }
                                    }
                                }
                            }
                        }
                    }
                }

                selectedItem?.let { (type, id) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Переместить:", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { project = moveTimelineItem(project, type, id, -500, playheadMs); repo.saveProject(project) }) { Text("←") }
                        TextButton(onClick = { project = moveTimelineItem(project, type, id, 500, playheadMs); repo.saveProject(project) }) { Text("→") }
                    }
                }

                if (selectedItem?.first == "clip") {
                    val clip = project.clips.firstOrNull { it.id == selectedItem?.second }
                    if (clip != null) {
                        fun updClip(mut: (Clip) -> Clip) { project = project.copy(clips = project.clips.map { if (it.id == clip.id) mut(it) else it }); repo.saveProject(project) }
                        Text("Обрезка (Trim): ${formatMs(clip.startMs)} - ${if (clip.endMs > 0) formatMs(clip.endMs) else "конец"}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { updClip { it.copy(startMs = (it.startMs - 250).coerceAtLeast(0L)) } }) { Text("In-") }
                            TextButton(onClick = { updClip { it.copy(startMs = (it.startMs + 250).coerceAtLeast(0L)) } }) { Text("In+") }
                            TextButton(onClick = { val e = if (itEnd(clip, durationMs) - 250 > clip.startMs) itEnd(clip, durationMs) - 250 else itEnd(clip, durationMs); updClip { c -> c.copy(endMs = e) } }) { Text("Out-") }
                            TextButton(onClick = { updClip { c -> c.copy(endMs = (itEnd(c, durationMs) + 250).coerceAtLeast(c.startMs + 250)) } }) { Text("Out+") }
                        }
                    }
                }

                val selEffect = if (selectedItem?.first == "effect") project.effects.firstOrNull { it.id == selectedItem?.second } else null
                AnimatedVisibility(visible = selEffect != null) {
                    val e = selEffect ?: return@AnimatedVisibility
                    fun updateEffect(mut: (EffectItem) -> EffectItem) { project = project.copy(effects = project.effects.map { if (it.id == e.id) mut(it) else it }); repo.saveProject(project) }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Эффект: ${e.type}", style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { project = project.copy(effects = project.effects.filterNot { it.id == e.id }); if (selectedItem == ("effect" to e.id)) selectedItem = null; repo.saveProject(project); status = "Эффект удалён" }) { Text("Удалить") }
                        }
                        Text("Интенсивность: ${"%.2f".format(e.intensity)}")
                        Slider(value = e.intensity, onValueChange = { v -> updateEffect { it.copy(intensity = v) } }, valueRange = 0f..1f)
                        Text("Угол Z: ${e.angleZ.toInt()}°")
                        Slider(value = e.angleZ, onValueChange = { v -> updateEffect { it.copy(angleZ = v) } }, valueRange = -180f..180f)
                        Text("Масштаб: ${"%.2f".format(e.scale)}")
                        Slider(value = e.scale, onValueChange = { v -> updateEffect { it.copy(scale = v) } }, valueRange = 0.2f..3f)
                    }
                }

                val selShape = if (selectedItem?.first == "shape") project.shapes.firstOrNull { it.id == selectedItem?.second } else null
                AnimatedVisibility(visible = selShape != null) {
                    val s = selShape ?: return@AnimatedVisibility
                    fun updateShape(mut: (ShapeItem) -> ShapeItem) { project = project.copy(shapes = project.shapes.map { if (it.id == s.id) mut(it) else it }); repo.saveProject(project) }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Фигура: ${s.type}", style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { project = project.copy(shapes = project.shapes.filterNot { it.id == s.id }); if (selectedItem == ("shape" to s.id)) selectedItem = null; repo.saveProject(project); status = "Фигура удалена" }) { Text("Удалить") }
                        }
                        Text("X: ${"%.2f".format(s.x)}"); Slider(value = s.x, onValueChange = { v -> updateShape { it.copy(x = v) } }, valueRange = 0f..1f)
                        Text("Y: ${"%.2f".format(s.y)}"); Slider(value = s.y, onValueChange = { v -> updateShape { it.copy(y = v) } }, valueRange = 0f..1f)
                        Text("Ширина: ${"%.2f".format(s.w)}"); Slider(value = s.w, onValueChange = { v -> updateShape { it.copy(w = v) } }, valueRange = 0.05f..1f)
                        Text("Высота: ${"%.2f".format(s.h)}"); Slider(value = s.h, onValueChange = { v -> updateShape { it.copy(h = v) } }, valueRange = 0.05f..1f)
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("Заливка"); Switch(checked = s.filled, onCheckedChange = { v -> updateShape { it.copy(filled = v) } }) }
                    }
                }

                if (clipModels.isNotEmpty()) {
                    val sel3d = clipModels.firstOrNull { it.id == selectedModel3dId } ?: clipModels.first()
                    fun updateModel(mut: (Model3DItem) -> Model3DItem) { project = project.copy(models3d = project.models3d.map { if (it.id == sel3d.id) mut(it) else it }); repo.saveProject(project) }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("3D: ${sel3d.name}", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { project = project.copy(models3d = project.models3d.filterNot { it.id == sel3d.id }); if (selectedModel3dId == sel3d.id) selectedModel3dId = project.models3d.firstOrNull { it.id != sel3d.id }?.id; repo.saveProject(project); status = "3D удалён" }) { Text("Удалить") }
                    }
                    Text("Масштаб: ${"%.2f".format(sel3d.scale)}")
                    Slider(value = sel3d.scale, onValueChange = { v -> updateModel { it.copy(scale = v) } }, valueRange = 0.2f..5f)
                    Text("Поворот Y: ${sel3d.rotY.toInt()}°")
                    Slider(value = sel3d.rotY, onValueChange = { v -> updateModel { it.copy(rotY = v) } }, valueRange = -180f..180f)
                }
            }

            contextMenuItem?.let { (type, id) ->
                AlertDialog(
                    onDismissRequest = { contextMenuItem = null },
                    title = { Text("Объект: $type") },
                    text = { Text("Зажатие: можно удалить, выбрать для группы или сгруппировать с выбранным.") },
                    confirmButton = {
                        TextButton(onClick = {
                            if (groupPick != null && groupPick != (type to id)) {
                                val gid = "g_${System.currentTimeMillis()}"
                                project = project.copy(
                                    clips = project.clips.map { if ((type == "clip" && it.id == id) || (groupPick!!.first == "clip" && it.id == groupPick!!.second)) it.copy(groupId = gid) else it },
                                    effects = project.effects.map { if ((type == "effect" && it.id == id) || (groupPick!!.first == "effect" && it.id == groupPick!!.second)) it.copy(groupId = gid) else it },
                                    models3d = project.models3d.map { if ((type == "model3d" && it.id == id) || (groupPick!!.first == "model3d" && it.id == groupPick!!.second)) it.copy(groupId = gid) else it },
                                    shapes = project.shapes.map { if ((type == "shape" && it.id == id) || (groupPick!!.first == "shape" && it.id == groupPick!!.second)) it.copy(groupId = gid) else it }
                                )
                                repo.saveProject(project); groupPick = null; status = "Объекты сгруппированы"
                            } else {
                                groupPick = type to id; status = "Выбрано для группы"
                            }
                            contextMenuItem = null
                        }) { Text(if (groupPick != null && groupPick != (type to id)) "Сгруппировать" else "Выбрать для группы") }
                    },
                    dismissButton = {
                        Row {
                            if (type == "clip") TextButton(onClick = {
                                val src = project.clips.firstOrNull { it.id == id } ?: return@TextButton
                                val copy = src.copy(id = System.currentTimeMillis(), label = src.label + " копия")
                                project = project.copy(clips = project.clips + copy); repo.saveProject(project); contextMenuItem = null; status = "Клип дублирован"
                            }) { Text("Дубль") }
                            TextButton(onClick = {
                                val newProject = when (type) {
                                    "clip" -> project.copy(clips = project.clips.filterNot { it.id == id }, effects = project.effects.filterNot { it.clipId == id }, models3d = project.models3d.filterNot { it.clipId == id }, shapes = project.shapes.filterNot { it.clipId == id })
                                    "effect" -> project.copy(effects = project.effects.filterNot { it.id == id })
                                    "model3d" -> project.copy(models3d = project.models3d.filterNot { it.id == id })
                                    "shape" -> project.copy(shapes = project.shapes.filterNot { it.id == id })
                                    else -> project
                                }
                                project = newProject
                                if (type == "clip" && selectedClipId == id) selectedClipId = newProject.clips.firstOrNull()?.id
                                if (selectedItem == (type to id)) selectedItem = null
                                repo.saveProject(newProject); contextMenuItem = null; status = "Удалено"
                            }) { Text("Удалить") }
                            TextButton(onClick = { contextMenuItem = null }) { Text("Закрыть") }
                        }
                    }
                )
            }
        }
    }
}
