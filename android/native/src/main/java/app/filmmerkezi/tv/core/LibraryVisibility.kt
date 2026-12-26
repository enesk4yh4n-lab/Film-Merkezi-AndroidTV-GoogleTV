package app.filmmerkezi.tv.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabaseCorruptException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class LibraryView { CONTINUE, HISTORY }
data class LibraryRemoval(val view: LibraryView, val at: Long, val previous: Map<String, Long?>)
data class LibraryVisibility(val hidden: Map<LibraryView, Map<String, Long>> = emptyMap()) {
    fun visible(record: LibraryRecord, view: LibraryView): Boolean {
        val values = hidden[view].orEmpty()
        val at = keys(record.card).maxOfOrNull { values[it] ?: 0 } ?: 0
        return at == 0L || record.playbackUpdatedAt > at
    }
    companion object {
        fun keys(card: Card) = setOf(ContentIdentity.key(card), SeriesIdentity.sourceKey(card))
    }
}

/** Presentation tombstones only. Progress, saved items and manual episode marks are untouched. */
class LibraryVisibilityStore(context: Context, name: String = "film-library-visibility.db") : AutoCloseable {
    private val lock = Mutex()
    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, 1,DatabaseErrorHandler {
        throw SQLiteDatabaseCorruptException("Kütüphane görünümü okunamadı; özgün kayıt korundu")
    }) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE visibility(scope TEXT NOT NULL, source TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(scope,source))")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported visibility version")
    }
    private suspend fun <T> io(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { block(helper.writableDatabase) }
    }
    suspend fun snapshot(): LibraryVisibility = io { db ->
        val result = mutableMapOf<LibraryView, MutableMap<String, Long>>()
        db.rawQuery("SELECT scope,source,at FROM visibility", null).use { cursor ->
            while (cursor.moveToNext()) {
                val view = LibraryView.valueOf(cursor.getString(0))
                result.getOrPut(view) { mutableMapOf() }[cursor.getString(1)] = cursor.getLong(2)
            }
        }
        LibraryVisibility(result)
    }
    suspend fun hide(view: LibraryView, cards: List<Card>, latestPlayback: Long): LibraryRemoval = io { db ->
        var at = maxOf(System.currentTimeMillis(), latestPlayback)
        val previous = linkedMapOf<String, Long?>()
        db.beginTransaction()
        try {
            val keys = cards.flatMap { LibraryVisibility.keys(it) }.distinct()
            for (key in keys) {
                val args = arrayOf(view.name, key)
                previous[key] = db.rawQuery("SELECT at FROM visibility WHERE scope=? AND source=?", args).use {
                    if (it.moveToFirst()) it.getLong(0) else null
                }
            }
            at = maxOf(at, (previous.values.filterNotNull().maxOrNull() ?: 0) + 1)
            for (key in keys) {
                db.insertWithOnConflict("visibility", null, ContentValues().apply {
                    put("scope", view.name); put("source", key); put("at", at)
                },SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        LibraryRemoval(view, at, previous)
    }
    suspend fun undo(removal: LibraryRemoval) = io { db ->
        db.beginTransaction()
        try {
            for ((key, previous) in removal.previous) {
                val args = arrayOf(removal.view.name, key, removal.at.toString())
                if (previous == null) db.delete("visibility", "scope=? AND source=? AND at=?", args)
                else db.update("visibility", ContentValues().apply { put("at", previous) },
                    "scope=? AND source=? AND at=?", args)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    override fun close() = helper.close()
}
