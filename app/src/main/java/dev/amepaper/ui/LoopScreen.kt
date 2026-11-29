package dev.amepaper.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Build
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.amepaper.data.K
import dev.amepaper.data.Library
import dev.amepaper.data.Loop
import dev.amepaper.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Loop maker for a video wallpaper: pick the part to repeat and smooth the seam, so it loops
 * like a GIF without a jump. "Find a seamless loop" looks for two moments that look alike.
 */
@Composable
fun LoopScreen(albumId: String, imageId: String, pop: () -> Unit) {
    val ctx = LocalContext.current
    val albums by Library.albums.collectAsState()
    val img = albums.firstOrNull { it.id == albumId }?.images?.firstOrNull { it.id == imageId }
    if (img == null || !img.isVideo) {
        LaunchedEffect(Unit) { pop() }
        return
    }
    val path = remember(img.motion) { Library.motionFile(img)?.absolutePath ?: "" }
    val dur = max(1L, img.loop.durMs).toFloat()
    var start by remember { mutableFloatStateOf(img.loop.startMs.toFloat()) }
    var end by remember { mutableFloatStateOf(img.loop.end().toFloat()) }
    var smooth by remember { mutableStateOf(img.loop.seamMs > 0) }
    var seam by remember { mutableFloatStateOf(if (img.loop.seamMs > 0) img.loop.seamMs.toFloat() else 600f) }
    var finding by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val scope = rememberCoroutineScope()

    fun save() {
        val s = start.roundToInt().toLong()
        val e = end.roundToInt().toLong()
        val loop = Loop(
            durMs = img.loop.durMs,
            startMs = s,
            endMs = if (e >= img.loop.durMs - 50) 0L else e,
            seamMs = if (smooth) seam.roundToInt().toLong() else 0L,
        )
        Library.setLoop(albumId, imageId, loop)
        val sp = Prefs.sp(ctx)
        sp.edit().putLong(K.REFRESH.name, System.currentTimeMillis()).apply()
        Toast.makeText(ctx, "Loop saved", Toast.LENGTH_SHORT).show()
        pop()
    }

    BackHandler { pop() }

    // keep the preview inside the chosen part
    LaunchedEffect(start, end) {
        while (true) {
            val mp = player
            if (mp != null) {
                val pos = runCatching { mp.currentPosition }.getOrDefault(0)
                if (pos >= end - 40 || pos < start - 400) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= 26) mp.seekTo(start.toLong(), MediaPlayer.SEEK_CLOSEST) else mp.seekTo(start.toInt())
                        if (!mp.isPlaying) mp.start()
                    }
                }
            }
            delay(30)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Loop") },
                navigationIcon = {
                    IconButton(onClick = pop) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            val aspect = (img.w.toFloat() / max(1, img.h)).coerceIn(0.4f, 2.4f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.aspectRatio(aspect).clip(RoundedCornerShape(18.dp))) {
                    AndroidView(
                        factory = { c ->
                            VideoView(c).apply {
                                setVideoPath(path)
                                setOnPreparedListener { mp ->
                                    mp.setVolume(0f, 0f)
                                    mp.isLooping = false
                                    player = mp
                                    runCatching {
                                        if (Build.VERSION.SDK_INT >= 26) mp.seekTo(start.toLong(), MediaPlayer.SEEK_CLOSEST)
                                        mp.start()
                                    }
                                }
                                setOnCompletionListener { mp ->
                                    runCatching {
                                        mp.seekTo(start.toInt())
                                        mp.start()
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            DisposableEffect(Unit) { onDispose { player = null } }

            Spacer(Modifier.height(12.dp))
            Text(
                "Loop ${fmt(start)} – ${fmt(end)}  ·  ${"%.1f".format((end - start) / 1000f)} s of ${fmt(dur)}",
                style = MaterialTheme.typography.titleSmall,
            )
            RangeSlider(
                value = start..end,
                onValueChange = { r ->
                    start = r.start
                    end = max(r.endInclusive, r.start + 500f).coerceAtMost(dur)
                },
                valueRange = 0f..dur,
            )
            Text(
                "Drag both ends to choose the part that repeats. Shorter loops (2–6 s) of steady motion look the most natural.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        finding = true
                        scope.launch {
                            val found = withContext(Dispatchers.Default) { findLoop(path, img.loop.durMs) }
                            finding = false
                            if (found == null) {
                                Toast.makeText(ctx, "Couldn't find a matching spot. Try picking one by hand.", Toast.LENGTH_LONG).show()
                            } else {
                                start = found.first.toFloat()
                                end = found.second.toFloat()
                                smooth = true
                                Toast.makeText(ctx, "Found a loop. Smooth seam is on.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = !finding,
                ) {
                    if (finding) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text("Looking…")
                    } else {
                        Text("Find a seamless loop")
                    }
                }
                OutlinedButton(onClick = {
                    start = 0f
                    end = dur
                }) { Text("Whole video") }
            }

            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Smooth seam", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The end fades into the start so the repeat has no jump, like a GIF. You'll see it on the wallpaper.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = smooth, onCheckedChange = { smooth = it })
            }
            if (smooth) {
                Text("Blend: ${"%.1f".format(seam / 1000f)} s", style = MaterialTheme.typography.bodyMedium)
                val maxSeam = max(300f, min(1500f, (end - start) / 3f))
                Slider(
                    value = seam.coerceIn(200f, maxSeam),
                    onValueChange = { seam = it },
                    valueRange = 200f..maxSeam,
                )
            }

            Spacer(Modifier.height(20.dp))
            Button(onClick = { save() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Save loop") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun fmt(ms: Float): String {
    val t = max(0f, ms) / 1000f
    val m = (t / 60).toInt()
    val s = t - m * 60
    return "%d:%04.1f".format(m, s)
}

/**
 * Looks through the video for two moments that look alike, 1.5–6 s apart: cutting there makes a
 * loop that repeats almost invisibly (the seam blend hides the rest). Returns start/end in ms.
 */
private fun findLoop(path: String, durMs: Long): Pair<Long, Long>? {
    val mmr = MediaMetadataRetriever()
    try {
        mmr.setDataSource(path)
        val span = min(durMs, 20_000L)
        val step = 200L
        val n = (span / step).toInt()
        if (n < 10) return null
        val frames = ArrayList<FloatArray?>(n)
        for (i in 0 until n) {
            val us = i * step * 1000L
            val b: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
                runCatching { mmr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, 48, 48) }.getOrNull()
            } else {
                runCatching { mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull()
                    ?.let { Bitmap.createScaledBitmap(it, 48, 48, true) }
            }
            frames.add(b?.let { signature(it) })
            b?.recycle()
        }
        var best = Float.MAX_VALUE
        var bi = -1
        var bj = -1
        val minGap = (1500L / step).toInt()
        val maxGap = (6000L / step).toInt()
        for (i in 0 until n) {
            val a = frames[i] ?: continue
            for (j in i + minGap..min(n - 1, i + maxGap)) {
                val b = frames[j] ?: continue
                // slight preference for longer loops, which feel less repetitive
                val d = diff(a, b) - (j - i) * 0.0004f
                if (d < best) {
                    best = d
                    bi = i
                    bj = j
                }
            }
        }
        if (bi < 0) return null
        return Pair(bi * step, bj * step)
    } catch (t: Throwable) {
        return null
    } finally {
        runCatching { mmr.release() }
    }
}

private fun signature(b: Bitmap): FloatArray {
    val w = b.width
    val h = b.height
    val px = IntArray(w * h)
    b.getPixels(px, 0, w, 0, 0, w, h)
    return FloatArray(px.size) { i ->
        val p = px[i]
        (0.299f * ((p shr 16) and 0xff) + 0.587f * ((p shr 8) and 0xff) + 0.114f * (p and 0xff)) / 255f
    }
}

private fun diff(a: FloatArray, b: FloatArray): Float {
    var s = 0f
    val n = min(a.size, b.size)
    for (i in 0 until n) s += abs(a[i] - b[i])
    return s / max(1, n)
}
