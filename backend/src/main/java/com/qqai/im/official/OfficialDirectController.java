package com.qqai.im.official;

import com.qqai.common.SecurityHelper;
import com.qqai.dto.common.ApiResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/user/official-bot/direct")
public class OfficialDirectController {
    private final SecurityHelper security;
    private final OfficialDirectService service;

    OfficialDirectController(SecurityHelper security, OfficialDirectService service) {
        this.security = security;
        this.service = service;
    }

    @GetMapping
    public ApiResponse<OfficialDirectService.Inbox> inbox(@RequestParam(defaultValue = "0") int page) {
        return ApiResponse.success(service.inbox(security.getCurrentUserId(), page));
    }

    @GetMapping("/{id}")
    public ApiResponse<OfficialDirectService.History> history(@PathVariable long id, @RequestParam(required = false) Long before) {
        return ApiResponse.success(service.history(security.getCurrentUserId(), id, before));
    }

    @PutMapping("/{id}/auto-reply")
    public ApiResponse<Boolean> autoReply(@PathVariable long id, @RequestParam boolean enabled) {
        service.setAutoReply(security.getCurrentUserId(), id, enabled);
        return ApiResponse.success(enabled);
    }

    @PostMapping("/{id}/draft")
    public ApiResponse<Draft> draft(@PathVariable long id) {
        return ApiResponse.success(new Draft(service.draft(security.getCurrentUserId(), id)));
    }

    record Draft(String text) {}
    record Send(String text, boolean menu, boolean active) {}

    @PostMapping("/{id}/messages")
    public ApiResponse<Boolean> send(@PathVariable long id, @RequestBody Send body) {
        service.manual(security.getCurrentUserId(), id, body.text(), body.menu(), null, body.active());
        return ApiResponse.success(true);
    }

    @PostMapping("/{id}/media")
    public ApiResponse<Boolean> media(@PathVariable long id, @RequestParam MultipartFile file,
                                      @RequestParam(defaultValue = "false") boolean active) {
        service.manual(security.getCurrentUserId(), id, null, false, file, active);
        return ApiResponse.success(true);
    }
}
