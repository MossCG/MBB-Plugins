package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Command.CommandSender;

import java.util.Locale;

/**
 * 按群查看或切换回复复核层。
 */
public class RoleplayReplyReviewCommandHandler {
    private final RoleplayCommand command;

    public RoleplayReplyReviewCommandHandler(RoleplayCommand command) {
        this.command = command;
    }

    void handleReplyReview(CommandSender sender,String[] args) {
        long groupID = sender == null ? 0L : sender.getGroupID();
        if (groupID <= 0) {
            if (sender != null) sender.sendMessage("请在群聊中使用。");
            return;
        }
        String action = args != null && args.length > 2
                ? args[2].trim().toLowerCase(Locale.ROOT) : "status";
        if (action.isEmpty() || "status".equals(action)) {
            sender.sendMessage(formatStatus(command.service().groupReplyReviewStatus(groupID)));
            return;
        }
        if ("on".equals(action) || "off".equals(action)) {
            boolean enabled = "on".equals(action);
            RoleplayGroupReplyReviewService.OperationResult result =
                    command.service().setGroupReplyReview(groupID,enabled);
            if (!result.success) {
                sender.sendMessage(result.message);
                return;
            }
            RoleplayGroupReplyReviewService.Resolution resolution = result.resolution;
            String source = resolution == null ? "" : sourceLabel(resolution.source);
            String message = result.message;
            if (resolution != null) {
                message += "\n实际状态："+(resolution.effectiveEnabled ? "开启" : "关闭")
                        +"（"+source+"）";
            }
            if (!enabled) {
                message += "\n本群后续不再发送复核 AI 请求，也不再执行复核层改写；"
                        +"结构解析、去舞台化清洗、链接过滤和发送前安全兜底仍会保留。";
            }
            sender.sendMessage(message);
            return;
        }
        sender.sendMessage("用法：/role reply-review status | /role reply-review on | /role reply-review off");
    }

    static String formatStatus(JSONObject status) {
        JSONObject value = status == null ? new JSONObject(true) : status;
        boolean global = value.getBooleanValue("globalEnabled");
        boolean effective = value.getBooleanValue("effectiveEnabled");
        String override = value.getString("groupOverrideMode");
        String source = value.getString("source");
        return "回复复核层："
                +"\n全局配置："+stateText(global)
                +"\n本群覆盖："+overrideText(override)
                +"\n实际状态："+stateText(effective)
                +"\n来源："+sourceLabel(source);
    }

    private static String overrideText(String mode) {
        if ("on".equals(mode)) return "开启（覆盖全局）";
        if ("off".equals(mode)) return "关闭（覆盖全局）";
        return "跟随全局";
    }

    private static String sourceLabel(String source) {
        if ("group".equals(source)) return "本群覆盖";
        if ("global".equals(source)) return "全局配置";
        return "未知";
    }

    private static String stateText(boolean enabled) {
        return enabled ? "开启" : "关闭";
    }
}
