package com.qqai.service;

import com.qqai.entity.InviteCode;
import com.qqai.exception.BizException;
import com.qqai.repository.InviteCodeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/** 注册邀请码：管理员创建/停用，注册时原子消费。 */
@Service
public class InviteCodeService {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final InviteCodeRepository repository;
    private final SecureRandom random = new SecureRandom();

    public InviteCodeService(InviteCodeRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public InviteCode create(String createdBy, Integer maxUses, LocalDateTime expiresAt, String note) {
        int uses = maxUses == null ? 1 : maxUses;
        if (uses < 1 || uses > 1000) {
            throw new BizException(400, "邀请码可用次数需在 1-1000 之间");
        }
        if (expiresAt != null && expiresAt.isBefore(LocalDateTime.now())) {
            throw new BizException(400, "过期时间必须晚于当前时间");
        }
        String code = null;
        for (int i = 0; i < 10; i++) {
            String candidate = randomCode(8);
            if (!repository.existsByCode(candidate)) {
                code = candidate;
                break;
            }
        }
        if (code == null) {
            throw new BizException(500, "生成邀请码失败，请重试");
        }
        InviteCode invite = new InviteCode();
        invite.setCode(code);
        invite.setMaxUses(uses);
        invite.setUsedCount(0);
        invite.setExpiresAt(expiresAt);
        invite.setActive(true);
        invite.setNote(note == null || note.isBlank() ? null : note.trim());
        invite.setCreatedBy(createdBy);
        invite.setCreatedAt(LocalDateTime.now());
        return repository.save(invite);
    }

    public List<InviteCode> list() {
        return repository.findTop100ByOrderByCreatedAtDescIdDesc();
    }

    @Transactional
    public InviteCode revoke(Long id) {
        InviteCode invite = repository.findById(id)
                .orElseThrow(() -> new BizException(404, "邀请码不存在"));
        invite.setActive(false);
        return repository.save(invite);
    }

    /** 校验并原子消费一个邀请码；不可用时抛 400。 */
    @Transactional
    public void consume(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new BizException(400, "需要邀请码才能注册");
        }
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        InviteCode invite = repository.findByCode(code)
                .orElseThrow(() -> new BizException(400, "邀请码无效"));
        int updated = repository.consume(invite.getId(), LocalDateTime.now());
        if (updated != 1) {
            throw new BizException(400, "邀请码无效、已过期或已用尽");
        }
    }

    public String randomCode(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
