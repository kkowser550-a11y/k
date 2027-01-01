package com.kawsar.jarvis

import android.content.Context
import java.io.File

data class ChatInfo(val id: String, val title: String, val time: Long)

// Each chat session is its own file under files/chats/. An index file lists
// all sessions so old chats stay visible after "New chat" is pressed.
class Memory(context: Context) {
    private val dir = File(context.filesDir, "chats").apply { mkdirs() }
    private val indexFile = File(dir, "index.txt")
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    private val splitter = "\n\u0001\n"

    var currentId: String
        get() = prefs.getString("chat_id", null) ?: newChat()
        private set(value) { prefs.edit().putString("chat_id", value).apply() }

    private fun file(id: String) = File(dir, "$id.txt")

    fun newChat(): String {
        val id = System.currentTimeMillis().toString()
        currentId = id
        return id
    }

    fun switchTo(id: String) { currentId = id }

    fun last(id: String = currentId, count: Int = Int.MAX_VALUE): List<String> {
        val f = file(id)
        if (!f.exists()) return emptyList()
        return f.readText().split(splitter).filter { it.isNotBlank() }.takeLast(count)
    }

    fun save(entry: String, firstLine: String) {
        val id = currentId
        file(id).appendText(entry + splitter)
        if (!indexFile.exists() || indexFile.readLines().none { it.startsWith("$id\t") }) {
            indexFile.appendText("$id\t${firstLine.take(60).replace("\t", " ").replace("\n", " ")}\n")
        }
    }

    fun delete(id: String) {
        file(id).delete()
        if (indexFile.exists()) indexFile.writeText(indexFile.readLines()
            .filterNot { it.startsWith("$id\t") }.joinToString("") { "$it\n" })
        if (currentId == id) newChat()
    }

    fun replaceLast(entry: String) {
        val all = last().dropLast(1) + entry
        file(currentId).writeText(all.joinToString("") { it.trimEnd('\n') + splitter })
    }

    fun list(): List<ChatInfo> = runCatching {
        indexFile.readLines().mapNotNull { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size < 2) null else ChatInfo(parts[0], parts[1], parts[0].toLongOrNull() ?: 0L)
        }.sortedByDescending { it.time }
    }.getOrDefault(emptyList())
}
