package com.qqai.service;

import com.qqai.entity.UserOfficialBot;
import com.qqai.exception.BizException;
import com.qqai.repository.UserOfficialBotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 每个用户自己的 QQ 官方机器人配置。
 *
 * <p>当前部署仍只允许一个 active（单 gateway）；表结构按 B 形态设计，
 * 后续多用户时把 active 换成 per-user runtime 即可。</p>
 */
@Service
public class UserOfficialBotService {

    private static final Logger log = LoggerFactory.getLogger(UserOfficialBotService.class);

    private final UserOfficialBotRepository repository;
    private final com.qqai.security.SecretCipher secretCipher;

    public UserOfficialBotService(UserOfficialBotRepository repository,
                                  com.qqai.security.SecretCipher secretCipher) {
        this.repository = repository;
        this.secretCipher = secretCipher;
    }

    public Optional<UserOfficialBot> active() {
        return repository.findFirstByActiveTrueAndEnabledTrue();
    }

    public Optional<UserOfficialBot> forUser(Long userId) {
        return userId == null ? Optional.empty() : repository.findByUserId(userId);
    }

    public boolean configured() {
        return active().isPresent();
    }

    public String appId() { return active().map(UserOfficialBot::getAppId).orElse(""); }
    /** 返回解密后的 AppSecret（供网关取 token 用）；历史明文原样返回。 */
    public String appSecret() {
        return active().map(b -> secretCipher.decrypt(b.getAppSecret())).orElse("");
    }
    public String botName() { return active().map(UserOfficialBot::getBotName).filter(s -> !s.isBlank()).orElse("QQ 官方机器人"); }

    /** 上一次的昵称（改名后保留），用于群名旧名替换；没有则返回空串。 */
    public String previousBotName() {
        return active().map(UserOfficialBot::getPreviousBotName).filter(s -> s != null && !s.isBlank()).orElse("");
    }
    public String addQrUrl() { return active().map(UserOfficialBot::getAddQrUrl).orElse(""); }

    public Map<String, Object> currentView(Long userId) {
        Optional<UserOfficialBot> own = forUser(userId);
        Optional<UserOfficialBot> active = active();
        Map<String, Object> out = own.map(this::view).orElseGet(() -> {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("configured", false);
            return empty;
        });
        out.put("activeOwnerUserId", active.map(UserOfficialBot::getUserId).orElse(null));
        out.put("activeOwnerIsMe", active.map(a -> a.getUserId().equals(userId)).orElse(false));
        return out;
    }

    /**
     * 用 QQ 平台下发的真实昵称同步配置里的展示名（READY 时调用）。
     * 平台改名后 DB 不会自动更新，不同步会导致网页一直显示旧名字。
     */
    @Transactional
    public void syncActualBotName(Long userId, String actualName) {
        if (userId == null || actualName == null || actualName.isBlank()) return;
        repository.findByUserId(userId).ifPresent(cfg -> {
            if (!actualName.trim().equals(cfg.getBotName())) {
                // 记住旧名，便于把官方群名里的旧机器人名替换成新名
                if (cfg.getBotName() != null && !cfg.getBotName().isBlank()) {
                    cfg.setPreviousBotName(cfg.getBotName());
                }
                cfg.setBotName(actualName.trim());
                repository.save(cfg);
                log.info("已同步官方机器人真实昵称 userId={} name={}", userId, actualName.trim());
            }
        });
    }

    @Transactional
    public Map<String, Object> save(Long userId, Map<String, String> body) {
        if (userId == null) throw new BizException(401, "未登录");
        String appId = trim(body.get("appId"));
        String secret = trim(body.get("appSecret"));
        String botName = trim(body.get("botName"));
        String addQrUrl = trim(body.get("addQrUrl"));

        UserOfficialBot config = repository.findByUserId(userId).orElseGet(UserOfficialBot::new);
        if (config.getId() == null) {
            if (appId.isBlank()) throw new BizException(400, "AppID 不能为空");
            if (secret.isBlank()) throw new BizException(400, "AppSecret 不能为空");
            config.setUserId(userId);
            config.setActive(false);
            config.setEnabled(true);
        }
        if (!appId.isBlank()) config.setAppId(appId);
        if (!secret.isBlank()) {
            // 长度校验必须针对明文：密文长度固定较长，校验密文会让短密钥蒙混过关
            if (secret.length() < 16) {
                throw new BizException(400, "AppSecret 长度异常：请从 QQ 开放平台重新复制完整密钥");
            }
            // 落库前加密；接口只回显掩码
            config.setAppSecret(secretCipher.encrypt(secret));
        }
        if (botName != null) config.setBotName(botName);
        if (addQrUrl != null) config.setAddQrUrl(addQrUrl);

        if (config.getAppId() == null || config.getAppId().isBlank()
                || config.getAppSecret() == null || config.getAppSecret().isBlank()) {
            throw new BizException(400, "AppID / AppSecret 不完整");
        }
        if (!config.getAppId().matches("\\d{6,20}")) {
            throw new BizException(400, "AppID 格式不对：应为 QQ 开放平台的数字 AppID，不是 xx 之类的占位符");
        }
        // 历史明文数据仍要校验长度；密文已在写入前按明文校验过
        if (!secretCipher.isEncrypted(config.getAppSecret()) && config.getAppSecret().length() < 16) {
            throw new BizException(400, "AppSecret 长度异常：请从 QQ 开放平台重新复制完整密钥");
        }

        Optional<UserOfficialBot> active = active();
        if (active.isEmpty()) {
            config.setActive(true);
        } else if (active.get().getUserId().equals(userId)) {
            config.setActive(true);
        } else {
            config.setActive(false);
        }
        UserOfficialBot saved = repository.save(config);
        log.info("用户官方机器人配置已保存 userId={} appId={} active={}", userId, saved.getAppId(), saved.isActive());
        return view(saved);
    }

    @Transactional
    public Map<String, Object> activate(Long userId, boolean admin) {
        UserOfficialBot target = repository.findByUserId(userId)
                .orElseThrow(() -> new BizException(404, "请先填写官方机器人配置"));
        if (!target.isEnabled()) throw new BizException(409, "该配置已被管理员禁用");
        Optional<UserOfficialBot> active = active();
        if (active.isPresent() && !active.get().getUserId().equals(userId) && !admin) {
            throw new BizException(409, "当前已有其他用户的官方机器人在线，需要管理员切换");
        }
        for (UserOfficialBot item : repository.findAll()) {
            if (item.isActive() && !item.getId().equals(target.getId())) {
                item.setActive(false);
                repository.save(item);
            }
        }
        target.setActive(true);
        repository.save(target);
        log.info("官方机器人切换 userId={} appId={} byAdmin={}", userId, target.getAppId(), admin);
        return view(target);
    }

    public List<Map<String, Object>> listAll() {
        return repository.findAllByOrderByUpdatedAtDesc().stream().map(this::view).toList();
    }

    public Map<String, Object> view(UserOfficialBot config) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", true);
        out.put("id", config.getId());
        out.put("userId", config.getUserId());
        out.put("appId", config.getAppId());
        out.put("botName", config.getBotName());
        out.put("addQrUrl", config.getAddQrUrl());
        out.put("active", config.isActive());
        out.put("enabled", config.isEnabled());
        out.put("secretConfigured", config.getAppSecret() != null && !config.getAppSecret().isBlank());
        // 掩码要基于明文，不能把密文掩码给用户看
        out.put("appSecretMasked", mask(secretCipher.decrypt(config.getAppSecret())));
        out.put("updatedAt", config.getUpdatedAt());
        return out;
    }

    public static String mask(String value) {
        if (value == null || value.isBlank()) return "";
        if (value.length() <= 8) return "****";
        return value.substring(0, 4) + "****" + value.substring(value.length() - 4);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
