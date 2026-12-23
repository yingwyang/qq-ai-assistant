package com.qqai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.UserSettings;
import com.qqai.repository.UserSettingsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
public class UserSettingsService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<Map<String, Object>>> PROVIDERS = new TypeReference<>() {};

    /** 打开面板、保存、拉取及同步使用同一份旧版配置映射。返回值仅供服务端使用。 */
    public static List<Map<String, Object>> providerEntries(UserSettings settings) {
        String raw = settings.getProviders();
        if (raw != null && !raw.isBlank()) {
            List<Map<String, Object>> entries = readProviders(raw);
            if (!entries.isEmpty()) return entries;
        }
        String key = Objects.toString(settings.getLlmApiKey(), "");
        String url = Objects.toString(settings.getLlmBaseUrl(), "");
        return key.isEmpty() && url.isEmpty() ? List.of() :
                List.of(Map.of("name", "default", "apiKey", key, "baseUrl", url));
    }

    private static List<Map<String, Object>> readProviders(String raw) {
        try {
            var entries = JSON.readValue(raw, PROVIDERS);
            if (entries != null && entries.stream().noneMatch(Objects::isNull)) return entries;
        } catch (JsonProcessingException ignored) {
            // 解析错误中可能包含原始配置，不能回显。
        }
        throw new IllegalArgumentException("提供商配置格式异常，已停止读写，请检查已保存的配置");
    }

    private static String mergeProviders(UserSettings settings, String raw) {
        var entries = readProviders(raw);
        var previous = providerEntries(settings);
        var ids = new HashSet<String>();
        for (var entry : entries) {
            String name = Objects.toString(entry.get("name"), "").trim();
            String id = AstrBotAdminConfigService.normalizeSourceId(name);
            if (id.isBlank() || !ids.add(id)) throw new IllegalArgumentException("提供商 ID 无效或重复");
            String key = Objects.toString(entry.get("apiKey"), "");
            if (!key.contains("****") && !key.contains("…")) continue;
            String saved = previous.stream()
                    .filter(p -> name.equals(p.get("name")) && Objects.equals(p.get("baseUrl"), entry.get("baseUrl")))
                    .map(p -> Objects.toString(p.get("apiKey"), ""))
                    .filter(k -> !k.isBlank() && !k.contains("****") && !k.contains("…"))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("无法沿用已保存的密钥，请重新填写 API Key"));
            entry.put("apiKey", saved);
        }
        try {
            return JSON.writeValueAsString(entries);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("提供商配置未能保存");
        }
    }

    @Autowired
    private UserSettingsRepository userSettingsRepository;

    public Optional<UserSettings> findByUserId(String userId) {
        return userSettingsRepository.findByUserId(userId);
    }

    public UserSettings save(UserSettings settings) {
        return userSettingsRepository.save(settings);
    }

    public UserSettings saveSettings(String userId, String botName,
                                     String astrbotApiKey, String llmApiKey, String llmBaseUrl,
                                     String llmModel, String llmModels, String providers) {
        if (userId == null || userId.isEmpty()) {
            userId = "default";
        }
        UserSettings settings = userSettingsRepository.findByUserId(userId)
                .orElse(new UserSettings());
        String merged = providers == null ? null : mergeProviders(settings, providers);
        settings.setUserId(userId);
        if (botName != null) settings.setBotName(botName);

        // API Key 掩码保护：若收到掩码值(含****)则保留数据库旧值
        if (astrbotApiKey != null) {
            if (astrbotApiKey.contains("****") && settings.getAstrbotApiKey() != null
                    && !settings.getAstrbotApiKey().isEmpty()) {
                // 保留旧值，不覆盖
            } else {
                settings.setAstrbotApiKey(astrbotApiKey);
            }
        }
        if (llmApiKey != null) {
            if (llmApiKey.contains("****") && settings.getLlmApiKey() != null
                    && !settings.getLlmApiKey().isEmpty()) {
                // 保留旧值，不覆盖
            } else {
                settings.setLlmApiKey(llmApiKey);
            }
        }

        if (llmBaseUrl != null) settings.setLlmBaseUrl(llmBaseUrl);
        if (llmModel != null) settings.setLlmModel(llmModel);
        if (llmModels != null) settings.setLlmModels(llmModels);
        if (merged != null) settings.setProviders(merged);
        return userSettingsRepository.save(settings);
    }
}
