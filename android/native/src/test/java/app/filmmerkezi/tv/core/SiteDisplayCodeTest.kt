package app.filmmerkezi.tv.core

import org.junit.Assert.*
import org.junit.Test

class SiteDisplayCodeTest {
    @Test fun visibleCodeComesFromPackageNotSiteNameOrLegacyId() {
        val before=Sites.all
        try {
            val site=SiteSpec("hdfilmdelisi","HDFilmDelisi","https://hdfilmdelisi1.com","/","/","a","h2")
            Sites.installed(listOf(site),mapOf(site.id to CatalogPluginMetadata("qa",null,"p009")))
            assertEquals("P009",Sites.displayCode(site.id))
            val option=SourceOption("source",ContentRef(site.id,site.base+"/film/test"),"Vixolity","https://ha.vixolity.com/test")
            assertEquals("P009 · Vixolity",option.scoped().label)
            assertEquals(option.scoped(),option.scoped().scoped())
            assertEquals("P009 · Vixolity",option.scoped().copy(label="HDFilmDelisi · Vixolity").scoped().label)
            assertEquals("P???",Sites.displayCode("unknown-name"))
            assertEquals("HDFilmDelisi",Sites.get(site.id).name)
        } finally {Sites.installed(before)}
    }
}
