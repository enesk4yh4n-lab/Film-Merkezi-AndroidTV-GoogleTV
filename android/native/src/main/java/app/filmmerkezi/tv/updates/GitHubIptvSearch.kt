package app.filmmerkezi.tv.updates

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

internal data class GitHubIptvResult(val repository: String, val path: String, val address: HttpUrl,
    val channelCount: Int, val matches: List<String>)

internal data class GitHubIptvResults(
    val rows: List<GitHubIptvResult>,
    val partial: Boolean,
    val nextPage: Int? = null
)

internal class GitHubIptvSearch(private val read: suspend (HttpUrl, Int) -> String = { url, limit ->
    UserIptvNetwork.fetchBytes(url, limit, UserIptvNetwork.publicClient, 7).first.toString(Charsets.UTF_8)
}) {
    private data class File(val repository: String, val branch: String, val path: String, val aliases: String = "")
    private val api = "https://api.github.com/".toHttpUrl()
    private val raw = "https://raw.githubusercontent.com/".toHttpUrl()
    private val repositoryName = Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")
    private val extensions = Regex("""\.m3u8?$""", RegexOption.IGNORE_CASE)
    private val accents = Regex("\\p{M}+")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val slots = Semaphore(3)
    private val cache = LinkedHashMap<Pair<String, Int>, Pair<Long, GitHubIptvResults>>(8, 0.75f, true)

    suspend fun search(query: String): List<GitHubIptvResult> = discover(query).rows

    suspend fun discover(query: String, force: Boolean = false, page: Int = 1): GitHubIptvResults = coroutineScope {
        require(query.length <= 80)
        val terms = words(query).split(' ').filter(String::isNotBlank)
        require(query.isBlank() || terms.isNotEmpty())
        val key = terms.joinToString(" ")
        val repositoriesPerPage = 5
        require(page in 1..200 && (page == 1 || key.isEmpty()))
        val cacheKey = key to page
        if (!force) synchronized(cache) {
            cache[cacheKey]?.takeIf { System.nanoTime() - it.first < 120_000_000_000L }
        }?.let { return@coroutineScope it.second }
        fun score(value: String): Int {
            if (key.isEmpty()) return 0
            val text = words(value)
            return when {
                text == key -> 3
                " $key " in " $text " -> 2
                terms.all { it in text } -> 1
                else -> 0
            }
        }
        val seeded = if (page > 1) emptyList() else listOf(File("iptv-org/iptv", "master", "streams/tr.m3u", "Türkiye Turkey Türkçe Turkish TR"),
            File("Free-TV/IPTV", "master", "playlists/playlist_turkey.m3u8", "Türkiye Turkey Türkçe Turkish TR"),
            File("Free-TV/IPTV", "master", "playlists/playlist_usa.m3u8", "United States ABD"))
        val queries = if (key.isEmpty()) listOf("iptv") else listOf("iptv $key", "iptv")
        val listings = queries.map { searchWords -> async {
            val listing = api.newBuilder().addPathSegments("search/repositories")
                .addQueryParameter("q", "$searchWords in:name,description,readme fork:false")
                .addQueryParameter("per_page", (if (key.isEmpty()) repositoriesPerPage else 6).toString())
                .addQueryParameter("page", page.toString()).build()
            slots.withPermit { attempt { JSONObject(read(listing, 256 * 1024)) } }
        } }.awaitAll()
        val repositories = listings.map { it?.optJSONArray("items") }
        val repositoryRows = repositories.map { entries -> (0 until (entries?.length() ?: 0)).mapNotNull { index ->
            val item = entries?.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("full_name")
            val branch = item.optString("default_branch")
            if (!repositoryName.matches(name) || name.split('/').any { it in setOf(".", "..") } ||
                item.optBoolean("private") || item.optBoolean("disabled") || branch.isBlank()) return@mapNotNull null
            name to branch
        } }
        // A channel name can be present in a playlist without appearing in the repository description.
        val selectedRepos = (repositoryRows.first().take(if (key.isEmpty()) repositoriesPerPage else 3) +
            repositoryRows.getOrNull(1).orEmpty()).distinctBy { it.first.lowercase(Locale.ROOT) }.take(repositoriesPerPage)
        val inventories = selectedRepos.map { (name, branch) ->
            async {
                val tree = api.newBuilder().addPathSegments("repos/$name/git/trees").addPathSegment(branch)
                    .addQueryParameter("recursive", "1").build()
                slots.withPermit {
                    attempt {
                        val response = JSONObject(read(tree, 768 * 1024))
                        val entries = response.getJSONArray("tree")
                        val files = (0 until entries.length()).mapNotNull { index ->
                            val item = entries.optJSONObject(index) ?: return@mapNotNull null
                            val path = item.optString("path")
                            if (item.optString("type") != "blob" || path.length > 300 ||
                                path.split('/').any { it.isBlank() || it in setOf(".", "..") } ||
                                !extensions.containsMatchIn(path) || item.optInt("size", 0) !in 1..UserIptvParser.playlistLimit)
                                null
                            else File(name, branch, path)
                        }.sortedWith(compareByDescending<File> { score(it.path) }
                            .thenByDescending { score("${it.repository} ${it.path}") }
                            .thenBy { it.path.count { character -> character == '/' } })
                            .take(6)
                        files to response.optBoolean("truncated")
                    }
                }
            }
        }.awaitAll()
        val discovered = inventories.filterNotNull().map { it.first }
        fun File.identity() = "${repository.lowercase(Locale.ROOT)}/$path"
        val candidates = (seeded + discovered.flatMap { it.take(3) }).distinctBy { it.identity() }
            .sortedByDescending { score("${it.repository} ${it.path} ${it.aliases}") }.take(if (page == 1) 12 else 15)
        suspend fun download(files: List<File>) = files.map { file ->
            async {
                val address = raw.newBuilder().addPathSegments(file.repository).addPathSegments(file.branch)
                    .apply { file.path.split('/').forEach(::addPathSegment) }.build()
                slots.withPermit {
                    val body = attempt { read(address, UserIptvParser.playlistLimit) } ?: return@withPermit null
                    val job = currentCoroutineContext()
                    val channels = attempt {
                        UserIptvParser.playlist(body, "github-preview", file.repository, address) { job.ensureActive() }.channels
                    }.orEmpty()
                    val names = if (key.isEmpty()) emptyList() else channels.mapNotNull { channel ->
                        val rank = maxOf(score(channel.name), if (score("${channel.name} ${channel.tvgId} ${channel.group}") > 0) 1 else 0)
                        if (rank == 0) null else channel.name to rank
                    }.sortedByDescending { it.second }.distinctBy { it.first }.take(4)
                    val metadataRank = score("${file.repository} ${file.path} ${file.aliases}")
                    val rank = names.firstOrNull()?.second?.plus(3) ?: metadataRank
                    val result = if (channels.isEmpty() || key.isNotEmpty() && rank == 0) null
                        else GitHubIptvResult(file.repository, file.path, address, channels.size, names.map { it.first }) to rank
                    listOfNotNull(result)
                }
            }
        }.awaitAll()
        val first = download(candidates)
        val checked = candidates.mapTo(HashSet()) { it.identity() }
        val matchesPerRepo = first.filterNotNull().flatten().groupingBy { it.first.repository.lowercase(Locale.ROOT) }.eachCount()
        // Try three more files only in repositories that returned few usable results.
        val fallback = discovered.filter { files ->
            val repository = files.firstOrNull()?.repository?.lowercase(Locale.ROOT)
            repository != null && matchesPerRepo.getOrDefault(repository, 0) < 2
        }.flatMap { files -> files.filterNot { it.identity() in checked }.take(3) }
            .distinctBy { it.identity() }.take(6)
        val downloads = first + download(fallback)
        val incomplete = repositories.any { it == null } || listings.any { it?.optBoolean("incomplete_results") == true } ||
            inventories.any { it == null || it.second } || downloads.any { it == null }
        val nextPage = when {
            key.isNotEmpty() -> null
            page > 1 && repositories.first() == null -> page
            page * repositoriesPerPage < (listings.first()?.optInt("total_count") ?: 0).coerceAtMost(1000) &&
                (repositories.first()?.length() ?: 0) > 0 -> page + 1
            else -> null
        }
        val results = GitHubIptvResults(downloads.filterNotNull().flatten().sortedByDescending { it.second }.map { it.first },
            incomplete, nextPage)
        if (results.rows.isNotEmpty() || !incomplete) synchronized(cache) {
            cache[cacheKey] = System.nanoTime() to results
            if (cache.size > 8) cache.remove(cache.keys.first())
        }
        results
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    private fun words(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace('ı', 'i').replace(accents, "").replace(separators, " ").trim()
}
