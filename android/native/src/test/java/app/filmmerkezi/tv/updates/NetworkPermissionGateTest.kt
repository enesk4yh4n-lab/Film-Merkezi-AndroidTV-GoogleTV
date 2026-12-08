package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.NetworkPermissionGate
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NetworkPermissionGateTest {
    @Test fun sourceCookieDoesNotLeakToAnotherPlaylistHost() {
        val previous=NetworkPermissionGate.checker
        try {
            NetworkPermissionGate.checker={_,_->true}
            val source=org.json.JSONObject().put("url","https://media.example.com/master.m3u8").put("type","hls")
                .put("cookie","session=fixture").put("headers",org.json.JSONObject().put("Authorization","Bearer fixture"))
            val base=OkHttpClient.Builder().addInterceptor{chain->Response.Builder().request(chain.request())
                .protocol(Protocol.HTTP_1_1).code(200).message("fixture").body("ok".toResponseBody()).build()}.build()
            val http=app.filmmerkezi.tv.PlaybackHttpPolicy.client(source,base){}
            for(host in listOf("media.example.com","alternate.example.net")){
                http.newCall(Request.Builder().url("https://$host/segment.ts").header("Cookie","session=fixture")
                    .header("Authorization","Bearer fixture").build()).execute().use{response->
                    if(host=="media.example.com")assertEquals("session=fixture",response.request.header("Cookie"))
                    else {assertNull(response.request.header("Cookie"));assertNull(response.request.header("Authorization"))}
                }
            }
        } finally {NetworkPermissionGate.checker=previous}
    }
    @Test fun changingClientPurposeDoesNotKeepOldGateOrRemoveOtherInterceptors() {
        val previous=NetworkPermissionGate.checker
        var requests=0
        try {
            NetworkPermissionGate.checker={url,use->url.startsWith("https://image.example.com/")&&use=="image"}
            val base=NetworkPermissionGate.client(OkHttpClient(),"site")
            val derived=NetworkPermissionGate.client(base,"image").newBuilder().addInterceptor{chain->
                requests++;Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body("ok".toResponseBody()).build()
            }.build()
            derived.newCall(Request.Builder().url("https://image.example.com/poster").build()).execute().use{assertEquals(200,it.code)}
            assertThrows(IOException::class.java){derived.newCall(Request.Builder().url("https://other.example.com/poster").build()).execute()}
            assertEquals(1,requests)
        } finally {NetworkPermissionGate.checker=previous}
    }
}
