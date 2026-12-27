package org.moboxlab.mbb.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.PluginService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * AI 公共服务实现
 */
public class AIService implements PluginService {
    private final AIPlugin plugin;
    private final AIStatsService stats;
    private volatile AIConfig config;
    private volatile Semaphore semaphore;
    private final Map<String,CacheEntry> cache = new LinkedHashMap<String,CacheEntry>(16,0.75f,true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String,CacheEntry> eldest) {
            return size() > 100;
        }
    };

    private static class CacheEntry {
        private final long expireTime;
        private final JSONObject result;

        private CacheEntry(long expireTime,JSONObject result) {
            this.expireTime = expireTime;
            this.result = result;
        }
    }

    public AIService(AIPlugin plugin,AIConfig config,AIStatsService stats) {
        this.plugin = plugin;
        this.stats = stats;
        reload(config);
    }

    @Override
    public String getName() {
        return "MBB-AI";
    }

    @Override
    public JSONObject call(String action,JSONObject params) {
        if (action == null) return error("缺少 AI 动作名！","action",false);
        if ("status".equalsIgnoreCase(action)) return status();
        if ("usage".equalsIgnoreCase(action)) return usage(params);
        if ("reload".equalsIgnoreCase(action)) return reloadAction();
        if (!config.enable) return error("AI 服务当前已关闭！","disabled",false);
        if ("chat".equalsIgnoreCase(action)) return chat(params,"chat");
        if ("complete".equalsIgnoreCase(action)) return complete(params);
        if ("embed".equalsIgnoreCase(action)) return embed(params);
        return error("不支持的 AI 动作："+action,"action",false);
    }

    public void reload(AIConfig newConfig) {
        this.config = newConfig;
        this.semaphore = new Semaphore(newConfig.maxConcurrent,true);
    }

    private JSONObject chat(JSONObject params,String action) {
        if (params == null) return error("chat 参数不能为空！","params",false);
        JSONArray messages = params.getJSONArray("messages");
        if (messages == null || messages.isEmpty()) {
            String prompt = params.getString("prompt");
            if (prompt == null || prompt.trim().isEmpty()) return error("messages 不能为空！","params",false);
            messages = new JSONArray();
            messages.add(message("user",prompt));
        }
        String profileName = params.getString("profile");
        AIProfile profile = config.getProfile(profileName);
        if (profile == null) {
            return error("没有找到 AI 模型配置："+(profileName == null ? config.defaultProfile : profileName),"profile",false);
        }
        String taskName = params.getString("taskName");
        String promptVersion = params.getString("promptVersion");
        long startTime = System.currentTimeMillis();
        boolean toolRequest = params.getJSONArray("tools") != null;
        String cacheKey = cacheKey(profile,messages,params);
        JSONObject cached = toolRequest ? null : getCache(cacheKey);
        if (cached != null) {
            stats.record(profile,action,taskName,promptVersion,true,true,0L,null);
            return cached;
        }

        boolean acquired = false;
        int timeoutSeconds = timeoutSeconds(profile,params);
        try {
            acquired = semaphore.tryAcquire(timeoutSeconds,TimeUnit.SECONDS);
            if (!acquired) {
                stats.record(profile,action,taskName,promptVersion,false,false,
                        System.currentTimeMillis() - startTime,null);
                return error("AI 服务当前并发已满，请稍后再试！","busy",true);
            }
            JSONObject result = callWithRetry(profile,messages,params);
            if (result.getBooleanValue("status")) {
                result.put("action",action);
                result.put("profile",profile.name);
                result.put("taskName",taskName == null ? action : taskName);
                result.put("promptVersion",promptVersion == null ? "" : promptVersion);
                result.put("cached",false);
                result.put("content",MarkdownUtil.toPlainText(result.getString("content")));
                stats.record(profile,action,taskName,promptVersion,true,false,
                        System.currentTimeMillis() - startTime,result.getJSONObject("usage"));
                if (!toolRequest && result.getJSONArray("toolCalls") == null) {
                    putCache(cacheKey,result);
                }
            } else {
                stats.record(profile,action,taskName,promptVersion,false,false,
                        System.currentTimeMillis() - startTime,result.getJSONObject("usage"));
            }
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stats.record(profile,action,taskName,promptVersion,false,false,
                    System.currentTimeMillis() - startTime,null);
            return error("AI 服务等待并发许可时被中断！","interrupted",true);
        } finally {
            if (acquired) semaphore.release();
        }
    }

    private JSONObject complete(JSONObject params) {
        if (params == null) return error("complete 参数不能为空！","params",false);
        String prompt = params.getString("prompt");
        if (prompt == null || prompt.trim().isEmpty()) return error("prompt 不能为空！","params",false);
        JSONObject chatParams = new JSONObject(true);
        chatParams.put("profile",params.getString("profile"));
        chatParams.put("temperature",params.get("temperature"));
        chatParams.put("maxTokens",params.get("maxTokens"));
        chatParams.put("reasoningEffort",params.get("reasoningEffort"));
        chatParams.put("timeoutSeconds",params.get("timeoutSeconds"));
        chatParams.put("retryCount",params.get("retryCount"));
        chatParams.put("taskName",params.get("taskName"));
        chatParams.put("promptVersion",params.get("promptVersion"));
        JSONArray messages = new JSONArray();
        messages.add(message("user",prompt));
        chatParams.put("messages",messages);
        return chat(chatParams,"complete");
    }

    private JSONObject embed(JSONObject params) {
        if (params == null) return error("embed 参数不能为空！","params",false);
        Object input = params.get("input");
        if (input == null) input = params.getString("prompt");
        if (input == null || (input instanceof String && String.valueOf(input).trim().isEmpty())) {
            return error("input 不能为空！","params",false);
        }
        String profileName = params.getString("profile");
        AIProfile profile = config.getProfile(profileName);
        if (profile == null) {
            return error("没有找到 AI 模型配置："
                    +(profileName == null ? config.defaultProfile : profileName),"profile",false);
        }
        String taskName = params.getString("taskName");
        String promptVersion = params.getString("promptVersion");
        long startTime = System.currentTimeMillis();
        boolean acquired = false;
        int timeoutSeconds = timeoutSeconds(profile,params);
        try {
            acquired = semaphore.tryAcquire(timeoutSeconds,TimeUnit.SECONDS);
            if (!acquired) {
                stats.record(profile,"embed",taskName,promptVersion,false,false,
                        System.currentTimeMillis() - startTime,null);
                return error("AI 服务当前并发已满，请稍后再试！","busy",true);
            }
            JSONObject result = callEmbedWithRetry(profile,input,params);
            if (result.getBooleanValue("status")) {
                result.put("action","embed");
                result.put("profile",profile.name);
                result.put("taskName",taskName == null ? "embed" : taskName);
                result.put("promptVersion",promptVersion == null ? "" : promptVersion);
            }
            stats.record(profile,"embed",taskName,promptVersion,result.getBooleanValue("status"),
                    false,System.currentTimeMillis() - startTime,result.getJSONObject("usage"));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stats.record(profile,"embed",taskName,promptVersion,false,false,
                    System.currentTimeMillis() - startTime,null);
            return error("AI 服务等待并发许可时被中断！","interrupted",true);
        } finally {
            if (acquired) semaphore.release();
        }
    }

    private JSONObject callEmbedWithRetry(AIProfile profile,Object input,JSONObject params) {
        int attempts = retryCount(params) + 1;
        JSONObject result = null;
        for (int i = 0; i < attempts; i++) {
            if (!"openai".equalsIgnoreCase(profile.provider)) {
                return error("暂不支持 AI 提供方："+profile.provider,"provider",false);
            }
            result = OpenAIProvider.embed(profile,input,params,config.logRequestContent,
                    plugin.getLogger());
            if (result.getBooleanValue("status")) return result;
            if (!result.getBooleanValue("retryable")) return result;
            if (i + 1 < attempts) {
                try {
                    Thread.sleep(300L * (i + 1));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return result == null ? error("AI 服务没有返回结果！","unknown",true) : result;
    }

    private JSONObject callWithRetry(AIProfile profile,JSONArray messages,JSONObject params) {
        int attempts = retryCount(params) + 1;
        JSONObject result = null;
        for (int i = 0; i < attempts; i++) {
            if (!"openai".equalsIgnoreCase(profile.provider)) {
                return error("暂不支持 AI 提供方："+profile.provider,"provider",false);
            }
            result = OpenAIProvider.chat(profile,messages,params,config.logRequestContent,plugin.getLogger());
            if (result.getBooleanValue("status")) return result;
            if (!result.getBooleanValue("retryable")) return result;
            if (i + 1 < attempts) {
                try {
                    Thread.sleep(300L * (i + 1));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return result == null ? error("AI 服务没有返回结果！","unknown",true) : result;
    }

    private JSONObject status() {
        JSONObject result = new JSONObject(true);
        result.put("status",true);
        result.put("enable",config.enable);
        result.put("defaultProfile",config.defaultProfile);
        result.put("maxConcurrent",config.maxConcurrent);
        result.put("cacheSecond",config.cacheSecond);
        result.put("retryCount",config.retryCount);
        result.put("logRequestContent",config.logRequestContent);
        JSONArray profiles = new JSONArray();
        for (String name : config.getProfileNames()) {
            AIProfile profile = config.getProfile(name);
            profiles.add(profileStatus(profile));
        }
        result.put("profiles",profiles);
        return result;
    }

    static JSONObject profileStatus(AIProfile profile) {
        JSONObject item = new JSONObject(true);
        if (profile == null) return item;
        item.put("name",profile.name);
        item.put("provider",profile.provider);
        item.put("model",profile.model);
        item.put("contextWindow",Math.max(0,profile.contextWindow));
        item.put("baseUrl",profile.baseUrl);
        return item;
    }

    private JSONObject usage(JSONObject params) {
        int days = params == null ? 7 : params.getIntValue("days");
        if (days < 1) days = 7;
        JSONObject result = stats.summary(days);
        result.put("cacheSize",cacheSize());
        return result;
    }

    private JSONObject reloadAction() {
        plugin.reloadConfig();
        JSONObject result = status();
        result.put("message","AI 配置已重载！");
        return result;
    }

    private JSONObject getCache(String key) {
        if (config.cacheSecond <= 0) return null;
        synchronized (cache) {
            CacheEntry entry = cache.get(key);
            if (entry == null) return null;
            if (entry.expireTime < System.currentTimeMillis()) {
                cache.remove(key);
                return null;
            }
            JSONObject result = new JSONObject(true);
            result.putAll(entry.result);
            result.put("cached",true);
            return result;
        }
    }

    private void putCache(String key,JSONObject result) {
        if (config.cacheSecond <= 0) return;
        JSONObject copy = new JSONObject(true);
        copy.putAll(result);
        synchronized (cache) {
            cache.put(key,new CacheEntry(System.currentTimeMillis() + config.cacheSecond * 1000L,copy));
        }
    }

    private int cacheSize() {
        synchronized (cache) {
            return cache.size();
        }
    }

    private String cacheKey(AIProfile profile,JSONArray messages,JSONObject params) {
        double temperature = params != null && params.get("temperature") != null
                ? params.getDoubleValue("temperature") : profile.temperature;
        int maxTokens = params != null && params.getIntValue("maxTokens") > 0
                ? params.getIntValue("maxTokens") : profile.maxTokens;
        String sessionId = params == null ? "" : params.getString("sessionId");
        String taskName = params == null ? "" : params.getString("taskName");
        String promptVersion = params == null ? "" : params.getString("promptVersion");
        String reasoningEffort = params == null || params.getString("reasoningEffort") == null
                ? "" : params.getString("reasoningEffort");
        int timeoutSeconds = timeoutSeconds(profile,params);
        int retryCount = retryCount(params);
        return profile.name+"|"+(sessionId == null ? "" : sessionId)+"|"
                +(taskName == null ? "" : taskName)+"|"
                +(promptVersion == null ? "" : promptVersion)+"|"
                +temperature+"|"+maxTokens+"|"+reasoningEffort+"|"+timeoutSeconds+"|"
                +retryCount+"|"+(params == null || params.get("tools") == null
                ? "" : params.get("tools").toString())+"|"
                +(params == null || params.get("tool_choice") == null
                ? "" : params.get("tool_choice").toString())+"|"+messages.toJSONString();
    }

    private int timeoutSeconds(AIProfile profile,JSONObject params) {
        int timeout = params == null ? 0 : params.getIntValue("timeoutSeconds");
        if (timeout <= 0) timeout = profile.timeoutSeconds;
        if (timeout < 1) timeout = 1;
        if (timeout > 600) timeout = 600;
        return timeout;
    }

    private int retryCount(JSONObject params) {
        int retry = params != null && params.get("retryCount") != null
                ? params.getIntValue("retryCount") : config.retryCount;
        if (retry < 0) retry = 0;
        if (retry > 3) retry = 3;
        return retry;
    }

    private JSONObject message(String role,String content) {
        JSONObject message = new JSONObject(true);
        message.put("role",role);
        message.put("content",content);
        return message;
    }

    private JSONObject error(String message,String type,boolean retryable) {
        JSONObject result = new JSONObject(true);
        result.put("status",false);
        result.put("message",message);
        result.put("errorType",type);
        result.put("retryable",retryable);
        return result;
    }
}
