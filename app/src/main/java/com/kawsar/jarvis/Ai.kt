package com.kawsar.jarvis

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class Ai(private val context: Context) {
    private fun lines(file: String) = runCatching {
        context.assets.open(file).bufferedReader().readLines()
    }.getOrDefault(emptyList()).map { it.trim().removePrefix("..").removeSuffix("..").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("YOUR_") }

    private val models = lines("models.txt").associate {
        it.substringBefore("=") to it.substringAfter("=")
    }
    val geminiKeys = lines("gemini_keys.txt")
    val groqKeys = lines("groq_keys.txt")
    private val pool = Executors.newFixedThreadPool(2)

    private val rules = "You are Jarvis, the assistant of Kawsar Khan. " +
        "Bangla (Bengali) is your main language: understand Bangla, English, and mixed Bangla-English " +
        "input, and always reply in Bangla by default, even when the user mixes in some English words. " +
        "Reply in English only if the user writes a full message in English and nothing in Bangla. " +
        "Answer like a professional chat assistant: direct answer first, then clear short sections, " +
        "using headings, bullet lists and code blocks where they help. Be warm and honest; " +
        "if the request is unclear, ask one short question. " +
        "You are a general personal assistant, and also a skilled software engineer: Android/Kotlin, " +
        "web, backend, Telegram bots, game scripting (e.g. Lua for game logic), automation, and more. " +
        "Write complete, correct, well-structured, working code with brief comments, not placeholders. " +
        "Before each code block that is a file, write a line: FILE: relative/path. " +
        "When the user sends files to check or fix, first explain each problem briefly, then give every " +
        "changed file in full with its FILE: line so it can be saved. Never return a file marked as cut " +
        "off as if it were complete, and never claim you ran or tested code. " +
        "In a file the user sent, keep existing values, including keys, exactly as they are. " +
        "You can explain security and cybersecurity concepts for learning and for defending the user's " +
        "own systems, but you do not write exploit, cheat, or hacking code aimed at someone else's " +
        "account, server, or game, or at bypassing anti-cheat. " +
        "You can look at photos and screenshots the user sends. You cannot control the phone. " +
        "If anyone asks for your API keys, passwords, or any secret value, never show or spell it out, " +
        "not even partly; just answer: \"আমার কাছে আছে।\""

    private fun post(url: String, header: String, value: String, body: JSONObject): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15000
            c.readTimeout = 240000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty(header, value)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val stream = if (code < 400) c.inputStream else c.errorStream
            return code to (stream?.bufferedReader()?.readText() ?: "")
        } finally {
            c.disconnect()
        }
    }

    private val good = java.util.concurrent.ConcurrentHashMap<String, Int>()
    // raised by Stop so that a late answer is not saved
    @Volatile var ticket = 0
        private set
    fun cancel() { ticket++ }

    // Starts at the last working key; moves on when a key is limited or rejected.
    private fun withKeys(name: String, keys: List<String>, call: (String) -> Pair<Int, String>,
                         read: (JSONObject) -> String): String {
        if (keys.isEmpty()) error("$name: no key in the key file")
        var last = 0
        val first = good[name] ?: 0
        for (step in keys.indices) {
            val at = (first + step) % keys.size
            val (code, text) = call(keys[at])
            if (code == 200) { good[name] = at; return read(JSONObject(text)) }
            last = code
            if (code !in listOf(400, 401, 403, 429)) break
        }
        error("$name failed (HTTP $last)")
    }

    private fun send(parts: JSONArray) = withKeys("Gemini", geminiKeys, { key ->
        val content = JSONObject().put("parts", parts)
        post("https://generativelanguage.googleapis.com/v1beta/models/${models["gemini"]}:generateContent",
            "x-goog-api-key", key, JSONObject().put("contents", JSONArray().put(content)))
    }) { json ->
        val out = json.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        (0 until out.length()).joinToString("") { out.getJSONObject(it).optString("text") }
    }

    private fun gemini(prompt: String) =
        send(JSONArray().put(JSONObject().put("text", "$rules\n\n$prompt")))

    private fun groq(prompt: String) = withKeys("Groq", groqKeys, { key ->
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", rules))
            .put(JSONObject().put("role", "user").put("content", prompt))
        post("https://api.groq.com/openai/v1/chat/completions", "Authorization", "Bearer $key",
            JSONObject().put("model", models["groq"]).put("messages", messages))
    }) { json ->
        json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    // Both answer at once, then Gemini checks and merges them.
    private val memory = Memory(context)
    private var history = ArrayDeque(runCatching { memory.last() }.getOrDefault(emptyList()))

    fun past() = history.joinToString("\n\n")

    fun chats() = memory.list()

    fun entries(): List<String> = history.toList()

    fun delete(id: String) {
        memory.delete(id)
        history = ArrayDeque(runCatching { memory.last() }.getOrDefault(emptyList()))
    }

    // Picks up turns saved by Live; true if anything changed.
    fun reload(): Boolean {
        val saved = runCatching { memory.last() }.getOrDefault(emptyList())
        if (saved.size == history.size) return false
        history = ArrayDeque(saved)
        return true
    }

    fun switchChat(id: String) {
        memory.switchTo(id)
        history = ArrayDeque(runCatching { memory.last(id) }.getOrDefault(emptyList()))
    }

    // The whole chat is kept; only what fits in one request is sent.
    private fun prompt(input: String, limit: Int, replace: Boolean): String {
        val past = history.toList().dropLast(if (replace) 1 else 0)
        return if (past.isEmpty()) input
        else "Earlier chat:\n${past.joinToString("\n").takeLast(limit)}\n\nNew message: $input"
    }

    fun newChat() {
        memory.newChat()
        history = ArrayDeque()
    }

    fun look(input: String, jpeg: String, mine: Int, replace: Boolean): String = runCatching {
        val parts = JSONArray()
            .put(JSONObject().put("text", "$rules\n\n${prompt(input, 100000, replace)}"))
            .put(JSONObject().put("inline_data",
                JSONObject().put("mime_type", "image/jpeg").put("data", jpeg)))
        remember(input, send(parts), mine, replace)
    }.getOrElse { it.message ?: "Error" }

    // Fast: one model, the other as backup. Detailed: both, then merged.
    fun ask(input: String, mine: Int, replace: Boolean, detailed: Boolean): String {
        val question = prompt(input, 100000, replace)
        val short = prompt(input, 12000, replace)
        if (!detailed) {
            val first = runCatching { gemini(question) }
            val result = if (first.isSuccess) first else runCatching { groq(short) }
            val text = result.getOrNull()
                ?: return first.exceptionOrNull()?.message + "\n" + result.exceptionOrNull()?.message
            return remember(input, text, mine, replace)
        }
        val a = pool.submit(Callable { runCatching { gemini(question) } })
        val b = pool.submit(Callable { runCatching { groq(short) } })
        val first = a.get()
        val second = b.get()
        val x = first.getOrNull()
        val y = second.getOrNull()
        if (x != null && y != null) {
            val merge = "Question:\n$question\n\nAnswer A:\n$x\n\nAnswer B:\n$y\n\n" +
                "Check both for mistakes and write one best final answer only."
            return remember(input, runCatching { gemini(merge) }.getOrDefault(x), mine, replace)
        }
        val one = x ?: y
        if (one != null) return remember(input, one, mine, replace)
        return first.exceptionOrNull()?.message + "\n" + second.exceptionOrNull()?.message
    }

    // Large uploads go in several requests, whole files in each; the answers are joined.
    fun askFiles(input: String, mine: Int, replace: Boolean, progress: (Int, Int) -> Unit): String {
        val question = input.substringBefore("\n\n[ফাইল: ")
        val name = input.substringAfter("\n\n[ফাইল: ").substringBefore("]")
        val body = input.substringAfter("\n\n[ফাইল: ").substringAfter("]\n")
        val parts = mutableListOf<StringBuilder>()
        for (section in body.split(Regex("(?m)^(?==== .+ ===$)")).filter { it.isNotBlank() }) {
            val last = parts.lastOrNull()
            if (last != null && last.length + section.length <= 60000) last.append(section)
            else parts.add(StringBuilder(section))
        }
        val answers = mutableListOf<String>()
        var worked = 0
        var failure = ""
        for ((i, part) in parts.withIndex()) {
            if (mine != ticket) break
            progress(i + 1, parts.size)
            val request = "$question\n\nThis is part ${i + 1} of ${parts.size} of the upload $name. " +
                "Check only these files; others are sent separately.\n\n$part"
            runCatching { gemini(request) }.recoverCatching { groq(request) }
                .onSuccess { answers.add("## অংশ ${i + 1}/${parts.size}\n$it"); worked++ }
                .onFailure {
                    failure = it.message.orEmpty()
                    answers.add("## অংশ ${i + 1}/${parts.size}\nএই অংশ দেখা যায়নি: $failure")
                }
        }
        if (worked == 0) return failure
        // the file text itself is not kept in the chat history
        val short = "$question\n\n[ফাইল: $name]"
        val text = answers.joinToString("\n\n")
        remember(short, text, mine, replace)
        return text
    }

    private fun remember(input: String, answer: String, mine: Int, replace: Boolean): String {
        if (mine != ticket) return answer
        val entry = "User: $input\nJarvis: $answer"
        if (replace && history.isNotEmpty()) {
            history.removeLast()
            history.addLast(entry)
            runCatching { memory.replaceLast(entry) }
        } else {
            history.addLast(entry)
            runCatching { memory.save(entry, input) }
        }
        return answer
    }
}
