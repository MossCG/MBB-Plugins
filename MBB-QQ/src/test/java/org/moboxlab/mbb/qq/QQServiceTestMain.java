package org.moboxlab.mbb.qq;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.List;

/**
 * QQ 群成员导出数据整理回归测试。
 */
public class QQServiceTestMain {
    public static void main(String[] args) {
        JSONArray rows = new JSONArray();
        rows.add(member(10003L));
        rows.add(member(10001L));
        rows.add(member(10003L));
        rows.add(member("10002"));
        rows.add(member(0L));
        rows.add("invalid");

        List<Long> ids = QQService.parseMemberIDs(rows);
        if (ids.size() != 3 || ids.get(0) != 10001L || ids.get(1) != 10002L
                || ids.get(2) != 10003L) {
            throw new AssertionError("群成员 QQ 必须去重并按数字升序排列");
        }
        String text = QQService.memberListText(ids);
        if (!"10001\n10002\n10003\n".equals(text)) {
            throw new AssertionError("群成员导出文本必须一行一个 QQ");
        }
    }

    private static JSONObject member(Object userID) {
        JSONObject row = new JSONObject(true);
        row.put("user_id",userID);
        return row;
    }
}
