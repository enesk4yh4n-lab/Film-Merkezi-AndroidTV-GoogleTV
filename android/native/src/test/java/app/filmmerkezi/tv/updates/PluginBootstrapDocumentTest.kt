package app.filmmerkezi.tv.updates

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class PluginBootstrapDocumentTest {
    private val document="<!doctype html><html><body>Türkçe + 2% / test</body></html>"
    @Test fun exactUtf8Base64DocumentIsAccepted() {
        val encoded=Base64.getEncoder().encodeToString(document.toByteArray(Charsets.UTF_8))
        assertTrue(matchesPluginBootstrapDocument("data:text/html;charset=utf-8;base64,$encoded",document))
        assertTrue(matchesPluginBootstrapDocument("data:text/html;base64,$encoded",document))
    }
    @Test fun percentEncodingPreservesLiteralPlus() {
        val encoded=java.net.URLEncoder.encode(document,"UTF-8").replace("+","%20")
        assertTrue(matchesPluginBootstrapDocument("data:text/html;charset=utf-8,$encoded",document))
    }
    @Test fun OtherDocumentsAndNetworkNavigationsStayBlocked() {
        val encoded=Base64.getEncoder().encodeToString(document.toByteArray(Charsets.UTF_8))
        for(address in listOf("data:text/plain;base64,$encoded","data:text/html;base64,YQ==",
            "https://example.com/$encoded","data:text/html;unknown;base64,$encoded",
            "data:text/html;base64;base64,$encoded","data:text/html;base64,%%%"))assertFalse(address,matchesPluginBootstrapDocument(address,document))
        assertFalse(matchesPluginBootstrapDocument("data:text/html;base64,$encoded",document+"changed"))
    }
    @Test fun emptyChromiumPlaceholderRequiresExplicitInitialLoadPermission() {
        val placeholder="data:text/html;charset=utf-8;base64,"
        assertFalse(matchesPluginBootstrapDocument(placeholder,document))
        assertTrue(matchesPluginBootstrapDocument(placeholder,document,allowEmptyPlaceholder=true))
        assertFalse(matchesPluginBootstrapDocument("data:text/plain;charset=utf-8;base64,",document,allowEmptyPlaceholder=true))
        assertFalse(matchesPluginBootstrapDocument(placeholder+"YQ==",document,allowEmptyPlaceholder=true))
    }
}
