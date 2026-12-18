package org.moboxlab.mbb.web;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Event.EventHandler;
import org.moboxlab.moboxbot.API.Event.EventPriority;
import org.moboxlab.moboxbot.API.Event.GroupMessageEvent;
import org.moboxlab.moboxbot.API.Event.Listener;
import org.moboxlab.moboxbot.API.Event.MetaEvent;
import org.moboxlab.moboxbot.API.Event.NoticeEvent;
import org.moboxlab.moboxbot.API.Event.PrivateMessageEvent;
import org.moboxlab.moboxbot.API.Event.RequestEvent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 控制台运行期间的事件计数，不记录消息正文。
 */
public class WebMetricsListener implements Listener {
    private final AtomicLong groupMessages = new AtomicLong();
    private final AtomicLong privateMessages = new AtomicLong();
    private final AtomicLong notices = new AtomicLong();
    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong metaEvents = new AtomicLong();

    @EventHandler(priority = EventPriority.MONITOR,ignoreCancelled = false)
    public void onGroupMessage(GroupMessageEvent event) {
        groupMessages.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR,ignoreCancelled = false)
    public void onPrivateMessage(PrivateMessageEvent event) {
        privateMessages.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR,ignoreCancelled = false)
    public void onNotice(NoticeEvent event) {
        notices.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR,ignoreCancelled = false)
    public void onRequest(RequestEvent event) {
        requests.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR,ignoreCancelled = false)
    public void onMeta(MetaEvent event) {
        metaEvents.incrementAndGet();
    }

    public JSONObject snapshot() {
        JSONObject result = new JSONObject(true);
        result.put("groupMessages",groupMessages.get());
        result.put("privateMessages",privateMessages.get());
        result.put("notices",notices.get());
        result.put("requests",requests.get());
        result.put("metaEvents",metaEvents.get());
        return result;
    }
}
