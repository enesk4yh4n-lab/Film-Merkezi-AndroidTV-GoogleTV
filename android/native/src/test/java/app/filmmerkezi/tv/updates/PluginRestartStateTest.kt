package app.filmmerkezi.tv.updates

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginRestartStateTest {
    @Test fun slowBootVerificationNeverRequestsAnotherRestart(){
        for(downloadsComplete in listOf(false,true))for(pending in listOf(false,true)){
            val state=JSONObject().put("bootPending",true).put("needsBoot",true)
            if(pending)state.put("pending",JSONObject())
            assertEquals(PluginRestartState.VERIFYING,PluginRestartState.from(state,downloadsComplete))
        }
    }
    @Test fun preparedAndActivatedUpdatesRequireRestart(){
        assertEquals(PluginRestartState.READY,PluginRestartState.from(JSONObject(),true))
        assertEquals(PluginRestartState.READY,PluginRestartState.from(JSONObject().put("pending",JSONObject())))
        assertEquals(PluginRestartState.READY,PluginRestartState.from(JSONObject().put("needsBoot",true)))
    }
    @Test fun acceptedBootHasNoRestartRequest(){
        assertEquals(PluginRestartState.IDLE,PluginRestartState.from(JSONObject().put("bootPending",false)))
    }
}
