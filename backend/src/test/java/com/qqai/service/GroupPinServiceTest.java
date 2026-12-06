package com.qqai.service;

import com.qqai.entity.GroupPin;
import com.qqai.repository.GroupPinRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 群置顶按 (用户, 群, 所属账号) 落库：重复置顶时间不变，取消置顶只删对应账号那一条。 */
class GroupPinServiceTest {

    private GroupPinRepository repository;
    private GroupPinService service;

    @BeforeEach
    void setUp() {
        repository = mock(GroupPinRepository.class);
        service = new GroupPinService(repository);
    }

    @Test
    void pinCreatesRowWithNow() {
        when(repository.findByUserIdAndGroupIdAndOwnerQq(2L, "1121567934", "2488130337"))
                .thenReturn(Optional.empty());
        when(repository.save(any(GroupPin.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.setPinned(2L, "1121567934", "2488130337", true);

        assertEquals(true, result.get("pinned"));
        assertNotNull(result.get("pinnedAt"));
        verify(repository).save(argThat(p ->
                p.getUserId().equals(2L)
                        && "1121567934".equals(p.getGroupId())
                        && "2488130337".equals(p.getOwnerQq())
                        && p.getPinnedAt() != null));
    }

    @Test
    void pinTwiceKeepsOriginalTimeSoOrderIsStable() {
        LocalDateTime created = LocalDateTime.of(2026, 12, 1, 8, 0);
        GroupPin existing = new GroupPin();
        existing.setUserId(2L);
        existing.setGroupId("1121567934");
        existing.setOwnerQq("2488130337");
        existing.setPinnedAt(created);
        when(repository.findByUserIdAndGroupIdAndOwnerQq(2L, "1121567934", "2488130337"))
                .thenReturn(Optional.of(existing));

        Map<String, Object> result = service.setPinned(2L, "1121567934", "2488130337", true);

        assertEquals(created.toString(), result.get("pinnedAt"));
        verify(repository, never()).save(any());
    }

    @Test
    void unpinDeletesOnlyMatchingOwner() {
        Map<String, Object> result = service.setPinned(2L, "1121567934", "3649735451", false);

        assertEquals(false, result.get("pinned"));
        assertNull(result.get("pinnedAt"));
        verify(repository).deleteByUserIdAndGroupIdAndOwnerQq(2L, "1121567934", "3649735451");
        verify(repository, never()).save(any());
    }

    @Test
    void keySeparatesOwnersAndNulls() {
        assertEquals("1|2488130337", GroupPinService.key("1", "2488130337"));
        assertNotEquals(GroupPinService.key("1", "2488130337"), GroupPinService.key("1", "3649735451"));
        assertEquals("1|", GroupPinService.key("1", null));
    }

    @Test
    void listPinnedWithoutUserReturnsEmpty() {
        assertTrue(service.listPinned(null).isEmpty());
        verifyNoInteractions(repository);
    }

    @Test
    void listPinnedPassesThroughRepositoryRows() {
        GroupPin pin = new GroupPin();
        pin.setGroupId("1");
        pin.setOwnerQq("2");
        when(repository.findByUserId(3L)).thenReturn(List.of(pin));

        assertEquals(1, service.listPinned(3L).size());
    }
}
