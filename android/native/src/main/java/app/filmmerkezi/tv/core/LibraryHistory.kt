package app.filmmerkezi.tv.core

data class HistoryGroup(val recent:LibraryRecord,val members:List<LibraryRecord>)

/** Group the history presentation while retaining each episode's stored progress. */
object LibraryHistory {
    fun groups(records:List<LibraryRecord>):List<HistoryGroup> {
        val seriesByRef=records.mapNotNull { record ->
            val card=record.card
            card.seriesRef?.takeIf{card.seriesIdentity.isNotBlank()}?.let {
                SeriesIdentity.sourceKey(Card(it,"")) to card.seriesIdentity
            }
        }.groupBy({it.first},{it.second}).mapNotNull { (ref,ids) ->
            ids.distinct().singleOrNull()?.let{ref to it}
        }.toMap()
        fun key(record:LibraryRecord):String {
            val card=record.card
            if(card.ref.kind==ContentKind.SERIES)return "history:series:"+ContentIdentity.key(card)
            if(card.ref.kind!=ContentKind.EPISODE)return record.identity
            if(card.seriesIdentity.isNotBlank())return "history:series:"+card.seriesIdentity
            val parent=card.seriesRef?:return record.identity
            val source=SeriesIdentity.sourceKey(Card(parent,""))
            return seriesByRef[source]?.let{"history:series:$it"}?:"history:series-source:$source"
        }
        return records.filter{it.positionMs>0}.groupBy(::key).map { (identity,members) ->
            val latest=members.maxWith(compareBy<LibraryRecord>{it.playbackUpdatedAt}.thenBy{it.updatedAt}.thenBy{it.identity})
            HistoryGroup(latest.copy(identity=identity),members)
        }.sortedWith(compareByDescending<HistoryGroup>{it.recent.playbackUpdatedAt}.thenBy{it.recent.identity})
    }

    fun latest(records:List<LibraryRecord>)=groups(records).map{it.recent}
}
