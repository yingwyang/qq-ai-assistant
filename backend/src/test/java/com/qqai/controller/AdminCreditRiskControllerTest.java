package com.qqai.controller;

import com.qqai.entity.User;
import com.qqai.repository.UserRepository;
import com.qqai.security.JwtAuthenticationFilter;
import com.qqai.security.JwtUtil;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 成本风控查询仅 ADMIN；普通用户和匿名不可见成本、坏账与熔断状态。 */
@SpringBootTest(properties = {
        "credits.reservation.reap-initial-delay-ms=3600000",
        "credits.reservation.reap-interval-ms=3600000"
})
@AutoConfigureMockMvc
class AdminCreditRiskControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;

    private Cookie adminCookie;
    private Cookie userCookie;

    @BeforeEach
    void setUp() {
        String suffix = Long.toString(System.nanoTime(), 36);
        adminCookie = cookieFor(saveUser("risk-adm-" + suffix, "ADMIN"));
        userCookie = cookieFor(saveUser("risk-usr-" + suffix, "USER"));
    }

    private User saveUser(String username, String role) {
        User user = new User();
        user.setUsername(username);
        user.setPassword("x");
        user.setRole(role);
        user.setActive(true);
        user.setTokenVersion(0);
        user.setCreatedAt(LocalDateTime.now());
        return userRepository.save(user);
    }

    private Cookie cookieFor(User user) {
        String token = jwtUtil.generateToken(user.getId(), user.getUsername(), user.getRole(), 0);
        return new Cookie(JwtAuthenticationFilter.COOKIE_NAME, token);
    }

    @Test
    @DisplayName("匿名/普通用户不可读取风险摘要；管理员返回生效阈值、吸收与在途字段")
    void riskSummaryRequiresAdmin() throws Exception {
        mockMvc.perform(get("/api/credits/admin/risk/summary"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/credits/admin/risk/summary").cookie(userCookie))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/credits/admin/risk/summary").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.dailyAbsorbedLimit").value(1000))
                .andExpect(jsonPath("$.data.userDailyAbsorbedLimit").value(200))
                .andExpect(jsonPath("$.data.state").isString())
                .andExpect(jsonPath("$.data.absorbedToday").isNumber())
                .andExpect(jsonPath("$.data.inflightHolds").isNumber())
                .andExpect(jsonPath("$.data.process.absorbedCredits").isNumber());
    }

    @Test
    @DisplayName("超额事件查询仅 ADMIN；支持用户过滤与分页，普通用户被拒绝")
    void riskIncidentsRequiresAdminAndSupportsFilters() throws Exception {
        mockMvc.perform(get("/api/credits/admin/risk/incidents").cookie(userCookie))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/credits/admin/risk/incidents")
                        .cookie(adminCookie)
                        .param("userId", "999999")
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-17")
                        .param("page", "0")
                        .param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.content").isArray())
                .andExpect(jsonPath("$.data.size").value(5))
                .andExpect(jsonPath("$.data.from").value("2026-12-01"))
                .andExpect(jsonPath("$.data.to").value("2026-12-17"));
    }
}
