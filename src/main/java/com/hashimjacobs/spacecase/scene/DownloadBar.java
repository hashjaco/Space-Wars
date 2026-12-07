package com.hashimjacobs.spacecase.scene;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;

import com.hashimjacobs.spacecase.ui.Meter;
import com.hashimjacobs.spacecase.ui.Tokens;

/**
 * The update screen's bar: how much of a download has arrived.
 *
 * A canvas drawn with {@link Meter}, so it is the same bar as every other in the game and costs a
 * few cached images to draw, which is what a Raspberry Pi can afford while it is also downloading.
 * It is redrawn only when told how far the download has got; nothing here animates.
 */
final class DownloadBar extends Canvas {

    private static final double BAR_HEIGHT = 12;
    /** Room for the dark frame {@link Meter} draws around a bar. */
    private static final double FRAME = 2;

    DownloadBar() {
        super(Tokens.ROW_WIDTH + 2 * FRAME, BAR_HEIGHT + 2 * FRAME);
        show(0);
    }

    /** @param fraction 0..1, or negative when the size is unknown: hatched end to end, a state not a level */
    void show(double fraction) {
        GraphicsContext gc = getGraphicsContext2D();
        gc.clearRect(0, 0, getWidth(), getHeight());
        boolean unknown = fraction < 0;
        double level = unknown ? 1 : fraction;
        Meter.draw(gc, FRAME, FRAME, Tokens.ROW_WIDTH, BAR_HEIGHT, level, level,
                unknown ? Tokens.BRAND_DEEP : Tokens.BRAND, Tokens.TRACK, 0, unknown);
    }
}
