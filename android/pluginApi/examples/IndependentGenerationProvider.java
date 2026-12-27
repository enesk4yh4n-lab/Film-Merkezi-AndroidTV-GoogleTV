package app.filmmerkezi.addon.example;

import app.filmmerkezi.tv.pluginapi.Plugin;
import app.filmmerkezi.tv.pluginapi.PluginHost;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Independent versioned fixture used to prove simultaneous old-session/new-catalog code. */
public final class IndependentGenerationProvider implements Plugin {
    private static final String VERSION="__VERSION__";
    private final Map<String,Integer> sessions=new HashMap<String,Integer>();
    private final Map<String,String> mediaUrls=new HashMap<String,String>();
    @Override public String call(String operation,String payload,PluginHost host) throws Exception {
        JSONObject input=new JSONObject(payload);
        JSONObject site=input.getJSONObject("site");String siteId=site.getString("id");
        if(operation.equals("describe"))return new JSONObject().put("sdk",3).put("version",VERSION).toString();
        if(operation.equals("search")) {
            JSONObject card=new JSONObject().put("schemaVersion",2).put("title","Generation "+VERSION)
                .put("ref",new JSONObject().put("siteId",siteId).put("pageUrl",site.getString("base")+"/film/fixture").put("kind","movie"));
            return new JSONObject().put("cards",new JSONArray().put(card)).put("next",JSONObject.NULL).put("version",VERSION).toString();
        }
        if(operation.equals("resolve")) {
            String id=siteId+":"+VERSION+":session-"+UUID.randomUUID().toString();sessions.put(id,0);
            String media=input.optString("fixtureMediaUrl","https://example.com/media/fixture/master.m3u8");
            java.net.URI address=new java.net.URI(media);
            if(!"https".equals(address.getScheme()) && !("http".equals(address.getScheme())&&"10.0.2.2".equals(address.getHost())))
                throw new IllegalArgumentException("Fixture URL must use HTTPS or emulator loopback");
            mediaUrls.put(id,media);
            JSONObject session=new JSONObject().put("siteId",siteId).put("id",id).put("statusOperation","fixture.status")
                .put("closeOperation","fixture.close").put("renewOperation","fixture.renew").put("renewIntervalMs",1000).put("pollIntervalMs",1000);
            return new JSONObject().put("id","generation-source").put("label","Generation "+VERSION)
                .put("url",media).put("type","hls")
                .put("navigation",new JSONObject().put("pluginSession",session)).toString();
        }
        if(operation.equals("fixture.status")||operation.equals("fixture.renew")) {
            String id=input.getString("sessionId");
            if(!id.startsWith(siteId+":"+VERSION+":session-"))throw new IllegalArgumentException("Wrong package generation");
            boolean restored=!sessions.containsKey(id);int count=restored?0:sessions.get(id);sessions.put(id,count+1);
            java.net.URI media=new java.net.URI(mediaUrls.containsKey(id)?mediaUrls.get(id):"https://example.com/media/fixture/master.m3u8");
            String prefix=media.getPath().substring(0,media.getPath().lastIndexOf('/')+1);
            return new JSONObject().put("version",VERSION).put("restored",restored).put("count",count+1)
                .put("requestUpdates",new JSONObject().put("match",new JSONObject().put("hosts",new JSONArray().put(media.getHost())).put("pathPrefix",prefix))
                    .put("headers",new JSONObject().put("X-Fixture-Session",VERSION)).put("query",new JSONObject().put("sessionVersion",VERSION))).toString();
        }
        if(operation.equals("fixture.close")) {
            String id=input.getString("sessionId");sessions.remove(id);mediaUrls.remove(id);
            return new JSONObject().put("version",VERSION).put("closed",true).toString();
        }
        throw new IllegalArgumentException("Unsupported operation: "+operation);
    }
}
