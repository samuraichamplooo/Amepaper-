package dev.amepaper.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A crop chosen in the editor, stored as fractions of the image. Values can go below 0 or
 * above 1 when the picture was zoomed out smaller than the frame; the empty space is then
 * filled with [fill]: "blur" (blurred copy), "extend" (edges stretched outward), "mirror"
 * (picture reflected), "color" (gradient from the edge colours) or "black".
 * [fillBlur], [fillDim] and [fillSoft] (0..1) set the fill's blur, darkening and how softly
 * the picture's edges blend into it.
 */
data class Crop(
    val aspect: String,
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float,
    val fill: String = "blur",
    val fillBlur: Float = 0.5f,
    val fillDim: Float = 0.25f,
    val fillSoft: Float = 0.3f,
    /** AI-generated fill (fill = "ai"): file in the ai folder and the area it covers (image fractions). */
    val aiFile: String? = null,
    val aiL: Float = 0f,
    val aiT: Float = 0f,
    val aiR: Float = 1f,
    val aiB: Float = 1f,
) {
    /** True when the crop stays inside the picture (no empty space to fill). */
    val inside: Boolean
        get() = l >= -0.0005f && t >= -0.0005f && r <= 1.0005f && b <= 1.0005f

    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("a", aspect).put("l", l.toDouble()).put("t", t.toDouble())
            .put("r", r.toDouble()).put("b", b.toDouble()).put("f", fill)
            .put("fb", fillBlur.toDouble()).put("fd", fillDim.toDouble()).put("fs", fillSoft.toDouble())
        if (aiFile != null) {
            o.put("ai", aiFile).put("al", aiL.toDouble()).put("at", aiT.toDouble())
                .put("ar", aiR.toDouble()).put("ab", aiB.toDouble())
        }
        return o
    }

    companion object {
        fun from(o: JSONObject?): Crop? {
            if (o == null) return null
            val c = Crop(
                o.optString("a", "custom"),
                o.optDouble("l", 0.0).toFloat(), o.optDouble("t", 0.0).toFloat(),
                o.optDouble("r", 1.0).toFloat(), o.optDouble("b", 1.0).toFloat(),
                o.optString("f", "blur"),
                o.optDouble("fb", 0.5).toFloat(),
                o.optDouble("fd", 0.25).toFloat(),
                o.optDouble("fs", 0.3).toFloat(),
                if (o.has("ai")) o.optString("ai") else null,
                o.optDouble("al", 0.0).toFloat(), o.optDouble("at", 0.0).toFloat(),
                o.optDouble("ar", 1.0).toFloat(), o.optDouble("ab", 1.0).toFloat(),
            )
            return if (c.r - c.l > 0.001f && c.b - c.t > 0.001f) c else null
        }
    }
}

data class WallImage(
    val id: String,
    /** The still picture. For videos and GIFs this is a poster frame, used for thumbnails, framing and palettes. */
    val file: String,
    val w: Int,
    val h: Int,
    /** Framings the user set, keyed by [Placement.key]. Others follow these (see CropMath). */
    val crops: Map<String, Crop> = emptyMap(),
    /** Moving wallpaper: the video or GIF file (null for a photo). */
    val motion: String? = null,
    val loop: Loop = Loop(),
) {
    val hasCrop: Boolean get() = crops.isNotEmpty()
    val isMotion: Boolean get() = motion != null
    val isGif: Boolean get() = motion?.endsWith(".gif", ignoreCase = true) == true
    val isVideo: Boolean get() = isMotion && !isGif
}

/**
 * How a video loops: the part to play ([startMs] up to [endMs]; 0 = to the end) and an optional
 * crossfade at the seam ([seamMs]) so the end melts into the start like a GIF. [durMs] is the
 * whole video's length.
 */
data class Loop(val durMs: Long = 0L, val startMs: Long = 0L, val endMs: Long = 0L, val seamMs: Long = 0L) {
    fun end(): Long = if (endMs in (startMs + 1)..durMs) endMs else durMs
    val trimmed: Boolean get() = startMs > 0L || (endMs in 1 until durMs)
}

data class Album(val id: String, val name: String, val images: List<WallImage>)

object Library {
    private const val TAG = "AmeLibrary"
    private const val FILE = "library.json"

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums

    @Volatile
    private var loaded = false
    private var dir: File? = null

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val d = ctx.applicationContext.filesDir
            dir = d
            var list = read(d)
            if (list.isEmpty()) {
                list = listOf(Album(newId(), "My walls", emptyList()))
                _albums.value = list
                save()
            } else {
                _albums.value = list
            }
            loaded = true
            val sp = Prefs.sp(ctx)
            val first = list.first().id
            val e = sp.edit()
            if (sp.get(K.HOME_ALBUM).isEmpty()) e.putString(K.HOME_ALBUM.name, first)
            if (sp.get(K.LOCK_ALBUM).isEmpty()) e.putString(K.LOCK_ALBUM.name, first)
            e.apply()
        }
    }

    fun file(img: WallImage): File = File(dir ?: File("/"), img.file)

    fun imageDir(): File = File(dir ?: File("/"), "img").also { it.mkdirs() }

    fun aiDir(): File = File(dir ?: File("/"), "ai").also { it.mkdirs() }

    fun aiFile(name: String): File = File(aiDir(), name)

    /** Deletes AI fills no picture uses any more. [keep] protects files still being edited. */
    fun cleanAi(keep: Set<String> = emptySet()) {
        val used = HashSet<String>(keep)
        for (a in _albums.value) for (img in a.images) for (c in img.crops.values) c.aiFile?.let { used.add(it) }
        aiDir().listFiles()?.forEach { f -> if (f.name !in used) runCatching { f.delete() } }
    }

    fun album(id: String): Album? = _albums.value.firstOrNull { it.id == id }

    fun createAlbum(name: String): Album {
        val a = Album(newId(), name.ifBlank { "Album" }, emptyList())
        update { it + a }
        return a
    }

    fun renameAlbum(id: String, name: String) {
        if (name.isBlank()) return
        update { list -> list.map { if (it.id == id) it.copy(name = name.trim()) else it } }
    }

    fun deleteAlbum(id: String) {
        val a = album(id) ?: return
        a.images.forEach { runCatching { file(it).delete() } }
        update { list ->
            val rest = list.filter { it.id != id }
            rest.ifEmpty { listOf(Album(newId(), "My walls", emptyList())) }
        }
        cleanAi()
    }

    fun addImage(albumId: String, img: WallImage) {
        update { list -> list.map { if (it.id == albumId) it.copy(images = it.images + img) else it } }
    }

    fun removeImage(albumId: String, imageId: String) {
        val img = album(albumId)?.images?.firstOrNull { it.id == imageId }
        update { list ->
            list.map { a -> if (a.id == albumId) a.copy(images = a.images.filter { it.id != imageId }) else a }
        }
        if (img != null) {
            runCatching { file(img).delete() }
            img.motion?.let { m -> runCatching { File(dir ?: File("/"), m).delete() } }
        }
        cleanAi()
    }

    /** Swap in a new picture file (e.g. one extended in an AI editor), keeping the same id. */
    fun replaceImage(albumId: String, imageId: String, newImg: WallImage) {
        val old = album(albumId)?.images?.firstOrNull { it.id == imageId } ?: return
        update { list ->
            list.map { a ->
                if (a.id != albumId) a
                else a.copy(images = a.images.map {
                    if (it.id == imageId) {
                        it.copy(
                            file = newImg.file, w = newImg.w, h = newImg.h, crops = emptyMap(),
                            motion = newImg.motion, loop = newImg.loop,
                        )
                    } else {
                        it
                    }
                })
            }
        }
        if (old.file != newImg.file) runCatching { file(old).delete() }
        if (old.motion != null && old.motion != newImg.motion) runCatching { File(dir ?: File("/"), old.motion).delete() }
        cleanAi()
    }

    /** The video or GIF of a moving wallpaper. */
    fun motionFile(img: WallImage): File? = img.motion?.let { File(dir ?: File("/"), it) }

    fun setLoop(albumId: String, imageId: String, loop: Loop) {
        update { list ->
            list.map { a ->
                if (a.id != albumId) a
                else a.copy(images = a.images.map { if (it.id == imageId) it.copy(loop = loop) else it })
            }
        }
    }

    fun setCrops(albumId: String, imageId: String, crops: Map<String, Crop>) {
        update { list ->
            list.map { a ->
                if (a.id != albumId) a
                else a.copy(images = a.images.map { if (it.id == imageId) it.copy(crops = crops) else it })
            }
        }
        cleanAi()
    }

    private fun update(f: (List<Album>) -> List<Album>) {
        synchronized(this) {
            _albums.value = f(_albums.value)
            save()
        }
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private fun read(d: File): List<Album> {
        val f = File(d, FILE)
        if (!f.exists()) return emptyList()
        return try {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray("albums") ?: JSONArray()
            (0 until arr.length()).map { i ->
                val a = arr.getJSONObject(i)
                val imgs = a.optJSONArray("images") ?: JSONArray()
                Album(
                    id = a.getString("id"),
                    name = a.optString("name", "Album"),
                    images = (0 until imgs.length()).map { j ->
                        val o = imgs.getJSONObject(j)
                        val crops = LinkedHashMap<String, Crop>()
                        val co = o.optJSONObject("crops")
                        if (co != null) {
                            val keys = co.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                Crop.from(co.optJSONObject(k))?.let { crops[k] = it }
                            }
                        } else {
                            // older versions: one crop for tall (cover) and one for wide (main) screens
                            Crop.from(o.optJSONObject("tall"))?.let { crops["home-cover-portrait"] = it }
                            Crop.from(o.optJSONObject("wide"))?.let { crops["home-main-portrait"] = it }
                        }
                        val lo = o.optJSONObject("loop")
                        WallImage(
                            id = o.getString("id"),
                            file = o.getString("file"),
                            w = o.optInt("w", 0),
                            h = o.optInt("h", 0),
                            crops = crops,
                            motion = if (o.has("motion")) o.optString("motion") else null,
                            loop = if (lo != null) {
                                Loop(lo.optLong("d"), lo.optLong("s"), lo.optLong("e"), lo.optLong("x"))
                            } else {
                                Loop()
                            },
                        )
                    },
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read library", e)
            emptyList()
        }
    }

    private fun save() {
        val d = dir ?: return
        try {
            val arr = JSONArray()
            for (a in _albums.value) {
                val imgs = JSONArray()
                for (img in a.images) {
                    val o = JSONObject().put("id", img.id).put("file", img.file).put("w", img.w).put("h", img.h)
                    if (img.motion != null) {
                        o.put("motion", img.motion)
                        o.put("loop", JSONObject().put("d", img.loop.durMs).put("s", img.loop.startMs)
                            .put("e", img.loop.endMs).put("x", img.loop.seamMs))
                    }
                    if (img.crops.isNotEmpty()) {
                        val co = JSONObject()
                        img.crops.forEach { (k, c) -> co.put(k, c.toJson()) }
                        o.put("crops", co)
                    }
                    imgs.put(o)
                }
                arr.put(JSONObject().put("id", a.id).put("name", a.name).put("images", imgs))
            }
            val tmp = File(d, "$FILE.tmp")
            tmp.writeText(JSONObject().put("albums", arr).toString())
            if (!tmp.renameTo(File(d, FILE))) {
                File(d, FILE).writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't save library", e)
        }
    }
}
