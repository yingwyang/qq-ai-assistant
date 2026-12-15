package com.qqai.service;

import com.qqai.entity.PasswordResetCode;
import com.qqai.entity.User;
import com.qqai.repository.PasswordResetCodeRepository;
import com.qqai.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordResetCodeRepository codeRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private EmailService emailService;

    private PasswordResetService service;

    @BeforeEach
    void setUp() {
        service = new PasswordResetService(userRepository, codeRepository, passwordEncoder, emailService, 10, 5);
    }

    private User activeUser(long id, String email) {
        User u = new User();
        u.setId(id);
        u.setUsername("alice");
        u.setEmail(email);
        u.setActive(true);
        u.setTokenVersion(3);
        return u;
    }

    @Test
    void requestExistingEmailSavesHashedCodeAndSendsMail() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        when(passwordEncoder.encode(anyString())).thenAnswer(inv -> "hash:" + inv.getArgument(0));

        boolean sent = service.requestReset("  A@QQ.COM ");

        assertTrue(sent);
        ArgumentCaptor<PasswordResetCode> saved = ArgumentCaptor.forClass(PasswordResetCode.class);
        verify(codeRepository).deleteByUserId(7L);
        verify(codeRepository).save(saved.capture());
        PasswordResetCode row = saved.getValue();
        assertEquals(7L, row.getUserId());
        assertEquals("a@qq.com", row.getEmail());
        assertEquals(0, row.getAttempts());
        assertTrue(row.getCodeHash().startsWith("hash:"));
        String plainCode = row.getCodeHash().substring("hash:".length());
        assertTrue(plainCode.matches("\\d{6}"), "验证码应为 6 位数字: " + plainCode);
        assertFalse(row.getCodeHash().contains("hash:hash:"));
        long ttlSeconds = Duration.between(row.getCreatedAt(), row.getExpiresAt()).getSeconds();
        assertEquals(600, ttlSeconds);

        verify(emailService).sendPasswordResetCode("a@qq.com", "alice", plainCode, 10);
    }

    @Test
    void requestUnknownOrAmbiguousOrInactiveEmailDoesNothing() {
        when(userRepository.findByEmailIgnoreCase("none@qq.com")).thenReturn(List.of());

        User a = activeUser(1L, "dup@qq.com");
        User b = activeUser(2L, "dup@qq.com");
        when(userRepository.findByEmailIgnoreCase("dup@qq.com")).thenReturn(List.of(a, b));
        User disabled = activeUser(3L, "off@qq.com");
        disabled.setActive(false);
        when(userRepository.findByEmailIgnoreCase("off@qq.com")).thenReturn(List.of(disabled));

        assertFalse(service.requestReset("none@qq.com"));
        assertFalse(service.requestReset("dup@qq.com"));
        assertFalse(service.requestReset("off@qq.com"));
        assertFalse(service.requestReset(" "));

        verify(codeRepository, never()).save(any());
        verifyNoInteractions(emailService);
    }

    @Test
    void requestMailFailureDeletesCodeAndReturnsFalse() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        when(passwordEncoder.encode(anyString())).thenReturn("hash");
        doThrow(new RuntimeException("smtp down"))
                .when(emailService).sendPasswordResetCode(eq("a@qq.com"), eq("alice"), anyString(), eq(10));

        assertFalse(service.requestReset("a@qq.com"));

        verify(codeRepository, times(2)).deleteByUserId(7L);
        verify(codeRepository, times(1)).save(any());
    }

    @Test
    void confirmValidCodeResetsPasswordAndBumpsTokenVersion() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        PasswordResetCode row = new PasswordResetCode();
        row.setUserId(7L);
        row.setEmail("a@qq.com");
        row.setCodeHash("hash");
        row.setAttempts(0);
        row.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        row.setExpiresAt(LocalDateTime.now().plusMinutes(9));
        when(codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(Optional.of(row));
        when(passwordEncoder.matches("123456", "hash")).thenReturn(true);
        when(passwordEncoder.encode("NewPass1")).thenReturn("encoded-new");

        assertTrue(service.confirmReset("A@QQ.COM", "123456", "NewPass1"));

        assertEquals("encoded-new", user.getPassword());
        assertEquals(4, user.getTokenVersion());
        verify(userRepository).save(user);
        verify(codeRepository).deleteByUserId(7L);
    }

    @Test
    void confirmWrongCodeIncrementsAttempts() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        PasswordResetCode row = new PasswordResetCode();
        row.setUserId(7L);
        row.setEmail("a@qq.com");
        row.setCodeHash("hash");
        row.setAttempts(1);
        row.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        row.setExpiresAt(LocalDateTime.now().plusMinutes(9));
        when(codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(Optional.of(row));
        when(passwordEncoder.matches("000000", "hash")).thenReturn(false);

        assertFalse(service.confirmReset("a@qq.com", "000000", "NewPass1"));

        assertEquals(2, row.getAttempts());
        verify(codeRepository).save(row);
        verify(codeRepository, never()).deleteByUserId(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void confirmMaxAttemptsInvalidatesCode() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        PasswordResetCode row = new PasswordResetCode();
        row.setUserId(7L);
        row.setEmail("a@qq.com");
        row.setCodeHash("hash");
        row.setAttempts(4);
        row.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        row.setExpiresAt(LocalDateTime.now().plusMinutes(9));
        when(codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(Optional.of(row));
        when(passwordEncoder.matches("000000", "hash")).thenReturn(false);

        assertFalse(service.confirmReset("a@qq.com", "000000", "NewPass1"));

        verify(codeRepository).deleteByUserId(7L);
        verify(codeRepository, never()).save(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void confirmExpiredCodeDeletesAndFails() {
        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        PasswordResetCode row = new PasswordResetCode();
        row.setUserId(7L);
        row.setEmail("a@qq.com");
        row.setCodeHash("hash");
        row.setAttempts(0);
        row.setCreatedAt(LocalDateTime.now().minusMinutes(11));
        row.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        when(codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(Optional.of(row));

        assertFalse(service.confirmReset("a@qq.com", "123456", "NewPass1"));

        verify(codeRepository).deleteByUserId(7L);
        verify(userRepository, never()).save(any());
    }

    @Test
    void confirmUnknownEmailOrNoCodeFailsWithoutRevealing() {
        when(userRepository.findByEmailIgnoreCase("none@qq.com")).thenReturn(List.of());
        assertFalse(service.confirmReset("none@qq.com", "123456", "NewPass1"));

        User user = activeUser(7L, "a@qq.com");
        when(userRepository.findByEmailIgnoreCase("a@qq.com")).thenReturn(List.of(user));
        when(codeRepository.findTopByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(Optional.empty());
        assertFalse(service.confirmReset("a@qq.com", "123456", "NewPass1"));

        verify(userRepository, never()).save(any());
    }
}
