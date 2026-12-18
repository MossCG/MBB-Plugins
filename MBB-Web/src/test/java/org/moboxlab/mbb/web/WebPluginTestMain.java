package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Command.BotCommand;
import org.moboxlab.moboxbot.API.Command.CommandInfo;
import org.moboxlab.moboxbot.API.Event.EventBus;
import org.moboxlab.moboxbot.API.Event.Listener;
import org.moboxlab.moboxbot.API.OneBot.OneBotClient;
import org.moboxlab.moboxbot.API.Plugin;
import org.moboxlab.moboxbot.API.PluginDescription;
import org.moboxlab.moboxbot.API.PluginInfo;
import org.moboxlab.moboxbot.API.PluginLogger;
import org.moboxlab.moboxbot.API.PluginManager;
import org.moboxlab.moboxbot.API.PluginService;
import org.moboxlab.moboxbot.API.Server;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * MBB-Web 登录、静态资源和 API 回归测试。
 */
public class WebPluginTestMain {
    public static void main(String[] args) throws Exception {
        ChunkOutput chunkOutput = new ChunkOutput();
        WebServerService.writeChunked(chunkOutput,new byte[10000]);
        if (chunkOutput.total != 10000 || chunkOutput.maxWrite > 4096) {
            throw new AssertionError("HttpServer 响应必须按 4KB 分块写入");
        }
        int port;
        ServerSocket socket = new ServerSocket(0);
        try {
            port = socket.getLocalPort();
        } finally {
            socket.close();
        }
        File data = Files.createTempDirectory("mbb-web-test").toFile();
        Files.write(new File(data,"config.yml").toPath(),Arrays.asList(
                "enable: true",
                "bindHost: \"127.0.0.1\"",
                "port: "+port,
                "accessToken: \"test-token-123456789012345678901234\"",
                "sessionHours: 1",
                "workerThreads: 2",
                "maxBodyBytes: 65536",
                "maxLoginFailures: 8",
                "loginWindowSecond: 300",
                "secureCookie: false"
        ),StandardCharsets.UTF_8);

        FakeStorage storage = new FakeStorage();
        FakePluginManager manager = new FakePluginManager();
        FakeServer server = new FakeServer(manager,storage);
        WebPlugin plugin = new WebPlugin();
        PluginDescription description = new PluginDescription();
        description.name = "MBB-Web";
        description.version = "test";
        description.apiVersion = "0.3";
        plugin.initPlugin(server,description,new PluginLogger("MBB-Web",null),data.getAbsolutePath());
        manager.web = plugin;
        try {
            plugin.onEnable();
            if (!"512".equals(System.getProperty("jdk.httpserver.maxConnections"))
                    || !"60".equals(System.getProperty("sun.net.httpserver.maxRspTime"))) {
                throw new AssertionError("HttpServer 安全属性未在启动前设置");
            }
            String base = "http://127.0.0.1:"+port;
            HttpResult index = request("GET",base+"/",null,null,null);
            assertStatus(index,200);
            if (index.body.indexOf("MoBoxBot 控制台") < 0) throw new AssertionError("首页内容缺失");
            if (!"nosniff".equals(index.nosniff)) throw new AssertionError("缺少安全响应头");

            HttpResult unauthorized = request("GET",base+"/api/overview",null,null,null);
            assertStatus(unauthorized,401);

            String loginBody = "{\"token\":\"test-token-123456789012345678901234\"}";
            HttpResult login = request("POST",base+"/api/login",loginBody,null,"127.0.0.1");
            assertStatus(login,200);
            String cookie = cookie(login.setCookie);
            if (cookie.isEmpty()) throw new AssertionError("登录没有返回会话 Cookie");

            HttpResult overview = request("GET",base+"/api/overview",null,cookie,null);
            assertStatus(overview,200);
            JSONObject overviewJson = JSON.parseObject(overview.body);
            if (!overviewJson.getBooleanValue("status")) throw new AssertionError("总览接口失败");
            if (!"MoBoxBot-Test".equals(overviewJson.getJSONObject("data").getString("botName"))) {
                throw new AssertionError("总览机器人名不正确");
            }

            HttpResult plugins = request("GET",base+"/api/plugins",null,cookie,null);
            assertStatus(plugins,200);
            if (JSON.parseObject(plugins.body).getJSONObject("data").getIntValue("count") < 1) {
                throw new AssertionError("插件列表为空");
            }

            HttpResult noOrigin = request("POST",base+"/api/plugins/action",
                    "{\"name\":\"MBB-Fake\",\"action\":\"reload\"}",cookie,null);
            assertStatus(noOrigin,403);

            HttpResult action = request("POST",base+"/api/plugins/action",
                    "{\"name\":\"MBB-Fake\",\"action\":\"reload\"}",cookie,"127.0.0.1");
            assertStatus(action,200);
            if (!manager.reloaded) throw new AssertionError("插件重载动作没有执行");
        } finally {
            plugin.onDisable();
            delete(data);
        }
    }

    private static HttpResult request(String method,String url,String body,String cookie,
                                      String originMarker) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(5000);
        if (cookie != null) connection.setRequestProperty("Cookie",cookie);
        if (originMarker != null) connection.setRequestProperty("X-MBB-Web","1");
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type","application/json");
            OutputStream output = connection.getOutputStream();
            try {
                output.write(body.getBytes(StandardCharsets.UTF_8));
            } finally {
                output.close();
            }
        }
        int status = connection.getResponseCode();
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = input == null ? "" : read(input);
        HttpResult result = new HttpResult();
        result.status = status;
        result.body = text;
        result.setCookie = connection.getHeaderField("Set-Cookie");
        result.nosniff = connection.getHeaderField("X-Content-Type-Options");
        connection.disconnect();
        return result;
    }

    private static String read(InputStream input) throws Exception {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[2048];
            int count;
            while ((count = input.read(buffer)) > 0) output.write(buffer,0,count);
            return new String(output.toByteArray(),StandardCharsets.UTF_8);
        } finally {
            input.close();
        }
    }

    private static String cookie(String value) {
        if (value == null || value.isEmpty()) return "";
        int index = value.indexOf(';');
        return index < 0 ? value : value.substring(0,index);
    }

    private static void assertStatus(HttpResult result,int expected) {
        if (result.status != expected) {
            throw new AssertionError("HTTP 状态应为 "+expected+"，实际 "+result.status+"："+result.body);
        }
    }

    private static void delete(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) delete(child);
        }
        file.delete();
    }

    private static class HttpResult {
        private int status;
        private String body = "";
        private String setCookie = "";
        private String nosniff = "";
    }

    private static class ChunkOutput extends OutputStream {
        private int total;
        private int maxWrite;

        @Override public void write(int value) {
            total++;
            maxWrite = Math.max(maxWrite,1);
        }

        @Override public void write(byte[] data,int offset,int length) {
            if (data != null && length > 0) {
                total += length;
                maxWrite = Math.max(maxWrite,length);
            }
        }
    }

    private static class FakeStorage implements StorageService {
        @Override public String get(Plugin plugin,String key) { return null; }
        @Override public void set(Plugin plugin,String key,String value) { }
        @Override public void remove(Plugin plugin,String key) { }
        @Override public List<JSONObject> query(String sql,Object... params) { return new ArrayList<>(); }
        @Override public JSONObject queryOne(String sql,Object... params) { return null; }
        @Override public int update(String sql,Object... params) { return 1; }
        @Override public long insert(String sql,Object... params) { return 1L; }
    }

    private static class FakePluginManager implements PluginManager {
        private Plugin web;
        private boolean reloaded;

        @Override public Plugin getPlugin(String name) {
            return "MBB-Web".equals(name) || "MBB-Fake".equals(name) ? web : null;
        }
        @Override public List<Plugin> getPlugins() { return Arrays.asList(web); }
        @Override public boolean isEnabled(String name) { return true; }
        @Override public void registerListener(Plugin plugin,Listener listener) { }
        @Override public void registerCommand(Plugin plugin,BotCommand command) { }
        @Override public boolean registerService(Plugin plugin,PluginService service) { return true; }
        @Override public PluginService getService(String name) { return null; }
        @Override public void runTask(Plugin plugin,Runnable task) { }
        @Override public void runTaskLater(Plugin plugin,Runnable task,long delaySeconds) { }
        @Override public void runTaskTimer(Plugin plugin,Runnable task,long delaySeconds,long periodSeconds) { }
        @Override public boolean enablePlugin(String name) { return true; }
        @Override public boolean disablePlugin(String name) { return true; }
        @Override public boolean reloadPlugin(String name) { reloaded = true; return true; }
    }

    private static class FakeServer implements Server {
        private final PluginManager manager;
        private final StorageService storage;

        private FakeServer(PluginManager manager,StorageService storage) {
            this.manager = manager;
            this.storage = storage;
        }

        @Override public String getVersion() { return "test"; }
        @Override public String getApiVersion() { return "0.3"; }
        @Override public String getBotName() { return "MoBoxBot-Test"; }
        @Override public PluginManager getPluginManager() { return manager; }
        @Override public EventBus getEventBus() { return null; }
        @Override public OneBotClient getOneBotClient() { return null; }
        @Override public StorageService getStorage() { return storage; }
        @Override public void reloadConfig() { }
        @Override public List<CommandInfo> getCommandList() { return new ArrayList<>(); }
        @Override public List<Long> getAdminList() { return Arrays.asList(1L); }
        @Override public List<Long> getOwnerList() { return Arrays.asList(1L); }
        @Override public boolean addAdmin(long userID) { return true; }
        @Override public boolean removeAdmin(long userID) { return true; }
        @Override public List<PluginInfo> getPluginInfoList() {
            PluginInfo webInfo = new PluginInfo();
            webInfo.name = "MBB-Web";
            webInfo.version = "V0.1.0.0.1543";
            webInfo.author = "MoBoxLab";
            webInfo.description = "测试控制台";
            webInfo.enabled = true;
            webInfo.listenerCount = 1;
            webInfo.commandCount = 1;
            PluginInfo fake = new PluginInfo();
            fake.name = "MBB-Fake";
            fake.version = "V0.0.1.0.0000";
            fake.author = "Test";
            fake.description = "测试插件";
            fake.enabled = true;
            return Arrays.asList(webInfo,fake);
        }
    }
}
