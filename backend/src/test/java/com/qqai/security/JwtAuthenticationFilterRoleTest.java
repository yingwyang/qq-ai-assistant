package com.qqai.security;

import com.qqai.repository.UserRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 角色以库为准：token 里写 role=ADMIN 不能提权，库里的 USER 就是 USER。
 * 回归点：鉴权曾经直接用 claims.get("role") 建 principal 与 ROLE_ 权限。
 */
class JwtAuthenticationFilterRoleTest {

    private JwtAuthenticationFilter filter;
    private JwtUtil jwtUtil;
    private TokenBlacklistService blacklistService;
    private UserRepository userRepository;

    @BeforeEach
    void setUp() throws Exception {
        filter = new JwtAuthenticationFilter();
        jwtUtil = mock(JwtUtil.class);
        blacklistService = mock(TokenBlacklistService.class);
        userRepository = mock(UserRepository.class);

        inject("jwtUtil", jwtUtil);
        inject("tokenBlacklistService", blacklistService);
        inject("userRepository", userRepository);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void roleClaimCannotEscalateUserFromDatabase() throws Exception {
        // token 声称 ADMIN，库里是 USER
        Claims claims = claims(25L, 2, "kkk", "ADMIN");
        when(jwtUtil.parseTokenSafely("t")).thenReturn(claims);
        when(blacklistService.isJtiBlacklisted(any())).thenReturn(false);
        UserRepository.AuthSnapshot userSnap = snapshot(true, 2, "USER");
        when(userRepository.findAuthSnapshotById(25L)).thenReturn(java.util.Optional.of(userSnap));

        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/system/tts/endpoints");
        request.addHeader("Authorization", "Bearer t");
        filter.doFilterInternal(request, response, mock(FilterChain.class));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(auth, "认证应通过（active/tv 都对）");
        assertTrue(auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_USER")),
                "权限必须是库里的 USER");
        assertFalse(auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
        Object principal = auth.getPrincipal();
        assertEquals("USER", ((AuthPrincipal) principal).role());
    }

    @Test
    void databaseAdminStaysAdminEvenIfClaimSaysUser() throws Exception {
        Claims claims = claims(3L, 2, "admin", "USER");
        when(jwtUtil.parseTokenSafely("t")).thenReturn(claims);
        when(blacklistService.isJtiBlacklisted(any())).thenReturn(false);
        UserRepository.AuthSnapshot adminSnap = snapshot(true, 2, "ADMIN");
        when(userRepository.findAuthSnapshotById(3L)).thenReturn(java.util.Optional.of(adminSnap));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/system/tts/endpoints");
        request.addHeader("Authorization", "Bearer t");
        filter.doFilterInternal(request, new MockHttpServletResponse(), mock(FilterChain.class));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertTrue(auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
    }

    private Claims claims(Long uid, Integer tv, String sub, String role) {
        Claims claims = mock(Claims.class);
        when(claims.get("uid", Long.class)).thenReturn(uid);
        when(claims.get("tv", Integer.class)).thenReturn(tv);
        when(claims.get("role", String.class)).thenReturn(role);
        when(claims.getSubject()).thenReturn(sub);
        when(claims.getId()).thenReturn("jti-1");
        return claims;
    }

    private UserRepository.AuthSnapshot snapshot(boolean active, int tv, String role) {
        UserRepository.AuthSnapshot s = mock(UserRepository.AuthSnapshot.class);
        when(s.getActive()).thenReturn(active);
        when(s.getTokenVersion()).thenReturn(tv);
        when(s.getRole()).thenReturn(role);
        return s;
    }

    private void inject(String name, Object value) throws Exception {
        Field f = JwtAuthenticationFilter.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(filter, value);
    }
}
