package com.qqai.service;

import com.qqai.entity.Group;
import com.qqai.repository.GroupRepository;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 官方群合并路径（3 参重载）：
 * 统计与置顶各只查一次，官方群不重复出现在 owner 群后面。
 */
class MessageServiceRecentGroupsMergeTest {

    private GroupRepository groupRepository;
    private MessageRepository messageRepository;
    private GroupPinService groupPinService;
    private RecentGroupStatsService recentGroupStatsService;
    private MessageService service;

    @BeforeEach
    void setUp() throws Exception {
        groupRepository = mock(GroupRepository.class);
        messageRepository = mock(MessageRepository.class);
        groupPinService = mock(GroupPinService.class);
        recentGroupStatsService = mock(RecentGroupStatsService.class);
        service = new MessageService();
        inject("groupRepository", groupRepository);
        inject("messageRepository", messageRepository);
        inject("groupPinService", groupPinService);
        inject("recentGroupStatsService", recentGroupStatsService);
    }

    @Test
    void officialMergeQueriesStatsAndPinsOnce() {
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList()))
                .thenReturn(List.of(group("1234567890", "2488130337", null)));
        when(groupRepository.findByGroupIdIn(anyList()))
                .thenReturn(List.of(group("1234567890", "2488130337", null),
                        group("9DB5D9B6829724B3FEF4B5274FD60961", null, null)));
        when(recentGroupStatsService.statsFor(eq(2L), anyList())).thenReturn(new ArrayList<>());
        when(groupPinService.listPinned(2L)).thenReturn(new ArrayList<>());

        List<Map<String, Object>> rows = service.getRecentGroupsForUser(2L,
                List.of("2488130337"), List.of("9DB5D9B6829724B3FEF4B5274FD60961"));

        // 一次统计覆盖 owner + 官方群；置顶只查一次（此前 owner 与官方各查一次）
        verify(recentGroupStatsService, times(1)).statsFor(eq(2L), anyList());
        verify(groupPinService, times(1)).listPinned(2L);
        // 已出现在 owner 列表的群不重复出现
        assertEquals(2, rows.size());
        assertEquals("1234567890", rows.get(0).get("groupId"));
        assertEquals("9DB5D9B6829724B3FEF4B5274FD60961", rows.get(1).get("groupId"));
        assertEquals(true, rows.get(1).get("official"));
        assertEquals(false, rows.get(0).get("pinned"));
    }

    @Test
    void officialIdsInStatsAreQueriedInTheSameCall() {
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList())).thenReturn(new ArrayList<>());
        when(groupRepository.findByGroupIdIn(anyList()))
                .thenReturn(List.of(group("OFFICIAL1", null, null)));
        when(recentGroupStatsService.statsFor(eq(2L), anyList())).thenReturn(new ArrayList<>());
        when(groupPinService.listPinned(2L)).thenReturn(new ArrayList<>());

        List<Map<String, Object>> rows = service.getRecentGroupsForUser(2L, List.of(), List.of("OFFICIAL1"));

        verify(recentGroupStatsService).statsFor(eq(2L), argThat(ids -> ids.size() == 1 && ids.get(0).equals("OFFICIAL1")));
        assertEquals(1, rows.size());
        assertEquals("官方群 OFFICIAL1", rows.get(0).get("groupName"));
        assertEquals("/images/default-avatar.svg", rows.get(0).get("avatar"));
    }

    @Test
    void emptyOwnerAndOfficialListReturnsEmptyWithoutQueries() {
        assertTrue(service.getRecentGroupsForUser(2L, List.of(), List.of()).isEmpty());

        verifyNoInteractions(groupRepository, recentGroupStatsService, groupPinService);
    }

    private Group group(String gid, String ownerQq, String name) {
        Group g = new Group();
        g.setGroupId(gid);
        g.setOwnerQq(ownerQq);
        g.setGroupName(name);
        g.setActive(true);
        return g;
    }

    private void inject(String name, Object value) throws Exception {
        Field f = MessageService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(service, value);
    }
}
