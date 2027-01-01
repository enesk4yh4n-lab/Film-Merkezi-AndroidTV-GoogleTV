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
    context.applicationContext, name, null, 4
) {
    private val bodies = File(directory, "$name-bodies")
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entry(owner TEXT NOT NULL, position INTEGER NOT NULL,
            stable TEXT NOT NULL, name TEXT NOT NULL, searchable TEXT NOT NULL, category TEXT NOT NULL,
            guide TEXT NOT NULL, logo TEXT NOT NULL, url TEXT NOT NULL, event INTEGER NOT NULL,
            channel_key TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'LIVE', request_headers TEXT NOT NULL DEFAULT '{}', movie_key TEXT NOT NULL DEFAULT '', PRIMARY KEY(owner,position))""")
        db.execSQL("CREATE INDEX entry_group ON entry(owner,category,position)")
        db.execSQL("CREATE INDEX entry_movie ON entry(movie_key,owner,position)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if(oldVersion<2) db.execSQL("ALTER TABLE entry ADD COLUMN kind TEXT NOT NULL DEFAULT 'LIVE'")
        if(oldVersion<3) db.execSQL("ALTER TABLE entry ADD COLUMN request_headers TEXT NOT NULL DEFAULT '{}'")
        if(oldVersion<4) {
            db.execSQL("ALTER TABLE entry ADD COLUMN movie_key TEXT NOT NULL DEFAULT ''")
            db.compileStatement("UPDATE entry SET movie_key=? WHERE owner=? AND position=?").use { update ->
                db.rawQuery("SELECT owner,position,name FROM entry WHERE kind='VOD'",null).use { rows ->
                    while(rows.moveToNext()) {
                        update.bindString(1,IptvMovieIdentity.movie(rows.getString(2))?.key.orEmpty())
                        update.bindString(2,rows.getString(0));update.bindLong(3,rows.getLong(1));update.executeUpdateDelete()
                    }
                }
            }
            db.execSQL("CREATE INDEX entry_movie ON entry(movie_key,owner,position)")
        }
    }
    override fun onOpen(db:SQLiteDatabase) {
        super.onOpen(db)
        if(!db.isReadOnly)db.execSQL("CREATE INDEX IF NOT EXISTS entry_source ON entry(stable,owner)")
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
        progress: (Int) -> Unit = {}, bytesRead: (Long) -> Unit = {}, base:okhttp3.HttpUrl?=null, check: () -> Unit): Imported {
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
                    db.compileStatement("INSERT INTO entry(owner,position,stable,name,searchable,category,guide,logo,url,event,channel_key,kind,request_headers,movie_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { statement ->
                        guide = UserIptvParser.scan(PlaylistStream.lines(source,
                            if (trusted) PlaylistStream.cacheLimit else PlaylistStream.fileLimit, bytesRead = bytesRead, check = check),
                            list.id, list.name, base=base, check = check, forcedKind = list.importKind, header = ::append) { row, location, normalized ->
                            val hash = UpdateProtocol.sha(location.toByteArray(Charsets.UTF_8))
                            seen.bindLong(1, count.toLong()); seen.bindString(2, row.id); seen.bindString(3, hash)
                            if (seen.executeInsert() != -1L) {
                                if (count >= PlaylistStream.recordLimit) throw PlaylistImportLimit(PlaylistImportLimit.Kind.RECORDS)
                                listOf(key, count.toString(), row.id, row.name, TextKey.fold(row.name), row.group,
                                    row.tvgId, row.logo, row.url, if (row.event) "1" else "0",
                                    LiveChannels.channelNameKey(row.name), row.mediaKind.name,
                                    org.json.JSONObject(row.requestHeaders).toString(),IptvMovieIdentity.key(row)).forEachIndexed { index, value ->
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
                db.compileStatement("INSERT INTO entry(owner,position,stable,name,searchable,category,guide,logo,url,event,channel_key,kind,request_headers,movie_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { statement ->
                    parsed.channels.forEachIndexed { position, row ->
                        check()
                        listOf(key, position.toString(), row.id, row.name, TextKey.fold(row.name), row.group,
                            row.tvgId, row.logo, row.url, if (row.event) "1" else "0",
                            LiveChannels.channelNameKey(row.name),row.mediaKind.name,org.json.JSONObject(row.requestHeaders).toString(),IptvMovieIdentity.key(row)).forEachIndexed { index, value ->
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
    private val movieColumns="stable,name,category,url,guide,logo,event,channel_key,owner,request_headers,movie_key,searchable"
    private fun movieRow(cursor:android.database.Cursor,lists:Map<String,IptvList>):LiveChannel {
        val list=lists.getValue(cursor.getString(8))
        val headers=org.json.JSONObject(cursor.getString(9))
        return LiveChannel(cursor.getString(0),cursor.getString(1),cursor.getString(2),cursor.getString(3),false,
            tvgId=cursor.getString(4),logo=cursor.getString(5),event=cursor.getInt(6)!=0,listId=list.id,
            source=list.name,publicOnly=list.publicOnly,mediaKind=IptvMediaKind.VOD,
            requestHeaders=headers.keys().asSequence().associateWith{headers.getString(it)},movieKey=cursor.getString(10))
    }

    /** LIMIT counts films, not sources. Only representative rows enter the UI heap. */
    fun movies(lists:List<IptvList>,group:String?,terms:List<String>,allowed:Set<String>?,hidden:Set<String>,
        favourites:Set<String>,limit:Int,alphabetical:Boolean,check:()->Unit={}):List<LiveChannel> {
        if(lists.isEmpty()||allowed?.isEmpty()==true)return emptyList()
        val byKey=lists.associateBy(IptvList::playlistCacheKey)
        val owners=byKey.keys.toList();val placeholders=owners.joinToString(","){"?"}
        val foldedTerms=terms.map(TextKey::fold)
        val result=ArrayList<LiveChannel>()
        fun appendMovie(identityKey:String) {
            check()
            val known=!identityKey.contains(':')
            val selection=if(known)"movie_key=? AND owner IN ($placeholders) AND kind='VOD'"
                else "owner=? AND position=? AND owner IN ($placeholders) AND kind='VOD'"
            val arguments=(if(known)listOf(identityKey)else listOf(identityKey.substringBeforeLast(':'),identityKey.substringAfterLast(':')))+owners
            var primary:LiveChannel?=null;var favourite:LiveChannel?=null;var count=0
            readableDatabase.rawQuery("SELECT $movieColumns FROM entry WHERE $selection ORDER BY owner,position",arguments.toTypedArray()).use { rows ->
                while(rows.moveToNext()) {
                    check()
                    val id=rows.getString(0)
                    if(id in hidden)continue
                    count++
                    if(allowed!=null&&id !in allowed)continue
                    if(primary==null&&(group==null||rows.getString(2)==group)&&foldedTerms.all{rows.getString(11).contains(it)})primary=movieRow(rows,byKey)
                    if(favourite==null&&id in favourites)favourite=movieRow(rows,byKey)
                }
            }
            val row=primary?:return
            if(!known)result.add(row)
            else result.add(row.copy(id=IptvMovieIdentity.display(identityKey),name=IptvMovieIdentity.movie(row.name)?.display?:row.name,
                movieGroup=true,sourceCount=count,variants=listOfNotNull(row,favourite).distinctBy(LiveChannels::sourceKey)))
        }
        if(allowed!=null) {
            // Visit selected source IDs through their index; favourites must not scan the whole catalogue.
            data class Candidate(val key:String,val order:String,val title:String)
            val candidates=linkedMapOf<String,Candidate>()
            allowed.asSequence().chunked(400).forEach { ids ->
                check()
                val sql="SELECT owner,position,movie_key,searchable FROM entry WHERE kind='VOD' AND owner IN ($placeholders) AND stable IN ("+ids.joinToString(","){"?"}+")"
                readableDatabase.rawQuery(sql,(owners+ids).toTypedArray()).use { rows ->
                    while(rows.moveToNext()) {
                        val owner=rows.getString(0);val position=rows.getInt(1)
                        val key=rows.getString(2).ifEmpty{"$owner:$position"}
                        val candidate=Candidate(key,owner+position.toString().padStart(8,'0'),rows.getString(3))
                        val old=candidates[key]
                        candidates[key]=if(old==null)candidate else Candidate(key,minOf(old.order,candidate.order),minOf(old.title,candidate.title))
                    }
                }
            }
            val ordered=if(alphabetical)candidates.values.sortedWith(compareBy<Candidate>{it.title}.thenBy{it.order}) else candidates.values.sortedBy{it.order}
            for(candidate in ordered){if(result.size>=limit)break;appendMovie(candidate.key)}
            return result
        }
        val where=mutableListOf("owner IN ($placeholders)","kind='VOD'");val args=owners.toMutableList()
        if(group!=null){where.add("category=?");args.add(group)}
        foldedTerms.forEach{where.add("instr(searchable,?)>0");args.add(it)}
        val identity="CASE WHEN movie_key='' THEN owner||':'||position ELSE movie_key END"
        val sql="SELECT $identity AS identity,MIN(owner||printf('%08d',position)) AS original_order,MIN(searchable) AS title_order FROM entry WHERE "+
            where.joinToString(" AND ")+" GROUP BY identity ORDER BY "+(if(alphabetical)"title_order,original_order" else "original_order")+" LIMIT 400 OFFSET ?"
        var offset=0
        while(result.size<limit) {
            check();var visited=0
            readableDatabase.rawQuery(sql,(args+offset.toString()).toTypedArray()).use { films ->
                while(result.size<limit&&films.moveToNext()){visited++;appendMovie(films.getString(0))}
            }
            if(visited<400)break
            offset+=visited
        }
        return result
    }

    fun movieCount(lists:List<IptvList>):Int {
        if(lists.isEmpty())return 0
        return readableDatabase.rawQuery("SELECT COUNT(DISTINCT CASE WHEN movie_key='' THEN owner||':'||position ELSE movie_key END) FROM entry WHERE kind='VOD' AND owner IN ("+
            lists.joinToString(","){"?"}+")",lists.map{it.playlistCacheKey}.toTypedArray()).use{it.moveToFirst();it.getInt(0)}
    }

    fun movieSources(lists:List<IptvList>,movieKey:String,hidden:Set<String>,check:()->Unit={}):List<LiveChannel> {
        if(lists.isEmpty()||movieKey.isEmpty())return emptyList()
        val byKey=lists.associateBy(IptvList::playlistCacheKey)
        val owners=byKey.keys.toList()
        return readableDatabase.rawQuery("SELECT $movieColumns FROM entry WHERE movie_key=? AND kind='VOD' AND owner IN ("+
            owners.joinToString(","){"?"}+") ORDER BY owner,position",(listOf(movieKey)+owners).toTypedArray()).use { rows ->
            buildList {while(rows.moveToNext()){check();if(rows.getString(0) !in hidden)add(movieRow(rows,byKey))}}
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
