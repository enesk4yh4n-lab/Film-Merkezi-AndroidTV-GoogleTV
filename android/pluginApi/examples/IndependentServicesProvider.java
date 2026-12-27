package app.filmmerkezi.addon.example;

import app.filmmerkezi.tv.pluginapi.Plugin;
import app.filmmerkezi.tv.pluginapi.PluginHost;
import app.filmmerkezi.tv.pluginapi.PluginServiceHost;
import org.json.JSONObject;

/** Local acceptance provider. Only platform JSON, Java and the public plugin ABI. */
public final class IndependentServicesProvider implements Plugin {
    @Override public String call(String operation, String payload, PluginHost host) throws Exception {
        if (operation.equals("describe")) return "{\"sdk\":3,\"independentServices\":true}";
        if (!(host instanceof PluginServiceHost)) throw new IllegalStateException("Plugin services unavailable");
        PluginServiceHost services=(PluginServiceHost)host;
        JSONObject input=new JSONObject(payload);
        if (operation.equals("browser.check")) {
            return services.service("browser",1,"evaluate",new JSONObject()
                .put("url","https://example.com/services-fixture")
                .put("document","<!doctype html><html><head><title>Independent browser</title></head><body><h1 id='name'>Plugin fixture</h1></body></html>")
                .put("script","({title:document.title,name:document.getElementById('name').textContent,count:document.querySelectorAll('h1').length})")
                .put("timeoutMs",15000).toString());
        }
        if (operation.equals("component.check")) {
            return services.service("components",1,"call",new JSONObject()
                .put("id","component-example").put("operation","catalog.decorate")
                .put("payload",new JSONObject("{\"cards\":[{\"title\":\"  Component fixture  \"}],\"next\":null}")).toString());
        }
        if (operation.equals("storage.check")) {
            services.service("storage",1,"put","{\"key\":\"fixture\",\"value\":\"preserved\"}");
            return services.service("storage",1,"get","{\"key\":\"fixture\"}");
        }
        if (operation.equals("asset.check")) {
            return services.service("assets",1,"read","{\"path\":\"assets/site-config.json\"}");
        }
        if (operation.equals("preferences.check")) {
            return services.service("preferences",1,"get","{}");
        }
        throw new IllegalArgumentException("Unsupported operation: "+operation);
    }
}
