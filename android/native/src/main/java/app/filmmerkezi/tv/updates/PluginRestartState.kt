package app.filmmerkezi.tv.updates

import org.json.JSONObject

/** Boot verification is not a second request to restart the host. */
internal enum class PluginRestartState {
    IDLE, VERIFYING, READY;
    companion object {
        fun from(state:JSONObject,downloadsComplete:Boolean=false):PluginRestartState=when {
            state.optBoolean("bootPending")->VERIFYING
            state.optBoolean("needsBoot")||state.has("pending")||downloadsComplete->READY
            else->IDLE
        }
    }
}
