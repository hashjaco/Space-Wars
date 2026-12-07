package com.hashimjacobs.spacecase.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import com.hashimjacobs.spacecase.ui.Tokens;
import com.hashimjacobs.spacecase.GameConfig;
import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.Baked;
import com.hashimjacobs.spacecase.asset.ChassisArt;
import com.hashimjacobs.spacecase.asset.Sprite;
import com.hashimjacobs.spacecase.asset.Turntables;
import com.hashimjacobs.spacecase.garage.GarageSession;
import com.hashimjacobs.spacecase.garage.Livery;
import com.hashimjacobs.spacecase.garage.Upgrade;
import com.hashimjacobs.spacecase.ui.Pill;

/**
 * The between-levels garage: a hangar deck, and a bay per pilot with their ship turning on a lift
 * pad above the counter. Whatever the cursor is browsing -- a frame, a paint job, a kit -- is what
 * turns on the pad, bought or not ({@link GarageSession#look}), so it can be seen before it is paid for.
 *
 * Canvas-drawn beside {@link Hud} and {@link DebriefOverlay} rather than built as JavaFX nodes, for
 * the same reason they are -- the router never swaps screens, so the world underneath stays alive
 * and the game is not torn down and rebuilt between every level.
 */
final class GarageOverlay {

    private static final Color BRAND = Tokens.BRAND;
    private static final Color LABEL = Tokens.LABEL;
    private static final Color MUTED = Tokens.TEXT_SECONDARY;
    private static final Color LOCKED = Tokens.TEXT_FAINT;
    private static final Color PANEL = Tokens.SURFACE_1;
    private static final Color PANEL_EDGE = Tokens.EDGE_STRONG;

    /**
     * Each bay is a ship column and a sidebar, side by side.
     *
     * The ship turns on its pad on the left with room to be looked at; the menu is a column down
     * the right, tabs at its top and LAUNCH pinned to its foot. Two pilots split the screen and each
     * gets the same arrangement at a smaller scale.
     */
    private static final double MARGIN = 16;
    private static final double BAY_GAP = 16;
    private static final double SIDEBAR_TOP = 96;
    private static final double SIDEBAR_BOTTOM_GAP = 48;
    private static final double SIDEBAR_WIDE = 420;
    private static final double SIDEBAR_NARROW = 286;
    private static final double SHOWCASE_WIDE = 400;
    private static final double SHOWCASE_NARROW = 176;
    private static final double TABS_OFFSET = 50;
    private static final double TAB_HEIGHT = 28;
    /** Icon width plus the breath between it and the label. */
    private static final double ICON_GAP = 32;

    private static final double ROW_PITCH = Tokens.ROW_GARAGE;
    private static final double ROWS_TOP_OFFSET = 110;

    /** Where the focused row's before-and-after readout sits, and what it adds to that row. */
    private static final double DETAIL_OFFSET = 17;
    private static final double DETAIL_HEIGHT = 18;

    /** The level meter: one segment per level of the track. */
    private static final double SEGMENT_WIDTH = 13;
    private static final double SEGMENT_HEIGHT = 8;
    private static final double SEGMENT_GAP = 3;

    /** The drawn fallback hulls still spin flat: degrees per tick, about six seconds a turn. */
    private static final double SPIN_DEGREES_PER_TICK = 1.0;

    private final GraphicsContext gc;
    private final Font titleFont = Font.font(Tokens.BODY, FontWeight.BOLD, 30);
    private final Font detailFont = Font.font(Tokens.BODY, FontWeight.NORMAL, Tokens.SIZE_SMALL);
    private final Font headingFont = Font.font(Tokens.BODY, FontWeight.BOLD, 17);
    private final Font rowFont = Font.font(Tokens.BODY, FontWeight.NORMAL, 13);
    private final Font valueFont = Font.font(Tokens.BODY, FontWeight.BOLD, 15);
    private final Font promptFont = Font.font(Tokens.BODY, FontWeight.BOLD, 13);

    GarageOverlay(GraphicsContext gc) {
        this.gc = gc;
    }

    /** Everything a bay draws but its turning hull; while none of it changes, only the hull is redrawn. */
    record BayState(String pilot, int credits, GarageSession.Tab tab, int cursor,
                            List<GarageSession.Row> rows, String message, boolean done, GarageSession.Look look) {
    }

    /**
     * What the canvas shows. {@code under} is whatever else the caller draws with the garage.
     * The session by identity: a new one is a new garage however alike its bays.
     */
    record Shown(GarageSession session, double wing, Object under, List<BayState> bays) {

        static Shown of(GarageSession session, double wing, Object under) {
            List<BayState> bays = new ArrayList<>(session.bayCount());
            for (int bay = 0; bay < session.bayCount(); bay++) {
                bays.add(new BayState(session.pilotName(bay), session.credits(bay), session.tab(bay),
                        session.cursor(bay), session.rows(bay), session.message(bay), session.done(bay),
                        session.look(bay)));
            }
            return new Shown(session, wing, under, bays);
        }

        boolean same(Shown other) {
            return other != null && session == other.session && wing == other.wing
                    && under.equals(other.under) && bays.equals(other.bays);
        }
    }

    private Shown shown;
    private List<Turntables.Turntable> tables = List.of();

    /** Forgets what is on the canvas, so the next draw is a whole one: it was resized, or drawn over. */
    void invalidate() {
        shown = null;
    }

    /**
     * Draws what has changed since the last draw. The canvas keeps its pixels, and all that moves in
     * a garage is the hulls: the hangar, panels and text are drawn when a pilot does something, and
     * in between only each hull's own square is, when it turns a frame.
     *
     * @param tick  the phase's own tick count, not a per-draw counter -- draws happen once per
     *              display refresh while the simulation steps at a fixed rate, so accumulating here
     *              would spin the ship twice as fast on a 120 Hz monitor
     * @param wing  how far the arena reaches past the hangar either side
     * @param under anything else on the canvas; a change in it is a whole draw
     * @return whether that was a whole draw, over anything that had been drawn on top
     */
    boolean draw(GarageSession session, int tick, double wing, Object under) {
        int bays = session.bayCount();
        Shown now = Shown.of(session, wing, under);
        boolean whole = !now.same(shown);
        if (shown == null || shown.session() != session) {
            onPad.clear();
        }
        if (whole) {
            wantLooks(session, tick);
        }
        for (int bay = 0; bay < bays; bay++) {
            boolean turned = turn(bay, now.bays().get(bay).look(), tick);
            if (turned && !whole) {
                double size = showcaseSize(bayWidth(bays), bays > 1);
                double left = padCentreX(bay, bays) - size / 2, top = PAD_CENTRE_Y - size / 2;
                gc.save();
                gc.beginPath();
                gc.rect(left, top, size, size);
                gc.clip();
                drawHangar(wing);
                drawShowcase(bay, now.bays().get(bay).look(), padCentreX(bay, bays), PAD_CENTRE_Y, size, tick);
                gc.restore();
            }
        }
        if (whole) {
            shown = now;
            drawWhole(session, tick, wing);
        }
        return whole;
    }

    private void wantLooks(GarageSession session, int tick) {
        List<Turntables.Model> onShow = new ArrayList<>(), near = new ArrayList<>();
        tableOf.clear();
        for (int bay = 0; bay < session.bayCount(); bay++) {
            Turntables.Model model = model(session.look(bay));
            if (model != null) {
                tableOf.put(bay, onShow.size());
                onShow.add(model);
            }
            for (GarageSession.Look next : session.neighbours(bay)) {
                if (model(next) != null) {
                    near.add(model(next));
                }
            }
        }
        tables = Turntables.want(onShow, near, ChassisArt.View.TURN.frameIndexAt(tick));
    }

    /** The look's turntable model, or null for a hull that is only drawn flat. */
    private static Turntables.Model model(GarageSession.Look look) {
        ChassisArt art = ChassisArt.named(look.chassis().name());
        return art == null ? null : new Turntables.Model(art, look.kit().slug());
    }

    /** The hangar, mirrored out to the edges of an arena wider than it, under a light veil. */
    private void drawHangar(double wing) {
        Image hangar = Assets.image(Sprite.GARAGE_BAY);
        gc.drawImage(hangar, 0, 0, GameConfig.WIDTH, GameConfig.HEIGHT);
        if (wing > 0) {
            gc.drawImage(hangar, 0, 0, -GameConfig.WIDTH, GameConfig.HEIGHT);
            gc.drawImage(hangar, 2 * GameConfig.WIDTH, 0, -GameConfig.WIDTH, GameConfig.HEIGHT);
        }
        gc.setFill(Tokens.veil(0.35));
        gc.fillRect(-wing, 0, GameConfig.WIDTH + 2 * wing, GameConfig.HEIGHT);
    }

    private void drawWhole(GarageSession session, int tick, double wing) {
        drawHangar(wing);

        gc.setTextBaseline(VPos.TOP);
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setFont(titleFont);
        gc.setFill(BRAND);
        gc.fillText("GARAGE", GameConfig.WIDTH / 2, 58);
        gc.setFont(rowFont);
        gc.setFill(MUTED);
        gc.fillText("Left/right on the tabs change category    up/down choose    left/right try on a look    fire to buy",
                GameConfig.WIDTH / 2, GameConfig.HEIGHT - 26);

        int bays = session.bayCount();
        for (int bay = 0; bay < bays; bay++) {
            drawBay(session, bay, MARGIN + bay * (bayWidth(bays) + BAY_GAP), bayWidth(bays), bays > 1, tick);
        }
    }

    /** The pad stands a little above the middle of the ship column: everything left of the sidebar. */
    private static final double PAD_CENTRE_Y =
            SIDEBAR_TOP + (GameConfig.HEIGHT - SIDEBAR_TOP - SIDEBAR_BOTTOM_GAP) * 0.42;

    private static double padCentreX(int bay, int bays) {
        double width = bayWidth(bays);
        return MARGIN + bay * (width + BAY_GAP) + (width - (bays > 1 ? SIDEBAR_NARROW : SIDEBAR_WIDE)) / 2;
    }

    private static double bayWidth(int bays) {
        return (GameConfig.WIDTH - 2 * MARGIN - (bays - 1) * BAY_GAP) / Math.max(1, bays);
    }

    /** How big the ship turns in a bay {@code width} across, beside its sidebar. */
    private static double showcaseSize(double width, boolean narrow) {
        double sideWidth = narrow ? SIDEBAR_NARROW : SIDEBAR_WIDE;
        return Math.min(narrow ? SHOWCASE_NARROW : SHOWCASE_WIDE, width - sideWidth - 20);
    }

    /**
     * Bakes the lift pad a garage of {@code bays} will draw, ahead of it opening. Two canvas
     * snapshots, which on the Pi made the garage's first frame most of a tenth of a second.
     */
    static void warmPad(int bays) {
        PADS.computeIfAbsent(showcaseSize(bayWidth(bays), bays > 1), Pad::new);
    }

    private void drawBay(GarageSession session, int bay, double x, double width, boolean narrow, int tick) {
        double sideWidth = narrow ? SIDEBAR_NARROW : SIDEBAR_WIDE;
        double sideX = x + width - sideWidth;
        double top = SIDEBAR_TOP;
        double height = GameConfig.HEIGHT - SIDEBAR_TOP - SIDEBAR_BOTTOM_GAP;

        drawShowcase(bay, session.look(bay), padCentreX(bay, session.bayCount()), PAD_CENTRE_Y,
                showcaseSize(width, narrow), tick);

        // Every rounded box here goes through Pill, every rule is a thin rect and the pad is drawn
        // once: on the Pi each shape filled or stroked on the canvas is a mask uploaded on its own,
        // and a bay was sixty of them a frame.
        gc.save();
        gc.setGlobalAlpha(0.92);
        Pill.fill(gc, PANEL, sideX, top, sideWidth, height, 12);
        gc.restore();
        Pill.stroke(gc, PANEL_EDGE, 1.5, sideX, top, sideWidth, height, 12);

        double left = sideX + 20;
        double right = sideX + sideWidth - 20;
        double y = top + 16;

        gc.setTextAlign(TextAlignment.LEFT);
        gc.setFont(headingFont);
        gc.setFill(Color.WHITE);
        gc.fillText(session.pilotName(bay), left, y);
        gc.setTextAlign(TextAlignment.RIGHT);
        gc.setFont(valueFont);
        gc.setFill(BRAND);
        gc.fillText(session.credits(bay) + " CR", right, y);

        drawTabs(session.tab(bay), session.cursor(bay) < 0, left + 6, top + TABS_OFFSET, right - left - 12);

        List<GarageSession.Row> rows = session.rows(bay);
        int cursor = session.cursor(bay);
        y = top + ROWS_TOP_OFFSET;
        int launch = rows.size() - 1;
        for (int i = 0; i < launch; i++) {
            y = drawRow(left, right, y, rows.get(i), i == cursor, false);
        }

        // LAUNCH is pinned to the foot of the sidebar, so the way out never moves between tabs.
        double launchY = top + height - 44;
        rule(left - 6, right + 6, launchY - 14);
        drawRow(left, right, launchY, rows.get(launch), cursor == launch, true);

        String message = session.message(bay);
        if (!message.isEmpty()) {
            gc.setTextAlign(TextAlignment.LEFT);
            gc.setFont(rowFont);
            gc.setFill(Tokens.DANGER_SOFT);
            gc.fillText(message, left, launchY - 40);
        }

        if (session.done(bay)) {
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setFont(promptFont);
            gc.setFill(MUTED);
            gc.fillText("READY - waiting for the other pilot", sideX + sideWidth / 2, top + height + 8);
        }
    }

    /**
     * The category strip. The current tab is filled; with the cursor on the strip it is outlined in
     * the brand colour and flanked by arrows, which is the cue that left and right now change tab.
     */
    private void drawTabs(GarageSession.Tab current, boolean focused, double x, double y, double width) {
        GarageSession.Tab[] tabs = GarageSession.Tab.values();
        double tabWidth = width / tabs.length;
        gc.setTextAlign(TextAlignment.CENTER);
        for (int i = 0; i < tabs.length; i++) {
            double tx = x + i * tabWidth;
            boolean selected = tabs[i] == current;
            if (selected) {
                Pill.fill(gc, Tokens.SURFACE_2, tx + 2, y, tabWidth - 4, TAB_HEIGHT, 6);
                if (focused) {
                    Pill.stroke(gc, BRAND, 1.5, tx + 2, y, tabWidth - 4, TAB_HEIGHT, 6);
                }
            }
            gc.setFont(selected ? valueFont : rowFont);
            gc.setFill(selected ? (focused ? BRAND : Color.WHITE) : MUTED);
            // Squeezed to its slot: four tabs share the panel, and WEAPONS is wider than a quarter of it.
            gc.fillText(tabs[i].label().toUpperCase(), tx + tabWidth / 2, y + 6, tabWidth - 8);
        }
        if (focused) {
            gc.setFont(valueFont);
            gc.setFill(BRAND);
            gc.fillText("<", x - 6, y + 6);
            gc.fillText(">", x + width + 6, y + 6);
        }
        rule(x, x + width, y + TAB_HEIGHT + 8);
    }

    /** A one-unit rule across from {@code x0} to {@code x1}, centred on {@code y}: a rect, not a stroked line. */
    private void rule(double x0, double x1, double y) {
        gc.setFill(PANEL_EDGE);
        gc.fillRect(x0, y - 0.5, x1 - x0, 1);
    }

    /** What stands on a pad: a hull in a livery, turned to a frame, and the image of that. */
    private record OnPad(Turntables.Turntable table, Livery livery, int index, Image image) {
    }

    private final Map<Integer, OnPad> onPad = new HashMap<>();
    private final Map<Integer, Turntables.Pad> pads = new HashMap<>();
    /** Which of {@link #tables} a bay turns; none for a hull that is only drawn flat. */
    private final Map<Integer, Integer> tableOf = new HashMap<>();

    /**
     * Turns a bay's pad to this tick's frame. While a hull just browsed to has no frame decoded yet
     * the last one goes on turning, rather than the pad freezing or standing empty.
     *
     * @return whether the pad shows something it did not before
     */
    private boolean turn(int bay, GarageSession.Look look, int tick) {
        Integer at = tableOf.get(bay);
        if (at == null) {
            onPad.remove(bay);
            return true;    // the flat hulls spin every tick
        }
        int index = ChassisArt.View.TURN.frameIndexAt(tick);
        OnPad before = onPad.get(bay);
        boolean turned = show(bay, tables.get(at), look.livery(), index)
                || before != null && show(bay, before.table(), before.livery(), index);
        timeLook(bay, look, onPad.containsKey(bay) && onPad.get(bay).table() == tables.get(at)
                && onPad.get(bay).livery() == look.livery());
        return turned && onPad.get(bay) != before;
    }

    /** Puts a frame on the pad, unless it is there already. False if it is still to be decoded. */
    private boolean show(int bay, Turntables.Turntable table, Livery livery, int index) {
        OnPad now = onPad.get(bay);
        if (now != null && now.table() == table && now.livery() == livery && now.index() == index) {
            return true;
        }
        Image image = pads.computeIfAbsent(bay, missing -> new Turntables.Pad())
                .show(table, index, livery.hue(), livery.saturation());
        if (image == null) {
            return false;
        }
        onPad.put(bay, new OnPad(table, livery, index, image));
        return true;
    }

    /** Starts decoding the crew's turntables before their garage opens, so no pad is empty at first. */
    static void warm(List<com.hashimjacobs.spacecase.garage.Loadout> loadouts) {
        List<Turntables.Model> looks = new ArrayList<>();
        for (com.hashimjacobs.spacecase.garage.Loadout loadout : loadouts) {
            Turntables.Model look = model(
                    new GarageSession.Look(loadout.chassis(), loadout.livery(), loadout.kit(), true));
            if (look != null) {
                looks.add(look);
            }
        }
        Turntables.want(looks, List.of(), 0);
    }

    private void drawShowcase(int bay, GarageSession.Look look, double centreX, double centreY, double size, int tick) {
        // The pad: a lit ring on the deck, and a cone of light from the gantry above it.
        Pad pad = PADS.computeIfAbsent(size, Pad::new);
        double padX = centreX - size * 0.62 - Pad.BLEED, padY = centreY - size * 0.95 - Pad.BLEED;
        gc.save();
        gc.setGlobalBlendMode(BlendMode.SCREEN);
        gc.drawImage(pad.light, padX, padY, pad.width, pad.height);
        gc.restore();
        gc.drawImage(pad.ring, padX, padY, pad.width, pad.height);

        if (tableOf.containsKey(bay)) {
            OnPad hull = onPad.get(bay);
            if (hull != null) {
                gc.drawImage(hull.image(), centreX - size / 2, centreY - size / 2, size, size);
            }
        } else {
            // The drawn hulls are flat art: they spin flat, decal and all.
            Sprite hull = look.chassis().pose(look.livery(), 2, false, false);
            Sprite kit = look.kit().overlay(2, false);
            double w = hull.width() * 2, h = hull.height() * 2;
            gc.save();
            gc.translate(centreX, centreY);
            gc.rotate(tick * SPIN_DEGREES_PER_TICK);
            gc.drawImage(Assets.image(hull), -w / 2, -h / 2, w, h);
            if (kit != null) {
                gc.drawImage(Assets.image(kit), -w / 2, -h / 2, w, h);
            }
            gc.restore();
        }

        if (!look.owned()) {
            gc.setTextBaseline(VPos.TOP);
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setFont(promptFont);
            gc.setFill(Tokens.DANGER_SOFT);
            gc.fillText("PREVIEW", centreX, centreY + size * 0.46);
        }
    }

    /** The garage bench's other number: what each bay last asked to see, and when, until it is on the pad. */
    private final Map<Integer, GarageSession.Look> timed = new HashMap<>();
    private final Map<Integer, Long> wantedAt = new HashMap<>();

    private void timeLook(int bay, GarageSession.Look look, boolean ready) {
        if (GameLoop.devBench == null) {
            return;
        }
        if (!look.equals(timed.put(bay, look))) {
            if (wantedAt.containsKey(bay)) {
                System.err.println("[look] never shown");
            }
            wantedAt.put(bay, System.nanoTime());
        }
        if (ready && wantedAt.containsKey(bay)) {
            System.err.printf("[look] %.0f ms %s %s %s%n", (System.nanoTime() - wantedAt.remove(bay)) / 1e6,
                    look.chassis(), look.livery(), look.kit());
        }
    }

    private static final Map<Double, Pad> PADS = new HashMap<>();

    /**
     * The lift pad for a showcase {@code size} across, drawn once: the light laid on under SCREEN
     * in one draw, the ring over it plainly. Both share a box that starts {@link #BLEED} up and
     * left of the cone's top-left corner.
     */
    private static final class Pad {
        static final double BLEED = 2;
        private static final double SCALE = 2;
        private static final Color CONE = Color.web("#ffd9a0");
        private static final Color RING = Color.web("#ffb347");

        final double width, height;
        final Image light, ring;

        Pad(double size) {
            width = size * 1.24 + 2 * BLEED;
            height = size * 1.29 + 2 * BLEED;
            // In the box's own frame the pad's centre sits at (cx, cy).
            double cx = size * 0.62 + BLEED, cy = size * 0.95 + BLEED;
            light = Baked.prerender(width, height, SCALE, g -> {
                g.setGlobalAlpha(0.10);
                g.setFill(CONE);
                g.fillPolygon(new double[] {cx - 26, cx + 26, cx + size * 0.62, cx - size * 0.62},
                        new double[] {cy - size * 0.95, cy - size * 0.95, cy + size * 0.22, cy + size * 0.22}, 4);
                g.setGlobalAlpha(0.30);
                g.setFill(BRAND);
                g.fillOval(cx - size * 0.62, cy + size * 0.12, size * 1.24, size * 0.22);
            });
            ring = Baked.prerender(width, height, SCALE, g -> {
                g.setStroke(RING);
                g.setLineWidth(2);
                g.setGlobalAlpha(0.8);
                g.strokeOval(cx - size * 0.55, cy + size * 0.14, size * 1.1, size * 0.18);
            });
        }
    }

    private double drawRow(double left, double right, double y, GarageSession.Row row,
                           boolean focused, boolean isLaunch) {
        if (focused) {
            Pill.fill(gc, Tokens.SURFACE_2, left - 10, y - 4, right - left + 20, 22, 5);
        }

        // Upgrade rows carry an icon ahead of the label; the cosmetic rows keep the bare label, so
        // the two kinds read differently before a word is read.
        double textLeft = left;
        if (row.upgrade() != null) {
            Sprite icon = iconFor(row.upgrade());
            gc.drawImage(Assets.image(icon), left, y + 8 - icon.height() / 2, icon.width(), icon.height());
            textLeft = left + ICON_GAP;
        }
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setFont(focused || isLaunch ? valueFont : rowFont);
        gc.setFill(isLaunch ? BRAND : focused ? Color.WHITE : MUTED);
        gc.fillText(row.label(), textLeft, y);

        if (isLaunch) {
            return y + ROW_PITCH;
        }

        boolean ladder = row.maxLevel() > 0;
        if (ladder) {
            drawMeter(right - 64 - row.maxLevel() * (SEGMENT_WIDTH + SEGMENT_GAP), y + 8 - SEGMENT_HEIGHT / 2, row);
        }

        gc.setTextAlign(TextAlignment.RIGHT);
        gc.setFont(rowFont);
        if (row.maxed()) {
            // Spelled out, not just coloured green: a maxed track and an unaffordable one must not
            // be told apart by hue alone.
            gc.setFill(BRAND);
            gc.fillText(ladder ? "MAX" : row.value(), right, y);
        } else {
            // The cosmetic rows carry the name of whatever is being browsed, and it has to stay
            // visible next to the price -- without it a pilot is buying a paint job blind.
            String price = (ladder ? "" : row.value() + "   ") + row.cost() + " CR";
            if (row.affordable()) {
                gc.setFill(Color.WHITE);
                gc.fillText(price, right, y);
            } else {
                // A leading dash as well as the muted colour, so affordability is not colour alone.
                gc.setFill(LOCKED);
                gc.fillText("- " + price, right, y);
            }
        }

        if (!focused || row.detail().isEmpty()) {
            return y + ROW_PITCH;
        }
        // The readout sits in its own band under the row rather than in the next row's, which is
        // what it did at first -- the line ran straight through the meter below it.
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setFont(detailFont);
        gc.setFill(Tokens.TEXT_DIM);
        gc.fillText(row.detail(), left, y + DETAIL_OFFSET);
        return y + ROW_PITCH + DETAIL_HEIGHT;
    }

    /**
     * One segment per level, filled for what is bought.
     *
     * Replaces a bar of ASCII hashes and dots. The segment after the last filled one is outlined
     * dashed when the next level is affordable and left plain when it is not, so whether a pilot can
     * buy is visible in the meter's shape rather than only in the colour of the price.
     */
    private void drawMeter(double x, double y, GarageSession.Row row) {
        for (int i = 0; i < row.maxLevel(); i++) {
            double sx = x + i * (SEGMENT_WIDTH + SEGMENT_GAP);
            boolean filled = i < row.level();
            boolean nextUp = i == row.level() && row.affordable();
            if (filled) {
                Pill.fill(gc, BRAND, sx, y, SEGMENT_WIDTH, SEGMENT_HEIGHT, Tokens.RADIUS_S);
            } else if (nextUp) {
                gc.drawImage(nextSegment(), sx - 1, y - 1, SEGMENT_WIDTH + 2, SEGMENT_HEIGHT + 2);
            } else {
                Pill.stroke(gc, PANEL_EDGE, 1, sx, y, SEGMENT_WIDTH, SEGMENT_HEIGHT, Tokens.RADIUS_S);
            }
        }
    }

    private static Image nextSegment;

    /** The dashed outline of the next affordable level, a unit of room round it for the stroke. */
    private static Image nextSegment() {
        if (nextSegment == null) {
            nextSegment = Baked.prerender(SEGMENT_WIDTH + 2, SEGMENT_HEIGHT + 2, 4, g -> {
                g.setStroke(BRAND);
                g.setLineWidth(1);
                g.setLineDashes(3, 2);
                g.strokeRoundRect(1, 1, SEGMENT_WIDTH, SEGMENT_HEIGHT, Tokens.RADIUS_S, Tokens.RADIUS_S);
            });
        }
        return nextSegment;
    }

    /** Where the visible slice sits in the whole list, for a bay that no longer shows all of it. */
    static Sprite iconFor(Upgrade upgrade) {
        return switch (upgrade) {
            case FIREPOWER -> Sprite.GARAGE_FIREPOWER;
            case FIRE_RATE -> Sprite.GARAGE_FIRE_RATE;
            case SALVO -> Sprite.GARAGE_SALVO;
            case FOCUS -> Sprite.GARAGE_FOCUS;
            case HONE -> Sprite.GARAGE_HONE;
            case CHOKE -> Sprite.GARAGE_CHOKE;
            case YIELD -> Sprite.GARAGE_YIELD;
            case HULL -> Sprite.GARAGE_HULL;
            case SHIELDING -> Sprite.GARAGE_SHIELDING;
            case CAPACITOR -> Sprite.GARAGE_CAPACITOR;
            case REPAIR -> Sprite.GARAGE_REPAIR;
            case SPEED -> Sprite.GARAGE_SPEED;
            case EJECT -> Sprite.GARAGE_EJECT;
            case COLLECTOR -> Sprite.GARAGE_COLLECTOR;
        };
    }
}
