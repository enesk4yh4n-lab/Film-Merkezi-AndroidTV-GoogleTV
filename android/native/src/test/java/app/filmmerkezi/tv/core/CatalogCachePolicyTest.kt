package app.filmmerkezi.tv.core

import org.junit.Assert.*
import org.junit.Test

class CatalogCachePolicyTest {
    @Test fun threeHoursIsAnExclusiveBoundary(){
        assertTrue(CatalogCachePolicy.fresh(1000,1000+CatalogCachePolicy.FRESH_MS-1))
        assertFalse(CatalogCachePolicy.fresh(1000,1000+CatalogCachePolicy.FRESH_MS))
        assertFalse(CatalogCachePolicy.fresh(1000,999))
        assertEquals(10_800_000L,CatalogCachePolicy.FRESH_MS)
    }
}
