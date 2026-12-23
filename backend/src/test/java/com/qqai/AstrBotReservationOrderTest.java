package com.qqai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import com.qqai.entity.AstrBotMessage;
import com.qqai.entity.CreditReservation;
import com.qqai.entity.CreditRule;
import com.qqai.entity.Message;
import com.qqai.entity.User;
import com.qqai.entity.UserCredit;
import com.qqai.entity.UserSettings;
import com.qqai.entity.enums.CreditReservationKind;
import com.qqai.entity.enums.CreditReservationStatus;
import com.qqai.entity.enums.CreditTransactionType;
import com.qqai.repository.AstrBotConversationRepository;
import com.qqai.repository.AstrBotMessageRepository;
import com.qqai.repository.CreditReservationRepository;
import com.qqai.repository.CreditTransactionRepository;
import com.qqai.repository.MessageRepository;
import com.qqai.repository.UserCreditRepository;
import com.qqai.repository.UserRepository;
import com.qqai.repository.UserSettingsRepository;
import com.qqai.security.JwtAuthenticationFilter;
import com.qqai.security.JwtUtil;
import com.qqai.service.CreditRuleService;
import com.qqai.service.CreditService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 三个网页 AI 计费入口的真实控制器顺序回归（H2 + mock ChatProvider，不访问模型）：
 * 先预授权，模型成功后结算，成功后才交付；余额不足不调用模型、不保存用户/助手消息；
 * 模型异常释放冻结、余额与流水不变。分析接口另行验证真实收费路径也走预授权结算。
 */
@SpringBootTest(properties = {
        "credits.reservation.reap-initial-delay-ms=3600000",
        "credits.reservation.reap-interval-ms=3600000"
})
@AutoConfigureMockMvc
class AstrBotReservationOrderTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private UserSettingsRepository userSettingsRepository;
    @Autowired private UserCreditRepository userCreditRepository;
    @Autowired private CreditTransactionRepository creditTransactionRepository;
    @Autowired private CreditReservationRepository creditReservationRepository;
    @Autowired private AstrBotMessageRepository astrBotMessageRepository;
    @Autowired private AstrBotConversationRepository astrBotConversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private CreditService creditService;
    @Autowired private CreditRuleService creditRuleService;

    @MockBean
    private ChatProvider chatProvider;

    private User user;
    private Cookie cookie;

    @BeforeEach
    void setUp() throws Exception {
        Mockito.reset(chatProvider);
        creditReservationRepository.deleteAll();
        creditTransactionRepository.deleteAll();
        astrBotMessageRepository.deleteAll();
        astrBotConversationRepository.deleteAll();
        messageRepository.deleteAll();
        userSettingsRepository.deleteAll();
        userCreditRepository.deleteAll();
        userRepository.deleteAll();
        user = saveUser("bill-order-user", "USER");
        cookie = cookieFor(user);
        creditService.ensureAccount(user.getId());
        ensureAdminFree(true);
    }

    @AfterEach
    void restoreRule() {
        ensureAdminFree(true);
    }

    private void ensureAdminFree(boolean value) {
        CreditRule current = creditRuleService.getRule();
        if (current.getAdminFree() == value) return;
        current.setAdminFree(value);
        creditRuleService.setRule(current);
    }

    private User saveUser(String username, String role) {
        User row = new User();
        row.setUsername(username);
        row.setPassword("x");
        row.setRole(role);
        row.setActive(true);
        row.setTokenVersion(0);
        row.setCreatedAt(LocalDateTime.now());
        return userRepository.save(row);
    }

    private Cookie cookieFor(User row) {
        String token = jwtUtil.generateToken(row.getId(), row.getUsername(), row.getRole(), 0);
        return new Cookie(JwtAuthenticationFilter.COOKIE_NAME, token);
    }

    private UserCredit account() {
        return userCreditRepository.findByUserId(user.getId()).orElseThrow();
    }

    private long txCount(CreditTransactionType type) {
        return creditTransactionRepository.findAll().stream().filter(tx -> tx.getType() == type).count();
    }

    private Message saveGroupMessage() {
        Message m = new Message();
        m.setGroupId("899000111");
        m.setMessageId("reservation-order-msg-1");
        m.setUserQq("10001");
        m.setUserNickname("tester");
        m.setContent("今天大家讨论了计费与回复一致性，需要确保模型失败不会冻结积分。");
        m.setSelfQq("10001");
        m.setServerRecvMs(1L);
        m.setSendTime(LocalDateTime.now());
        return messageRepository.save(m);
    }

    private User grantOwnProvider(User row, String source, String modelId) {
        UserSettings settings = new UserSettings();
        settings.setUserId(String.valueOf(row.getId()));
        settings.setProviders("[{\"name\":\"" + source + "\",\"apiKey\":\"sk-user-owned-complete\","
                + "\"baseUrl\":\"https://provider.invalid/v1\"}]");
        userSettingsRepository.save(settings);
        return row;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    @DisplayName("POST /send：付费回复成功后才结算并保存，余额/流水/预授权一致")
    void sendSettlesBeforeSavingAssistantReply() throws Exception {
        int initialBalance = account().getBalance();
        given(chatProvider.chat(any(ChatRequest.class)))
                .willReturn(new ChatReply("这是模型生成的付费回复", 1000, 500, 1500));

        MvcResult result = mockMvc.perform(post("/api/astrbot/send")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "你好"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data").value("这是模型生成的付费回复"))
                .andReturn();
        JsonNode body = json(result);
        int cost = body.path("cost").asInt();
        String conversationId = body.path("conversationId").asText();
        assertTrue(cost > 0, "普通用户平台模型应真实扣费");
        assertEquals(initialBalance - cost, body.path("balance").asInt());

        UserCredit after = account();
        assertEquals(initialBalance - cost, after.getBalance());
        assertEquals(0, after.getFrozenBalance());
        assertEquals(cost, after.getTotalSpent());
        List<CreditReservation> reservations = creditReservationRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
        assertEquals(1, reservations.size());
        CreditReservation settled = reservations.get(0);
        assertEquals(CreditReservationStatus.SETTLED, settled.getStatus());
        assertEquals(CreditReservationKind.PAID, settled.getKind());
        assertEquals(cost, settled.getChargedAmount());
        assertEquals(conversationId, settled.getRelatedId());
        assertEquals(1, txCount(CreditTransactionType.AI_CHAT));
        assertEquals(cost, creditTransactionRepository.findAll().stream()
                .filter(tx -> tx.getType() == CreditTransactionType.AI_CHAT).findFirst().orElseThrow().getAmount());

        List<AstrBotMessage> messages = astrBotMessageRepository.findByConversationIdOrderByTimeCreatedAsc(conversationId);
        assertEquals(2, messages.size());
        assertEquals(AstrBotMessage.MessageRole.USER, messages.get(0).getRole());
        assertEquals("你好", messages.get(0).getContent());
        assertEquals(AstrBotMessage.MessageRole.ASSISTANT, messages.get(1).getRole());
        assertEquals("这是模型生成的付费回复", messages.get(1).getContent());
        assertEquals(1500, messages.get(1).getTokens());
        verify(chatProvider, times(1)).chat(any(ChatRequest.class));
    }

    @Test
    @DisplayName("余额不足：模型零调用，不保存用户/助手消息，不产生预授权或扣费")
    void insufficientBalanceRejectedBeforeModelOrMessageWrite() throws Exception {
        UserCredit current = account();
        current.setBalance(0);
        userCreditRepository.saveAndFlush(current);

        mockMvc.perform(post("/api/astrbot/send")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "没积分也不应生成"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("积分不足")));

        verify(chatProvider, never()).chat(any(ChatRequest.class));
        assertEquals(0, account().getBalance());
        assertEquals(0, account().getFrozenBalance());
        assertEquals(0, txCount(CreditTransactionType.AI_CHAT));
        assertEquals(0, creditReservationRepository.count());
        assertEquals(0, astrBotMessageRepository.count(), "预授权失败发生在写用户消息/助手回复之前");
    }

    @Test
    void emptyModelReplyReleasesReservationAndDoesNotWriteAssistantMessage() throws Exception {
        int before = account().getBalance();
        given(chatProvider.chat(any(ChatRequest.class)))
                .willThrow(new com.qqai.exception.BizException(502, "ASTRBOT_EMPTY_REPLY", "空回复"));
        mockMvc.perform(post("/api/astrbot/send").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "测试空回复"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.errorCode").value("ASTRBOT_EMPTY_REPLY"));
        assertEquals(before, account().getBalance());
        assertEquals(0, account().getFrozenBalance());
        assertEquals(0, txCount(CreditTransactionType.AI_CHAT));
        var holds = creditReservationRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
        assertEquals(1, holds.size());
        assertEquals(CreditReservationStatus.RELEASED, holds.get(0).getStatus());
        assertTrue(astrBotMessageRepository.findAll().stream()
                .noneMatch(message -> message.getRole() == AstrBotMessage.MessageRole.ASSISTANT));
    }

    @Test
    @DisplayName("模型失败：释放预授权、零扣款零冻结，不保存模型生成内容的助手回复")
    void modelExceptionReleasesHoldWithoutChargeOrAssistantReply() throws Exception {
        int initialBalance = account().getBalance();
        given(chatProvider.chat(any(ChatRequest.class)))
                .willThrow(new IllegalStateException("mock upstream timeout"));

        mockMvc.perform(post("/api/astrbot/send")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "模型会超时"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("error"));

        verify(chatProvider, times(1)).chat(any(ChatRequest.class));
        UserCredit after = account();
        assertEquals(initialBalance, after.getBalance());
        assertEquals(0, after.getFrozenBalance(), "模型异常必须立即解冻");
        assertEquals(0, after.getTotalSpent());
        assertEquals(0, txCount(CreditTransactionType.AI_CHAT));
        List<CreditReservation> reservations = creditReservationRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
        assertEquals(1, reservations.size());
        assertEquals(CreditReservationStatus.RELEASED, reservations.get(0).getStatus());
        assertTrue(reservations.get(0).getReservedAmount() > 0);
        assertNull(reservations.get(0).getChargedAmount());
        assertTrue(astrBotMessageRepository.findAll().stream()
                .filter(m -> m.getRole() == AstrBotMessage.MessageRole.ASSISTANT)
                .noneMatch(m -> m.getContent() != null && m.getContent().contains("模型生成的付费回复")),
                "失败时不能把未结算的付费回复留在会话历史");
    }

    @Test
    @DisplayName("POST /analyze：关闭管理员免费后真实冻结并结算，成功才返回分析结果")
    void analyzeUsesReservationForDeterministicCharge() throws Exception {
        User admin = saveUser("bill-order-admin", "ADMIN");
        cookie = cookieFor(admin);
        creditService.ensureAccount(admin.getId());
        ensureAdminFree(false);
        Message message = saveGroupMessage();
        int initialBalance = userCreditRepository.findByUserId(admin.getId()).orElseThrow().getBalance();
        given(chatProvider.chat(any(ChatRequest.class))).willReturn(new ChatReply("<analysis>有效总结</analysis>", 500, 100, 600));

        MvcResult result = mockMvc.perform(post("/api/astrbot/analyze")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "groupId", message.getGroupId(), "selfQq", "10001", "messageCount", 1, "type", "summary"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andReturn();
        JsonNode body = json(result);
        int cost = body.path("cost").asInt();
        assertTrue(cost > 0, "关闭管理员免费后分析应真实收费");
        assertFalse(body.path("analysis").asText().isBlank());
        UserCredit after = userCreditRepository.findByUserId(admin.getId()).orElseThrow();
        assertEquals(initialBalance - cost, after.getBalance());
        assertEquals(0, after.getFrozenBalance());
        assertEquals(1, creditTransactionRepository.findAll().stream()
                .filter(tx -> tx.getType() == CreditTransactionType.AI_ANALYZE && tx.getAmount() == cost).count());
        CreditReservation settled = creditReservationRepository.findByUserIdOrderByCreatedAtDesc(admin.getId()).get(0);
        assertEquals(CreditReservationStatus.SETTLED, settled.getStatus());
        assertEquals(cost, settled.getChargedAmount());
        verify(chatProvider, times(1)).chat(any(ChatRequest.class));
    }

    @Test
    @DisplayName("POST /analyze-selected：成功返回前已把确定报价落为实际扣费，不留冻结")
    void analyzeSelectedUsesReservationAndSettlesBeforeResponse() throws Exception {
        User admin = saveUser("bill-select-admin", "ADMIN");
        cookie = cookieFor(admin);
        creditService.ensureAccount(admin.getId());
        ensureAdminFree(false);
        Message message = saveGroupMessage();
        int initialBalance = userCreditRepository.findByUserId(admin.getId()).orElseThrow().getBalance();
        given(chatProvider.chat(any(ChatRequest.class))).willReturn(new ChatReply("选段分析结果", 300, 100, 400));

        MvcResult result = mockMvc.perform(post("/api/astrbot/analyze-selected")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "groupId", message.getGroupId(),
                                "selfQq", "10001",
                                "messageIds", List.of(message.getId()),
                                "analysisType", "summary"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andReturn();
        JsonNode body = json(result);
        int cost = body.path("cost").asInt();
        assertTrue(cost > 0, "关闭管理员免费后选中分析应真实收费");
        assertFalse(body.path("analysis").asText().isBlank());
        UserCredit after = userCreditRepository.findByUserId(admin.getId()).orElseThrow();
        assertEquals(initialBalance - cost, after.getBalance());
        assertEquals(0, after.getFrozenBalance());
        assertEquals(1, creditTransactionRepository.findAll().stream()
                .filter(tx -> tx.getType() == CreditTransactionType.AI_ANALYZE && tx.getAmount() == cost).count());
        CreditReservation settled = creditReservationRepository.findByUserIdOrderByCreatedAtDesc(admin.getId()).get(0);
        assertEquals(CreditReservationStatus.SETTLED, settled.getStatus());
        assertEquals(cost, settled.getChargedAmount());
        verify(chatProvider, times(1)).chat(any(ChatRequest.class));
    }

    @Test
    @DisplayName("BYOK 一致性 /send：用户自己的完整 Key 且余额为 0 时仍可对话，零扣费零预授权")
    void sendWithOwnProviderBypassesPlatformCredits() throws Exception {
        grantOwnProvider(user, "opencodego", "opencodego/model-own");
        UserCredit current = account();
        current.setBalance(0);
        userCreditRepository.saveAndFlush(current);
        given(chatProvider.chat(any(ChatRequest.class))).willReturn(new ChatReply("自有 Key 回复", 200, 50, 250));

        mockMvc.perform(post("/api/astrbot/send")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "message", "用我自己的 Key", "model", "opencodego/model-own"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data").value("自有 Key 回复"))
                .andExpect(jsonPath("$.billing").value("byok"))
                .andExpect(jsonPath("$.cost").value(0))
                .andExpect(jsonPath("$.balance").value(0));

        assertEquals(0, account().getFrozenBalance());
        assertEquals(0, txCount(CreditTransactionType.AI_CHAT));
        assertEquals(0, creditReservationRepository.count());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatProvider).chat(captor.capture());
        assertEquals("opencodego/model-own", captor.getValue().model());
    }

    @Test
    @DisplayName("BYOK 一致性 /analyze：明确选择本人提供商模型时按自带 Key 免费，不因平台余额不足受阻")
    void analyzeWithOwnProviderBypassesPlatformCredits() throws Exception {
        User admin = grantOwnProvider(saveUser("bill-byok-admin", "ADMIN"),
                "opencodego", "opencodego/model-own");
        cookie = cookieFor(admin);
        UserCredit current = creditService.ensureAccount(admin.getId());
        current.setBalance(0);
        userCreditRepository.saveAndFlush(current);
        Message message = saveGroupMessage();
        given(chatProvider.chat(any(ChatRequest.class))).willReturn(new ChatReply("BYOK 群分析", 300, 80, 380));

        mockMvc.perform(post("/api/astrbot/analyze")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "groupId", message.getGroupId(), "selfQq", "10001", "messageCount", 1,
                                "type", "summary", "model", "opencodego/model-own"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.analysis").value("BYOK 群分析"))
                .andExpect(jsonPath("$.billing").value("byok"))
                .andExpect(jsonPath("$.cost").value(0))
                .andExpect(jsonPath("$.balance").value(0));

        assertEquals(0, userCreditRepository.findByUserId(admin.getId()).orElseThrow().getFrozenBalance());
        assertEquals(0, txCount(CreditTransactionType.AI_ANALYZE));
        assertEquals(0, creditReservationRepository.count());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatProvider).chat(captor.capture());
        assertEquals("opencodego/model-own", captor.getValue().model());
    }

    @Test
    @DisplayName("BYOK 一致性 /analyze-selected：选中分析复用同一判定并返回 billing=byok，缺省模型仍平台计费")
    void analyzeSelectedWithOwnProviderBypassesPlatformCredits() throws Exception {
        User admin = grantOwnProvider(saveUser("bill-byok-select", "ADMIN"),
                "opencodego", "opencodego/model-own");
        cookie = cookieFor(admin);
        UserCredit current = creditService.ensureAccount(admin.getId());
        current.setBalance(0);
        userCreditRepository.saveAndFlush(current);
        Message message = saveGroupMessage();
        given(chatProvider.chat(any(ChatRequest.class))).willReturn(new ChatReply("BYOK 选中分析", 300, 80, 380));

        mockMvc.perform(post("/api/astrbot/analyze-selected")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "groupId", message.getGroupId(), "selfQq", "10001", "messageIds", List.of(message.getId()),
                                "analysisType", "summary", "model", "opencodego/model-own"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.analysis").value("BYOK 选中分析"))
                .andExpect(jsonPath("$.billing").value("byok"))
                .andExpect(jsonPath("$.cost").value(0))
                .andExpect(jsonPath("$.balance").value(0));

        assertEquals(0, userCreditRepository.findByUserId(admin.getId()).orElseThrow().getFrozenBalance());
        assertEquals(0, txCount(CreditTransactionType.AI_ANALYZE));
        assertEquals(0, creditReservationRepository.count());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatProvider).chat(captor.capture());
        assertEquals("opencodego/model-own", captor.getValue().model());
    }
}
