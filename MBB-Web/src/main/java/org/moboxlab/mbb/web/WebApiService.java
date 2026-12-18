package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Command.CommandInfo;
import org.moboxlab.moboxbot.API.OneBot.OneBotClient;
import org.moboxlab.moboxbot.API.Plugin;
import org.moboxlab.moboxbot.API.PluginDescription;
import org.moboxlab.moboxbot.API.PluginInfo;
import org.moboxlab.moboxbot.API.PluginManager;
import org.moboxlab.moboxbot.API.Server;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Web 控制台数据投影和受控操作入口。
 */
public class WebApiService {
    private static final String AUDIT_TABLE = "plugin_mbb_web_audit";
    private final Plugin plugin;
    private final WebConfig config;
    private final WebMetricsListener metrics;
    private final long startedAt;

    public WebApiService(Plugin plugin,WebConfig config,WebMetricsListener metrics) {
        this.plugin = plugin;
        this.config = config;
        this.metrics = metrics;
        this.startedAt = System.currentTimeMillis();
    }

    public void init() {
        storage().update("CREATE TABLE IF NOT EXISTS `"+AUDIT_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`action` TEXT NOT NULL DEFAULT '',"
                + "`pluginName` TEXT NOT NULL DEFAULT '',"
                + "`remoteAddress` TEXT NOT NULL DEFAULT '',"
                + "`success` INTEGER NOT NULL DEFAULT 0,"
                + "`message` TEXT NOT NULL DEFAULT '',"
                + "`createTime` INTEGER NOT NULL DEFAULT 0"
                + ")");
        storage().update("CREATE INDEX IF NOT EXISTS `idx_mbb_web_audit_time` "
                + "ON `"+AUDIT_TABLE+"` (`createTime`)");
    }

    public JSONObject overview() {
        Server server = server();
        Runtime runtime = Runtime.getRuntime();
        List<PluginInfo> plugins = safePlugins();
        int enabled = 0;
        int listeners = 0;
        int tasks = 0;
        for (PluginInfo item : plugins) {
            if (item.enabled) enabled++;
            listeners += item.listenerCount;
            tasks += item.taskCount;
        }
        OneBotClient client = server.getOneBotClient();
        JSONObject data = new JSONObject(true);
        data.put("botName",server.getBotName());
        data.put("version",server.getVersion());
        data.put("apiVersion",server.getApiVersion());
        data.put("connected",client != null && client.isConnected());
        data.put("processUptimeMillis",ManagementFactory.getRuntimeMXBean().getUptime());
        data.put("webUptimeMillis",System.currentTimeMillis() - startedAt);
        data.put("memoryUsed",runtime.totalMemory() - runtime.freeMemory());
        data.put("memoryCommitted",runtime.totalMemory());
        data.put("memoryMax",runtime.maxMemory());
        data.put("processors",runtime.availableProcessors());
        data.put("threadCount",ManagementFactory.getThreadMXBean().getThreadCount());
        data.put("ownerCount",safeList(server.getOwnerList()).size());
        data.put("adminCount",safeList(server.getAdminList()).size());
        data.put("pluginCount",plugins.size());
        data.put("enabledPluginCount",enabled);
        data.put("listenerCount",listeners);
        data.put("taskCount",tasks);
        data.put("commandCount",server.getCommandList() == null ? 0 : server.getCommandList().size());
        data.put("metrics",metrics == null ? new JSONObject(true) : metrics.snapshot());
        data.put("recentActions",recentActions(6));
        data.put("serverTime",System.currentTimeMillis());
        return ok("读取运行状态",data);
    }

    public JSONObject plugins() {
        PluginManager manager = server().getPluginManager();
        List<PluginInfo> source = safePlugins();
        List<PluginInfo> sorted = new ArrayList<>(source);
        Collections.sort(sorted,new Comparator<PluginInfo>() {
            @Override
            public int compare(PluginInfo left,PluginInfo right) {
                return safe(left == null ? null : left.name)
                        .compareToIgnoreCase(safe(right == null ? null : right.name));
            }
        });
        JSONArray items = new JSONArray();
        for (PluginInfo info : sorted) {
            if (info == null) continue;
            JSONObject item = new JSONObject(true);
            item.put("name",safe(info.name));
            item.put("version",safe(info.version));
            item.put("author",safe(info.author));
            item.put("description",safe(info.description));
            item.put("enabled",info.enabled);
            item.put("listenerCount",info.listenerCount);
            item.put("commandCount",info.commandCount);
            item.put("taskCount",info.taskCount);
            Plugin loaded = manager == null ? null : manager.getPlugin(info.name);
            PluginDescription description = loaded == null ? null : loaded.getDescription();
            item.put("apiVersion",description == null ? "" : safe(description.apiVersion));
            item.put("depend",stringArray(description == null ? null : description.depend));
            item.put("softDepend",stringArray(description == null ? null : description.softDepend));
            item.put("provides",stringArray(description == null ? null : description.provides));
            item.put("self","MBB-Web".equalsIgnoreCase(info.name));
            items.add(item);
        }
        JSONObject data = new JSONObject(true);
        data.put("items",items);
        data.put("count",items.size());
        return ok("读取插件列表",data);
    }

    public JSONObject commands() {
        List<CommandInfo> source = server().getCommandList();
        List<CommandInfo> sorted = new ArrayList<>();
        if (source != null) sorted.addAll(source);
        Collections.sort(sorted,new Comparator<CommandInfo>() {
            @Override
            public int compare(CommandInfo left,CommandInfo right) {
                return safe(left == null ? null : left.name)
                        .compareToIgnoreCase(safe(right == null ? null : right.name));
            }
        });
        JSONArray items = new JSONArray();
        for (CommandInfo command : sorted) {
            if (command == null) continue;
            JSONObject item = new JSONObject(true);
            item.put("name",safe(command.name));
            item.put("aliases",stringArray(command.aliases));
            item.put("description",safe(command.description));
            item.put("permission",command.permission == null ? "EVERYONE" : command.permission.name());
            item.put("source",safe(command.source));
            item.put("usages",stringArray(command.usages));
            items.add(item);
        }
        JSONObject data = new JSONObject(true);
        data.put("items",items);
        data.put("count",items.size());
        return ok("读取命令列表",data);
    }

    public JSONObject pluginAction(String name,String action,String remote) {
        String pluginName = safe(name);
        String operation = safe(action).toLowerCase();
        if (pluginName.isEmpty()) return error("缺少插件名");
        if (!validAction(operation)) return error("不支持的插件操作");
        if ("MBB-Web".equalsIgnoreCase(pluginName)) {
            return error("MBB-Web 自身只能通过控制台重载或停用");
        }
        PluginManager manager = server().getPluginManager();
        if (manager == null || manager.getPlugin(pluginName) == null) {
            return error("插件不存在："+pluginName);
        }
        boolean success;
        if ("enable".equals(operation)) success = manager.enablePlugin(pluginName);
        else if ("disable".equals(operation)) success = manager.disablePlugin(pluginName);
        else success = manager.reloadPlugin(pluginName);
        String message;
        if (success) message = actionLabel(operation)+"成功："+pluginName;
        else message = actionLabel(operation)+"失败："+pluginName;
        audit(operation,pluginName,remote,success,message);
        JSONObject data = new JSONObject(true);
        data.put("pluginName",pluginName);
        data.put("action",operation);
        data.put("enabled",manager.isEnabled(pluginName));
        JSONObject result = success ? ok(message,data) : error(message);
        if (!success) result.put("data",data);
        return result;
    }

    public JSONObject statusData() {
        JSONObject data = new JSONObject(true);
        data.put("url",config.url());
        data.put("bindHost",config.bindHost);
        data.put("port",config.port);
        data.put("secureCookie",config.secureCookie);
        data.put("sessionHours",config.sessionHours);
        return data;
    }

    static boolean validAction(String action) {
        return "enable".equals(action) || "disable".equals(action) || "reload".equals(action);
    }

    private JSONArray recentActions(int limit) {
        List<JSONObject> rows = storage().query("SELECT * FROM `"+AUDIT_TABLE+"` "
                + "ORDER BY `ID` DESC LIMIT "+Math.max(1,limit));
        JSONArray items = new JSONArray();
        if (rows == null) return items;
        for (JSONObject row : rows) {
            if (row == null) continue;
            JSONObject item = new JSONObject(true);
            item.put("action",safe(row.getString("action")));
            item.put("pluginName",safe(row.getString("pluginName")));
            item.put("remoteAddress",safe(row.getString("remoteAddress")));
            item.put("success",row.getIntValue("success") == 1);
            item.put("message",safe(row.getString("message")));
            item.put("createTime",row.getLongValue("createTime"));
            items.add(item);
        }
        return items;
    }

    private void audit(String action,String pluginName,String remote,boolean success,String message) {
        storage().insert("INSERT INTO `"+AUDIT_TABLE+"` "
                        + "(`action`,`pluginName`,`remoteAddress`,`success`,`message`,`createTime`) "
                        + "VALUES (?,?,?,?,?,?)",
                action,pluginName,shortText(remote,80),success ? 1 : 0,
                shortText(message,300),System.currentTimeMillis());
        storage().update("DELETE FROM `"+AUDIT_TABLE+"` WHERE `ID` NOT IN "
                + "(SELECT `ID` FROM `"+AUDIT_TABLE+"` ORDER BY `ID` DESC LIMIT 2000)");
    }

    private List<PluginInfo> safePlugins() {
        List<PluginInfo> plugins = server().getPluginInfoList();
        return plugins == null ? new ArrayList<PluginInfo>() : plugins;
    }

    private List<Long> safeList(List<Long> values) {
        return values == null ? new ArrayList<Long>() : values;
    }

    private JSONArray stringArray(List<String> values) {
        JSONArray result = new JSONArray();
        if (values == null) return result;
        for (String value : values) result.add(safe(value));
        return result;
    }

    private String actionLabel(String action) {
        if ("enable".equals(action)) return "启用插件";
        if ("disable".equals(action)) return "停用插件";
        return "重载插件";
    }

    private String shortText(String value,int max) {
        String text = safe(value);
        return text.length() <= max ? text : text.substring(0,max);
    }

    private Server server() {
        return plugin.getServer();
    }

    private StorageService storage() {
        return plugin.getServer().getStorage();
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
        result.put("message",message);
        return result;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
