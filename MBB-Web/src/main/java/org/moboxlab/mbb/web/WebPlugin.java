package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Plugin;

/**
 * MBB-Web 单实例控制台。
 */
public class WebPlugin extends Plugin {
    private WebConfig webConfig;
    private WebMetricsListener metrics;
    private WebServerService webServer;

    @Override
    public void onLoad() {
        saveDefaultConfig();
    }

    @Override
    public void onEnable() {
        metrics = new WebMetricsListener();
        getServer().getPluginManager().registerListener(this,metrics);
        getServer().getPluginManager().registerCommand(this,new WebCommand(this));
        startWeb();
    }

    @Override
    public void onDisable() {
        stopWeb();
        getLogger().sendInfo("MBB-Web 已停用！");
    }

    public synchronized boolean reloadWeb() {
        stopWeb();
        return startWeb();
    }

    public synchronized JSONObject status() {
        JSONObject result = new JSONObject(true);
        result.put("status",webServer != null && webServer.running());
        result.put("enable",webConfig != null && webConfig.enable);
        result.put("url",webConfig == null ? "" : webConfig.url());
        result.put("bindHost",webConfig == null ? "" : webConfig.bindHost);
        result.put("port",webConfig == null ? 0 : webConfig.port);
        result.put("secureCookie",webConfig != null && webConfig.secureCookie);
        return result;
    }

    private synchronized boolean startWeb() {
        try {
            webConfig = WebConfig.load(this);
        } catch (Exception e) {
            getLogger().sendWarn("[Web] 读取配置失败："+safe(e.getMessage()));
            return false;
        }
        if (!webConfig.enable) {
            getLogger().sendInfo("[Web] 控制台已关闭");
            return true;
        }
        if (!"127.0.0.1".equals(webConfig.bindHost)
                && !"localhost".equalsIgnoreCase(webConfig.bindHost)
                && !"::1".equals(webConfig.bindHost)) {
            getLogger().sendWarn("[Web] 当前监听 "+webConfig.bindHost
                    +"，远程访问请使用 HTTPS 反向代理并设置 secureCookie=true");
        }
        WebAuthService auth = new WebAuthService(webConfig);
        WebApiService api = new WebApiService(this,webConfig,metrics);
        api.init();
        WebServerService service = new WebServerService(this,webConfig,auth,api);
        try {
            service.start();
            webServer = service;
            getLogger().sendInfo("[Web] 控制台已启动："+webConfig.url());
            return true;
        } catch (Exception e) {
            getLogger().sendWarn("[Web] 控制台启动失败："+safe(e.getMessage()));
            service.stop();
            webServer = null;
            return false;
        }
    }

    private synchronized void stopWeb() {
        if (webServer != null) {
            webServer.stop();
            webServer = null;
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
