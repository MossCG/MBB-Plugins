package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Plugin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 角色台词语料检索
 */
public class RoleplaySpeechCorpusService {
    private final Plugin plugin;
    private final RoleplayService service;
    private volatile RoleplayConfig config;
    private volatile Map<String,Corpus> corpora = new ConcurrentHashMap<>();

    private static class Corpus {
        List<SpeechCorpusEntry> entries = new ArrayList<>();
        String path = "";
    }

    public RoleplaySpeechCorpusService(Plugin plugin,RoleplayConfig config,RoleplayService service) {
        this.plugin = plugin;
        this.config = config;
        this.service = service;
    }

    public void init() {
        reload(config);
    }

    public void reload(RoleplayConfig config) {
        this.config = config;
        corpora = new ConcurrentHashMap<>();
    }

    public int count() {
        return count(0L);
    }

    public int count(long groupID) {
        return corpus(groupID).entries.size();
    }

    public String getCorpusPath() {
        return corpus(0L).path;
    }

    public String promptText(String query,String context) {
        return promptText(query,context,"","");
    }

    /**
     * 带情绪与场景提示的检索。
     * 情绪与场景是加成而不是过滤条件：语料里 neutral 占大多数，
     * 硬过滤会把可用台词砍掉大半，加成只影响同类候选之间的排序。
     */
    public String promptText(String query,String context,String emotionHint,String sceneHint) {
        return promptText(0L,query,context,emotionHint,sceneHint);
    }

    public String promptText(long groupID,String query,String context,
                             String emotionHint,String sceneHint) {
        List<SpeechCorpusEntry> selected = retrieve(groupID,query,context,emotionHint,sceneHint,
                config.speechRetrievalCount,config.speechRetrievalMaxChars);
        if (selected.isEmpty()) return "";
        StringBuilder builder = new StringBuilder(
                "群聊语气示例（只参考长短、停顿和说话态度；不要照抄，不要沿用具体话题、剧情称呼、"
                        +"职业内容、项目进度或戏剧化节奏；不要模仿示例里的笑声位置，也不要把“哈哈”加在句尾）：\n");
        for (SpeechCorpusEntry entry : selected) {
            if (isLaughterHeavy(entry.text)) continue;
            builder.append("- ").append(entry.text).append("\n");
        }
        return builder.toString().endsWith("：\n") ? "" : builder.toString();
    }

    static boolean isLaughterHeavy(String text) {
        String value = text == null ? "" : text.replaceAll("[\\p{P}\\p{S}\\s]","");
        if (value.isEmpty()) return false;
        int laughs = 0;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '哈' || current == '呵' || current == '嘿') laughs++;
        }
        return laughs >= 3 || (value.length() <= 12 && value.startsWith("啊哈"));
    }

    public JSONArray search(String query,int limit) {
        return search(0L,query,limit);
    }

    public JSONArray search(long groupID,String query,int limit) {
        JSONArray result = new JSONArray();
        List<SpeechCorpusEntry> selected = retrieve(groupID,query,"","","",limit,Integer.MAX_VALUE);
        for (SpeechCorpusEntry entry : selected) {
            JSONObject item = new JSONObject(true);
            item.put("id",entry.id);
            item.put("text",entry.text);
            item.put("tags",entry.tags);
            item.put("emotion",entry.emotion);
            item.put("scene",entry.scene);
            item.put("weight",entry.weight);
            result.add(item);
        }
        return result;
    }

    public JSONObject stats() {
        return stats(0L);
    }

    public JSONObject stats(long groupID) {
        Corpus corpus = corpus(groupID);
        JSONObject result = new JSONObject(true);
        result.put("enabled",config.speechCorpusEnable);
        result.put("count",corpus.entries.size());
        result.put("path",corpus.path);
        int qqCount = 0;
        Set<String> tags = new LinkedHashSet<>();
        for (SpeechCorpusEntry entry : corpus.entries) {
            tags.addAll(entry.tags);
            if (entry.isQqRegister()) qqCount++;
        }
        result.put("tagCount",tags.size());
        result.put("qqCount",qqCount);
        return result;
    }

    public boolean tooSimilar(String reply) {
        return tooSimilar(0L,reply);
    }

    public boolean tooSimilar(long groupID,String reply) {
        Corpus corpus = corpus(groupID);
        if (!config.speechCorpusEnable || corpus.entries.isEmpty()) return false;
        String normalized = SpeechCorpusEntry.normalize(reply);
        if (normalized.length() < config.speechSimilarityMinChars) return false;
        Set<String> bigrams = SpeechCorpusEntry.bigrams(normalized);
        for (SpeechCorpusEntry entry : corpus.entries) {
            if (dice(bigrams,entry.bigrams) >= config.speechSimilarityThreshold) return true;
        }
        return false;
    }

    private List<SpeechCorpusEntry> retrieve(long groupID,String query,String context,String emotionHint,
                                             String sceneHint,int limit,int maxChars) {
        Corpus corpus = corpus(groupID);
        if (!config.speechCorpusEnable || corpus.entries.isEmpty() || limit <= 0) return new ArrayList<>();
        String queryText = SpeechCorpusEntry.normalize(query);
        String contextText = SpeechCorpusEntry.normalize(context);
        Set<String> queryBigrams = SpeechCorpusEntry.bigrams(queryText);
        Set<String> contextBigrams = SpeechCorpusEntry.bigrams(contextText);
        Set<String> emotions = splitHint(emotionHint);
        String scene = safe(sceneHint).trim();
        if (queryBigrams.isEmpty() && contextBigrams.isEmpty()
                && emotions.isEmpty() && scene.isEmpty()) return new ArrayList<>();

        List<ScoredEntry> scored = new ArrayList<>();
        for (SpeechCorpusEntry entry : corpus.entries) {
            //超过允许等级的剧透台词直接不参与检索
            if (entry.spoiler > config.speechSpoilerLevel) continue;
            double score = dice(queryBigrams,entry.bigrams);
            if (!contextBigrams.isEmpty()) {
                score = score * 0.8 + dice(contextBigrams,entry.bigrams) * 0.2;
            }
            for (String tag : entry.tags) {
                String tagText = SpeechCorpusEntry.normalize(tag);
                if (!tagText.isEmpty() && (queryText.contains(tagText) || contextText.contains(tagText))) {
                    score += 0.12;
                }
            }
            //情绪与场景命中给加成：让“什么场合说哪种话”参与排序，而不是只看字面相似
            if (!emotions.isEmpty() && emotions.contains(entry.emotion)) score += 0.2;
            if (!scene.isEmpty() && scene.equals(entry.scene)) score += 0.12;
            if (entry.isQqRegister()) score += 0.7;
            else score -= 0.08;
            score += (entry.weight - 1.0) * 0.05;
            if (score >= config.speechRetrievalMinScore) scored.add(new ScoredEntry(entry,score));
        }
        Collections.sort(scored,new Comparator<ScoredEntry>() {
            @Override
            public int compare(ScoredEntry left,ScoredEntry right) {
                return Double.compare(right.score,left.score);
            }
        });

        List<SpeechCorpusEntry> result = new ArrayList<>();
        //同一出处最多取一条，避免整批示例都来自同一段剧情、语气高度雷同
        Set<String> usedSources = new LinkedHashSet<>();
        int totalChars = 0;
        for (ScoredEntry scoredEntry : scored) {
            SpeechCorpusEntry entry = scoredEntry.entry;
            String source = safe(entry.source).trim();
            if (!source.isEmpty() && usedSources.contains(source)) continue;
            boolean tooSimilar = false;
            for (SpeechCorpusEntry selected : result) {
                if (dice(entry.bigrams,selected.bigrams) >= 0.85) {
                    tooSimilar = true;
                    break;
                }
            }
            if (tooSimilar) continue;
            if (totalChars + entry.text.length() > maxChars && !result.isEmpty()) break;
            result.add(entry);
            if (!source.isEmpty()) usedSources.add(source);
            totalChars += entry.text.length();
            if (result.size() >= limit) break;
        }
        return result;
    }

    /**
     * 把逗号分隔的情绪提示拆成集合
     */
    private Set<String> splitHint(String value) {
        Set<String> result = new LinkedHashSet<>();
        String text = safe(value).trim();
        if (text.isEmpty()) return result;
        for (String item : text.split(",")) {
            String label = item == null ? "" : item.trim();
            if (!label.isEmpty()) result.add(label);
        }
        return result;
    }

    private Corpus corpus(long groupID) {
        if (!config.speechCorpusEnable) return new Corpus();
        String key = personaKey(service == null ? config.personaFile : service.personaFile(groupID));
        Corpus existing = corpora.get(key);
        if (existing != null) return existing;
        synchronized (corpora) {
            existing = corpora.get(key);
            if (existing == null) {
                existing = loadCorpus(key);
                corpora.put(key,existing);
            }
            return existing;
        }
    }

    private Corpus loadCorpus(String key) {
        Corpus corpus = new Corpus();
        File qqFile = new File(plugin.getDataFolder(),
                config.speechCorpusDirectory+"/speech-corpus-"+key+"-qq.jsonl");
        File storyFile = new File(plugin.getDataFolder(),
                config.speechCorpusDirectory+"/speech-corpus-"+key+".jsonl");
        loadFile(qqFile,"qq",corpus);
        loadFile(storyFile,"story",corpus);
        if (corpus.entries.isEmpty()) {
            plugin.getLogger().sendInfo("[语料] 未找到 "+key+" 的可用台词语料，跳过台词检索");
        } else {
            plugin.getLogger().sendInfo("[语料] 已加载 "+corpus.entries.size()+" 条台词："+corpus.path);
        }
        return corpus;
    }

    private void loadFile(File file,String defaultRegister,Corpus corpus) {
        if (file == null || !file.exists()) return;
        if (!corpus.path.isEmpty()) corpus.path += ",";
        corpus.path += file.getAbsolutePath();
        try {
            List<String> lines = Files.readAllLines(file.toPath(),StandardCharsets.UTF_8);
            int lineNumber = 0;
            for (String line : lines) {
                lineNumber++;
                String text = line == null ? "" : line.trim();
                if (text.isEmpty() || text.startsWith("#")) continue;
                JSONObject json;
                try {
                    json = JSONObject.parseObject(text);
                } catch (Exception e) {
                    plugin.getLogger().sendWarn("[语料] "+file.getName()+" 第 "+lineNumber+" 行不是合法 JSON");
                    continue;
                }
                if (json == null) continue;
                SpeechCorpusEntry entry = new SpeechCorpusEntry();
                entry.id = safe(json.getString("id"));
                entry.role = safe(json.getString("role"));
                entry.text = safe(json.getString("text")).trim();
                entry.emotion = safe(json.getString("emotion"));
                entry.scene = safe(json.getString("scene"));
                entry.register = safe(json.getString("register"));
                if (entry.register.isEmpty()) entry.register = defaultRegister;
                entry.source = safe(json.getString("source"));
                entry.weight = json.get("weight") == null ? 1.0 : json.getDoubleValue("weight");
                entry.spoiler = json.getIntValue("spoiler");
                JSONArray tags = json.getJSONArray("tags");
                if (tags != null) {
                    for (Object tag : tags) {
                        if (tag != null && !String.valueOf(tag).trim().isEmpty()) {
                            entry.tags.add(String.valueOf(tag).trim());
                        }
                    }
                }
                if (entry.text.isEmpty()) continue;
                if (entry.weight <= 0) entry.weight = 1.0;
                if (entry.emotion.isEmpty()) entry.emotion = "neutral";
                if (entry.scene.isEmpty()) entry.scene = "group_chat";
                entry.buildIndex();
                corpus.entries.add(entry);
            }
        } catch (Exception e) {
            plugin.getLogger().sendWarn("[语料] 读取 "+file.getName()+" 失败："+e.getMessage());
        }
    }

    static String personaKey(String personaFile) {
        String value = personaFile == null ? "" : personaFile.trim().toLowerCase();
        if (value.startsWith("persona-")) value = value.substring("persona-".length());
        if (value.endsWith(".json")) value = value.substring(0,value.length() - ".json".length());
        return value.isEmpty() ? "default" : value;
    }

    private double dice(Set<String> left,Set<String> right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) return 0;
        int intersection = 0;
        for (String item : left) {
            if (right.contains(item)) intersection++;
        }
        return 2.0 * intersection / (left.size() + right.size());
    }

    private static class ScoredEntry {
        private final SpeechCorpusEntry entry;
        private final double score;

        private ScoredEntry(SpeechCorpusEntry entry,double score) {
            this.entry = entry;
            this.score = score;
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
