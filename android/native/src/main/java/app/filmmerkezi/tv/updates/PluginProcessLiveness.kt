package app.filmmerkezi.tv.updates

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/** /proc visibility is not proof that another app process has died.
 * Signal zero probes existence without sending a signal. Permission denial
 * must not cause the cleanup of a generation still used for playback.
 */
internal fun pluginProcessAlive(pid:Int):Boolean {
    if(pid<=0)return false
    return try { Os.kill(pid,0);true }
    catch(error:ErrnoException) { error.errno!=OsConstants.ESRCH }
}
