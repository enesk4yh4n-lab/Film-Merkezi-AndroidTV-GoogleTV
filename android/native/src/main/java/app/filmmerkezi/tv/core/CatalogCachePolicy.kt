package app.filmmerkezi.tv.core

/** One freshness rule for disk pages and Activity-owned first-page reads. */
internal object CatalogCachePolicy {
    const val FRESH_MS=4*60*60*1000L
    fun fresh(savedAt:Long,now:Long)=now>=savedAt&&now-savedAt<FRESH_MS
}
