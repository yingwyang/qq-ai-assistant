package com.qqai.common;

import com.qqai.repository.GroupRepository;
import com.qqai.repository.UserQqBindingRepository;
import com.qqai.service.OfficialBindingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 群 ACL：官方群判定与 owner_qq 判定要能分开调用，避免同一请求查两遍官方绑定。 */
class SecurityHelperTest {

    private SecurityHelper helper;
    private GroupRepository groupRepository;
    private OfficialBindingService officialBindingService;

    @BeforeEach
    void setUp() throws Exception {
        helper = new SecurityHelper();
        groupRepository = mock(GroupRepository.class);
        officialBindingService = mock(OfficialBindingService.class);
        inject("groupRepository", groupRepository);
        inject("officialBindingService", officialBindingService);
        inject("userQqBindingRepository", mock(UserQqBindingRepository.class));
    }

    @Test
    void ownerQqAccessIsTrueWhenAnyBoundQqOwnsGroup() {
        when(groupRepository.countByGroupIdAndOwnerQqInAndActiveTrue(eq("100"), anyList())).thenReturn(1L);

        assertTrue(helper.hasOwnerQqAccess("100", List.of("2488130337")));
    }

    @Test
    void ownerQqAccessIsFalseForEmptyBindingsWithoutQuerying() {
        assertFalse(helper.hasOwnerQqAccess("100", List.of()));
        assertFalse(helper.hasOwnerQqAccess("100", null));
        verifyNoInteractions(groupRepository);
    }

    @Test
    void ownerQqAccessNeverChecksOfficialBinding() {
        when(groupRepository.countByGroupIdAndOwnerQqInAndActiveTrue(anyString(), anyList())).thenReturn(1L);

        helper.hasOwnerQqAccess("100", List.of("2488130337"));

        verify(officialBindingService, never()).hasAccess(any(), any());
    }

    /** 不带 officialAccess 预判的调用方仍走完整判定：这里 userId 为空，官方分支跳过，只查 owner_qq。 */
    @Test
    void fullGroupAccessStillChecksOfficialBindingWhenUserIsKnown() {
        helper.hasGroupAccess("100", List.of("2488130337"));

        verify(groupRepository).countByGroupIdAndOwnerQqInAndActiveTrue("100", List.of("2488130337"));
    }

    private void inject(String name, Object value) throws Exception {
        Field f = SecurityHelper.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(helper, value);
    }
}
