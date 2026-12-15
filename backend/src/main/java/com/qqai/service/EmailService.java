package com.qqai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 邮件发送封装。SMTP 配置来自环境变量（spring.mail.* / app.mail.*），
 * 未启用或未配置完整时只抛出异常，由调用方按“通用成功”策略处理，避免泄露账号是否存在。
 * 注意：日志里绝不打印验证码。
 */
@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final boolean enabled;
    private final String host;
    private final String username;
    private final String from;

    public EmailService(ObjectProvider<JavaMailSender> mailSenderProvider,
                        @Value("${app.mail.enabled:false}") boolean enabled,
                        @Value("${spring.mail.host:}") String host,
                        @Value("${spring.mail.username:}") String username,
                        @Value("${app.mail.from:}") String from) {
        this.mailSenderProvider = mailSenderProvider;
        this.enabled = enabled;
        this.host = host;
        this.username = username;
        this.from = from;
    }

    public boolean isConfigured() {
        return enabled && StringUtils.hasText(host)
                && StringUtils.hasText(username) && StringUtils.hasText(from)
                && mailSenderProvider.getIfAvailable() != null;
    }

    public void sendPasswordResetCode(String to, String account, String code, int ttlMinutes) {
        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (!enabled || !StringUtils.hasText(host) || !StringUtils.hasText(username)
                || !StringUtils.hasText(from) || mailSender == null) {
            throw new IllegalStateException("邮件服务未配置");
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject("【QQ AI Assistant】找回密码验证码");
        message.setText("你好：\n\n"
                + "你正在找回 QQ AI Assistant 账号（" + account + "）的密码。\n\n"
                + "本次验证码：" + code + "\n"
                + "有效期：" + ttlMinutes + " 分钟，仅可使用一次。\n\n"
                + "请勿将验证码告诉他人；如果这不是你本人操作，请忽略本邮件，你的密码不会被修改。\n");
        mailSender.send(message);
        log.info("找回密码验证码邮件已发送至 {}", maskEmail(to));
    }

    private static String maskEmail(String email) {
        if (!StringUtils.hasText(email)) return "(空)";
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(at);
    }
}
