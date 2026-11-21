package com.qqai.service;

import com.qqai.entity.OfficialBindCode;
import com.qqai.entity.OfficialGroupBinding;
import com.qqai.repository.OfficialBindCodeRepository;
import com.qqai.repository.OfficialGroupBindingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 官方群 member_openid 与系统用户绑定。 */
@Service
public class OfficialBindingService {

    private static final Logger log = LoggerFactory.getLogger(OfficialBindingService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final OfficialBindCodeRepository codeRepository;
    private final OfficialGroupBindingRepository bindingRepository;
    private final UserOfficialBotService userBots;

    public OfficialBindingService(OfficialBindCodeRepository codeRepository,
                                  OfficialGroupBindingRepository bindingRepository,
                                  UserOfficialBotService userBots) {
        this.codeRepository = codeRepository;
        this.bindingRepository = bindingRepository;
        this.userBots = userBots;
    }

    /** 当前 active 官方机器人配置的 owner 自动可见其机器人所在群。 */
    @Transactional
    public void ensureActiveOwnerBinding(String groupOpenid) {
        userBots.active().ifPresent(bot -> {
            if (!bindingRepository.existsByUserIdAndGroupOpenidAndActiveTrue(bot.getUserId(), groupOpenid)) {
                OfficialGroupBinding binding = new OfficialGroupBinding();
                binding.setUserId(bot.getUserId());
                binding.setGroupOpenid(groupOpenid);
                binding.setMemberOpenid("owner");
                bindingRepository.save(binding);
                log.info("官方群自动绑定机器人 owner userId={} group={}", bot.getUserId(), shortId(groupOpenid));
            }
        });
    }

    @Transactional
    public Map<String, Object> generateCode(Long userId) {
        if (userId == null) throw new com.qqai.exception.BizException(401, "未登录");
        codeRepository.deleteByUserIdAndUsedFalse(userId);
        String code;
        do {
            code = String.format("%06d", RANDOM.nextInt(1_000_000));
        } while (codeRepository.findFirstByCodeAndUsedFalseAndExpiresAtAfterOrderByCreatedAtDesc(
                code, LocalDateTime.now()).isPresent());
        OfficialBindCode entity = new OfficialBindCode();
        entity.setUserId(userId);
        entity.setCode(code);
        entity.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        codeRepository.save(entity);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("expiresAt", entity.getExpiresAt());
        return out;
    }

    @Transactional
    public Optional<Long> bind(String code, String groupOpenid, String memberOpenid) {
        if (code == null || code.isBlank() || groupOpenid == null || groupOpenid.isBlank()
                || memberOpenid == null || memberOpenid.isBlank()) return Optional.empty();
        Optional<OfficialBindCode> opt = codeRepository
                .findFirstByCodeAndUsedFalseAndExpiresAtAfterOrderByCreatedAtDesc(code.trim(), LocalDateTime.now());
        if (opt.isEmpty()) return Optional.empty();
        OfficialBindCode bindCode = opt.get();
        Optional<OfficialGroupBinding> existing = bindingRepository
                .findByGroupOpenidAndMemberOpenidAndActiveTrue(groupOpenid, memberOpenid);
        if (existing.isPresent()) {
            if (existing.get().getUserId().equals(bindCode.getUserId())) {
                bindCode.setUsed(true);
                codeRepository.save(bindCode);
                return Optional.of(bindCode.getUserId());
            }
            log.warn("官方群成员已绑定其他用户 group={} member={}", shortId(groupOpenid), shortId(memberOpenid));
            return Optional.empty();
        }
        if (bindingRepository.existsByUserIdAndGroupOpenidAndActiveTrue(bindCode.getUserId(), groupOpenid)) {
            log.warn("该用户已绑定此官方群 userId={} group={}", bindCode.getUserId(), shortId(groupOpenid));
            return Optional.empty();
        }
        OfficialGroupBinding binding = new OfficialGroupBinding();
        binding.setUserId(bindCode.getUserId());
        binding.setGroupOpenid(groupOpenid);
        binding.setMemberOpenid(memberOpenid);
        bindingRepository.save(binding);
        bindCode.setUsed(true);
        codeRepository.save(bindCode);
        log.info("官方群绑定成功 userId={} group={} member={}", bindCode.getUserId(), shortId(groupOpenid), shortId(memberOpenid));
        return Optional.of(bindCode.getUserId());
    }

    public List<Map<String, Object>> list(Long userId) {
        return bindingRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(userId).stream().map(b -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", b.getId());
            out.put("groupOpenid", b.getGroupOpenid());
            out.put("memberOpenid", b.getMemberOpenid());
            out.put("createdAt", b.getCreatedAt());
            return out;
        }).toList();
    }

    public boolean hasAccess(Long userId, String groupOpenid) {
        return userId != null && groupOpenid != null
                && bindingRepository.existsByUserIdAndGroupOpenidAndActiveTrue(userId, groupOpenid);
    }

    public List<String> groupIds(Long userId) {
        if (userId == null) return List.of();
        List<OfficialGroupBinding> rows = bindingRepository.findByUserIdAndActiveTrue(userId);
        log.info("官方群绑定查询 userId={} rows={}", userId, rows == null ? -1 : rows.size());
        return rows.stream()
                .map(OfficialGroupBinding::getGroupOpenid).distinct().toList();
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}
