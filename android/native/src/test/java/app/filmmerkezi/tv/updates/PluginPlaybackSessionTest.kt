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
    @Test fun genericSessionUsesPinnedMethodsAndReleasesOnlyAfterClose():Unit=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val calls=CopyOnWriteArrayList<String>();val updates=CopyOnWriteArrayList<String>()
        val token="1".repeat(32)
        val session=PluginPlaybackSession(scope,intervalMs=20,
            claim={calls.add("claim:$it")},release={calls.add("release:$it")},
            pinnedRequest={generation,operation,id->
                assertEquals(token,generation);assertEquals("opaque-session",id)
                calls.add(operation)
                JSONObject().put("requestUpdates",JSONObject().put("revision",calls.size))
            },update={key,_->updates.add(key)})
        val source=JSONObject().put("navigation",JSONObject().put("pluginGeneration",JSONObject().put("token",token))
            .put("pluginSession",JSONObject("""{"siteId":"fixture","id":"opaque-session","statusOperation":"fixture.status",
                "closeOperation":"fixture.close","renewOperation":"fixture.renew","renewIntervalMs":1000}""")))
        try {
            session.activate(source)
            withTimeout(2500){while("fixture.renew" !in calls)delay(20)}
            assertTrue(updates.isNotEmpty());assertTrue(updates.all{it==token})
            session.activate(null)
            withTimeout(2000){while("release:$token" !in calls)delay(10)}
            assertTrue(calls.indexOf("fixture.close")<calls.indexOf("release:$token"))
            assertEquals(1,calls.count{it=="fixture.close"});assertEquals(1,calls.count{it=="release:$token"})
        } finally {session.activate(null);scope.cancel()}
    }
    @Test fun generationWithoutProviderHooksStillHasAnOwnedLifetime():Unit=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default);val calls=CopyOnWriteArrayList<String>()
        val token="2".repeat(32)
        val session=PluginPlaybackSession(scope,claim={calls.add("claim")},release={calls.add("release")},
            pinnedRequest={_,_,_->error("A plain media source has no provider session calls")})
        try {
            session.activate(JSONObject().put("navigation",JSONObject().put("pluginGeneration",JSONObject().put("token",token))))
            withTimeout(2000){while("claim" !in calls)delay(10)}
            session.activate(null)
            withTimeout(2000){while("release" !in calls)delay(10)}
            assertEquals(listOf("claim","release"),calls.toList())
        } finally {session.activate(null);scope.cancel()}
    }
}
