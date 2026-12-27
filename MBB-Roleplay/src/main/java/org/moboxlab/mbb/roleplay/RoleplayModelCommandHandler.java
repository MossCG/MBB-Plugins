package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Command.CommandSender;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 按群查看或切换群文本推理模型。
 */
public class RoleplayModelCommandHandler {
    private final RoleplayCommand command;

    public RoleplayModelCommandHandler(RoleplayCommand command) {
        this.command = command;
    }

    void handleModel(CommandSender sender,String[] args) {
        long groupID = sender == null ? 0L : sender.getGroupID();
        if (groupID <= 0) {
            if (sender != null) sender.sendMessage("请在群聊中使用。");
            return;
        }
        String action = args != null && args.length > 2
                ? args[2].trim().toLowerCase(Locale.ROOT) : "status";
        if (action.isEmpty() || "status".equals(action)) {
            sender.sendMessage(formatStatus(command.service().groupReplyProfileStatus(groupID)));
            return;
        }
        if ("set".equals(action)) {
            String profile = command.joinArgs(args,3);
            if (profile.isEmpty()) {
                sender.sendMessage("用法：/role model set <profile>");
                return;
            }
            RoleplayGroupReplyProfileService.OperationResult result =
                    command.service().setGroupReplyProfile(groupID,profile);
            if (result.success && result.resolution != null) {
                sender.sendMessage(result.message
                        +"\n实际生效："+result.resolution.effectiveProfile
                        +"（"+sourceLabel(result.resolution.source)+"）"
                        +"\nprofile 窗口："+windowText(result.resolution.effectiveContextWindow)
                        +"\n有效窗口："+result.resolution.effectiveTokenLimit+" Token");
            } else {
                sender.sendMessage(result.message);
            }
            return;
        }
        if ("reset".equals(action)) {
            RoleplayGroupReplyProfileService.OperationResult result =
                    command.service().resetGroupReplyProfile(groupID);
            sender.sendMessage(result.message);
            return;
        }
        sender.sendMessage("用法：/role model status | /role model set <profile> | /role model reset");
    }

    /**
     * 只输出 profile 名称和生效关系，不透传 MBB-AI status 里的 baseUrl 等配置。
     */
    static String formatStatus(JSONObject status) {
        JSONObject value = status == null ? new JSONObject(true) : status;
        String configured = display(value.getString("defaultProfile"),"未知");
        String saved = display(value.getString("savedProfile"),"");
        String effective = display(value.getString("effectiveProfile"),"未知");
        int defaultWindow = value.getIntValue("defaultContextWindow");
        int savedWindow = value.getIntValue("savedContextWindow");
        int effectiveWindow = value.getIntValue("effectiveContextWindow");
        StringBuilder message = new StringBuilder();
        message.append("当前群文本推理模型：")
                .append("\n配置默认：").append(configured)
                .append("（窗口：").append(windowText(defaultWindow)).append("）")
                .append("\n群保存覆盖：").append(saved.isEmpty()
                        ? "未设置（继承配置默认）" : saved+"（窗口："+windowText(savedWindow)+"）")
                .append("\n实际生效：").append(effective)
                .append("（窗口：").append(windowText(effectiveWindow)).append("）")
                .append("\n实际 profile 窗口：").append(windowText(effectiveWindow))
                .append("\n全局窗口上限：").append(value.getLongValue("globalTokenLimit")).append(" Token")
                .append("\n有效窗口：").append(value.getLongValue("effectiveTokenLimit")).append(" Token")
                .append("\n来源：").append(sourceLabel(value.getString("source")))
                .append("\n作用范围：本群全部文本推理与上下文链路（视觉、向量、私聊和非群后台任务除外）");
        if (!value.getBooleanValue("contextWindowKnown")) {
            message.append("\n窗口状态：未知，沿用全局窗口上限");
        }
        if (value.getBooleanValue("windowTooSmall")) {
            message.append("\n窗口告警：profile 窗口小于当前稳定提示词与固定预留，无法正常回复");
        }
        if (value.getBooleanValue("fallback")) {
            String reason = display(value.getString("reason"),"已保存 profile 当前不可用");
            message.append("\n回退原因：").append(reason)
                    .append("（群覆盖仍保留，profile 恢复后自动继续生效）");
        }
        boolean available = value.getBooleanValue("available");
        List<String> names = profileNames(value.getJSONArray("profiles"));
        if (!available) {
            message.append("\nMBB-AI 可用 profile：无法读取（MBB-AI 未启用或 status 调用失败）");
        } else if (names.isEmpty()) {
            message.append("\nMBB-AI 可用 profile：无");
        } else {
            message.append("\nMBB-AI 可用 profile：").append(join(names,"、"));
            if (!names.contains(effective)) {
                message.append("\n提示：实际生效 profile 不在当前 MBB-AI 列表中，模型调用会沿用现有失败路径。");
            }
        }
        return message.toString();
    }

    private static List<String> profileNames(JSONArray profiles) {
        List<String> names = new ArrayList<>();
        if (profiles == null) return names;
        for (Object item : profiles) {
            String name = item == null ? "" : String.valueOf(item).trim();
            if (!name.isEmpty()) names.add(name);
        }
        return names;
    }

    private static String sourceLabel(String source) {
        String value = source == null ? "" : source.trim();
        if ("default".equals(value)) return "配置默认（aiProfile）";
        if ("group".equals(value)) return "本群覆盖";
        if ("default-fallback".equals(value)) return "覆盖不可用，回退配置默认";
        return value.isEmpty() ? "未知" : value;
    }

    private static String display(String value,String fallback) {
        String text = value == null ? "" : value.trim();
        return text.isEmpty() ? fallback : text;
    }

    private static String windowText(int value) {
        return value > 0 ? value+" Token" : "未知";
    }

    private static String join(List<String> values,String separator) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (builder.length() > 0) builder.append(separator);
            builder.append(value);
        }
        return builder.toString();
    }
}
