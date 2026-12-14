package com.qqai.service;

import com.qqai.exception.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class AiReplySettingsServiceTest {

    private AiReplySettingsService fresh() {
        AiReplySettingsService s = new AiReplySettingsService();
        ReflectionTestUtils.setField(s, "env", new MockEnvironment());
        ReflectionTestUtils.setField(s, "configService", null);
        s.reload();
        return s;
    }

    @Test
    void defaultsAllOff() {
        AiReplySettingsService s = fresh();
        assertFalse(s.isEnabled());
        assertFalse(s.isPrivateEnabled());
        assertFalse(s.isGroupEnabled());
        assertFalse(s.isAllowed("1082243522", "10001", false));
        assertFalse(s.isAllowed(null, "10001", true));
    }

    @Test
    void groupAndUserWhiteBlacklistSemantics() {
        AiReplySettingsService s = fresh();
        s.update(java.util.Map.of(
                "enabled", true,
                "groupEnabled", true,
                "privateEnabled", true,
                "groupWhitelist", "1082243522，999",
                "groupBlacklist", "999",
                "userBlacklist", "10002"));
        // 白名单内且未被个人黑名单拦截
        assertTrue(s.isAllowed("1082243522", "10001", false));
        // 个人黑名单优先
        assertFalse(s.isAllowed("1082243522", "10002", false));
        // 群黑名单优先于白名单
        assertFalse(s.isAllowed("999", "10001", false));
        // 不在群白名单
        assertFalse(s.isAllowed("123", "10001", false));
        // 私聊：私聊开关开 + 人名单生效，群名单不影响
        assertTrue(s.isAllowed(null, "10001", true));
        assertFalse(s.isAllowed(null, "10002", true));

        s.update(java.util.Map.of("userWhitelist", "10001"));
        assertTrue(s.isAllowed(null, "10001", true));
        assertFalse(s.isAllowed(null, "10003", true));
    }

    @Test
    void rejectsNonNumericIds() {
        AiReplySettingsService s = fresh();
        assertThrows(BizException.class,
                () -> s.update(java.util.Map.of("groupWhitelist", "abc")));
    }
}
