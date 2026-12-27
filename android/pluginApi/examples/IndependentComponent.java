package app.filmmerkezi.addon.example;

import app.filmmerkezi.tv.pluginapi.Plugin;
import app.filmmerkezi.tv.pluginapi.PluginHost;
import org.json.JSONArray;
import org.json.JSONObject;

/** A new component method requires a signed export, not a new APK operation. */
public final class IndependentComponent implements Plugin {
    @Override public String call(String operation, String payload, PluginHost host) throws Exception {
        if (!operation.equals("catalog.decorate")) throw new IllegalArgumentException("Unsupported operation");
        JSONObject page = new JSONObject(payload);
        JSONArray cards = page.getJSONArray("cards");
        for (int i = 0; i < cards.length(); i++) {
            JSONObject card = cards.getJSONObject(i);
            card.put("title", card.getString("title").trim());
        }
        return page.toString();
    }
}
