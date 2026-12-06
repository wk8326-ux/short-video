package com.github.catvod.spider;

import android.content.Context;
import com.github.catvod.crawler.Spider;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;
import org.json.JSONObject;

/** Inherits Spider.proxyLocal returning null; all proxy traffic must use Proxy.proxy. */
public class StaticFixture extends Spider {
    private final Fixture catalog = new Fixture();
    private String base;

    @Override public void init(Context context, String ext) throws Exception {
        base = new JSONObject(ext).getString("base");
        catalog.init(context, ext);
    }
    @Override public String homeContent(boolean filter) throws Exception { return catalog.homeContent(filter); }
    @Override public String categoryContent(String tid, String pg, boolean filter, HashMap<String,String> ext) throws Exception {
        return catalog.categoryContent(tid, pg, filter, ext);
    }
    @Override public String detailContent(List<String> ids) throws Exception { return catalog.detailContent(ids); }
    @Override public String searchContent(String key, boolean quick, String pg) throws Exception {
        return catalog.searchContent(key, quick, pg);
    }
    @Override public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        JSONObject result = new JSONObject(catalog.playerContent(flag, id, vipFlags));
        String playlist = base+"/protected/sample.m3u8?signature=a%2Bb%2Fc%3D&part=1";
        String query = "do=playlist&url="+URLEncoder.encode(playlist, "UTF-8")
            +"&token="+URLEncoder.encode("a+b/c%2F=", "UTF-8");
        return result.put("parse", 0).put("url", "proxy://"+query).toString();
    }
}
