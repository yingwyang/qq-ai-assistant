package com.qqai.service;

import com.qqai.entity.Group;
import com.qqai.entity.GroupPin;
import com.qqai.repository.GroupReadStateRepository;
import com.qqai.repository.GroupRepository;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** recent-groups 要带上 pinned 标记，并把置顶群排在最新消息之前。 */
class MessageServiceRecentGroupsPinTest {

    private GroupRepository groupRepository;
    private GroupReadStateRepository readStateRepository;
    private MessageRepository messageRepository;
    private GroupPinService groupPinService;
    private MessageService service;

    @BeforeEach
    void setUp() throws Exception {
        groupRepository = mock(GroupRepository.class);
        readStateRepository = mock(GroupReadStateRepository.class);
        messageRepository = mock(MessageRepository.class);
        groupPinService = mock(GroupPinService.class);
        service = new MessageService();
        inject("groupRepository", groupRepository);
        inject("groupReadStateRepository", readStateRepository);
        inject("messageRepository", messageRepository);
        inject("groupPinService", groupPinService);
    }

    private void inject(String name, Object value) throws Exception {
        Field field = MessageService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private Group group(String gid) {
        Group g = new Group();
        g.setGroupId(gid);
        g.setOwnerQq("2488130337");
        g.setGroupName("群" + gid);
        return g;
    }

    @Test
    void pinnedGroupComesFirstEvenWhenOlder() {
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList()))
                .thenReturn(List.of(group("100"), group("200")));
        when(messageRepository.recentGroupStats(eq(2L), anyList())).thenReturn(List.of(
                new Object[]{"100", 2000L, 0L},
                new Object[]{"200", 1000L, 0L}
        ));
        GroupPin pin = new GroupPin();
        pin.setGroupId("200");
        pin.setOwnerQq("2488130337");
        pin.setPinnedAt(LocalDateTime.of(2026, 12, 1, 9, 0));
        when(groupPinService.listPinned(2L)).thenReturn(List.of(pin));

        List<Map<String, Object>> rows = service.getRecentGroupsForUser(2L, List.of("2488130337"));

        assertEquals(2, rows.size());
        assertEquals("200", rows.get(0).get("groupId"));
        assertEquals(true, rows.get(0).get("pinned"));
        assertEquals("100", rows.get(1).get("groupId"));
        assertEquals(false, rows.get(1).get("pinned"));
    }

    @Test
    void noPinsKeepsTimeOrder() {
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList()))
                .thenReturn(List.of(group("100"), group("200")));
        when(messageRepository.recentGroupStats(eq(2L), anyList())).thenReturn(List.of(
                new Object[]{"100", 1000L, 0L},
                new Object[]{"200", 3000L, 0L}
        ));
        when(groupPinService.listPinned(2L)).thenReturn(new ArrayList<>());

        List<Map<String, Object>> rows = service.getRecentGroupsForUser(2L, List.of("2488130337"));

        assertEquals("200", rows.get(0).get("groupId"));
        assertEquals(false, rows.get(0).get("pinned"));
    }

    @Test
    void pinLookupFailureFallsBackToTimeOrder() {
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList()))
                .thenReturn(List.of(group("100"), group("200")));
        when(messageRepository.recentGroupStats(eq(2L), anyList())).thenReturn(List.of(
                new Object[]{"100", 1000L, 0L},
                new Object[]{"200", 3000L, 0L}
        ));
        when(groupPinService.listPinned(2L)).thenThrow(new RuntimeException("db down"));

        List<Map<String, Object>> rows = service.getRecentGroupsForUser(2L, List.of("2488130337"));

        assertEquals("200", rows.get(0).get("groupId"));
        assertEquals(false, rows.get(0).get("pinned"));
    }

    @Test
    void recentGroupsDoesNotQueryReadStateTable() {
        // 未读已由 recentGroupStats/快照在库里算好，再查一次 group_read_state 纯属浪费一次往返
        when(groupRepository.findByOwnerQqInAndActiveTrue(anyList()))
                .thenReturn(List.of(group("100")));
        when(messageRepository.recentGroupStats(eq(2L), anyList())).thenReturn(List.<Object[]>of(
                new Object[]{"100", 1000L, 0L}
        ));
        when(groupPinService.listPinned(2L)).thenReturn(new ArrayList<>());

        service.getRecentGroupsForUser(2L, List.of("2488130337"));

        verify(readStateRepository, never()).findByUserIdAndGroupIdIn(any(), anyList());
    }
}
