package app.filmmerkezi.tv.pluginapi;

/**
 * Optional, additive host ABI. Existing PluginHost implementations remain valid.
 * All arguments/results are UTF-8 JSON; no APK implementation classes are shared.
 */
public interface PluginServiceHost extends PluginHost {
    /** Returns {"version":1,"services":{"network":1,...}}. */
    String capabilities();

    /** Calls a versioned host service. Unsupported services fail explicitly. */
    String service(String service, int version, String method, String payload) throws Exception;
}
