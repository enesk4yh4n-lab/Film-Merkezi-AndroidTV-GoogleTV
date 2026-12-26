package app.filmmerkezi.tv.updates

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class XtreamAccount(val username: String, val password: String, val category: String = "",
    val transportStream: Boolean = false, val categoryId: String = "") {
    init {
        require(username.length in 1..120 && password.length in 1..160)
        require(category.length <= 80 && category.none(Char::isISOControl))
        require(categoryId.isEmpty() || categoryId.matches(Regex("(?:(?:vod|series):)?[0-9]{1,18}")))
        require(listOf(username, password).all { it !in setOf(".", "..") && it.none(Char::isISOControl) })
    }

    override fun equals(other: Any?) = other is XtreamAccount && username == other.username &&
        password == other.password && category == other.category && transportStream == other.transportStream &&
        categoryId == other.categoryId
    override fun hashCode() = listOf(username, password, category, transportStream, categoryId).hashCode()

    fun endpoint(base: HttpUrl, script: String, action: String? = null): HttpUrl = base.newBuilder()
        .addPathSegment(script).addQueryParameter("username", username).addQueryParameter("password", password)
        .apply { if (action != null) addQueryParameter("action", action) }.build()
}

internal object XtreamIptv {
    fun categoryKind(id:String)=when(id.substringBefore(':',"")){"vod"->IptvMediaKind.VOD;"series"->IptvMediaKind.SERIES;else->IptvMediaKind.LIVE}
    fun categoryNumber(id:String)=id.substringAfter(':',id).also{require(it.matches(Regex("[0-9]{1,18}")))}
    fun categoryKey(kind:IptvMediaKind,id:String)=if(kind==IptvMediaKind.LIVE)id else "${kind.name.lowercase(java.util.Locale.ROOT)}:$id"
    data class Category(val id: String, val name: String)
    data class Login(val transportStream: Boolean, val categories: List<Category>)
    class Rejected : Exception()

    fun server(address: String): HttpUrl? {
        val value = address.trim()
        if (value.isEmpty()) return null
        return UserIptvNetwork.xtreamAddress(if ("://" in value) value else "https://$value")?.takeIf { it.query == null }
            ?.let { if (it.encodedPath.endsWith('/')) it else it.newBuilder().addPathSegment("").build() }
    }

    fun media(base: HttpUrl, account: XtreamAccount, id: String,kind:IptvMediaKind=IptvMediaKind.LIVE,extension:String="mp4"): HttpUrl =
        base.newBuilder().addPathSegment(when(kind){IptvMediaKind.LIVE->"live";IptvMediaKind.VOD->"movie";IptvMediaKind.SERIES->"series"})
            .addPathSegment(account.username).addPathSegment(account.password)
            .addPathSegment("$id.${if(kind==IptvMediaKind.LIVE){if(account.transportStream)"ts"else"m3u8"}else extension.also{require(it.matches(Regex("[a-zA-Z0-9]{1,8}")))}}").build()

    suspend fun readCategory(base: HttpUrl, account: XtreamAccount, id: String): List<XtreamChannelCache.Entry> {
        val number=categoryNumber(id)
        val kind=categoryKind(id)
        val action=when(kind){IptvMediaKind.LIVE->"get_live_streams";IptvMediaKind.VOD->"get_vod_streams";IptvMediaKind.SERIES->"get_series"}
        val url = account.endpoint(base, "player_api.php", action).newBuilder()
            .addQueryParameter("category_id", number).build()
        val body = UserIptvNetwork.fetchBytes(url, 3 * 1024 * 1024, UserIptvNetwork.xtreamClient(base, media = false), 12)
            .first.toString(Charsets.UTF_8)
        val rows = JSONArray(body)
        require(rows.length() <= 12_000)
        val seen = HashSet<String>()
        return buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val category = row.optString("category_id")
                if (category.isNotBlank() && category != "null" && category != number) continue
                val stream = row.optString(if(kind==IptvMediaKind.SERIES)"series_id"else"stream_id")
                val name = row.optString("name").takeUnless { it == "null" }.orEmpty()
                    .filterNot(Char::isISOControl).trim().take(160)
                if (!stream.matches(Regex("[0-9]{1,18}")) || name.isBlank() || !seen.add(stream)) continue
                val guide = row.optString("epg_channel_id").takeUnless { it == "null" }.orEmpty()
                    .filterNot(Char::isISOControl).trim().take(160)
                val logo = UserIptvNetwork.publicAddress(row.optString("stream_icon").ifBlank{row.optString("cover")})?.takeUnless {
                    val sensitive = setOf(account.username, account.password)
                    it.pathSegments.any(sensitive::contains) ||
                        it.queryParameterNames.any { name -> it.queryParameterValues(name).any(sensitive::contains) }
                }?.toString().orEmpty()
                val extension=row.optString("container_extension","mp4").takeIf{it.matches(Regex("[a-zA-Z0-9]{1,8}"))}?:"mp4"
                add(XtreamChannelCache.Entry(stream, name, guide, logo,extension))
            }
        }.also { require(rows.length() == 0 || it.isNotEmpty()) }
    }

    suspend fun login(base: HttpUrl, account: XtreamAccount): Login {
        val client = UserIptvNetwork.xtreamClient(base, media = false)
        suspend fun read(action: String?, limit: Int): String =
            UserIptvNetwork.fetchBytes(account.endpoint(base, "player_api.php", action), limit, client, 12)
                .first.toString(Charsets.UTF_8)
        val info = JSONObject(read(null, 128 * 1024)).optJSONObject("user_info") ?: throw Rejected()
        if (info.optInt("auth") != 1 || info.optString("status").lowercase(java.util.Locale.ROOT) in
            setOf("expired", "disabled", "banned")) throw Rejected()
        val format = info.optJSONArray("allowed_output_formats")
        val outputs = (0 until (format?.length() ?: 0)).map { format!!.optString(it).lowercase(java.util.Locale.ROOT) }
        val categories = IptvMediaKind.entries.flatMap { kind -> try {
            val action=when(kind){IptvMediaKind.LIVE->"get_live_categories";IptvMediaKind.VOD->"get_vod_categories";IptvMediaKind.SERIES->"get_series_categories"}
            val rows = JSONArray(read(action, 512 * 1024))
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val id = row.optString("category_id")
                val name = row.optString("category_name").filterNot(Char::isISOControl).trim().take(80)
                if (id.matches(Regex("[0-9]{1,18}")) && name.isNotBlank()) Category(categoryKey(kind,id), name) else null
            }.distinctBy { it.id }.take(1000)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() } }
        return Login("ts" in outputs && "m3u8" !in outputs && "hls" !in outputs, categories)
    }
    data class SeriesEpisode(val id:String,val title:String,val season:Int?,val number:Int?,val extension:String)
    fun parseSeriesEpisodes(body:String):List<SeriesEpisode> {
        val groups=JSONObject(body).getJSONObject("episodes")
        require(groups.length()<=1000)
        val result=mutableListOf<SeriesEpisode>()
        for(season in groups.keys()) {
            val rows=groups.optJSONArray(season)?:continue
            require(result.size+rows.length()<=30_000)
            for(index in 0 until rows.length()) {
                val row=rows.optJSONObject(index)?:continue
                val id=row.optString("id").takeIf{it.matches(Regex("[0-9]{1,18}"))}?:continue
                val number=row.optString("episode_num").toIntOrNull()?.takeIf{it>0}
                val seasonNumber=(row.optString("season").toIntOrNull()?:season.toIntOrNull())?.takeIf{it>=0}
                val extension=row.optString("container_extension","mp4").takeIf{it.matches(Regex("[a-zA-Z0-9]{1,8}"))}?:"mp4"
                result.add(SeriesEpisode(id,row.optString("title").filterNot(Char::isISOControl).take(160),seasonNumber,number,extension))
            }
        }
        return result.distinctBy{it.id}.sortedWith(compareBy<SeriesEpisode>{it.season?:Int.MAX_VALUE}.thenBy{it.number?:Int.MAX_VALUE}.thenBy{it.id})
    }
    suspend fun seriesEpisodes(base:HttpUrl,account:XtreamAccount,id:String):List<SeriesEpisode> {
        require(id.matches(Regex("[0-9]{1,18}")))
        val url=account.endpoint(base,"player_api.php","get_series_info").newBuilder().addQueryParameter("series_id",id).build()
        val body=UserIptvNetwork.fetchBytes(url,3*1024*1024,UserIptvNetwork.xtreamClient(base,media=false),12).first.toString(Charsets.UTF_8)
        return parseSeriesEpisodes(body)
    }

    suspend fun playlist(base: HttpUrl, account: XtreamAccount, fetch: (suspend (HttpUrl) -> JSONArray)? = null): String =
        coroutineScope {
        val client = if (fetch == null) UserIptvNetwork.xtreamClient(base, media = false) else null
        val read: suspend (HttpUrl) -> JSONArray = fetch ?: { url ->
            val bytes = UserIptvNetwork.fetchBytes(url, 2 * 1024 * 1024, requireNotNull(client), 15).first
            JSONArray(bytes.toString(Charsets.UTF_8))
        }
        suspend fun load(action: String, category: String? = null): JSONArray {
            val endpoint = account.endpoint(base, "player_api.php", action)
            return read(if (category == null) endpoint else endpoint.newBuilder().addQueryParameter("category_id", category).build())
        }
        if (account.categoryId.isNotEmpty()) {
            val selected = JSONArray().put(JSONObject().put("category_id", account.categoryId)
                .put("category_name", account.category))
            val rows = load("get_live_streams", account.categoryId)
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                if (row.optString("category_id").isBlank() || row.isNull("category_id")) row.put("category_id", account.categoryId)
            }
            return@coroutineScope render(base, account, selected, rows)
        }
        val groups = async {
            try { load("get_live_categories") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (account.category.isNotBlank()) throw e else JSONArray() }
        }
        val channels = if (account.category.isBlank()) load("get_live_streams") else {
            val available = groups.await()
            val selected = (0 until available.length()).mapNotNull { index ->
                val group = available.optJSONObject(index) ?: return@mapNotNull null
                group.optString("category_id").takeIf {
                    it.matches(Regex("[0-9]{1,18}")) && group.optString("category_name").contains(account.category, ignoreCase = true)
                }
            }.distinct()
            require(selected.size in 1..8)
            JSONArray().also { result ->
                for (id in selected) {
                    val rows = load("get_live_streams", id)
                    require(result.length() + rows.length() <= 30000)
                    for (index in 0 until rows.length()) {
                        val row = rows.optJSONObject(index) ?: continue
                        if (row.optString("category_id").isNullOrBlank() || row.isNull("category_id")) row.put("category_id", id)
                        result.put(row)
                    }
                }
            }
        }
        render(base, account, groups.await(), channels)
    }

    internal fun render(base: HttpUrl, account: XtreamAccount, groups: JSONArray, channels: JSONArray): String {
        require(groups.length() <= 10000 && channels.length() <= 30000)
        fun clean(value: String, max: Int) = value.filterNot { it.isISOControl() || it == '"' }.trim().take(max)
        fun value(row: org.json.JSONObject, name: String) = row.optString(name).takeUnless { it == "null" }.orEmpty()
        val categories = (0 until groups.length()).mapNotNull { index ->
            groups.optJSONObject(index)?.let { value(it, "category_id") to clean(value(it, "category_name"), 80) }
        }.toMap()
        val output = StringBuilder("#EXTM3U\n")
        val ids = HashSet<String>()
        for (index in 0 until channels.length()) {
            val row = channels.optJSONObject(index) ?: continue
            val id = value(row, "stream_id")
            val name = clean(value(row, "name"), 160)
            val categoryId = value(row, "category_id")
            if (account.categoryId.isNotEmpty() && account.categoryId != categoryId) continue
            val group = categories[categoryId].orEmpty()
            if (account.categoryId.isEmpty() && account.category.isNotEmpty() &&
                !group.contains(account.category, ignoreCase = true)) continue
            if (!id.matches(Regex("[0-9]{1,18}")) || name.isEmpty() || !ids.add(id)) continue
            val logo = UserIptvNetwork.publicAddress(value(row, "stream_icon"))?.toString().orEmpty()
            val guideId = clean(value(row, "epg_channel_id"), 160)
            val address = media(base, account, id)
            val entry = "#EXTINF:-1 tvg-id=\"$guideId\" group-title=\"$group\" tvg-logo=\"$logo\",$name\n$address\n"
            require(ids.size <= 3000 && output.length + entry.length <= UserIptvParser.playlistLimit)
            output.append(entry)
        }
        return output.toString()
    }
}

/** The cached M3U contains account credentials in media URLs. Seal the entire record. */
internal object XtreamRecordCipher {
    private const val alias = "film-merkezi-iptv-credentials"
    private const val algorithm = "AES/GCM/NoPadding"
    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun seal(id: String, plain: String): String = Cipher.getInstance(algorithm).run {
        init(Cipher.ENCRYPT_MODE, key(true))
        updateAAD(id.toByteArray())
        check(iv.size == 12)
        Base64.encodeToString(iv + doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun open(id: String, sealed: String): String = Cipher.getInstance(algorithm).run {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        require(bytes.size >= 28)
        init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        updateAAD(id.toByteArray())
        doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }
}
