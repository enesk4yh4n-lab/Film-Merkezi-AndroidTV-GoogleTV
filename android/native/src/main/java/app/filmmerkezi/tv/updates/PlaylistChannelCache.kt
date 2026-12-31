package app.filmmerkezi.tv.updates

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.AtomicFile
import app.filmmerkezi.tv.core.TextKey
import java.io.File
import java.io.InputStream

/** Immutable generations: publish the generation in user-iptv.json only after both writes succeed. */
internal class PlaylistChannelCache(context: Context, directory: File, name: String) : SQLiteOpenHelper(
    context.applicationContext, name, null, 3
) {
    private val bodies = File(directory, "$name-bodies")
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entry(owner TEXT NOT NULL, position INTEGER NOT NULL,
            stable TEXT NOT NULL, name TEXT NOT NULL, searchable TEXT NOT NULL, category TEXT NOT NULL,
            guide TEXT NOT NULL, logo TEXT NOT NULL, url TEXT NOT NULL, event INTEGER NOT NULL,
            channel_key TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'LIVE', request_headers TEXT NOT NULL DEFAULT '{}', PRIMARY KEY(owner,position))""")
        db.execSQL("CREATE INDEX entry_group ON entry(owner,category,position)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if(oldVersion<2) db.execSQL("ALTER TABLE entry ADD COLUMN kind TEXT NOT NULL DEFAULT 'LIVE'")
        if(oldVersion<3) db.execSQL("ALTER TABLE entry ADD COLUMN request_headers TEXT NOT NULL DEFAULT '{}'")
    }
    private fun body(key: String): AtomicFile {
        require(key.matches(Regex("[a-f0-9-]{36}")))
        check(bodies.isDirectory || bodies.mkdirs())
        return AtomicFile(File(bodies, "$key.m3u"))
    }
    fun read(key: String): String = body(key).openRead().use {
        UserIptvNetwork.read(it, UserIptvParser.normalizedLimit).toString(Charsets.UTF_8)
    }
    fun open(key: String): InputStream = body(key).openRead()
    fun size(key: String): Long = body(key).baseFile.length()

    data class Imported(val guide: String, val count: Int)

    /** The temporary identity table and new generation share one transaction: cancel/failure rolls both back. */
    fun writeStreaming(key: String, list: IptvList, source: InputStream, trusted: Boolean = false,
        progress: (Int) -> Unit = {}, bytesRead: (Long) -> Unit = {}, check: () -> Unit): Imported {
        val target = body(key)
        val raw = target.startWrite()
        val output = raw.buffered(32 * 1024)
        var bytes = 0L
        var count = 0
        fun append(text: String) {
            val data = text.toByteArray(Charsets.UTF_8)
            bytes += data.size
            if (bytes > PlaylistStream.cacheLimit) throw PlaylistImportLimit(PlaylistImportLimit.Kind.BYTES)
            output.write(data)
        }
        var finished = false
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                // This ordinary table lives only inside this transaction. SQLite can keep its pages on disk.
                db.execSQL("""CREATE TABLE playlist_import_identity(position INTEGER PRIMARY KEY,
                    stable TEXT NOT NULL, location TEXT NOT NULL, UNIQUE(stable,location))""")
                var guide = ""
                db.compileStatement("INSERT OR IGNORE INTO playlist_import_identity(position,stable,location) VALUES(?,?,?)").use { seen ->
                    db.compileStatement("INSERT INTO entry(owner,position,stable,name,searchable,category,guide,logo,url,event,channel_key,kind,request_headers) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)").use { statement ->
                        guide = UserIptvParser.scan(PlaylistStream.lines(source,
                            if (trusted) PlaylistStream.cacheLimit else PlaylistStream.fileLimit, bytesRead = bytesRead, check = check),
                            list.id, list.name, check = check, forcedKind = list.importKind, header = ::append) { row, location, normalized ->
                            val hash = UpdateProtocol.sha(location.toByteArray(Charsets.UTF_8))
                            seen.bindLong(1, count.toLong()); seen.bindString(2, row.id); seen.bindString(3, hash)
                            if (seen.executeInsert() != -1L) {
                                if (count >= PlaylistStream.recordLimit) throw PlaylistImportLimit(PlaylistImportLimit.Kind.RECORDS)
                                listOf(key, count.toString(), row.id, row.name, TextKey.fold(row.name), row.group,
                                    row.tvgId, row.logo, row.url, if (row.event) "1" else "0",
                                    LiveChannels.channelNameKey(row.name), row.mediaKind.name,
                                    org.json.JSONObject(row.requestHeaders).toString()).forEachIndexed { index, value ->
                                    statement.bindString(index + 1, value)
                                }
                                statement.executeInsert()
                                append(normalized)
                                count++
                                if (count % 1000 == 0) progress(count)
                            }
                        }
                    }
                }
                require(count > 0) { "Empty playlist" }
                check()
                progress(count)
                // Preserve the existing stable-ID rule for same-title streams, including token renewal.
                db.execSQL("""UPDATE entry SET stable=stable || '-' ||
                    (SELECT location FROM playlist_import_identity WHERE position=entry.position)
                    WHERE owner=? AND stable IN (SELECT stable FROM playlist_import_identity
                    GROUP BY stable HAVING COUNT(*)>1)""", arrayOf(key))
                db.execSQL("DROP TABLE playlist_import_identity")
                check()
                output.flush()
                target.finishWrite(raw)
                finished = true
                db.setTransactionSuccessful()
                return Imported(guide, count)
            } finally { db.endTransaction() }
        } catch (e: Exception) {
            if (!finished) target.failWrite(raw)
            runCatching { remove(key) }
            throw e
        }
    }

    fun guideIds(key: String): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT guide FROM entry WHERE owner=? AND guide!=''", arrayOf(key)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    fun count(key: String): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM entry WHERE owner=?",
        arrayOf(key)).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
    fun write(key: String, parsed: UserIptvParser.Parsed, check: () -> Unit) {
        val target = body(key)
        val output = target.startWrite()
        try {
            output.write(parsed.normalized.toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.compileStatement("INSERT INTO entry(owner,position,stable,name,searchable,category,guide,logo,url,event,channel_key,kind,request_headers) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)").use { statement ->
                    parsed.channels.forEachIndexed { position, row ->
                        check()
                        listOf(key, position.toString(), row.id, row.name, TextKey.fold(row.name), row.group,
                            row.tvgId, row.logo, row.url, if (row.event) "1" else "0",
                            LiveChannels.channelNameKey(row.name),row.mediaKind.name,org.json.JSONObject(row.requestHeaders).toString()).forEachIndexed { index, value ->
                            statement.bindString(index + 1, value)
                        }
                        statement.executeInsert()
                    }
                }
                check()
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } catch (e: Exception) {
            remove(key)
            throw e
        }
    }
    fun groups(lists: List<IptvList>,kind:IptvMediaKind): List<Pair<String, String>> = lists.flatMap { list ->
        readableDatabase.rawQuery("SELECT DISTINCT category FROM entry WHERE owner=? AND kind=? ORDER BY category",
            arrayOf(list.playlistCacheKey,kind.name)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0) to list.name) }
        }
    }.distinct()

    fun channels(lists: List<IptvList>, group: String?, terms: List<String>, allowed: Set<String>?,
        hidden: Set<String>, limit: Int, alphabetical: Boolean, allowedChannels: Map<String, Boolean>,
        hiddenChannels: Map<String, Boolean>, eventsOnly: Boolean,mediaKind:IptvMediaKind): List<LiveChannel> {
        if (lists.isEmpty()) return emptyList()
        val byKey = lists.associateBy(IptvList::playlistCacheKey)
        val args = byKey.keys.toMutableList()
        val where = mutableListOf("owner IN (${args.joinToString(",") { "?" }})")
        where.add("kind=?");args.add(mediaKind.name)
        if (group != null) { where.add("category=?"); args.add(group) }
        if (eventsOnly) where.add("event=1")
        for (term in terms) { where.add("instr(searchable,?)>0"); args.add(TextKey.fold(term)) }
        // Cursor pages keep the Java heap bounded, including very large favourite/hidden sets.
        val sql = "SELECT stable,name,category,url,guide,logo,event,channel_key,owner,request_headers FROM entry WHERE " +
            where.joinToString(" AND ") + " ORDER BY " +
            (if (alphabetical) "searchable,owner,position" else "owner,position") + " LIMIT 400 OFFSET ?"
        var offset = 0
        return buildList {
            while (size < limit) {
                var visited = 0
                readableDatabase.rawQuery(sql, (args + offset.toString()).toTypedArray()).use { cursor ->
                    while (size < limit && cursor.moveToNext()) {
                        visited++
                        val id = cursor.getString(0)
                        val event = cursor.getInt(6) != 0
                        val key = cursor.getString(7)
                        val favourite = (if (event || mediaKind != IptvMediaKind.LIVE) null else allowedChannels[key]) ?: (allowed?.contains(id) == true)
                        val excluded = (if (event || mediaKind != IptvMediaKind.LIVE) null else hiddenChannels[key]) ?: (id in hidden)
                        if (excluded || allowed != null && !favourite) continue
                        val list = byKey.getValue(cursor.getString(8))
                        val headerObject=org.json.JSONObject(cursor.getString(9))
                        val headers=headerObject.keys().asSequence().associateWith{headerObject.getString(it)}
                        add(LiveChannel(id, cursor.getString(1), cursor.getString(2), cursor.getString(3), false,
                            tvgId = cursor.getString(4), logo = cursor.getString(5), event = event,
                            listId = list.id, source = list.name, publicOnly = list.publicOnly,mediaKind=mediaKind,requestHeaders=headers))
                    }
                }
                if (visited < 400) break
                offset += visited
            }
        }
    }
    fun identities(key: String): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT stable FROM entry WHERE owner=?", arrayOf(key)
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    fun remove(key: String) {
        writableDatabase.delete("entry", "owner=?", arrayOf(key))
        body(key).delete()
    }
}
