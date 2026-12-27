package com.hashimjacobs.spacecase.onfoot;

import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which pictures a stage loads, and that cutting them down moves and loses nothing. No toolkit. */
class OnFootArtTest {

    @Test
    void aCutKeepsEveryPixelWhereItWas() {
        int w = 9, h = 7;
        int[] argb = new int[w * h];
        argb[2 * w + 3] = 0xff112233;
        argb[2 * w + 6] = 0x01445566;     // barely there is still there
        argb[5 * w + 4] = 0x80778899;
        OnFootArt.Cut cut = OnFootArt.Cut.of(argb, w, h);
        assertEquals(List.of(3, 2, 4, 4), List.of(cut.x(), cut.y(), cut.w(), cut.h()));
        int[] back = new int[w * h];
        for (int y = 0; y < cut.h(); y++) {
            for (int x = 0; x < cut.w(); x++) {
                back[(cut.y() + y) * w + cut.x() + x] = cut.argb()[y * cut.w() + x];
            }
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(argb, back);
    }

    @Test
    void anEmptyFrameIsStillAFrame() {
        OnFootArt.Cut cut = OnFootArt.Cut.of(new int[12], 4, 3);
        assertEquals(1, cut.argb().length);
        assertEquals(0, cut.argb()[0]);
        assertEquals(3, cut.fullHeight());
    }

    @Test
    void theCastIsEverybodyInTheStageAndNobodyElse() {
        for (Mission mission : Mission.values()) {
            for (int players = 1; players <= 2; players++) {
                List<OnFootArt.Look> cast = OnFootArt.cast(mission, players);
                assertEquals(cast.size(), new HashSet<>(cast).size(), "nobody twice");
                assertEquals(players + 4, cast.size());
                for (int seat = 1; seat <= players; seat++) {
                    assertTrue(cast.contains(OnFootArt.Look.of(new Fighter(Fighter.Kind.PILOT, seat, 0), mission)));
                }
                for (Fighter.Kind kind : List.of(Fighter.Kind.THRALL, Fighter.Kind.RIVETEER, Fighter.Kind.BRUTE, mission.boss)) {
                    OnFootArt.Look look = OnFootArt.Look.of(new Fighter(kind, 0, 0), mission);
                    assertTrue(cast.contains(look), mission + " never loads its " + kind);
                    assertEquals(kind.boss() ? 0 : mission.hue(), look.hue(), "a boss keeps its own colours");
                }
            }
        }
        List<OnFootArt.Look> pair = OnFootArt.cast(Mission.UNDERCITY, 2);
        assertNotEquals(pair.get(0), pair.get(1), "the second seat is told apart");
    }
}
