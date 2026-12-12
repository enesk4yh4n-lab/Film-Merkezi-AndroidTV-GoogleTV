package app.filmmerkezi.tv.updates

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.filmmerkezi.tv.core.TextKey

/** Stores only catalogue metadata. Playback URLs are built from the encrypted account on demand. */
internal class XtreamChannelCache(context: Context, databaseName: String) : SQLiteOpenHelper(
    context.applicationContext, databaseName, null, 1
) {
    data class Group(val owner: String, val id: String, val name: String, val updated: Long)
    data class Entry(val id: String, val name: String, val guideId: String, val logo: String)

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE category(
            owner TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, updated INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(owner,id))""")
        db.execSQL("""CREATE TABLE channel(
            owner TEXT NOT NULL, category TEXT NOT NULL, stream TEXT NOT NULL, stable TEXT NOT NULL,
            name TEXT NOT NULL, searchable TEXT NOT NULL, guide TEXT NOT NULL, logo TEXT NOT NULL,
            position INTEGER NOT NULL,
            PRIMARY KEY(owner,category,stream),
            FOREIGN KEY(owner,category) REFERENCES category(owner,id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX channel_search ON channel(owner,searchable,category,stream)")
        db.execSQL("CREATE INDEX channel_identity ON channel(owner,stable)")
        db.execSQL("CREATE INDEX channel_position ON channel(owner,category,position)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun replaceCategories(owner: String, categories: List<XtreamIptv.Category>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val previous = groups(listOf(owner)).associateBy(Group::id)
            for (category in categories) {
                val values = ContentValues().apply { put("title", category.name) }
                if (category.id in previous) {
                    db.update("category", values, "owner=? AND id=?", arrayOf(owner, category.id))
                } else {
                    values.put("owner", owner)
                    values.put("id", category.id)
                    db.insertOrThrow("category", null, values)
                }
            }
            val active = categories.mapTo(HashSet(), XtreamIptv.Category::id)
            previous.keys.filterNot(active::contains).forEach { id ->
                db.delete("category", "owner=? AND id=?", arrayOf(owner, id))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun replaceChannels(group: Group, listId: String, channels: List<Entry>, now: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val args = arrayOf(group.owner, group.id)
            db.delete("channel", "owner=? AND category=?", args)
            db.compileStatement("INSERT INTO channel VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)").use { statement ->
                for ((position, channel) in channels.withIndex()) {
                    statement.bindString(1, group.owner)
                    statement.bindString(2, group.id)
                    statement.bindString(3, channel.id)
                    statement.bindString(4, identity(listId, channel.id))
                    statement.bindString(5, channel.name)
                    statement.bindString(6, TextKey.fold(channel.name))
                    statement.bindString(7, channel.guideId)
                    statement.bindString(8, channel.logo)
                    statement.bindLong(9, position.toLong())
                    statement.executeInsert()
                }
            }
            db.update("category", ContentValues().apply { put("updated", now) }, "owner=? AND id=?", args)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun groups(owners: List<String>): List<Group> {
        if (owners.isEmpty()) return emptyList()
        val marks = owners.joinToString(",") { "?" }
        return readableDatabase.rawQuery("SELECT owner,id,title,updated FROM category WHERE owner IN ($marks) ORDER BY title COLLATE NOCASE,id",
            owners.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Group(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3)))
            }
        }
    }

    fun channels(lists: List<IptvList>, group: String?, terms: List<String>, allowed: Set<String>?,
        hidden: Set<String>, limit: Int, alphabetical: Boolean = false): List<LiveChannel> {
        val byKey = lists.associateBy(IptvList::xtreamCacheKey)
        if (byKey.isEmpty() || allowed?.isEmpty() == true) return emptyList()
        val where = mutableListOf("c.owner IN (${byKey.keys.joinToString(",") { "?" }})")
        val arguments = byKey.keys.toMutableList()
        if (group != null) { where.add("g.title = ?"); arguments.add(group) }
        for (term in terms) { where.add("instr(c.searchable, ?) > 0"); arguments.add(TextKey.fold(term)) }
        if (allowed != null && allowed.size <= 400) {
            where.add("c.stable IN (${allowed.joinToString(",") { "?" }})")
            arguments.addAll(allowed)
        }
        if (hidden.isNotEmpty() && hidden.size <= 400) {
            where.add("c.stable NOT IN (${hidden.joinToString(",") { "?" }})")
            arguments.addAll(hidden)
        }
        val accounts = lists.associateWith { requireNotNull(XtreamIptv.server(it.address)) }
        val order = if (alphabetical) "c.searchable,c.owner,c.category,c.position" else "c.owner,c.category,c.position"
        val sql = """SELECT c.owner,c.stream,c.stable,c.name,c.guide,c.logo,g.title
            FROM channel c JOIN category g ON c.owner=g.owner AND c.category=g.id
            WHERE ${where.joinToString(" AND ")} ORDER BY $order LIMIT ? OFFSET ?"""
        val seen = HashSet<String>()
        val chunk = limit.coerceIn(128, 400)
        var offset = 0
        return buildList {
            while (size < limit) {
                var visited = 0
                readableDatabase.rawQuery(sql, (arguments + listOf(chunk.toString(), offset.toString())).toTypedArray()).use { cursor ->
                    while (size < limit && cursor.moveToNext()) {
                        visited++
                        val stable = cursor.getString(2)
                        if ((allowed != null && stable !in allowed) || stable in hidden || !seen.add(stable)) continue
                        val list = byKey.getValue(cursor.getString(0))
                        val base = accounts.getValue(list)
                        val media = XtreamIptv.media(base, requireNotNull(list.xtream), cursor.getString(1))
                        add(LiveChannel(stable, cursor.getString(3), cursor.getString(6), media.toString(), false,
                            tvgId = cursor.getString(4), logo = cursor.getString(5), listId = list.id, source = list.name,
                            publicOnly = true, xtreamOrigin = base.toString()))
                    }
                }
                if (visited < chunk) break
                offset += visited
            }
        }
    }

    fun identities(owner: String): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT stable FROM channel WHERE owner=?", arrayOf(owner)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    fun remove(owner: String) {
        writableDatabase.delete("category", "owner=?", arrayOf(owner))
    }

    companion object {
        fun identity(listId: String, streamId: String): String =
            UpdateProtocol.sha("$listId/xtream/$streamId".toByteArray())
    }
}
