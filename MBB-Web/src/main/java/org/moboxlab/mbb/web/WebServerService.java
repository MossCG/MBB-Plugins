package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.moboxlab.moboxbot.API.Plugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * JDK HttpServer 控制台入口。
 */
public class WebServerService {
    private static final int WRITE_CHUNK_SIZE = 4096;
    private final Plugin plugin;
    private final WebConfig config;
    private final WebAuthService auth;
    private final WebApiService api;
    private final Map<String,byte[]> resources = new HashMap<>();
    private volatile HttpServer server;
    private volatile ExecutorService executor;

    public WebServerService(Plugin plugin,WebConfig config,WebAuthService auth,WebApiService api) {
        this.plugin = plugin;
        this.config = config;
        this.auth = auth;
        this.api = api;
    }

    public synchronized void start() throws IOException {
        if (server != null) return;
        applyHttpServerProperties();
        loadResource("index.html","index.html");
        loadResource("app.css","app.css");
        loadResource("app.js","app.js");
        HttpServer created = HttpServer.create(new InetSocketAddress(config.bindHost,config.port),64);
        ExecutorService pool = Executors.newFixedThreadPool(config.workerThreads,new ThreadFactory() {
            private int index = 0;
            @Override
            public synchronized Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable,"MBB-Web-"+(++index));
                thread.setDaemon(true);
                return thread;
            }
        });
        created.setExecutor(pool);
        created.createContext("/",this::handle);
        created.start();
        executor = pool;
        server = created;
    }

    public synchronized void stop() {
        HttpServer current = server;
        server = null;
        if (current != null) current.stop(1);
        ExecutorService pool = executor;
        executor = null;
        if (pool != null) pool.shutdownNow();
    }

    public boolean running() {
        return server != null;
    }

    private void handle(HttpExchange exchange) {
        try {
            route(exchange);
        } catch (UncheckedIOException e) {
            throw e;
        } catch (Exception e) {
            plugin.getLogger().sendWarn("[Web] 请求处理失败："+safe(e.getMessage()));
            try {
                sendJson(exchange,500,error("控制台请求处理失败"),null);
            } catch (UncheckedIOException writeError) {
                throw writeError;
            }
        } finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI() == null ? "/" : exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod() == null ? "" : exchange.getRequestMethod().toUpperCase();
        if ("/".equals(path)) {
            if (!"GET".equals(method)) {
                sendJson(exchange,405,error("请求方法不允许"),null);
                return;
            }
            sendResource(exchange,"index.html","text/html; charset=utf-8");
            return;
        }
        if ("/app.css".equals(path)) {
            sendResource(exchange,"app.css","text/css; charset=utf-8");
            return;
        }
        if ("/app.js".equals(path)) {
            sendResource(exchange,"app.js","application/javascript; charset=utf-8");
            return;
        }
        if ("/favicon.ico".equals(path)) {
            sendBytes(exchange,204,new byte[0],"image/x-icon",null);
            return;
        }
        if (path != null && path.startsWith("/api/")) {
            handleApi(exchange,path,method);
            return;
        }
        sendJson(exchange,404,error("页面不存在"),null);
    }

    private void handleApi(HttpExchange exchange,String path,String method) throws IOException {
        if ("/api/login".equals(path)) {
            if (!"POST".equals(method)) {
                sendJson(exchange,405,error("请求方法不允许"),null);
                return;
            }
            JSONObject body = readJson(exchange,config.maxBodyBytes);
            String token = body == null ? "" : safe(body.getString("token"));
            String session = auth.login(token,remoteAddress(exchange));
            if (session == null) {
                sendJson(exchange,401,error("访问口令不正确或尝试次数过多"),null);
                return;
            }
            Map<String,String> headers = new HashMap<>();
            headers.put("Set-Cookie",auth.cookieHeader(session));
            sendJson(exchange,200,ok("登录成功",new JSONObject(true)),headers);
            return;
        }
        if ("/api/logout".equals(path)) {
            if (!requirePost(exchange,method)) return;
            if (!writeRequest(exchange)) {
                sendJson(exchange,403,error("缺少请求来源标记"),null);
                return;
            }
            auth.logout(exchange);
            Map<String,String> headers = new HashMap<>();
            headers.put("Set-Cookie",auth.expiredCookieHeader());
            sendJson(exchange,200,ok("已退出登录",new JSONObject(true)),headers);
            return;
        }
        if ("/api/session".equals(path)) {
            if (!"GET".equals(method)) {
                sendJson(exchange,405,error("请求方法不允许"),null);
                return;
            }
            JSONObject data = new JSONObject(true);
            data.put("authenticated",auth.authenticated(exchange));
            sendJson(exchange,200,ok("读取会话状态",data),null);
            return;
        }
        if (!auth.authenticated(exchange)) {
            sendJson(exchange,401,error("登录已失效，请重新登录"),null);
            return;
        }
        if ("/api/overview".equals(path)) {
            if (!requireGet(exchange,method)) return;
            sendJson(exchange,200,api.overview(),null);
            return;
        }
        if ("/api/plugins".equals(path)) {
            if (!requireGet(exchange,method)) return;
            sendJson(exchange,200,api.plugins(),null);
            return;
        }
        if ("/api/commands".equals(path)) {
            if (!requireGet(exchange,method)) return;
            sendJson(exchange,200,api.commands(),null);
            return;
        }
        if ("/api/plugins/action".equals(path)) {
            if (!requirePost(exchange,method)) return;
            if (!writeRequest(exchange)) {
                sendJson(exchange,403,error("缺少请求来源标记"),null);
                return;
            }
            JSONObject body = readJson(exchange,config.maxBodyBytes);
            String name = body == null ? "" : safe(body.getString("name"));
            String action = body == null ? "" : safe(body.getString("action"));
            JSONObject result = api.pluginAction(name,action,remoteAddress(exchange));
            sendJson(exchange,result.getBooleanValue("status") ? 200 : 400,result,null);
            return;
        }
        sendJson(exchange,404,error("接口不存在"),null);
    }

    private boolean requireGet(HttpExchange exchange,String method) {
        if ("GET".equals(method)) return true;
        sendJson(exchange,405,error("请求方法不允许"),null);
        return false;
    }

    private boolean requirePost(HttpExchange exchange,String method) {
        if ("POST".equals(method)) return true;
        sendJson(exchange,405,error("请求方法不允许"),null);
        return false;
    }

    private boolean writeRequest(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("X-MBB-Web");
        return "1".equals(value);
    }

    private JSONObject readJson(HttpExchange exchange,int maxBytes) throws IOException {
        byte[] body = readBody(exchange.getRequestBody(),maxBytes);
        if (body.length == 0) return new JSONObject(true);
        try {
            return JSON.parseObject(new String(body,StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] readBody(InputStream input,int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int read;
        while ((read = input.read(buffer)) > 0) {
            if (output.size() + read > maxBytes) throw new IOException("请求体过大");
            output.write(buffer,0,read);
        }
        return output.toByteArray();
    }

    private void sendResource(HttpExchange exchange,String name,String contentType) throws IOException {
        byte[] data = resources.get(name);
        if (data == null) {
            sendJson(exchange,404,error("资源不存在"),null);
            return;
        }
        sendBytes(exchange,200,data,contentType,null);
    }

    private void sendJson(HttpExchange exchange,int status,JSONObject body,
                          Map<String,String> extraHeaders) {
        byte[] data = JSON.toJSONString(body).getBytes(StandardCharsets.UTF_8);
        sendBytes(exchange,status,data,"application/json; charset=utf-8",extraHeaders);
    }

    private void sendBytes(HttpExchange exchange,int status,byte[] data,String contentType,
                           Map<String,String> extraHeaders) {
        try {
            exchange.getResponseHeaders().set("Content-Type",contentType);
            exchange.getResponseHeaders().set("Cache-Control","no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options","nosniff");
            exchange.getResponseHeaders().set("X-Frame-Options","DENY");
            exchange.getResponseHeaders().set("Referrer-Policy","no-referrer");
            exchange.getResponseHeaders().set("Permissions-Policy","camera=(), microphone=(), geolocation=()");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; script-src 'self'; style-src 'self'; "
                            +"img-src 'self' data:; connect-src 'self'; object-src 'none'; "
                            +"base-uri 'self'; form-action 'self'; frame-ancestors 'none'");
            if (extraHeaders != null) {
                for (Map.Entry<String,String> entry : extraHeaders.entrySet()) {
                    exchange.getResponseHeaders().set(entry.getKey(),entry.getValue());
                }
            }
            if (status == 204) {
                exchange.sendResponseHeaders(status,-1);
                return;
            }
            exchange.sendResponseHeaders(status,data.length);
            OutputStream output = exchange.getResponseBody();
            writeChunked(output,data);
        } catch (Exception e) {
            plugin.getLogger().sendWarn("[Web] 响应写出失败："+safe(e.getMessage()));
            throw writeFailed(e);
        }
    }

    private void loadResource(String resourceName,String key) throws IOException {
        InputStream input = WebServerService.class.getResourceAsStream("/web/"+resourceName);
        if (input == null) throw new IOException("缺少 Web 资源："+resourceName);
        try {
            resources.put(key,readAll(input));
        } finally {
            input.close();
        }
    }

    private byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) > 0) output.write(buffer,0,read);
        return output.toByteArray();
    }

    static void writeChunked(OutputStream output,byte[] data) throws IOException {
        if (data == null || data.length == 0) return;
        int offset = 0;
        while (offset < data.length) {
            int length = Math.min(WRITE_CHUNK_SIZE,data.length - offset);
            output.write(data,offset,length);
            offset += length;
        }
    }

    private RuntimeException writeFailed(Exception error) {
        if (error instanceof UncheckedIOException) return (UncheckedIOException)error;
        return new UncheckedIOException(new IOException("Web 响应写出失败",error));
    }

    private void applyHttpServerProperties() {
        applyProperty("jdk.httpserver.maxConnections",512);
        applyProperty("sun.net.httpserver.maxRspTime",60);
        applyProperty("sun.net.httpserver.maxIdleConnections",200);
        applyProperty("sun.net.httpserver.idleInterval",30);
        applyProperty("sun.net.httpserver.maxReqTime",60);
    }

    private void applyProperty(String key,int value) {
        if (System.getProperty(key) == null) System.setProperty(key,String.valueOf(value));
    }

    private String remoteAddress(HttpExchange exchange) {
        if (exchange == null || exchange.getRemoteAddress() == null) return "";
        if (exchange.getRemoteAddress().getAddress() == null) return "";
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    private JSONObject ok(String message,JSONObject data) {
        JSONObject result = new JSONObject(true);
        result.put("status",true);
        result.put("message",message);
        result.put("data",data == null ? new JSONObject(true) : data);
        return result;
    }

    private JSONObject error(String message) {
        JSONObject result = new JSONObject(true);
        result.put("status",false);
        result.put("message",message == null ? "请求失败" : message);
        return result;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
