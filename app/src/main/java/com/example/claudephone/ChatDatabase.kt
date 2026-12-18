package com.example.claudephone

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

fun utcNow(): String = Instant.now().toString()

data class Chat(
    val id: String,
    var name: String,
    val messages: JSONArray = JSONArray(),
    val createdAt: String = utcNow(),
    var updatedAt: String = utcNow(),
    var lastError: JSONObject? = null
) {
    fun toJson(): JSONObject {
        return JSONObject()
            .put("id", id)
            .put("name", name)
            .put("messages", messages)
            .put("created_at", createdAt)
            .put("updated_at", updatedAt)
            .put("last_error", lastError ?: JSONObject.NULL)
    }

    companion object {
        fun create(name: String): Chat {
            return Chat(
                id = UUID.randomUUID().toString(),
                name = name
            )
        }

        fun fromJson(json: JSONObject): Chat {
            return Chat(
                id = json.getString("id"),
                name = json.optString("name", "Чат"),
                messages = json.getJSONArray("messages"),
                createdAt = json.optString("created_at", utcNow()),
                updatedAt = json.optString("updated_at", utcNow()),
                lastError = json.optJSONObject("last_error")
            )
        }
    }
}

class ChatDatabase(context: Context) : SQLiteOpenHelper(
    context,
    "chat_history.sqlite3",
    null,
    1
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE chats (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ) {
        throw IllegalStateException(
            "Не поддерживается обновление базы: $oldVersion → $newVersion"
        )
    }

    fun loadChats(): MutableList<Chat> {
        val result = mutableListOf<Chat>()

        readableDatabase.query(
            "chats",
            arrayOf("payload"),
            null,
            null,
            null,
            null,
            "rowid ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    Chat.fromJson(
                        JSONObject(cursor.getString(0))
                    )
                )
            }
        }

        return result
    }

    fun save(chat: Chat) {
        chat.updatedAt = utcNow()

        val values = ContentValues().apply {
            put("id", chat.id)
            put("payload", chat.toJson().toString())
        }

        val result = writableDatabase.insertWithOnConflict(
            "chats",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )

        check(result != -1L) {
            "Не удалось сохранить чат"
        }
    }

    fun delete(chatId: String) {
        writableDatabase.delete(
            "chats",
            "id = ?",
            arrayOf(chatId)
        )
    }
}
