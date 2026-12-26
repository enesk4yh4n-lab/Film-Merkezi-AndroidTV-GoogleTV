package app.filmmerkezi.tv

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** No live resolver/network. Real Media3 engine, deterministic metadata boundary faults. */
class PlaybackResolutionTest {
    private val ins=InstrumentationRegistry.getInstrumentation()
    private fun main(block:()->Unit){var error:Throwable?=null;ins.runOnMainSync{try{block()}catch(e:Throwable){error=e}};error?.let{throw it}}
    private suspend fun until(check:()->Boolean){withTimeout(5000){while(true){var done=false;main{done=check()};if(done)return@withTimeout;delay(25)}}}
    private fun candidate(id:String)=JSONObject().put("id",id).put("label",id).put("lazyOptionId",id)
    private class Notices:PlaybackSession.Listener {
        val messages=mutableListOf<Int>();var exhausted=0
        override fun onEngineChanged(player:ExoPlayer?){}
        override fun onMessage(resource:Int,label:String){messages.add(resource)}
        override fun onSourcesExhausted(message:String){exhausted++}
    }
    @Test fun hangingManualResolverTimesOutCancelsAndKeepsResumePoint()=runBlocking {
        val notices=Notices();var closed=0;var calls=0;lateinit var session:PlaybackSession
        main{session=PlaybackSession(ins.targetContext,notices,resolutionTimeoutMs=150).apply{automaticSources=false}
            session.start(listOf(candidate("a"),candidate("b")),OkHttpClient(),lookup=PlaybackSession.SourceLookup{_,_->calls++;AutoCloseable{closed++}},resumePositionMs=35000)}
        try{until{notices.exhausted==1};main{
            assertEquals(1,calls);assertEquals(1,closed);assertFalse(session.snapshot().getBoolean("resolving"))
            assertEquals(35000L,session.snapshot().getLong("positionMs"));assertEquals("a",session.snapshot().getString("sourceId"))
            assertEquals(ins.targetContext.getString(R.string.player_failure_timeout),session.sourceEntries().first().reason)
        }}finally{main{session.close()}}
    }
    @Test fun autoTimeoutWaitsForDiscoveryThenAcceptsNewCandidateOnSameEngine()=runBlocking {
        val notices=Notices();val calls=mutableListOf<String>();var closed=0;lateinit var session:PlaybackSession;var engine=0
        main{session=PlaybackSession(ins.targetContext,notices,resolutionTimeoutMs=150)
            session.start(listOf(candidate("a")),OkHttpClient(),lookup=PlaybackSession.SourceLookup{o,done->
                calls.add(o.getString("id"));if(o.getString("id")=="b")done(null,IllegalStateException("fixture"));AutoCloseable{closed++}
            },resumePositionMs=42000)
            engine=session.snapshot().getInt("engineIdentity");session.appendCandidates(emptyList(),true)}
        try{
            until{notices.messages.contains(R.string.player_waiting_sources)}
            main{assertEquals(0,notices.exhausted);assertEquals(1,closed);session.appendCandidates(listOf(candidate("b")),false)}
            until{notices.exhausted==1}
            main{assertEquals(listOf("a","b"),calls);assertEquals(engine,session.snapshot().getInt("engineIdentity"));assertEquals(42000L,session.snapshot().getLong("positionMs"))}
        }finally{main{session.close()}}
    }
    @Test fun synchronousResolverExceptionBecomesARecoverableSourceFailure()=runBlocking {
        val notices=Notices();lateinit var session:PlaybackSession
        main{session=PlaybackSession(ins.targetContext,notices).apply{automaticSources=false}
            session.start(listOf(candidate("a")),OkHttpClient(),lookup=PlaybackSession.SourceLookup{_,_->throw IllegalStateException("fixture-private-url")})}
        try{until{notices.exhausted==1};main{assertFalse(session.snapshot().getBoolean("resolving"));assertEquals("failed",session.sourceEntries().single().state)}}finally{main{session.close()}}
    }
    @Test fun duplicateAndCancelledCallbacksCannotReplaceTheSelectedSource()=runBlocking {
        val notices=Notices();val callbacks=mutableMapOf<String,(JSONObject?,Throwable?)->Unit>();var closed=0;lateinit var session:PlaybackSession
        main{session=PlaybackSession(ins.targetContext,notices,resolutionTimeoutMs=2000).apply{automaticSources=false}
            session.start(listOf(candidate("a"),candidate("b")),OkHttpClient(),lookup=PlaybackSession.SourceLookup{o,done->callbacks[o.getString("id")]=done;AutoCloseable{closed++}})
            session.chooseSource(1)
            callbacks.getValue("a")(JSONObject().put("url","https://example.invalid/late.m3u8"),null)
            callbacks.getValue("b")(null,IllegalStateException("fixture"))
            callbacks.getValue("b")(JSONObject().put("url","https://example.invalid/duplicate.m3u8"),null)}
        try{until{notices.exhausted==1};main{assertEquals(1,closed);assertEquals("b",session.snapshot().getString("sourceId"));assertEquals("failed",session.sourceEntries()[1].state)}}finally{main{session.close()}}
    }
    @Test fun stopSurvivesFailingCancellationAndIgnoresLateResult()=runBlocking {
        val notices=Notices();lateinit var done:(JSONObject?,Throwable?)->Unit;lateinit var session:PlaybackSession
        main{session=PlaybackSession(ins.targetContext,notices,resolutionTimeoutMs=150)
            session.start(listOf(candidate("a")),OkHttpClient(),lookup=PlaybackSession.SourceLookup{_,callback->done=callback;AutoCloseable{throw IllegalStateException("cancel fixture")}})
            session.close();done(JSONObject().put("url","https://example.invalid/late.m3u8"),null)}
        delay(250);main{assertFalse(session.active);assertNull(session.player);assertEquals(0,notices.exhausted)}
    }
}
