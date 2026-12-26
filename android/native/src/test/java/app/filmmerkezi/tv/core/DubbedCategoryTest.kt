package app.filmmerkezi.tv.core

import org.junit.Assert.*
import org.junit.Test

class DubbedCategoryTest {
    private fun site(id:String)=SiteSpec(id,id,"https://provider.example","/search","/movies","a","h2",seriesPath="/series")
    @Test fun tizenProviderCategoriesDriveDubbedRequestsAndKeepOtherCriteriaLocal() {
        for((id,kind,path)in listOf(
            Triple("diziboxum",ContentKind.SERIES,"/diziler/?dil=dublaj"),
            Triple("filmizlehell",ContentKind.MOVIE,"/filmler?language=tr-dub"),
            Triple("filmifullizle",ContentKind.MOVIE,"/turkce-dublaj-filmler-izle"),
            Triple("p019",ContentKind.MOVIE,"/turkce-dublaj/")
        )){
            val plan=SiteFilters.plan(site(id),CatalogQuery(kind,genre="Aksiyon",language="dublaj",year=2024),FilterOptions())
            assertEquals("https://provider.example$path",plan.request!!.url)
            assertEquals(setOf("language"),plan.coverage.remote)
            assertEquals(setOf("genre","year"),plan.coverage.local)
        }
    }
    @Test fun wrongKindAndSubtitledSelectionDoNotUseTheDubbedCategory() {
        assertNull(SiteFilters.plan(site("diziboxum"),CatalogQuery(ContentKind.MOVIE,language="dublaj"),FilterOptions()).request)
        assertNull(SiteFilters.plan(site("filmifullizle"),CatalogQuery(ContentKind.SERIES,language="dublaj"),FilterOptions()).request)
        assertNull(SiteFilters.plan(site("p019"),CatalogQuery(language="altyazi"),FilterOptions()).request)
    }
    @Test fun paginationKeepsTheProviderCursorAndRejectsADifferentQuery() {
        val site=site("diziboxum");val query=CatalogQuery(ContentKind.SERIES,language="dublaj")
        val cursor=PageCursor(site.id,"https://provider.example/diziler/page/2/?dil=dublaj",2,mapOf("_query" to query.signature))
        assertEquals(cursor.url,SiteFilters.plan(site,query,FilterOptions(),cursor).request!!.url)
        assertThrows(DataFailure::class.java){SiteFilters.plan(site,query.copy(language="altyazi"),FilterOptions(),cursor)}
    }
}
