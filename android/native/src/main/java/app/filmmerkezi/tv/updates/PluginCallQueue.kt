package app.filmmerkezi.tv.updates

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Reserve the package and root worker slot together. Dependency calls share their
 * parent's worker slot, but still serialize access to the dependency package. */
internal class PluginCallQueue(private val capacity: Int = 2) {
    private class Ticket(val identity: String, val root: Boolean)
    private val lock = Any()
    private val owners = mutableSetOf<String>()
    private val waiting = mutableListOf<Ticket>()
    private val revision = MutableStateFlow(0L)
    private var active = 0

    suspend fun <T> call(identity: String, block: suspend () -> T): T = access(identity, true, block)
    suspend fun <T> dependency(identity: String, block: suspend () -> T): T = access(identity, false, block)

    private suspend fun <T> access(identity: String, root: Boolean, block: suspend () -> T): T {
        val ticket = Ticket(identity, root)
        var granted = false
        synchronized(lock) { waiting.add(ticket); revision.value++ }
        try {
            while (!granted) {
                currentCoroutineContext().ensureActive()
                val seen = synchronized(lock) {
                    val next = waiting.firstOrNull { it.identity !in owners && (!it.root || active < capacity) }
                    if (next === ticket) {
                        owners.add(identity)
                        if (root) active++
                        waiting.remove(ticket)
                        granted = true
                        revision.value++
                    }
                    revision.value
                }
                if (!granted) revision.first { it != seen }
            }
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            synchronized(lock) {
                if (granted) { owners.remove(identity); if (root) active-- }
                else waiting.remove(ticket)
                revision.value++
            }
        }
    }
}
