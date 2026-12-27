package app.filmmerkezi.addon.example;

import app.filmmerkezi.tv.pluginapi.Plugin;
import app.filmmerkezi.tv.pluginapi.PluginHost;
import app.filmmerkezi.tv.pluginapi.PluginServiceHost;
import java.net.URLEncoder;
import org.json.JSONObject;

/** Example provider compiled against only the published API and Android's JSON API. */
public final class IndependentProvider implements Plugin {
    @Override public String call(String operation, String payload, PluginHost host) throws Exception {
        if (operation.equals("describe")) return "{\"capabilities\":[\"suggest\"]}";
        if (!operation.equals("search") && !operation.equals("suggest")) throw new IllegalArgumentException("Unsupported operation");
        if (!(host instanceof PluginServiceHost)) throw new IllegalStateException("network/components services required");
        PluginServiceHost services = (PluginServiceHost) host;
        JSONObject input = new JSONObject(payload);
        String query = input.getString("query");
        String address = input.getJSONObject("site").getString("base") + "/catalog?q=" + URLEncoder.encode(query, "UTF-8");
        JSONObject response = new JSONObject(services.service("network", 1, "request",
            new JSONObject().put("url", address).put("method", "GET").toString()));
        if (response.getInt("code") != 200) throw new IllegalStateException("Catalog HTTP " + response.getInt("code"));
        return services.service("components", 1, "call", new JSONObject()
            .put("id", "component-example").put("operation", "catalog.decorate")
            .put("payload", new JSONObject(response.getString("body"))).toString());
    }
}
