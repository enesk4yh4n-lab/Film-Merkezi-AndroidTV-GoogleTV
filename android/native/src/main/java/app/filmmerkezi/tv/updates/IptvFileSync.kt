package app.filmmerkezi.tv.updates

internal enum class IptvSyncPhase { READING, INDEXING, GUIDE, SAVING, COMPLETE, FAILED, CANCELLED }
internal data class IptvFileSync(
    val listId: String, val name: String, val phase: IptvSyncPhase = IptvSyncPhase.READING,
    val records: Int = 0, val bytes: Long = 0, val totalBytes: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val running get() = phase in setOf(IptvSyncPhase.READING, IptvSyncPhase.INDEXING, IptvSyncPhase.GUIDE, IptvSyncPhase.SAVING)
    val percent: Int? get() = if (phase == IptvSyncPhase.COMPLETE) 100
        else totalBytes?.takeIf { it > 0 }?.let { (bytes.coerceAtLeast(0).coerceAtMost(it) * 100 / it).toInt().coerceAtMost(99) }
}
