package org.moboxlab.mbb.web;

import org.moboxlab.moboxbot.API.Plugin;
import org.moboxlab.moboxbot.API.Util.PluginConfig;

import java.security.SecureRandom;

/**
 * MBB-Web 配置。
 */
public class WebConfig {
    public boolean enable = true;
    public String bindHost = "127.0.0.1";
    public int port = 18766;
    public String accessToken = "";
    public int sessionHours = 12;
    public int workerThreads = 4;
    public int maxBodyBytes = 65536;
    public int maxLoginFailures = 8;
    public int loginWindowSecond = 300;
    public boolean secureCookie = false;

    public static WebConfig load(Plugin plugin) {
        PluginConfig raw = plugin.getConfig();
        WebConfig config = new WebConfig();
        config.enable = raw.getBoolean("enable",true);
        config.bindHost = safe(raw.getString("bindHost","127.0.0.1"));
        if (config.bindHost.isEmpty()) config.bindHost = "127.0.0.1";
        config.port = clamp(raw.getInt("port",18766),1,65535);
        config.accessToken = safe(raw.getString("accessToken",""));
        config.sessionHours = clamp(raw.getInt("sessionHours",12),1,168);
        config.workerThreads = clamp(raw.getInt("workerThreads",4),1,16);
        config.maxBodyBytes = clamp(raw.getInt("maxBodyBytes",65536),4096,1048576);
        config.maxLoginFailures = clamp(raw.getInt("maxLoginFailures",8),3,50);
        config.loginWindowSecond = clamp(raw.getInt("loginWindowSecond",300),30,3600);
        config.secureCookie = raw.getBoolean("secureCookie",false);
        if (config.accessToken.length() < 24) {
            config.accessToken = randomToken();
            raw.set("accessToken",config.accessToken);
            if (!raw.save()) {
                throw new IllegalStateException("自动生成 accessToken 后写回 config.yml 失败");
            }
            plugin.getLogger().sendWarn("[Web] accessToken 为空或过短，已自动生成并写入 config.yml");
        }
        return config;
    }

    public String url() {
        String host = bindHost;
        if ("0.0.0.0".equals(host) || "::".equals(host)) host = "127.0.0.1";
        return "http://"+host+":"+port+"/";
    }

    static int clamp(int value,int min,int max) {
        if (value < min) return min;
        return Math.min(value,max);
    }

    private static String randomToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return hex(bytes);
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x",value & 0xff));
        }
        return builder.toString();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}
