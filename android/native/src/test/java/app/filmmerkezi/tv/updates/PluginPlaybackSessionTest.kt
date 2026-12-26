package app.filmmerkezi.tv.updates

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PluginPlaybackSessionTest {
    private fun source(id:String)=JSONObject().put("navigation",JSONObject().put("pluginSession",
        JSONObject().put("siteId","filmizlebabam").put("id",id)))
    @Test fun sameSessionKeepsPollingAndSwitchClosesOldSessionOnce():Unit=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val calls=CopyOnWriteArrayList<Pair<String,String>>()
        val session=PluginPlaybackSession(scope,{_,op,id->calls.add(op to id);Unit},20)
        val first="a".repeat(32);val second="b".repeat(32)
        try {
            session.activate(source(first))
            withTimeout(2000){while(calls.none{it=="sessionStatus" to first})delay(10)}
            session.activate(source(first));delay(30)
            assertTrue(calls.none{it.first=="sessionClose"})
            session.activate(source(second))
            withTimeout(2000){while(calls.none{it=="sessionClose" to first})delay(10)}
            session.activate(null);session.activate(null)
            withTimeout(2000){while(calls.none{it=="sessionClose" to second})delay(10)}
            assertEquals(1,calls.count{it=="sessionClose" to first})
            assertEquals(1,calls.count{it=="sessionClose" to second})
            val afterStop=calls.count{it.first=="sessionStatus"};delay(50)
            assertEquals(afterStop,calls.count{it.first=="sessionStatus"})
        }finally{session.activate(null);scope.cancel()}
    }
}
