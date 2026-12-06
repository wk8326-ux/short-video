package com.github.catvod.spider;

import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/** Static CatVod dispatcher used only by the local dex fixture. */
public class Proxy {
    public static Object[] proxy(Map<String,String> params) throws Exception {
        if (!"playlist".equals(params.get("do"))) throw new IllegalArgumentException("Proxy action lost");
        if (!"a+b/c%2F=".equals(params.get("token"))) throw new IllegalArgumentException("Proxy token changed");
        URL url = new URL(params.get("url"));
        if (!"http".equals(url.getProtocol()) || !"127.0.0.1".equals(url.getHost())
            || !"/protected/sample.m3u8".equals(url.getPath())
            || !"signature=a%2Bb%2Fc%3D&part=1".equals(url.getQuery())) {
            throw new IllegalArgumentException("Expected a local playlist with its original encoded signature");
        }
        Object[] response = Fixture.playlistResponse(url.toString());
        Map<String,String> headers = new HashMap<>();
        headers.put("X-TVBox-Proxy", "static");
        return new Object[]{response[0], response[1], response[2], headers};
    }
}
