package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Command.BotCommand;
import org.moboxlab.moboxbot.API.Command.CommandPermission;
import org.moboxlab.moboxbot.API.Command.CommandSender;

import java.util.Arrays;
import java.util.List;

/**
 * /web 控制台管理命令。
 */
public class WebCommand extends BotCommand {
    private final WebPlugin plugin;

    public WebCommand(WebPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public List<String> prefix() {
        return Arrays.asList("web");
    }

    @Override
    public CommandPermission permission() {
        return CommandPermission.BOT_ADMIN;
    }

    @Override
    public int cooldownSeconds() {
        return 3;
    }

    @Override
    public String description() {
        return "查看或重载 MoBoxBot Web 控制台";
    }

    @Override
    public List<String> usage() {
        return Arrays.asList("/web status","/web reload");
    }

    @Override
    public boolean execute(CommandSender sender,String[] args) {
        String action = args != null && args.length > 1 ? args[1].toLowerCase() : "status";
        if ("reload".equals(action)) {
            boolean success = plugin.reloadWeb();
            sender.sendMessage(success ? "MBB-Web 已重载。" : "MBB-Web 重载失败，请查看控制台日志。");
            return true;
        }
        JSONObject status = plugin.status();
        sender.sendMessage("MBB-Web：\n"
                +"状态："+(status.getBooleanValue("status") ? "运行中" : "未运行")+"\n"
                +"地址："+status.getString("url"));
        return true;
    }
}
