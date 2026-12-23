package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.exception.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;

@Component
class OfficialDirectContent {
    static final String HELP = "快捷指令\n/帮助 查看菜单\n/时间 查看北京时间\n/ai 问题 让 AI 回答";
    private final ObjectMapper mapper;
    private final String template;
    private final String keyboard;

    OfficialDirectContent(ObjectMapper mapper,
                          @Value("${official.direct.template-id:}") String template,
                          @Value("${official.direct.keyboard-id:}") String keyboard) {
        this.mapper = mapper;
        this.template = template.trim();
        this.keyboard = keyboard.trim();
    }

    boolean hasCard() {
        return !template.isBlank() && !keyboard.isBlank();
    }

    record Payload(ObjectNode body, String text, String attachments) {}

    Payload text(String text, boolean menu) {
        if (menu) text = HELP;
        if (text == null || text.isBlank() || text.length() > 2000) throw new BizException(400, "请输入 1 至 2000 个字符");
        ObjectNode body = mapper.createObjectNode();
        if (menu && hasCard()) {
            body.put("msg_type", 2);
            ObjectNode markdown = body.putObject("markdown").put("custom_template_id", template);
            markdown.putArray("params").addObject().put("key", "content").putArray("values").add(text);
            body.putObject("keyboard").put("id", keyboard);
        } else {
            body.put("msg_type", 0).put("content", text);
        }
        return new Payload(body, text, "[]");
    }

    Payload media(OfficialDialog dialog, MultipartFile file, OfficialBotGateway gateway) {
        if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) throw new BizException(400, "文件为空或超过 5 MB");
        String mime = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        int type = mime.startsWith("image/") ? 1 : mime.startsWith("video/") ? 2 : mime.startsWith("audio/") ? 3 : 4;
        String name = filename(file.getOriginalFilename());
        ObjectNode upload = mapper.createObjectNode().put("file_type", type).put("srv_send_msg", false);
        if (type == 4) upload.put("file_name", name);
        try {
            upload.put("file_data", Base64.getEncoder().encodeToString(file.getBytes()));
        } catch (IOException e) {
            throw new BizException(400, "附件读取失败");
        }
        String info = gateway.postDirect(dialog, true, upload);
        ObjectNode body = mapper.createObjectNode().put("msg_type", 7);
        body.putObject("media").put("file_info", info);
        var files = mapper.createArrayNode();
        files.addObject().put("name", name).put("type", mime).put("url", "");
        return new Payload(body, "", files.toString());
    }

    String attachments(JsonNode event) {
        var files = mapper.createArrayNode();
        for (var file : event.path("attachments")) {
            if (files.size() >= 10) break;
            files.addObject().put("name", filename(file.path("filename").asText("")))
                    .put("type", limit(file.path("content_type").asText(""), 100))
                    .put("url", mediaUrl(file.path("url").asText("")));
        }
        return files.toString();
    }

    JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (IOException e) {
            return mapper.createArrayNode();
        }
    }

    private static String filename(String raw) {
        if (raw == null || raw.isBlank()) return "附件";
        return limit(raw.replaceAll("[\\\\/\\p{Cntrl}]", "_"), 128);
    }

    private static String mediaUrl(String raw) {
        if (raw.length() > 2048) return "";
        try {
            URI uri = URI.create(raw.startsWith("//") ? "https:" + raw : raw);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getPort() != -1) return "";
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (host.endsWith(".qq.com") || host.endsWith(".qq.com.cn")
                    || host.endsWith(".qpic.cn") || host.endsWith(".qlogo.cn")) {
                return uri.toString();
            }
        } catch (IllegalArgumentException ignored) { }
        return "";
    }

    static long timestamp(String value) {
        try {
            return Math.min(Instant.parse(value).toEpochMilli(), System.currentTimeMillis());
        } catch (RuntimeException e) {
            // 时间不明的事件可阅读，但不能重新获得被动回复窗口。
            return 0;
        }
    }

    static String time() {
        return DateTimeFormatter.ofPattern("北京时间 yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.of("Asia/Shanghai")).format(Instant.now());
    }

    static String limit(String text, int max) {
        if (text.length() <= max) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }
}
