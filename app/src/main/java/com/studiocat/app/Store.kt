package com.studiocat.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

const val IMAGE_DEFAULT_MS = 3_000L
const val IMAGE_MAX_MS = 30_000L

/** Projects and their media live in app-private storage, so they survive offline and source deletion. */
class Store(private val context: Context) {
    private val root = File(context.filesDir, "projects").apply { mkdirs() }

    fun dir(id: String) = File(root, id).apply { mkdirs() }
    fun media(projectId: String, clip: Clip) = File(dir(projectId), clip.file)

    fun list(): List<Project> = root.listFiles().orEmpty()
        .sortedByDescending { File(it, "project.json").lastModified() }
        .mapNotNull { load(it.name) }

    fun create(name: String) = Project(UUID.randomUUID().toString(), name).also { save(it) }

    fun delete(id: String) {
        File(root, id).deleteRecursively()
    }

    fun save(p: Project) {
        val clips = JSONArray()
        p.clips.forEach {
            clips.put(
                JSONObject().put("id", it.id).put("file", it.file).put("kind", it.kind.name)
                    .put("source", it.sourceMs).put("start", it.startMs).put("end", it.endMs),
            )
        }
        val bytes = JSONObject().put("name", p.name).put("clips", clips).toString().toByteArray()
        val atomic = AtomicFile(File(dir(p.id), "project.json"))
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    fun load(id: String): Project? = runCatching {
        val json = JSONObject(AtomicFile(File(File(root, id), "project.json")).readFully().decodeToString())
        val a = json.getJSONArray("clips")
        val clips = (0 until a.length()).map { i ->
            val c = a.getJSONObject(i)
            Clip(
                c.getString("id"), c.getString("file"), Kind.valueOf(c.getString("kind")),
                c.getLong("source"), c.getLong("start"), c.getLong("end"),
            )
        }
        Project(id, json.getString("name"), clips)
    }.getOrNull()

    /** Copies a picked video or image into the project. Returns null if it cannot be read. */
    fun import(projectId: String, uri: Uri): Clip? {
        val mime = context.contentResolver.getType(uri) ?: return null
        val kind = when {
            mime.startsWith("video/") -> Kind.VIDEO
            mime.startsWith("image/") -> Kind.IMAGE
            else -> return null
        }
        val id = UUID.randomUUID().toString()
        val ext = mime.substringAfter('/').filter { it.isLetterOrDigit() }.take(5)
        val file = File(dir(projectId), "$id.$ext")
        return runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            if (kind == Kind.IMAGE) {
                Clip(id, file.name, kind, IMAGE_MAX_MS, 0, IMAGE_DEFAULT_MS)
            } else {
                val ms = videoDurationMs(file)
                require(ms >= MIN_CLIP_MS)
                Clip(id, file.name, kind, ms, 0, ms)
            }
        }.onFailure { file.delete() }.getOrNull()
    }
}

fun videoDurationMs(file: File): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(file.path)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
    } finally {
        r.release()
    }
}
