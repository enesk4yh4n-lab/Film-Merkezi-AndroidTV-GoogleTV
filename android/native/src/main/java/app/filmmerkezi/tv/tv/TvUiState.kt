package app.filmmerkezi.tv.tv

import app.filmmerkezi.tv.settings.PlaybackOverrides

class TvUiState {
    var classicSort: ClassicSort = ClassicSort.DEFAULT
    var classicFilter: ClassicFilter = ClassicFilter()
    var setupShowing: Boolean = false
    var preferenceRevision: Int = 0
    var adultBlocked: Boolean = false
    var sleepMinutes: Int = 0
    var sleepDeadline: Long = 0L
    var playbackOverrides: PlaybackOverrides = PlaybackOverrides()
}