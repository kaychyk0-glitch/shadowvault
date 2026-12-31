package com.shadowvault.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

/**
 * Хранилище «невозможно найти»:
 *  - filesDir недоступен галереям, файловым менеджерам и другим приложениям (без root)
 *  - изображение шифруется целиком (AES-256-GCM), затем режется на куски
 *  - каждый кусок лежит в случайном подкаталоге под случайным именем без расширения
 *  - индекс (какие куски к какой картинке) — отдельный зашифрованный JSON
 *    под случайным именем; само имя индекса лежит в приватных SharedPreferences
 *  - в распакованном виде изображение на диске никогда не существует:
 *    расшифровка только в памяти, в момент показа
 */
object VaultStore {

    private const val PREFS = "sys_cfg"
    private const val KEY_INDEX_NAME = "idx"
    private const val CHUNK_SIZE = 128 * 1024
    private const val SYS_DIR = ".sys"

    data class Entry(
        val id: String,
        val size: Long,
        val addedAt: Long,
        val chunks: List<String> // пути относительно filesDir
    )

    // ---------- индекс ----------

    private fun indexFile(ctx: Context): File {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var name = prefs.getString(KEY_INDEX_NAME, null)
        if (name == null) {
            name = GestureMath.randomHex(16)
            if (!prefs.edit().putString(KEY_INDEX_NAME, name).commit()) {
                throw IOException("Could not save vault index name")
            }
        }
        return File(ctx.filesDir, "$SYS_DIR/$name")
    }

    @Synchronized
    fun load(ctx: Context): MutableList<Entry> {
        val f = indexFile(ctx)
        val blob = try {
            Files.readAllBytes(f.toPath())
        } catch (e: NoSuchFileException) {
            return mutableListOf()
        }
        val plain = CryptoManager.decrypt(blob)
        val arr = JSONArray(String(plain, Charsets.UTF_8))
        val out = mutableListOf<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val chunks = mutableListOf<String>()
            val ca = o.getJSONArray("chunks")
            for (j in 0 until ca.length()) chunks.add(ca.getString(j))
            out.add(Entry(o.getString("id"), o.getLong("size"), o.getLong("added"), chunks))
        }
        return out
    }

    @Synchronized
    private fun save(ctx: Context, entries: List<Entry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject()
                .put("id", e.id)
                .put("size", e.size)
                .put("added", e.addedAt)
                .put("chunks", JSONArray(e.chunks)))
        }
        val blob = CryptoManager.encrypt(arr.toString().toByteArray(Charsets.UTF_8))
        val f = indexFile(ctx)
        f.parentFile?.mkdirs()
        // Пишем через временный файл, чтобы не оставить частичный индекс
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            FileOutputStream(tmp).use {
                it.write(blob)
                it.fd.sync()
            }
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
    }

    // ---------- импорт / чтение / удаление ----------

    @Synchronized
    fun import(ctx: Context, uri: Uri): Entry {
        val all = load(ctx)
        val plain = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Could not open selected image")
        val blob = CryptoManager.encrypt(plain)

        // Случайное «облако» директорий: .sys/ab/12/…
        val shardDir = File(
            ctx.filesDir,
            "$SYS_DIR/${GestureMath.randomHex(2)}/${GestureMath.randomHex(2)}"
        ).apply { mkdirs() }

        val chunks = mutableListOf<String>()
        try {
            var off = 0
            while (off < blob.size) {
                val end = minOf(off + CHUNK_SIZE, blob.size)
                val partFile = File(shardDir, GestureMath.randomHex(16))
                // Прямая запись без мусора во временных папках
                if (!partFile.createNewFile()) throw IOException("Vault chunk already exists")
                chunks.add(partFile.relativeTo(ctx.filesDir).path)
                FileOutputStream(partFile).use {
                    it.write(blob, off, end - off)
                    it.fd.sync()
                }
                off = end
            }

            val entry = Entry(
                id = GestureMath.randomHex(8),
                size = plain.size.toLong(),
                addedAt = System.currentTimeMillis(),
                chunks = chunks
            )
            all.add(entry)
            save(ctx, all)
            return entry
        } catch (e: Exception) {
            chunks.forEach { File(ctx.filesDir, it).delete() }
            if (shardDir.list()?.isEmpty() == true) shardDir.delete()
            throw e
        }
    }

    /** Собрать куски и расшифровать В ПАМЯТЬ. На диск расшифрованное не пишется. */
    fun readPlain(ctx: Context, entry: Entry): ByteArray {
        val full = java.io.ByteArrayOutputStream()
        entry.chunks.forEach { rel ->
            val f = File(ctx.filesDir, rel)
            if (!f.exists()) throw java.io.FileNotFoundException(rel)
            full.write(f.readBytes())
        }
        return CryptoManager.decrypt(full.toByteArray())
    }

    @Synchronized
    fun delete(ctx: Context, entry: Entry) {
        val all = load(ctx)
        val stored = all.firstOrNull { it.id == entry.id } ?: return
        all.remove(stored)
        save(ctx, all)

        stored.chunks.forEach { rel -> File(ctx.filesDir, rel).delete() }
        // Чистим пустые директории-шарды
        stored.chunks.map { File(ctx.filesDir, it).parentFile }.distinct().forEach { dir ->
            dir?.takeIf { it.isDirectory && it.list()?.isEmpty() == true }?.delete()
        }
    }
}
