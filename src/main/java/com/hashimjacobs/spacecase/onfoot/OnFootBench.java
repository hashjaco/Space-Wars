package com.hashimjacobs.spacecase.onfoot;

import java.util.ArrayList;
import java.util.List;

/**
 * Dev only: plays the stage by itself for {@code --bench=onfoot}, the same way every run.
 *
 * Each pilot goes for the nearest enemy and works round a fixed list of moves -- the punch chain, the
 * kick chain, a jump kick, a needle, a full lance -- so every clip, spark and beam comes up. Nobody
 * dies, and half way through both are put at the boss's door.
 *
 * {@code --bench=onfoot} starts cold, and shows stalls play does not have: nothing was loaded in the
 * level before, and about nine seconds in the music engine starts, which on the Raspberry Pi 5 is
 * one frame of 35 to 100 ms. In play that happens at the menu. Judge hitches by
 * {@code --bench=flow,coop,level=24}, which gets here by way of a level.
 */
public final class OnFootBench {

    /** Ticks in, the crowd is left behind for the boss. */
    static final int BOSS_TICK = 1200;
    private static final int ROUND = 420;

    private OnFootBench() {
    }

    /** Heals and refills the pilots, moves on to the boss when it is time, and presses their buttons. */
    public static List<Buttons> drive(OnFootStage stage) {
        if (stage.tick() == BOSS_TICK) {
            stage.skipToBoss();
        }
        List<Buttons> pads = new ArrayList<>();
        for (Fighter pilot : stage.pilots()) {
            if (pilot.alive()) {
                pilot.health = pilot.kind.health;
                pilot.ki = Math.max(pilot.ki, 60);
            }
            pads.add(press(stage, pilot));
        }
        return pads;
    }

    private static Buttons press(OnFootStage stage, Fighter pilot) {
        Fighter target = null;
        for (Fighter e : stage.enemies()) {
            if (e.alive() && (target == null || Math.abs(e.x - pilot.x) < Math.abs(target.x - pilot.x))) {
                target = e;
            }
        }
        if (target == null) {
            return new Buttons(false, true, false, false, false, false, false, false);    // on to the next arena
        }
        // Half a round apart, so one is usually in a beam while the other is in a combo.
        int t = (stage.tick() + pilot.player * ROUND / 2) % ROUND;
        double gap = target.x - pilot.x;
        boolean tap = t % 8 < 3;
        boolean lance = t >= 320 && t < 392;    // after the needle is over, or the press is lost
        boolean walk = Math.abs(gap) > 70 && !lance;
        boolean needle = t >= 280 && t < 284;
        return new Buttons(walk && gap < 0, walk && gap > 0, t >= 220 && t < 232, needle,
                tap && t < 110, tap && t >= 120 && t < 270, lance || needle, t >= 400);
    }
}
