package com.qqai.service;

import com.qqai.entity.PasswordResetCode;
import com.qqai.entity.User;
import com.qqai.repository.PasswordResetCodeRepository;
import com.qqai.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 邮箱验证码找回密码。
 *
 * <p>安全约定：
 * <ul>
 *   <li>请求阶段无论邮箱是否绑定账号都返回同样的成功响应（防账号枚举）；</li>
 *   <li>验证码只存 BCrypt 哈希，不存明文；日志不打印验证码；</li>
 *   <li>同一用户仅保留最新一条验证码，10 分钟过期、最多尝试 5 次；</li>
 *   <li>重置成功后 tokenVersion+1，使该用户所有已签发 JWT 失效；</li>
 *   <li>同一邮箱对应多个账号时拒绝发送（避免改错账号）。</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordResetCodeRepository codeRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final int ttlMinutes;
    private final int maxAttempts;

    public PasswordResetService(UserRepository userRepository,
                                PasswordResetCodeRepository codeRepository,
                                PasswordEncoder passwordEncoder,
                                EmailService emailService,
                                @Value("${app.mail.code-ttl-minutes:10}") int ttlMinutes,
                                @Value("${app.mail.max-attempts:5}") int maxAttempts) {
        this.userRepository = userRepository;
        this.codeRepository = codeRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
        this.ttlMinutes = ttlMinutes;
        this.maxAttempts = maxAttempts;
    }

    /**
     * 发送验证码。返回值仅供调用方记录，接口对外始终返回通用成功。
     */
    @Transactional
    public boolean requestReset(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        if (email == null) {
            return false;
        }
        User user = findUniqueActiveUser(email);
        if (user == null) {
            log.info("找回密码请求：邮箱未绑定唯一可用账号（{}）", maskEmail(email));
            return false;
        }

        codeRepository.deleteByUserId(user.getId());

        String code = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        LocalDateTime now = LocalDateTime.now();
        PasswordResetCode row = new PasswordResetCode();
        row.setUserId(user.getId());
        row.setEmail(email);
        row.setCodeHash(passwordEncoder.encode(code));
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusMinutes(ttlMinutes));
        row.setAttempts(0);
        codeRepository.save(row);

        try {
            emailService.sendPasswordResetCode(email, user.getUsername(), code, ttlMinutes);
            return true;
        } catch (Exception e) {
            log.warn("找回密码邮件发送失败（{}）：{}", maskEmail(email), e.getMessage());
            codeRepository.deleteByUserId(user.getId());
            return false;
        }
    }

    /**
     * 校验验证码并重置密码；成功返回 true，其余一律返回 false（由控制器返回统一错误文案）。
     */
    @Transactional
    public boolean confirmReset(String rawEmail, String code, String newPassword) {
        String email = normalizeEmail(rawEmail);
        if (email == null || code == null || !code.matches("\\d{6}")) {
            return false;
        }
        User user = findUniqueActiveUser(email);
        if (user == null) {
            return false;
        }
        Optional<PasswordResetCode> opt = codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(user.getId());
        if (opt.isEmpty()) {
            return false;
        }
        PasswordResetCode row = opt.get();
        LocalDateTime now = LocalDateTime.now();
        if (!email.equalsIgnoreCase(row.getEmail())
                || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(now)
                || (row.getAttempts() != null && row.getAttempts() >= maxAttempts)) {
            codeRepository.deleteByUserId(user.getId());
            return false;
        }
        if (!passwordEncoder.matches(code, row.getCodeHash())) {
            int attempts = (row.getAttempts() == null ? 0 : row.getAttempts()) + 1;
            if (attempts >= maxAttempts) {
                codeRepository.deleteByUserId(user.getId());
            } else {
                row.setAttempts(attempts);
                codeRepository.save(row);
            }
            return false;
        }

        user.setPassword(passwordEncoder.encode(newPassword));
        int tokenVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        user.setTokenVersion(tokenVersion + 1);
        userRepository.save(user);
        codeRepository.deleteByUserId(user.getId());
        log.info("用户 {} 已通过邮箱验证码重置密码，tokenVersion={}", user.getUsername(), tokenVersion + 1);
        return true;
    }

    private User findUniqueActiveUser(String normalizedEmail) {
        List<User> users = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (users == null || users.size() != 1) {
            return null;
        }
        User user = users.get(0);
        return user != null && user.isActive() ? user : null;
    }

    private static String normalizeEmail(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String email = raw.trim().toLowerCase(Locale.ROOT);
        return (email.isEmpty() || email.length() > 255) ? null : email;
    }

    private static String maskEmail(String email) {
        if (!StringUtils.hasText(email)) return "(空)";
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(at);
    }
}
