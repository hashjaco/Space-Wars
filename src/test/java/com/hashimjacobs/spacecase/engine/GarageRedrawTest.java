package com.hashimjacobs.spacecase.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import javafx.scene.input.KeyCode;

import org.junit.jupiter.api.Test;

import com.hashimjacobs.spacecase.garage.GarageSession;
import com.hashimjacobs.spacecase.garage.Loadout;

/** The garage is drawn whole only when something in it changed, and always when something did. */
class GarageRedrawTest {

    private static GarageSession session(int credits) {
        return new GarageSession(List.of(new GarageSession.Seat("ONE", Set.of(KeyCode.W), Set.of(KeyCode.S),
                Set.of(KeyCode.A), Set.of(KeyCode.D), Set.of(KeyCode.SHIFT))),
                List.of(credits), List.of(Loadout.stock(1)));
    }

    private static GarageOverlay.Shown shown(GarageSession session) {
        return GarageOverlay.Shown.of(session, 0, "");
    }

    private static void changes(GarageSession session, KeyCode key, String what) {
        GarageOverlay.Shown before = shown(session);
        session.handleKey(key);
        assertFalse(shown(session).same(before), what);
        assertTrue(shown(session).same(shown(session)), "and then it holds still");
    }

    @Test
    void everythingAPilotDoesIsAWholeDraw() {
        GarageSession session = session(1000);
        changes(session, KeyCode.D, "changing tab");
        changes(session, KeyCode.S, "moving the cursor");
        changes(session, KeyCode.SHIFT, "buying");
        changes(session, KeyCode.ESCAPE, "being ready");

        GarageSession broke = session(0);
        broke.handleKey(KeyCode.S);
        changes(broke, KeyCode.D, "trying on a look");
        changes(broke, KeyCode.SHIFT, "being told there is no money");
    }

    @Test
    void soIsANewGarageAWiderArenaOrAChangeInWhatLiesOverIt() {
        GarageSession session = session(0);
        GarageOverlay.Shown before = shown(session);
        assertFalse(before.same(null), "the first draw");
        assertFalse(shown(session(0)).same(before), "another garage, though it looks the same");
        assertFalse(GarageOverlay.Shown.of(session, 270, "").same(before));
        assertFalse(GarageOverlay.Shown.of(session, 0, "muted").same(before));
    }
}
