package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import com.qqai.entity.FileRecord;
import com.qqai.service.FileStorageService;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * /messages/file/{id} 的失败语义：查不到才是 404，内部异常必须 500，不能一起吞成「文件不存在」。
 */
class MessageControllerFileInfoTest {

    private MessageController controller;
    private FileStorageService fileStorageService;
    private SecurityHelper securityHelper;

    @BeforeEach
    void setUp() throws Exception {
        controller = new MessageController();
        fileStorageService = mock(FileStorageService.class);
        securityHelper = mock(SecurityHelper.class);
        when(securityHelper.getCurrentUserId()).thenReturn(2L);

        inject("fileStorageService", fileStorageService);
        inject("securityHelper", securityHelper);
        inject("messageService", mock(MessageService.class));
    }

    @Test
    void missingRecordIs404() {
        when(fileStorageService.getFileRecord("nope")).thenReturn(null);

        var resp = controller.getFileInfo("nope");

        assertEquals(404, resp.getStatusCode().value());
    }

    @Test
    void internalFailureIs500Not404() {
        when(fileStorageService.getFileRecord("f1")).thenThrow(new RuntimeException("db down"));

        var resp = controller.getFileInfo("f1");

        assertEquals(500, resp.getStatusCode().value());
    }

    @Test
    void notFoundBubblesToGlobalHandler() {
        when(fileStorageService.getFileRecord("f0"))
                .thenThrow(new com.qqai.exception.NotFoundException("文件不存在"));

        // NotFoundException 继承 BizException，交给 GlobalExceptionHandler 输出 404
        assertThrows(com.qqai.exception.NotFoundException.class, () -> controller.getFileInfo("f0"));
    }

    @Test
    void otherUsersFileIsForbidden() {
        FileRecord record = new FileRecord();
        record.setUploaderId(99L);
        when(fileStorageService.getFileRecord("f2")).thenReturn(record);

        var resp = controller.getFileInfo("f2");

        assertEquals(403, resp.getStatusCode().value());
    }

    @Test
    void ownFileIsReturned() {
        FileRecord record = new FileRecord();
        record.setUploaderId(2L);
        when(fileStorageService.getFileRecord("f3")).thenReturn(record);

        var resp = controller.getFileInfo("f3");

        assertEquals(200, resp.getStatusCode().value());
    }

    private void inject(String name, Object value) throws Exception {
        Field f = MessageController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(controller, value);
    }
}
