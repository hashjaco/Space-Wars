package com.hashimjacobs.spacecase.asset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;

/** What the garage's decoders do next: the frame about to be shown first, and nothing nobody is looking at. */
class TurntablesTest {

    private static final int FRAMES = ChassisArt.View.TURN.frameCount();

    private static Turntables.Turntable table(int kit) {
        return new Turntables.Turntable(new Turntables.Model(null, "kit" + kit));
    }

    @Test
    void decodesFromTheFrameAboutToBeShownAndRoundTheLoopOnce() {
        Turntables.Queue queue = new Turntables.Queue();
        queue.want(List.of(table(0)), List.of(), FRAMES - 2);
        assertEquals(FRAMES - 2, queue.poll().index());
        assertEquals(FRAMES - 1, queue.poll().index());
        for (int i = 0; i < FRAMES - 2; i++) {
            assertEquals(i, queue.poll().index());
        }
        assertNull(queue.poll(), "every frame is decoded once");
    }

    @Test
    void twoBaysShareTheDecodersAndNeighboursWaitForBoth() {
        Turntables.Queue queue = new Turntables.Queue();
        Turntables.Turntable left = table(0), right = table(1), near = table(2);
        queue.want(List.of(left, right), List.of(near), 0);
        assertSame(left, queue.poll().table());
        assertSame(right, queue.poll().table(), "the second bay's first frame comes before the first bay's second");
        for (int i = 0; i < 2 * FRAMES - 2; i++) {
            queue.poll();
        }
        assertSame(near, queue.poll().table());
    }

    @Test
    void aLookBrowsedPastIsDroppedAndPicksUpWhereItLeftOff() {
        Turntables.Queue queue = new Turntables.Queue();
        Turntables.Turntable first = table(0), second = table(1);
        queue.want(List.of(first), List.of(), 5);
        queue.poll();
        queue.want(List.of(second), List.of(), 9);
        for (int i = 0; i < FRAMES; i++) {
            assertSame(second, queue.poll().table());
        }
        assertNull(queue.poll(), "nobody wants the rest of the first");
        queue.want(List.of(first), List.of(), 20);
        assertEquals(6, queue.poll().index());
    }

    @Test
    void aPaintedPaletteIsTheSamePictureAsPaintingEveryPixel() {
        int[] in = new int[Assets.TURN_PX * Assets.TURN_PX];
        java.util.Random random = new java.util.Random(3);
        int[] colours = random.ints(256).map(c -> c | 0xff000000).toArray();
        colours[0] = 0;
        for (int i = 0; i < in.length; i++) {
            in[i] = colours[random.nextInt(colours.length)];
        }
        int[] out = new int[in.length];
        Turntables.Frame.of(in).paint(0.98f, 0.8f, out);
        assertArrayEquals(HullPaint.derive(in, Assets.TURN_PX, Assets.TURN_PX, 0.98f, 0.8f, 2, false, false), out);

        Turntables.Frame.of(new int[] {0x80ff8040}).paint(0.33f, 1f, out = new int[1]);
        assertEquals(0x80804020, out[0], "see-through pixels are premultiplied");
    }

    @Test
    void everyTurntableFrameIsTwoHundredAndFiftySixColoursAtItsOwnSize() throws java.io.IOException {
        for (ChassisArt art : ChassisArt.values()) {
            for (String kit : new String[] {null, "fins", "armour", "lance"}) {
                for (int index = 1; index <= FRAMES; index++) {
                    String path = art.framePath(kit, ChassisArt.View.TURN, index);
                    java.awt.image.BufferedImage image =
                            javax.imageio.ImageIO.read(TurntablesTest.class.getResource(path));
                    int w = image.getWidth(), h = image.getHeight();
                    assertEquals(Assets.TURN_PX, w, path);
                    assertNotNull(Turntables.Frame.of(image.getRGB(0, 0, w, h, null, 0, w)), path);
                }
            }
        }
    }
}
