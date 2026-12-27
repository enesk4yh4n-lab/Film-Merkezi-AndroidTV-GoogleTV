package app.filmmerkezi.tv.updates

import app.filmmerkezi.tv.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProviderSectionServiceTest {
    @Test fun pluginOwnsSectionRequestAndOpaquePaginationInsteadOfNativeUrlRules()=runBlocking {
        val original=Sites.all;val remote=PluginGateway.remote
        val site=SiteSpec("service-catalog","P002","https://catalog.example","/search?q=","/","a","h2")
        try {
            Sites.installed(listOf(site),mapOf(site.id to CatalogPluginMetadata("test",emptyMap(),"p002",standalone=true,
                operations=setOf("catalog.section"),serviceSections=setOf("ANIMATION"))))
            var requested:JSONObject?=null
            PluginGateway.remote={_,_,operation,payload->
                assertEquals("catalog.section",operation);requested=payload
                PluginWire.page(CatalogPage(listOf(Card(ContentRef(site.id,site.base+"/film/one"),"Fixture")),
                    PageCursor(site.id,site.base+"/",2,mapOf("opaque" to "next-token"))))
            }
            val network=object:WebTransport{override suspend fun request(request:WebRequest):WebResponse=error("APK must not request a category URL")}
            val provider=NativeSiteProvider(site,network,Dispatchers.Unconfined)
            val first=provider.section(CatalogSection.ANIMATION,null)
            assertEquals("ANIMATION",requested!!.getString("section"))
            provider.section(CatalogSection.ANIMATION,first.next)
            assertEquals("next-token",requested!!.getJSONObject("next").getJSONObject("fields").getString("opaque"))
            assertEquals(1,first.cards.size)
        } finally { PluginGateway.remote=remote;Sites.installed(original) }
    }
}
