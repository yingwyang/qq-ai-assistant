package com.qqai.service;

import com.qqai.entity.UserOfficialBot;
import com.qqai.exception.BizException;
import com.qqai.repository.UserOfficialBotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserOfficialBotServiceTest {

    private UserOfficialBotRepository repository;
    private com.qqai.security.SecretCipher secretCipher;
    private UserOfficialBotService service;

    @BeforeEach
    void setUp() {
        repository = mock(UserOfficialBotRepository.class);
        // 用真实的 SecretCipher（固定密钥），验证「落库加密 + 回显掩码」的真实行为
        secretCipher = new com.qqai.security.SecretCipher("test-secret-key-for-unit-tests", "");
        service = new UserOfficialBotService(repository, secretCipher);
    }

    @Test
    @DisplayName("第一个用户的配置自动 active，Secret 只返回掩码")
    void firstSaveBecomesActiveAndMasked() {
        when(repository.findByUserId(1L)).thenReturn(Optional.empty());
        when(repository.findFirstByActiveTrueAndEnabledTrue()).thenReturn(Optional.empty());
        when(repository.save(any(UserOfficialBot.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> view = service.save(1L, Map.of(
                "appId", "102123456",
                "appSecret", "secret-1234567890",
                "botName", "测试机器人",
                "addQrUrl", "/uploads/qr.png"));

        assertTrue((Boolean) view.get("active"));
        assertEquals("102123456", view.get("appId"));
        assertEquals("secr****7890", view.get("appSecretMasked"));
        verify(repository).save(any(UserOfficialBot.class));
    }

    @Test
    @DisplayName("已有其他用户 active 时，新用户保存不抢占 active")
    void secondUserDoesNotStealActive() {
        UserOfficialBot other = new UserOfficialBot();
        other.setUserId(1L);
        other.setAppId("other");
        other.setAppSecret("x");
        other.setActive(true);
        when(repository.findByUserId(2L)).thenReturn(Optional.empty());
        when(repository.findFirstByActiveTrueAndEnabledTrue()).thenReturn(Optional.of(other));
        when(repository.save(any(UserOfficialBot.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> view = service.save(2L, Map.of("appId", "102123", "appSecret", "secret-abcdef123456"));

        assertFalse((Boolean) view.get("active"));
    }

    @Test
    @DisplayName("普通用户不能抢占其他用户的 active，管理员可以")
    void activateConflictRequiresAdmin() {
        UserOfficialBot target = new UserOfficialBot();
        target.setId(10L);
        target.setUserId(2L);
        target.setAppId("102");
        target.setAppSecret("secret");
        target.setEnabled(true);
        UserOfficialBot other = new UserOfficialBot();
        other.setId(11L);
        other.setUserId(1L);
        other.setActive(true);
        other.setEnabled(true);

        when(repository.findByUserId(2L)).thenReturn(Optional.of(target));
        when(repository.findFirstByActiveTrueAndEnabledTrue()).thenReturn(Optional.of(other));
        when(repository.findAll()).thenReturn(List.of(other, target));
        when(repository.save(any(UserOfficialBot.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(BizException.class, () -> service.activate(2L, false));
        Map<String, Object> view = service.activate(2L, true);
        assertTrue((Boolean) view.get("active"));
        assertFalse(other.isActive());
    }

    @Test
    @DisplayName("未配置用户返回 configured=false")
    void emptyView() {
        when(repository.findByUserId(9L)).thenReturn(Optional.empty());
        when(repository.findFirstByActiveTrueAndEnabledTrue()).thenReturn(Optional.empty());
        Map<String, Object> view = service.currentView(9L);
        assertEquals(false, view.get("configured"));
    }
}
