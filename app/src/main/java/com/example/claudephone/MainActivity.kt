package com.example.claudephone

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import io.noties.markwon.Markwon
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var database: ChatDatabase
    private lateinit var secretStore: SecretStore
    private lateinit var markwon: Markwon

    private val api = ApiClient()
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val preferences by lazy {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    private val chats = mutableListOf<Chat>()
    private val projectFiles = mutableListOf<ProjectFile>()

    private var currentChatId = ""
    private var apiKey = ""
    private var draft = ""
    private var busy = false
    private var closed = false
    private var exportText: String? = null

    private var partialText = ""
    private var liveView: TextView? = null
    private var inputView: EditText? = null

    private lateinit var messagesScroll: ScrollView
    private lateinit var messagesColumn: LinearLayout

    private val currentChat: Chat
        get() = chats.first { it.id == currentChatId }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        markwon = Markwon.create(this)
        secretStore = SecretStore(this)
        database = ChatDatabase(this)

        try {
            chats.addAll(database.loadChats())
        } catch (error: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Ошибка базы данных")
                .setMessage(
                    "История не загружена. Данные не будут перезаписаны.\n\n" +
                        error.message
                )
                .setCancelable(false)
                .setPositiveButton("Закрыть") { _, _ -> finish() }
                .show()
            return
        }

        if (chats.isEmpty()) {
            val chat = Chat.create("Чат 1")
            chats.add(chat)
            save(chat)
        }

        val savedId = preferences.getString("current_chat", null)

        currentChatId = chats.firstOrNull {
            it.id == savedId
        }?.id ?: chats.first().id

        try {
            apiKey = secretStore.read()
        } catch (error: Exception) {
            toast(
                "Не удалось прочитать сохранённый API-ключ. " +
                    "Введите его заново в настройках."
            )
        }

        render()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun column(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
    }

    private fun row(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    private fun label(
        value: String,
        size: Float = 15f
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.rgb(35, 35, 35))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
    }

    private fun button(
        title: String,
        enabled: Boolean = true,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            text = title
            isAllCaps = false
            isEnabled = enabled
            textSize = 12f
            setOnClickListener { action() }
        }
    }

    private fun addWeighted(
        parent: LinearLayout,
        child: View
    ) {
        parent.addView(
            child,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        )
    }

    private fun save(chat: Chat): Boolean {
        return try {
            database.save(chat)
            true
        } catch (error: Exception) {
            toast("Ошибка сохранения: ${error.message}")
            false
        }
    }

    private fun pending(chat: Chat = currentChat): Boolean {
        val length = chat.messages.length()

        return length > 0 &&
            chat.messages.getJSONObject(length - 1)
                .optString("role") == "user"
    }

    private fun rememberDraft() {
        inputView?.let {
            draft = it.text.toString()
        }
    }

    private fun render() {
        inputView = null
        liveView = null

        val root = column().apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.rgb(246, 243, 238))
        }

        val chatRow = row()

        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            chats.map { it.name }
        )

        spinner.setSelection(
            chats.indexOfFirst { it.id == currentChatId }
        )

        spinner.isEnabled = !busy

        spinner.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val selected = chats[position]

                    if (selected.id != currentChatId) {
                        rememberDraft()
                        currentChatId = selected.id

                        preferences.edit()
                            .putString("current_chat", currentChatId)
                            .apply()

                        render()
                    }
                }

                override fun onNothingSelected(
                    parent: AdapterView<*>?
                ) = Unit
            }

        addWeighted(chatRow, spinner)

        chatRow.addView(
            button("+", !busy) {
                rememberDraft()

                val number = chats.mapNotNull {
                    Regex("^Чат (\\d+)$")
                        .matchEntire(it.name)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                }.maxOrNull()?.plus(1) ?: 1

                val chat = Chat.create("Чат $number")
                chats.add(chat)
                currentChatId = chat.id
                save(chat)
                render()
            }
        )

        chatRow.addView(
            button("Удалить", !busy) {
                confirmDeleteChat()
            }
        )

        root.addView(chatRow)

        val actions = row()

        addWeighted(
            actions,
            button("Настройки", !busy) {
                rememberDraft()
                showSettings()
            }
        )

        addWeighted(
            actions,
            button("Файлы: ${projectFiles.size}", !busy) {
                rememberDraft()
                showFiles()
            }
        )

        addWeighted(
            actions,
            button("Экспорт", !busy) {
                exportChat()
            }
        )

        root.addView(actions)

        val model = preferences.getString("model", "").orEmpty()

        root.addView(
            label(
                if (model.isBlank()) {
                    "Укажите API-ключ, модель и max_tokens в настройках"
                } else {
                    "Модель: $model"
                },
                12f
            )
        )

        messagesScroll = ScrollView(this)
        messagesColumn = column()
        messagesScroll.addView(messagesColumn)

        root.addView(
            messagesScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val chat = currentChat

        for (index in 0 until chat.messages.length()) {
            val message = chat.messages.getJSONObject(index)

            addMessage(
                message.optString("role"),
                message.optString("content"),
                message
            )
        }

        chat.lastError?.let { error ->
            messagesColumn.addView(
                label(
                    "Ошибка: ${error.optString("message")}"
                ).apply {
                    setTextColor(Color.rgb(170, 30, 30))
                }
            )

            val partial = error.optString("partial_response")

            if (partial.isNotBlank()) {
                messagesColumn.addView(
                    label(
                        "Незавершённый ответ. " +
                            "Не включён в историю API.",
                        12f
                    )
                )

                addMessage("assistant", partial, null)
            }
        }

        if (busy) {
            messagesColumn.addView(
                label("Ассистент отвечает…", 12f)
            )

            liveView = label(
                partialText.ifBlank { "Ожидание API…" }
            ).apply {
                setTextIsSelectable(true)
            }

            messagesColumn.addView(liveView)
        }

        if (pending() && !busy) {
            root.addView(
                label(
                    "Последнее сообщение ещё не получило ответ.",
                    12f
                )
            )

            val pendingActions = row()

            addWeighted(
                pendingActions,
                button("Повторить") {
                    rememberDraft()
                    requestAnswer()
                }
            )

            addWeighted(
                pendingActions,
                button("Изменить") {
                    editPending()
                }
            )

            addWeighted(
                pendingActions,
                button("Убрать") {
                    val length = chat.messages.length()
                    chat.messages.remove(length - 1)
                    chat.lastError = null
                    save(chat)
                    render()
                }
            )

            root.addView(pendingActions)
        }

        val inputRow = row()

        val input = EditText(this).apply {
            hint = "Ваше сообщение"
            textSize = 15f
            minLines = 1
            maxLines = 5

            inputType =
                InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

            setText(draft)
            isEnabled = !busy && !pending()
        }

        inputView = input
        addWeighted(inputRow, input)

        inputRow.addView(
            button(
                if (busy) "Стоп" else "Отправить",
                busy || !pending()
            ) {
                if (busy) {
                    api.cancel()
                } else {
                    sendMessage()
                }
            }
        )

        root.addView(inputRow)
        setContentView(root)
        scrollToBottom()
    }

    private fun addMessage(
        role: String,
        text: String,
        metadata: JSONObject?
    ) {
        val box = column().apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(
                if (role == "user") {
                    Color.rgb(235, 229, 219)
                } else {
                    Color.WHITE
                }
            )
        }

        box.addView(
            label(
                if (role == "user") "Вы" else "Ассистент",
                12f
            ).apply {
                setTypeface(null, Typeface.BOLD)
            }
        )

        val content = label("")

        if (role == "assistant") {
            markwon.setMarkdown(content, text)
        } else {
            content.text = text
        }

        content.setTextIsSelectable(true)
        box.addView(content)

        box.addView(
            button("Копировать сообщение") {
                copy(text)
            }
        )

        if (role == "assistant") {
            extractCodeBlocks(text).forEachIndexed { index, code ->
                box.addView(
                    button("Копировать код ${index + 1}") {
                        copy(code)
                    }
                )
            }

            if (metadata?.optString("stop_reason") == "max_tokens") {
                box.addView(
                    label(
                        "Ответ достиг max_tokens и мог быть обрезан.",
                        12f
                    ).apply {
                        setTextColor(Color.rgb(170, 80, 0))
                    }
                )
            }

            val usage = metadata?.optJSONObject("usage")

            if (
                usage != null &&
                !usage.isNull("input_tokens") &&
                !usage.isNull("output_tokens")
            ) {
                box.addView(
                    label(
                        "Вход: ${usage.getInt("input_tokens")} · " +
                            "Выход: ${usage.getInt("output_tokens")}",
                        11f
                    )
                )
            }
        }

        messagesColumn.addView(
            box,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        )
    }

    private fun extractCodeBlocks(text: String): List<String> {
        val result = mutableListOf<String>()
        var fenceChar: Char? = null
        var fenceLength = 0
        val code = StringBuilder()

        for (line in text.split('\n')) {
            if (fenceChar == null) {
                val opening = Regex(
                    "^ {0,3}(`{3,}|~{3,})(.*)$"
                ).matchEntire(line)

                if (opening != null) {
                    val fence = opening.groupValues[1]
                    val info = opening.groupValues[2]

                    if (fence[0] == '`' && info.contains('`')) {
                        continue
                    }

                    fenceChar = fence[0]
                    fenceLength = fence.length
                    code.setLength(0)
                }
            } else {
                val closing = Regex(
                    "^ {0,3}" +
                        Regex.escape(fenceChar.toString()) +
                        "{$fenceLength,}[ \\t\\r]*$"
                )

                if (closing.matches(line)) {
                    result.add(code.toString())
                    fenceChar = null
                } else {
                    code.append(line).append('\n')
                }
            }
        }

        if (fenceChar != null) {
            result.add(code.toString())
        }

        return result
    }

    private fun copy(text: String) {
        val clipboard = getSystemService(
            Context.CLIPBOARD_SERVICE
        ) as ClipboardManager

        clipboard.setPrimaryClip(
            ClipData.newPlainText("Claude Phone", text)
        )

        toast("Скопировано")
    }

    private fun scrollToBottom() {
        messagesScroll.post {
            messagesScroll.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun settings(): ApiSettings {
        val baseUrl = preferences.getString(
            "base_url",
            "https://api.anthropic.com"
        ).orEmpty().trim()

        val model = preferences.getString(
            "model",
            ""
        ).orEmpty().trim()

        val maxTokens = preferences.getString(
            "max_tokens",
            ""
        ).orEmpty().toIntOrNull()

        require(apiKey.isNotBlank()) {
            "Введите API-ключ в настройках"
        }

        require(model.isNotBlank()) {
            "Введите идентификатор модели"
        }

        require(maxTokens != null && maxTokens > 0) {
            "Укажите положительное целое max_tokens"
        }

        api.endpoint(baseUrl)

        return ApiSettings(
            apiKey = apiKey,
            baseUrl = baseUrl,
            model = model,
            maxTokens = maxTokens
        )
    }

    private fun sendMessage() {
        val text = inputView?.text?.toString()?.trim().orEmpty()

        if (text.isBlank()) {
            return
        }

        try {
            settings()
        } catch (error: Exception) {
            toast(error.message ?: "Проверьте настройки")
            return
        }

        val chat = currentChat

        chat.messages.put(
            JSONObject()
                .put("role", "user")
                .put("content", text)
                .put("created_at", utcNow())
        )

        chat.lastError = null

        if (!save(chat)) {
            chat.messages.remove(chat.messages.length() - 1)
            return
        }

        draft = ""
        requestAnswer()
    }

    private fun requestAnswer() {
        if (busy || !pending()) {
            return
        }

        val connection = try {
            settings()
        } catch (error: Exception) {
            toast(error.message ?: "Проверьте настройки")
            return
        }

        val chat = currentChat
        val messagesSnapshot = org.json.JSONArray(
            chat.messages.toString()
        )
        val filesSnapshot = projectFiles.toList()

        chat.lastError = null

        if (!save(chat)) {
            return
        }

        partialText = ""
        busy = true
        render()

        executor.execute {
            var latestPartial = ""

            try {
                val result = api.request(
                    connection,
                    messagesSnapshot,
                    filesSnapshot
                ) { text ->
                    latestPartial = text

                    handler.post {
                        if (!closed) {
                            partialText = text
                            liveView?.text = text.ifBlank {
                                "Ожидание API…"
                            }
                            scrollToBottom()
                        }
                    }
                }

                handler.post {
                    if (!closed) {
                        chat.messages.put(
                            JSONObject()
                                .put("role", "assistant")
                                .put("content", result.text)
                                .put("created_at", utcNow())
                                .put("model", connection.model)
                                .put(
                                    "stop_reason",
                                    result.stopReason ?: JSONObject.NULL
                                )
                                .put(
                                    "usage",
                                    JSONObject()
                                        .put(
                                            "input_tokens",
                                            result.inputTokens
                                                ?: JSONObject.NULL
                                        )
                                        .put(
                                            "output_tokens",
                                            result.outputTokens
                                                ?: JSONObject.NULL
                                        )
                                )
                        )

                        chat.lastError = null
                        save(chat)
                        busy = false
                        partialText = ""
                        render()
                    }
                }
            } catch (error: Exception) {
                val partial = latestPartial

                handler.post {
                    if (!closed) {
                        chat.lastError = JSONObject()
                            .put(
                                "message",
                                error.message ?: "Запрос не завершён"
                            )
                            .put("created_at", utcNow())
                            .put("partial_response", partial)

                        save(chat)
                        busy = false
                        partialText = ""
                        render()
                    }
                }
            }
        }
    }

    private fun showSettings() {
        val container = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        fun field(
            title: String,
            value: String,
            type: Int
        ): EditText {
            container.addView(label(title, 13f))

            return EditText(this).apply {
                inputType = type
                setText(value)
                container.addView(this)
            }
        }

        val keyInput = field(
            "API-ключ",
            apiKey,
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        )

        val urlInput = field(
            "Base URL — только HTTPS",
            preferences.getString(
                "base_url",
                "https://api.anthropic.com"
            ).orEmpty(),
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI
        )

        val modelInput = field(
            "Идентификатор модели",
            preferences.getString("model", "").orEmpty(),
            InputType.TYPE_CLASS_TEXT
        )

        val tokensInput = field(
            "max_tokens — поддерживаемый моделью лимит",
            preferences.getString("max_tokens", "").orEmpty(),
            InputType.TYPE_CLASS_NUMBER
        )

        container.addView(
            label(
                "Прокси получает ваш API-ключ и содержимое запросов. " +
                    "Используйте только доверенный адрес.\n\n" +
                    "Чтобы удалить сохранённый ключ, " +
                    "очистите поле API-ключа и сохраните настройки.",
                12f
            )
        )

        val scroll = ScrollView(this).apply {
            addView(container)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Подключение к API")
            .setView(scroll)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    try {
                        val baseUrl = urlInput.text.toString().trim()
                        val model = modelInput.text.toString().trim()
                        val rawTokens = tokensInput.text.toString().trim()
                        val tokens = rawTokens.toIntOrNull()

                        api.endpoint(baseUrl)

                        require(model.isNotBlank()) {
                            "Укажите модель"
                        }

                        require(tokens != null && tokens > 0) {
                            "max_tokens должен быть положительным целым"
                        }

                        val newKey = keyInput.text.toString().trim()
                        secretStore.write(newKey)
                        apiKey = newKey

                        check(
                            preferences.edit()
                                .putString("base_url", baseUrl)
                                .putString("model", model)
                                .putString("max_tokens", rawTokens)
                                .commit()
                        ) {
                            "Не удалось сохранить настройки"
                        }

                        dialog.dismiss()
                        render()
                    } catch (error: Exception) {
                        toast(error.message ?: "Ошибка настроек")
                    }
                }
        }

        dialog.show()
    }

    private fun showFiles() {
        val totalSize = projectFiles.sumOf { it.sizeBytes }

        val description = buildString {
            append(
                "Контекст общий для всех чатов и хранится " +
                    "только до закрытия приложения.\n\n"
            )

            append(
                "Лимиты: $MAX_FILES файлов, " +
                    "${MAX_FILE_BYTES / 1024} КБ на файл, " +
                    "${MAX_TOTAL_BYTES / 1024 / 1024} МБ суммарно.\n\n"
            )

            append(
                "Принимаются текстовые файлы UTF-8. " +
                    "Не добавляйте .env, пароли и приватные ключи.\n\n"
            )

            append("Всего: ${totalSize / 1024} КБ\n\n")

            if (projectFiles.isEmpty()) {
                append("Файлы не выбраны.")
            } else {
                projectFiles.forEach {
                    append("${it.name} (${it.sizeBytes} байт)\n")
                }
            }
        }

        val body = label(description)

        val scroll = ScrollView(this).apply {
            addView(body)
        }

        AlertDialog.Builder(this)
            .setTitle("Контекст проекта")
            .setView(scroll)
            .setPositiveButton("Добавить файлы") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }

                startActivityForResult(intent, REQUEST_FILES)
            }
            .setNeutralButton("Очистить") { _, _ ->
                projectFiles.clear()
                render()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getString(0) ?: "file.txt"
            }
        }

        return uri.lastPathSegment ?: "file.txt"
    }

    private fun readLimited(uri: Uri): ByteArray {
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException(
                "Не удалось открыть файл"
            )

        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0

            while (true) {
                val count = stream.read(buffer)

                if (count == -1) {
                    break
                }

                total += count

                require(total <= MAX_FILE_BYTES) {
                    "Файл превышает ${MAX_FILE_BYTES / 1024} КБ"
                }

                output.write(buffer, 0, count)
            }

            return output.toByteArray()
        }
    }

    private fun addFiles(uris: List<Uri>) {
        val warnings = mutableListOf<String>()

        for (uri in uris) {
            if (projectFiles.size >= MAX_FILES) {
                warnings.add("Достигнут лимит $MAX_FILES файлов")
                break
            }

            var name = "Файл"

            try {
                name = displayName(uri)

                require(
                    projectFiles.none { it.name == name }
                ) {
                    "Файл с таким именем уже добавлен"
                }

                val data = readLimited(uri)

                require(
                    projectFiles.sumOf { it.sizeBytes } +
                        data.size <= MAX_TOTAL_BYTES
                ) {
                    "Превышен суммарный лимит файлов"
                }

                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)

                val text = decoder.decode(
                    ByteBuffer.wrap(data)
                ).toString().removePrefix("\uFEFF")

                require(!text.contains('\u0000')) {
                    "Похоже на бинарный файл"
                }

                projectFiles.add(
                    ProjectFile(
                        name = name,
                        content = text,
                        sizeBytes = data.size
                    )
                )
            } catch (error: Exception) {
                warnings.add(
                    "$name: ${error.message ?: "не удалось прочитать"}"
                )
            }
        }

        render()

        if (warnings.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Некоторые файлы пропущены")
                .setMessage(warnings.joinToString("\n"))
                .setPositiveButton("Понятно", null)
                .show()
        }
    }

    private fun editPending() {
        val chat = currentChat
        val message = chat.messages.getJSONObject(
            chat.messages.length() - 1
        )

        val editor = EditText(this).apply {
            inputType =
                InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE

            minLines = 4
            setText(message.getString("content"))
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Изменить сообщение")
            .setView(editor)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val value = editor.text.toString().trim()

                    if (value.isBlank()) {
                        toast("Сообщение не может быть пустым")
                    } else {
                        message.put("content", value)
                        chat.lastError = null
                        save(chat)
                        dialog.dismiss()
                        render()
                    }
                }
        }

        dialog.show()
    }

    private fun confirmDeleteChat() {
        AlertDialog.Builder(this)
            .setTitle("Удалить чат?")
            .setMessage(
                "Чат «${currentChat.name}» будет удалён вместе с историей."
            )
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                try {
                    val removed = currentChat
                    database.delete(removed.id)
                    chats.remove(removed)

                    if (chats.isEmpty()) {
                        val chat = Chat.create("Чат 1")
                        chats.add(chat)
                        save(chat)
                    }

                    currentChatId = chats.first().id
                    render()
                } catch (error: Exception) {
                    toast("Ошибка удаления: ${error.message}")
                }
            }
            .show()
    }

    private fun exportChat() {
        rememberDraft()

        val chat = currentChat

        exportText = chat.toJson()
            .put("format_version", 1)
            .put("chat_id", chat.id)
            .toString(2)

        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(
                Intent.EXTRA_TITLE,
                "chat-${chat.id}.json"
            )
        }

        startActivityForResult(intent, REQUEST_EXPORT)
    }

    @Deprecated("Используется платформенный API Activity")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (resultCode != RESULT_OK || data == null) {
            if (requestCode == REQUEST_EXPORT) {
                exportText = null
            }
            return
        }

        when (requestCode) {
            REQUEST_FILES -> {
                val uris = mutableListOf<Uri>()
                val clips = data.clipData

                if (clips != null) {
                    for (index in 0 until clips.itemCount) {
                        uris.add(clips.getItemAt(index).uri)
                    }
                } else {
                    data.data?.let { uris.add(it) }
                }

                addFiles(uris.distinct())
            }

            REQUEST_EXPORT -> {
                val uri = data.data
                val text = exportText

                if (uri != null && text != null) {
                    try {
                        val stream = contentResolver
                            .openOutputStream(uri, "wt")
                            ?: throw IllegalStateException(
                                "Не удалось открыть файл для записи"
                            )

                        stream.bufferedWriter(Charsets.UTF_8).use {
                            it.write(text)
                        }

                        toast("Чат экспортирован")
                    } catch (error: Exception) {
                        toast("Ошибка экспорта: ${error.message}")
                    }
                } else {
                    toast(
                        "Экспорт не завершён. Повторите экспорт чата."
                    )
                }

                exportText = null
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(
            this,
            message,
            Toast.LENGTH_LONG
        ).show()
    }

    override fun onDestroy() {
        closed = true
        api.close()
        executor.shutdownNow()
        handler.removeCallbacksAndMessages(null)

        if (::database.isInitialized) {
            database.close()
        }

        super.onDestroy()
    }

    companion object {
        private const val REQUEST_FILES = 1001
        private const val REQUEST_EXPORT = 1002

        private const val MAX_FILES = 20
        private const val MAX_FILE_BYTES = 512 * 1024
        private const val MAX_TOTAL_BYTES = 2 * 1024 * 1024
    }
}
