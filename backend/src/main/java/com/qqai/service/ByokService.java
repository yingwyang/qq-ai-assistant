package com.qqai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.UserSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 判断「这次请求走的是不是用户自己掏钱买的 Key」。
 *
 * <p>背景：项目里有两套并存的计费口味——平台积分制（用户充积分、按模型/token 扣费）和
 * 自带 Key（BYOK，用户在面板填自己的提供商，费用由用户直接付给上游）。两者不区分就会出现
 * 「用自己的 key 还在扣积分」「积分不足导致自己的 key 也用不了」这类矛盾。
 *
 * <p>判定规则（单机单租户前提下够用、且不依赖 AstrBot 里额外的元数据）：
 * 模型 ID 形如 {@code <providerSource>/<model>}，把前缀和该用户在 user_settings 里保存的提供商名
 * 做归一化比较；命中且该提供商的 apiKey 是完整 key（不是掩码）→ 视为 BYOK。
 *
 * <p>{@code credits.byok.free=false} 可以关掉这个优惠（回归纯积分制）。
 */
@Service
public class ByokService {

    private static final Logger log = LoggerFactory.getLogger(ByokService.class);

    private final UserSettingsService userSettingsService;
    private final ObjectMapper objectMapper;

    @Value("${credits.byok.free:true}")
    private boolean byokFree = true;

    public ByokService(UserSettingsService userSettingsService, ObjectMapper objectMapper) {
        this.userSettingsService = userSettingsService;
        this.objectMapper = objectMapper;
    }

    /**
     * @param userId 用户 ID（未登录传 null）
     * @param model  AstrBot 模型 ID，如 {@code opencodego/deepseek-v4.1-flash}
     * @return true = 自带 Key，调用方不应扣积分
     */
    public boolean isByok(Long userId, String model) {
        if (!byokFree || userId == null || model == null) {
            return false;
        }
        String trimmed = model.trim();
        if (trimmed.isEmpty() || "default".equalsIgnoreCase(trimmed)) {
            return false;  // 默认模型由 AstrBot 配置档案决定，归属不明，按平台计费
        }
        int slash = trimmed.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String source = normalize(trimmed.substring(0, slash));
        try {
            Optional<UserSettings> settings = userSettingsService.findByUserId(String.valueOf(userId));
            if (settings.isEmpty() || settings.get().getProviders() == null) {
                return false;
            }
            List<Map<String, Object>> providers = objectMapper.readValue(
                    settings.get().getProviders(), new TypeReference<List<Map<String, Object>>>() {
                    });
            for (Map<String, Object> provider : providers) {
                Object name = provider.get("name");
                Object key = provider.get("apiKey");
                if (name == null || key == null) {
                    continue;
                }
                String keyText = String.valueOf(key).trim();
                // 掩码说明这只是用户"曾经填过"，真实 key 在库里但这里只做归属判断：
                // 只要不是掩码/空值就认为是他自己的 key。
                if (keyText.isEmpty() || keyText.contains("****") || keyText.contains("…")) {
                    continue;
                }
                if (normalize(String.valueOf(name)).equals(source)) {
                    return true;
                }
            }
        }
        catch (Exception e) {
            log.warn("BYOK 判定失败（按平台计费处理）: user={}, model={}, err={}", userId, model, e.toString());
        }
        return false;
    }

    /** 与 AstrBotAdminConfigService.normalizeSourceId 保持同一口径：小写、非字母数字转 - */
    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toLowerCase();
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
            else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '-') {
                sb.append('-');
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }
}
