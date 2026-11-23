package com.qqai.service;

import com.qqai.entity.Group;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 同一个群被多个绑定 QQ 看到时，不能只保留一条 owner_qq。 */
class MessageServiceRecentGroupsTest {

    private Group group(String gid, String owner) {
        Group g = new Group();
        g.setGroupId(gid);
        g.setOwnerQq(owner);
        return g;
    }

    @Test
    void sameGroupUnderTwoOwnersKeepsBoth() {
        List<Group> out = MessageService.dedupeByGroupAndOwner(List.of(
                group("1082243522", "2488130337"),
                group("1082243522", "3649735451"),
                group("1121567934", "2488130337")));

        assertEquals(3, out.size());
        assertTrue(out.stream().anyMatch(g -> "2488130337".equals(g.getOwnerQq())));
        assertTrue(out.stream().anyMatch(g -> "3649735451".equals(g.getOwnerQq())));
    }

    @Test
    void exactDuplicatePairIsCollapsed() {
        List<Group> out = MessageService.dedupeByGroupAndOwner(List.of(
                group("1082243522", "2488130337"),
                group("1082243522", "2488130337")));

        assertEquals(1, out.size());
    }

    @Test
    void nullOwnerDoesNotCrash() {
        List<Group> out = MessageService.dedupeByGroupAndOwner(List.of(group("1", null), group("1", null)));
        assertEquals(1, out.size());
    }
}
