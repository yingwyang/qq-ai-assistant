package com.qqai.service;

import com.qqai.entity.AiReplyTurn;
import com.qqai.repository.AiReplyTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedList;
import java.util.List;

/**
 * AI 自动回复的多轮上下文记忆。
 *
 * <p>只保存机器人真正发出去的问答对：私聊按 {@code private_<QQ>}、群聊按群号聚合。
 * 生成下一条回复时渲染最近 {@code max-turns} 轮（总字数受 {@code max-chars} 限制），
 * 超过 {@code keep-per-scope} 条的旧记录自动裁剪。</p>
 *
 * <p>任何异常都只记日志、不影响回复主流程。</p>
 */
@Service
public class AiReplyMemoryService {

    private static final Logger log = LoggerFactory.getLogger(AiReplyMemoryService.class);

    public static final String SCOPE_PRIVATE = "PRIVATE";
    public static final String SCOPE_GROUP = "GROUP";

    @Autowired(required = false)
    private AiReplyTurnRepository repository;

    @Value("${qqai.ai-reply-memory.enabled:true}")
    private boolean enabled;

    @Value("${qqai.ai-reply-memory.max-turns:6}")
    private int maxTurns;

    @Value("${qqai.ai-reply-memory.max-chars:1200}")
    private int maxChars;

    @Value("${qqai.ai-reply-memory.keep-per-scope:50}")
    private int keepPerScope;

    public boolean isEnabled() {
        return enabled && repository != null;
    }

    /** 记录一轮成功发出的问答。 */
    @Transactional
    public void record(String scopeType, String scopeId, String userQq, String question, String answer) {
        if (!isEnabled() || isBlank(scopeType) || isBlank(scopeId)
                || isBlank(question) || isBlank(answer)) {
            return;
        }
        try {
            repository.save(new AiReplyTurn(scopeType, scopeId, userQq,
                    question.trim(), answer.trim(), LocalDateTime.now()));
            trim(scopeType, scopeId);
        } catch (Exception e) {
            log.warn("AI 回复记忆写入失败 scope={}/{}: {}", scopeType, scopeId, e.getMessage());
        }
    }

    /** 渲染最近若干轮；没有记录或关闭时返回空串。 */
    @Transactional(readOnly = true)
    public String render(String scopeType, String scopeId) {
        if (!isEnabled() || isBlank(scopeType) || isBlank(scopeId) || maxTurns <= 0) {
            return "";
        }
        try {
            List<AiReplyTurn> rows = repository.findByScopeTypeAndScopeIdOrderByIdDesc(
                    scopeType, scopeId, PageRequest.of(0, maxTurns));
            if (rows == null || rows.isEmpty()) {
                return "";
            }
            int budget = maxChars > 0 ? maxChars : 1200;
            int used = 0;
            LinkedList<String> blocks = new LinkedList<>();
            // rows 是倒序（最新在前）；逐条往前插，最终得到正序
            for (AiReplyTurn turn : rows) {
                String q = oneLine(turn.getQuestion());
                String a = oneLine(turn.getAnswer());
                if (q.isEmpty() || a.isEmpty()) {
                    continue;
                }
                String block = "对方: " + q + "\n你: " + a;
                if (used + block.length() > budget) {
                    if (blocks.isEmpty()) {
                        block = block.substring(0, budget);
                    } else {
                        break;
                    }
                }
                blocks.addFirst(block);
                used += block.length() + 1;
            }
            if (blocks.isEmpty()) {
                return "";
            }
            return "【最近的 AI 对话】（仅作上下文，不要逐句复述）\n" + String.join("\n", blocks);
        } catch (Exception e) {
            log.debug("AI 回复记忆读取失败 scope={}/{}: {}", scopeType, scopeId, e.getMessage());
            return "";
        }
    }

    private void trim(String scopeType, String scopeId) {
        if (keepPerScope <= 0) {
            return;
        }
        List<AiReplyTurn> extra = repository.findByScopeTypeAndScopeIdOrderByIdDesc(
                scopeType, scopeId, PageRequest.of(keepPerScope, 1));
        if (extra != null && !extra.isEmpty()) {
            repository.deleteByScopeTypeAndScopeIdAndIdLessThanEqual(
                    scopeType, scopeId, extra.get(0).getId());
        }
    }

    private static String oneLine(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
