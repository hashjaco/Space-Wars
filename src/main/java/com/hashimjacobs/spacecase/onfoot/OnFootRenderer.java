package com.hashimjacobs.spacecase.onfoot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import com.hashimjacobs.spacecase.GameConfig;
import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.Baked;
import com.hashimjacobs.spacecase.asset.ChassisArt;
import com.hashimjacobs.spacecase.garage.Livery;
import com.hashimjacobs.spacecase.asset.Sprite;
import com.hashimjacobs.spacecase.engine.Renderer;
import com.hashimjacobs.spacecase.prefs.Settings;
import com.hashimjacobs.spacecase.ui.Tokens;

/**
 * Draws the on-foot stage: a lit, layered undercity with the fight in it.
 *
 * Depth comes from three planes at different parallax -- the painted cavern, the floor the fight
 * stands on, and chains hung in front of the camera -- with furnace light
 * pooled on top. The screen-space finish (vignette, grain) is {@link Renderer}'s, so the
 * two modes share one look.
 *
 * Everything here is drawn under plain alpha. On the Canvas any other blend mode renders each draw to
 * a scratch texture and blends that back, one pass a draw; on the Raspberry Pi 5 four faint light
 * shafts under ADD were 6.6 ms of the frame, the arena's walls 4.8 and a boss's slag 3.8, and the
 * whole of the rest of the scene fits in a 60 Hz frame. Bright layers need whitening by hand; see drawBeam.
 *
 * Character art is Sprixen moveset frames under {@code /sprites/onfoot/<who>/<move>/<n>.png}, kept by
 * {@link OnFootArt}. One with nothing is drawn as a silhouette.
 */
public final class OnFootRenderer {

    private static final Color TEAL = Color.web("#5ff2ff");
    private static final Color VIOLET = Color.web("#c08bff");
    private static final Color MOLTEN = Color.web("#ff7a2a");
    private static final Color ICE = Color.web("#bfefff");
    private static final Color PULL_VIOLET = Color.web("#b07cff");
    private static final Color SPIKE_SHADE = Color.web("#0b2a55");
    private static final Color FURNACE = Color.web("#ff8c3b");
    private static final Color KEY_COLD = Color.web("#64b2ff");
    private static final Paint FURNACE_POOL = Renderer.halo(FURNACE);
    private static final Paint KEY_HALO = Renderer.halo(VIOLET);
    private static final Paint TEAL_HALO = Renderer.halo(TEAL);
    private static final Paint MOLTEN_HALO = Renderer.halo(MOLTEN);

    /** Built once: these were new gradients every frame. */
    private static final Paint CAVERN = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#06080d")), new Stop(1, Color.web("#1e1518")));
    private static final Paint SHAFT = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, KEY_COLD), new Stop(1, Color.TRANSPARENT));
    private static final Paint HAZE = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.rgb(8, 10, 14, 0.15)), new Stop(0.7, Color.rgb(8, 10, 14, 0.45)),
            new Stop(1, Color.rgb(30, 14, 10, 0.6)));
    private static final Paint FLOOR_FALL = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.TRANSPARENT), new Stop(1, Color.rgb(3, 4, 7, 0.85)));
    private static final Paint WALL_GLOW = new LinearGradient(0, 0, 1, 0, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.TRANSPARENT), new Stop(0.5, MOLTEN), new Stop(1, Color.TRANSPARENT));
    private static final Map<Color, Paint> FLOOR_LIGHTS = new HashMap<>();
    private static final Color FLOOR_PLAIN = Color.web("#14161c");
    private static final Color FLOOR_SEAM = Color.web("#2b3140");
    private static final Color CHAIN = Color.web("#050608");
    private static final Color SPARK = Color.web("#ffd27a");
    private static final Color KI = Color.web("#9ffcff");
    private static final Color DUST = Color.rgb(90, 84, 80);
    private static final Font TITLE = Font.font(Tokens.BODY, FontWeight.BOLD, 46);
    private static final Font CAPTION = Font.font(Tokens.BODY, FontWeight.BOLD, Tokens.SIZE_LABEL);
    private static final double FLOOR = OnFootStage.FLOOR;

    private final GraphicsContext gc;
    private final Settings settings;
    private Font cinemaTitle, cinemaObjective;

    /** Made on first use, not per frame: the display face is only registered once assets load. */
    private Font cinemaTitle() {
        if (cinemaTitle == null) {
            cinemaTitle = Font.font(Assets.displayFontFamily(), FontWeight.BOLD, 54);
        }
        return cinemaTitle;
    }

    private Font cinemaObjective() {
        if (cinemaObjective == null) {
            cinemaObjective = Font.font(Assets.displayFontFamily(), FontWeight.NORMAL, 18);
        }
        return cinemaObjective;
    }

    public OnFootRenderer(GraphicsContext gc, Settings settings) {
        this.gc = gc;
        this.settings = settings;
    }

    /** The pictures of the stage being played or about to be; null between them. */
    private OnFootArt art;

    /**
     * Starts loading a stage's pictures in the background; called again, makes images of what has
     * come in. Call it every tick of the level before.
     */
    public void warm(Mission next, int players) {
        double scale = Math.max(1, gc.getTransform().getMxx());
        if (art == null || art.mission != next || art.players != players || art.scale != scale) {
            load(next, players, scale);
        }
        // The one-off pictures wait for the render thread, 10 to 40 ms each: apart, not in a row.
        if (++warmTicks % 8 == 0 && !chores.isEmpty()) {
            chores.remove(0).run();
        } else if (warmTicks % 8 == 4) {
            art.pump();
        }
    }

    private void load(Mission next, int players, double scale) {
        release();
        art = new OnFootArt(next, players, scale);
        chores.clear();
        chores.addAll(List.of(OnFootRenderer::shipFrames, OnFootRenderer::shaft,
                () -> Baked.paint(HAZE, 4, 256), () -> Baked.paint(FLOOR_FALL, 4, 256), () -> Baked.paint(WALL_GLOW, 64, 4)));
        for (int i = 0; i < 5; i++) {
            int length = chainLength(i);
            chores.add(() -> chain(length));
        }
        for (Color core : List.of(TEAL, VIOLET, MOLTEN)) {
            chores.add(() -> floorLight(core));
        }
        for (Paint halo : List.of(FURNACE_POOL, TEAL_HALO, MOLTEN_HALO, KEY_HALO)) {
            chores.add(() -> Renderer.haloImage(halo));
        }
        // A stage nobody plays: the first one's classes took 5 to 13 ms to load at touchdown.
        chores.add(() -> new OnFootStage(0, players, Physics.DEFAULT, next)
                .step(java.util.Collections.nCopies(players, new Buttons(false, false, false, false, false, false, false, false))));
        uploads.clear();
        lettered = false;
        for (String still : List.of("backdrop", "floor", "crate")) {
            chores.add(() -> {
                Image picture = missionStill(next, still, new boolean[1]);
                if (picture != null) {
                    uploads.add(picture);
                }
            });
        }
        chores.add(() -> uploads.addAll(List.of(shaft(), Baked.paint(HAZE, 4, 256), Baked.paint(FLOOR_FALL, 4, 256))));
        chores.add(() -> {
            for (int i = 0; i < 5; i++) {
                uploads.add(chain(chainLength(i)));
            }
            if (shipFrames() != null) {
                uploads.addAll(shipFrames());
            }
        });
        if (next == Mission.UNDER_ICE) {
            chores.add(OnFootRenderer::spike);
            for (int width = SPIKE_MARK / 2; width <= SPIKE_MARK; width += RING_STEP) {
                int ring = width;
                chores.add(() -> ring(ring));
            }
        }
        if (next == Mission.HULK_DRIFT) {
            for (int i = 0; i < PULL_RINGS; i++) {
                int size = i;
                chores.add(() -> pullRing(size));
            }
        }
    }

    /** What is drawn once and kept, still to be drawn. */
    private final List<Runnable> chores = new java.util.ArrayList<>();
    private int warmTicks;
    /** What the stage's first frame draws, kept on the GPU until then. */
    private final java.util.ArrayDeque<Image> uploads = new java.util.ArrayDeque<>();
    private boolean lettered;

    /**
     * Draws a clear pixel of the next of the landing's pictures, round and round. That sends it to the
     * GPU ahead of time, 30 ms for all of them on the Raspberry Pi 5, and keeps it there: once is not
     * enough, as JavaFX drops what has not been drawn lately when a level fills its texture memory.
     * Call it after a frame is drawn: the Canvas forgets whatever lies under a full-screen clear.
     */
    public void upload() {
        Image image = uploads.poll();
        if (image == null) {
            return;
        }
        uploads.add(image);
        gc.save();
        gc.setGlobalAlpha(0);
        gc.drawImage(image, 0, 0, 1, 1);
        if (!lettered && chores.isEmpty()) {
            // The title card's letters too, which are pictures of their own to the GPU: 20 ms more.
            lettered = true;
            drawTitle(art.mission);
        }
        gc.restore();
    }

    /** Lets the stage's pictures go, once it is over. */
    public void release() {
        uploads.clear();
        if (art != null) {
            art.discard();
            art = null;
        }
    }

    /** The stage being drawn; set once per {@link #draw}. */
    private Mission mission = Mission.UNDERCITY;

    /**
     * An image under {@code ColorAdjust(hue, saturation, 0, 0)}: the baked copy, or the live effect
     * for the few frames before it comes back. Live, every copy of the backdrop and every enemy
     * was a render to a scratch texture and back, each frame.
     */
    private void drawAdjusted(Image image, double hue, double saturation, double x, double y, double w, double h) {
        Image baked = hue == 0 && saturation == 0 ? image : Baked.hueShifted(image, hue, saturation);
        if (baked != null) {
            gc.drawImage(baked, x, y, w, h);
            return;
        }
        gc.setEffect(new ColorAdjust(hue, saturation, 0, 0));
        gc.drawImage(image, x, y, w, h);
        gc.setEffect(null);
    }

    /** A halo paint's glow over a box, as an image rather than a filled oval: no mask to upload. */
    private void glow(Paint halo, double x, double y, double w, double h) {
        gc.drawImage(Renderer.haloImage(halo), x, y, w, h);
    }

    /** A filled ellipse as an image, at {@code alpha} of the current alpha: no mask to upload. */
    private void disc(Color colour, double alpha, double x, double y, double w, double h) {
        double was = gc.getGlobalAlpha();
        gc.setGlobalAlpha(was * alpha);
        gc.drawImage(Baked.disc(colour), x, y, w, h);
        gc.setGlobalAlpha(was);
    }

    /** Scale the drawn-once pictures are made at, so they stay sharp on a 1080p screen. */
    private static final double PRERENDER = 2;

    /**
     * Shapes that never change, drawn once onto a scratch canvas and kept as an image. A shape
     * filled or stroked on the game canvas is rasterized into a mask on the CPU and uploaded to the
     * GPU every frame; on the Pi that, for the shafts and the chains, was most of the frame.
     */
    private static Image prerender(double w, double h, java.util.function.Consumer<GraphicsContext> draw) {
        javafx.scene.canvas.Canvas canvas = new javafx.scene.canvas.Canvas(w * PRERENDER, h * PRERENDER);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.scale(PRERENDER, PRERENDER);
        draw.accept(g);
        javafx.scene.SnapshotParameters clear = new javafx.scene.SnapshotParameters();
        clear.setFill(Color.TRANSPARENT);
        return canvas.snapshot(clear, null);
    }

    private static Image shaft;

    /** One light shaft, its box 260 by the floor's height, the slanted quad and fade inside it. */
    private static Image shaft() {
        if (shaft == null) {
            shaft = prerender(260, FLOOR, g -> {
                g.setFill(SHAFT);
                g.fillPolygon(new double[] {0, 70, 260, 120}, new double[] {0, 0, FLOOR, FLOOR}, 4);
            });
        }
        return shaft;
    }

    private static final Map<Integer, Image> CHAINS = new HashMap<>();

    /** A hanging chain {@code length} long; its image starts 16 above and 16 left of the anchor. */
    private static Image chain(int length) {
        return CHAINS.computeIfAbsent(length, len -> prerender(56, len + 40, g -> {
            g.translate(16, 16);
            g.setStroke(CHAIN);
            g.setLineWidth(9);
            g.strokeLine(0, -10, 6, len);
            g.setLineWidth(5);
            for (double y = 0; y < len; y += 22) {
                g.strokeOval(-6 + y * 0.05, y, 12, 20);
            }
        }));
    }

    /** A beam's light on the floor under it, to stretch along its length. */
    private static Image floorLight(Color core) {
        return Baked.paint(FLOOR_LIGHTS.computeIfAbsent(core, c -> new LinearGradient(0, 0, 0, 1, true,
                CycleMethod.NO_CYCLE, new Stop(0, c), new Stop(1, Color.TRANSPARENT))), 4, 64);
    }

    /** How wide the Matriarch's spike mark is, and how far apart the sizes its ring is kept at. */
    private static final int SPIKE_MARK = 96, RING_STEP = 12;
    private static final Map<Integer, Image> RINGS = new HashMap<>();

    /**
     * The white ring of a spike mark, {@code width} across, in a box 2 larger all round. Kept at a few
     * sizes, so stretched to the one between them its line stays about as thick.
     */
    private static Image ring(int width) {
        return RINGS.computeIfAbsent(width, w -> prerender(w + 4, w * 20.0 / SPIKE_MARK + 4, g -> {
            g.setStroke(Color.WHITE);
            g.setLineWidth(3);
            g.strokeOval(2, 2, w, w * 20.0 / SPIKE_MARK);
        }));
    }

    /** The pull's rings shrink tenfold, so they are kept at sizes a fifth apart from this radius up. */
    private static final double PULL_RADIUS = 60, PULL_STEP = 1.2;
    private static final int PULL_RINGS = 13;
    private static final Map<Integer, Image> PULL = new HashMap<>();

    private static double pullRadius(int size) {
        return PULL_RADIUS * Math.pow(PULL_STEP, size);
    }

    /**
     * One ring of the Revenant's pull, in a box 2 larger all round. Stroked live, four of them were
     * rasterized on the CPU, for frames of 24 to 30 ms on the Raspberry Pi 5. Made no finer than a 1080p
     * screen shows, as the widest is most of it.
     */
    private static Image pullRing(int size) {
        return PULL.computeIfAbsent(size, s -> {
            double radius = pullRadius(s);
            return Baked.prerender(2 * radius + 4, 0.9 * radius + 4, 1.25, g -> {
                g.setStroke(PULL_VIOLET);
                g.setLineWidth(3);
                g.strokeOval(2, 2, 2 * radius, 0.9 * radius);
            });
        });
    }

    private static Image spike;

    /** One ice spike, to stretch to its height. */
    private static Image spike() {
        if (spike == null) {
            spike = prerender(22, 90, g -> {
                g.setFill(ICE);
                g.fillPolygon(new double[] {0, 11, 22}, new double[] {90, 0, 90}, 3);
            });
        }
        return spike;
    }

    private static int chainLength(int i) {
        return 120 + Math.floorMod(i * 31, 5) * 60;
    }

    /** The stock hull from the side, or null where only the drawn fallback is bundled. */
    private static List<Image> shipFrames() {
        ChassisArt stock = ChassisArt.named("STOCK");
        return stock == null ? null : Assets.chassisFrames(stock, null, ChassisArt.View.SIDE,
                Livery.MILITIA_GREEN.hue(), Livery.MILITIA_GREEN.saturation(), 2, false);
    }

    /** The mission's hue over art it borrowed from the Undercity, or 0 where none is needed. */
    private double tint(boolean borrowed) {
        return borrowed ? mission.hue() : 0;
    }

    /** The mission's own still if it has one, otherwise the Undercity's, which then wants the tint. */
    private Image missionStill(String name, boolean[] borrowed) {
        return missionStill(mission, name, borrowed);
    }

    private Image missionStill(Mission mission, String name, boolean[] borrowed) {
        Image own = art.still(mission.artFolder() + "/" + name);
        borrowed[0] = own == null;
        return own != null ? own : art.still(name);
    }

    public void draw(OnFootStage s) {
        mission = s.mission();
        if (art == null || art.mission != mission || art.players != s.pilots().size()) {
            load(mission, s.pilots().size(), Math.max(1, gc.getTransform().getMxx()));
        }
        art.pump();
        double shake = settings.reducedFlash() ? 0 : s.shake();
        double zoom = 1 + (settings.reducedFlash() ? 0 : s.zoomKick() * 0.006);
        int tick = s.tick();
        double cam = Math.round(s.camera());

        gc.save();
        gc.translate(OnFootStage.VIEW / 2, GameConfig.HEIGHT * 0.6);
        gc.scale(zoom, zoom);
        gc.translate(-OnFootStage.VIEW / 2 + shake * Math.sin(tick * 2.7), -GameConfig.HEIGHT * 0.6 + shake * Math.cos(tick * 3.9));

        drawCavern(cam, tick);

        gc.save();
        gc.translate(-cam, 0);
        drawFloor(cam);
        drawWalls(s, tick);
        drawShip(s, tick);
        for (Fighter f : s.enemies()) {
            shadow(f);
        }
        for (Fighter f : s.pilots()) {
            if (s.beat() != OnFootStage.Beat.LANDING && s.beat() != OnFootStage.Beat.LIFTOFF && visible(f, s)) {
                shadow(f);
            }
        }
        for (OnFootStage.Shock shock : s.shocks()) {
            drawShock(shock, tick);
        }
        for (OnFootStage.Hazard hazard : s.hazards()) {
            drawHazard(hazard, tick);
        }
        drawPull(s.boss(), tick);
        for (Fighter f : s.enemies()) {
            drawFighter(f, tick);
            drawRivetAim(f, tick);
        }
        for (Fighter f : s.pilots()) {
            if (visible(f, s)) {
                drawFighter(f, tick);
            }
        }
        for (OnFootStage.Beam beam : s.beams()) {
            drawBeam(beam, tick);
        }
        drawCharge(s, tick);
        drawParticles(s);
        if (s.hasKey()) {
            drawKey(s, tick);
        }
        drawLight(cam, tick);
        gc.restore();

        drawChains(cam);
        gc.restore();

        drawHud(s, tick);
        drawCinema(s);
    }

    /** A pilot is in the cockpit until EXIT puts them on the floor, and back in it for LIFTOFF. */
    private static boolean visible(Fighter f, OnFootStage s) {
        return switch (s.beat()) {
            case LANDING, LIFTOFF, DONE -> false;
            case EXIT -> s.beatTicks() >= 12;
            default -> true;
        };
    }

    // ---- planes

    private void drawCavern(double cam, int tick) {
        gc.setFill(Tokens.SPACE);
        gc.fillRect(-40, -40, OnFootStage.VIEW + 80, GameConfig.HEIGHT + 80);
        boolean[] borrowed = new boolean[1];
        Image back = missionStill("backdrop", borrowed);
        double h = FLOOR + 30;
        if (back != null) {
            double hue = tint(borrowed[0]);
            double w = back.getWidth() * h / back.getHeight();
            double off = -(cam * 0.25) % (2 * w);
            // Every other copy mirrored, so a painting never meant to tile still has no seam.
            for (double x = off - 2 * w; x < OnFootStage.VIEW + 2 * w; x += 2 * w) {
                drawAdjusted(back, hue, 0, x, 0, w, h);
                drawAdjusted(back, hue, 0, x + 2 * w, 0, -w, h);
            }
        } else {
            gc.drawImage(Baked.paint(CAVERN, 4, 256), -40, 0, OnFootStage.VIEW + 80, h);
        }
        // Cold light shafts from the city above, slowly breathing.
        gc.save();
        // Spaced off the view, so the shafts spread across a 16:9 screen rather than bunching left.
        double period = OnFootStage.VIEW + 644;
        for (int i = 0; i < 4; i++) {
            double x = ((i * period / 4 - cam * 0.32) % period + period) % period - 200;
            gc.setGlobalAlpha(0.05 + 0.025 * Math.sin(tick * 0.013 + i));
            gc.drawImage(shaft(), x, 0, 260, FLOOR);
        }
        gc.restore();
        // Haze: the far plane sits in fog, which is what pushes it back.
        gc.drawImage(Baked.paint(HAZE, 4, 256), -40, 0, OnFootStage.VIEW + 80, FLOOR + 30);
    }

    private void drawFloor(double cam) {
        boolean[] borrowed = new boolean[1];
        Image floor = missionStill("floor", borrowed);
        double top = FLOOR - 6;
        double h = GameConfig.HEIGHT - top + 60;
        if (floor != null) {
            double hue = tint(borrowed[0]);
            double w = floor.getWidth() * h / floor.getHeight();
            double start = Math.floor(cam / (2 * w)) * 2 * w;
            for (double x = start - 2 * w; x < cam + OnFootStage.VIEW + 2 * w; x += 2 * w) {
                drawAdjusted(floor, hue, 0, x, top, w, h);
                drawAdjusted(floor, hue, 0, x + 2 * w, top, -w, h);
            }
        } else {
            gc.setFill(FLOOR_PLAIN);
            gc.fillRect(cam - 60, top, OnFootStage.VIEW + 120, h);
            gc.setStroke(FLOOR_SEAM);
            gc.setLineWidth(2);
            for (double x = Math.floor(cam / 120) * 120; x < cam + OnFootStage.VIEW + 120; x += 120) {
                gc.strokeLine(x, top, x - 30, GameConfig.HEIGHT);
            }
        }
        // The walkway's lit lip, and the floor falling away into dark below it.
        gc.setFill(Color.rgb(255, 160, 90, 0.35));
        gc.fillRect(cam - 60, top, OnFootStage.VIEW + 120, 2);
        gc.drawImage(Baked.paint(FLOOR_FALL, 4, 256), cam - 60, top + 20, OnFootStage.VIEW + 120, h);
        // Untinted: a hue-shifted crate went magenta. Iron reads as iron in any galaxy.
        Image crate = missionStill("crate", borrowed);
        if (crate != null) {
            for (double x : new double[] {420, 1180, 1960, 2700, 3560, 4300, 5100, 5900}) {
                if (x > cam - 200 && x < cam + OnFootStage.VIEW + 200) {
                    double ch = 96, cw = crate.getWidth() * ch / crate.getHeight();
                    gc.drawImage(crate, x, FLOOR - ch + 8, cw, ch);
                }
            }
        }
    }

    /**
     * Pulsing pools of furnace light, laid over everything in the world plane.
     *
     * Plain alpha, not ADD. Under ADD these 520x300 gradient ovals came out as a blocky dark-navy
     * band across the lower half of the screen on some frames -- which ones shifted with whatever
     * else the frame drew (a hit flash, a beam), so it read as the enemy laser blacking out the
     * room. At this alpha the warm wash looks the same either way.
     */
    private void drawLight(double cam, int tick) {
        gc.save();
        for (int i = 0; i < 18; i++) {
            double x = 180 + i * 360;
            if (x < cam - 400 || x > cam + OnFootStage.VIEW + 400) {
                continue;
            }
            double flicker = settings.reducedFlash() ? 0.8 : 0.7 + 0.15 * Math.sin(tick * 0.07 + i * 1.7)
                    + 0.08 * Math.sin(tick * 0.31 + i);
            gc.setGlobalAlpha(0.32 * flicker);
            glow(FURNACE_POOL, x - 260, FLOOR - 220, 520, 300);
        }
        gc.restore();
    }

    /** Chains hung close to the lens, moving faster than the fight: the cheapest depth there is. */
    private void drawChains(double cam) {
        for (int i = 0; i < 20; i++) {
            double x = i * 520 + 130 - cam * 1.35;
            if (x < -60 || x > OnFootStage.VIEW + 60) {
                continue;
            }
            int len = chainLength(i);
            gc.drawImage(chain(len), x - 16, -16, 56, len + 40);
        }
    }

    private void drawWalls(OnFootStage s, int tick) {
        if (!s.locked()) {
            return;
        }
        gc.save();
        for (double x : new double[] {s.wallLeft(), s.wallRight()}) {
            double pulse = 0.5 + 0.2 * Math.sin(tick * 0.2);
            gc.setGlobalAlpha(pulse);
            gc.drawImage(Baked.paint(WALL_GLOW, 64, 4), x - 14, FLOOR - 420, 28, 420);
            gc.setGlobalAlpha(0.8);
            gc.setFill(Color.WHITE);
            gc.fillRect(x - 1, FLOOR - 420, 2, 420);
        }
        gc.restore();
    }

    private void drawShip(OnFootStage s, int tick) {
        List<Image> side = shipFrames();
        boolean profile = side != null;
        Image ship = profile ? side.get(ChassisArt.View.SIDE.frameIndexAt(tick)) : Assets.image(Sprite.P1_STRAIGHT);
        double w = 190, h = w * ship.getHeight() / ship.getWidth();
        double x = s.shipX(), y = s.shipY();
        if (y < -150) {
            return;
        }
        boolean burning = s.beat() == OnFootStage.Beat.LANDING || s.beat() == OnFootStage.Beat.PICKUP
                || s.beat() == OnFootStage.Beat.LIFTOFF;
        if (burning) {
            gc.save();
            double flame = 70 + 20 * Math.sin(tick * 0.9);
            glow(TEAL_HALO, x - flame, y + 10, flame * 2, flame * 1.6);
            gc.restore();
        }
        // Seen from the side: the hull's true profile, nose right; the drawn fallback is the
        // top-down hull turned nose-right, which reads as a ship on its skids.
        gc.save();
        gc.translate(x, y - 20);
        if (profile) {
            gc.drawImage(ship, -w / 2, -h / 2, w, h);
        } else {
            gc.rotate(90);
            gc.drawImage(ship, -h / 2, -w / 2, h, w);
        }
        gc.restore();
        double above = Math.max(0, FLOOR - (y + 40));
        double spread = 220 * Math.max(0.3, 1 - above / 600);
        disc(Color.BLACK, 0.5 * Math.max(0.2, 1 - above / 600), x - spread / 2, FLOOR - 10, spread, 18);
    }

    // ---- the fight

    private void shadow(Fighter f) {
        if (!f.alive() && f.stateTicks() > 40) {
            return;
        }
        double above = FLOOR - f.y();
        double w = f.kind.width() * 1.7 * Math.max(0.35, 1 - above / 400);
        disc(Color.BLACK, 0.55 * Math.max(0.25, 1 - above / 400), f.x() - w / 2, FLOOR - 8, w, 14);
    }

    /**
     * A Riveteer's tell: a thin red line down its aim that brightens as the wind-up runs out, so the
     * shot is read and jumped rather than eaten.
     */
    private void drawRivetAim(Fighter f, int tick) {
        if (f.kind != Fighter.Kind.RIVETEER || f.state() != Fighter.State.ATTACK || f.move() != Move.RIVET
                || f.stateTicks() >= Move.RIVET.startup) {
            return;
        }
        double p = f.stateTicks() / (double) Move.RIVET.startup;
        double y = f.y() - f.kind.height() * 0.6;
        double x = f.x() + f.facing() * f.kind.width() * 0.6;
        boolean blink = !settings.reducedFlash() && p > 0.7 && (tick / 3) % 2 == 0;
        gc.setStroke(Color.color(1, 0.2, 0.15, blink ? 0.9 : 0.25 + 0.5 * p));
        gc.setLineWidth(1.5);
        gc.strokeLine(x, y, x + f.facing() * 900, y);
    }

    private void drawFighter(Fighter f, int tick) {
        String[] anim = animFor(f);
        OnFootArt.Look look = OnFootArt.Look.of(f, mission);
        List<OnFootArt.Frame> frames = List.of();
        for (int i = 0; frames.isEmpty() && i < anim.length; i++) {
            frames = art.frames(look, anim[i]);
        }

        double fade = f.alive() ? 1 : Math.max(0, 1 - Math.max(0, f.stateTicks() - 30) / 40.0);
        if (f.player > 0) {
            fade = 1;
        }
        if (fade <= 0) {
            return;
        }
        double sx = 1, sy = 1;
        if (f.landed() > 0) {
            double k = f.landed() / 8.0;
            sx = 1 + 0.08 * k;
            sy = 1 - 0.08 * k;
        } else if (!f.grounded() && f.vy() < -6) {
            sx = 0.95;
            sy = 1.06;
        }

        gc.save();
        gc.setGlobalAlpha(fade);
        gc.translate(f.x(), f.y());
        if (f.state() == Fighter.State.LAUNCHED) {
            gc.rotate(-f.facing() * Math.max(-40, Math.min(40, f.vy() * 3)));
        }
        gc.scale(f.facing() * sx, sy);
        if (frames.isEmpty()) {
            silhouette(f);
        } else {
            OnFootArt.Frame frame = frames.get(frameIndex(f, anim[0], frames.size(), tick));
            if (f.mercy() > 0 && (tick / 4) % 2 == 0) {
                gc.setGlobalAlpha(fade * 0.45);    // protected after a hit: blinks until it can be hit again
            }
            gc.drawImage(frame.image(), frame.x(), frame.y(), frame.w(), frame.h());
            if (f.hurtFlash() > 0 && !settings.reducedFlash()) {
                // Plain alpha, not ADD: an image drawn with ADD lightens its whole rectangle here, clear
                // pixels included, which is the box that used to flash around a struck enemy.
                gc.setGlobalAlpha(fade * f.hurtFlash() / 12.0);
                gc.drawImage(Baked.whiteOf(frame.image()), frame.x(), frame.y(), frame.w(), frame.h());
            }
        }
        gc.restore();
        if (f.kind != Fighter.Kind.PILOT && f.alive() && f.healthFraction() < 1 && !f.kind.boss()) {
            double w = 54;
            gc.setFill(Color.rgb(0, 0, 0, 0.6));
            gc.fillRect(f.x() - w / 2, f.y() - f.kind.height() - 18, w, 5);
            gc.setFill(Tokens.DANGER_BAR);
            gc.fillRect(f.x() - w / 2, f.y() - f.kind.height() - 18, w * f.healthFraction(), 5);
        }
    }

    /** Which moveset key to show, with fallbacks for a character whose set lacks it. */
    private static String[] animFor(Fighter f) {
        return switch (f.state()) {
            case ATTACK -> new String[] {f.move().anim(), "combo_1"};
            case CHARGE -> new String[] {"special", "combat_idle", "idle"};
            case GUARD -> new String[] {"victory", "combat_idle", "idle"};
            case HITSTUN, LAUNCHED -> new String[] {"hurt", "idle", "combat_idle"};
            case DOWN, DEAD, GETUP -> new String[] {"death", "hurt"};
            default -> !f.grounded()
                    ? new String[] {"jump", "idle", "combat_idle"}
                    : Math.abs(f.vx()) > 4.8 && f.heldTicks() > 0
                    ? new String[] {"run", "walk"}
                    : Math.abs(f.vx()) > 0.6
                    ? new String[] {"walk", "combat_idle", "idle"}
                    : new String[] {f.kind == Fighter.Kind.PILOT ? "idle" : "combat_idle", "idle", "combat_idle"};
        };
    }

    private static int frameIndex(Fighter f, String anim, int count, int tick) {
        double t;
        switch (f.state()) {
            case ATTACK -> {
                Move m = f.move();
                if (m == Move.SOLAR_LANCE || m == Move.MOLTEN_BEAM) {
                    // Wind up, then hold the firing frame while the beam lives: the pilot's arms-forward
                    // release, the Foreman's flame.
                    double from = m == Move.SOLAR_LANCE ? 0.65 : 0, fire = m == Move.SOLAR_LANCE ? 0.85 : 0.55;
                    t = from + (fire - from) * Math.min(1, f.stateTicks() / (double) Math.max(1, m.startup + 1));
                } else {
                    t = f.stateTicks() / (double) m.length();
                }
            }
            case CHARGE -> t = 0.15 + 0.5 * Math.min(1, f.charge() / (double) Fighter.CHARGE_MAX);
            case GUARD -> t = Math.min(0.5, f.stateTicks() / 16.0);
            case HITSTUN -> t = Math.min(0.6, f.stateTicks() / 20.0);
            case LAUNCHED -> t = 0.4;
            case DOWN, DEAD -> t = Math.min(0.999, f.stateTicks() / 18.0);
            case GETUP -> t = 1 - f.stateTicks() / (double) Fighter.GETUP_TICKS;
            default -> {
                if (!f.grounded()) {
                    // The jump clip is airborne frames only (see onfoot.py), indexed by vertical speed:
                    // take-off stretch at full rise, the tuck at the apex, reaching down on the way in.
                    t = Math.max(0, Math.min(0.999, (f.vy() + 14) / 31));
                } else if (anim.equals("walk") || anim.equals("run")) {
                    return (int) (f.stride() / (anim.equals("run") ? 26 : 18)) % count;
                } else {
                    return (tick / 6) % count;
                }
            }
        }
        return Math.max(0, Math.min(count - 1, (int) (t * count)));
    }

    private void silhouette(Fighter f) {
        double w = f.kind.width(), h = f.kind.height();
        gc.setFill(f.kind == Fighter.Kind.PILOT ? (f.player == 2 ? Color.web("#d8a24a") : Color.web("#2f6f7a"))
                : Color.web("#1d2b1a"));
        gc.fillRoundRect(-w / 2, -h, w, h * 0.62, w * 0.6, w * 0.6);
        gc.fillOval(-w * 0.32, -h - w * 0.5, w * 0.64, w * 0.64);
        gc.fillRect(-w * 0.4, -h * 0.4, w * 0.3, h * 0.4);
        gc.fillRect(w * 0.1, -h * 0.4, w * 0.3, h * 0.4);
        if (f.state() == Fighter.State.ATTACK && f.move() != null) {
            gc.fillRect(w * 0.3, -h * 0.75, f.move().reach * Math.min(1, f.stateTicks() / (double) f.move().startup), 12);
        }
    }

    private void drawBeam(OnFootStage.Beam b, int tick) {
        // Any enemy's beam is molten; only a pilot's is teal.
        boolean hostile = b.owner().kind != Fighter.Kind.PILOT;
        Color core = b.needle() ? VIOLET : hostile ? MOLTEN : TEAL;
        Paint halo = b.needle() ? KEY_HALO : hostile ? MOLTEN_HALO : TEAL_HALO;
        double life = b.life() / (double) b.maxLife();
        double swell = Math.min(1, (1 - life) * 6) * Math.min(1, life * 4);
        double wobble = settings.reducedFlash() ? 1 : 1 + 0.1 * Math.sin(tick * 1.3);
        double t = b.thickness() * Math.max(0.15, swell) * wobble;
        gc.save();
        // Width, alpha, and how far to white: light piled on light burns out toward the middle.
        for (double[] layer : new double[][] {{2.4, 0.28, 0.1}, {1.4, 0.65, 0.5}, {0.8, 0.9, 0.93}, {0.3, 1, 1}}) {
            gc.setGlobalAlpha(layer[1]);
            gc.setFill(core.interpolate(Color.WHITE, layer[2]));
            double th = t * layer[0];
            gc.fillRoundRect(b.left(), b.y() - th / 2, b.length(), th, th, th);
        }
        double bloom = 40 + t * 2.2;
        gc.setGlobalAlpha(1);
        glow(halo, b.x() - bloom / 2, b.y() - bloom / 2, bloom, bloom);
        double end = b.dir() > 0 ? b.right() : b.left();
        glow(halo, end - bloom * 0.6, b.y() - bloom * 0.6, bloom * 1.2, bloom * 1.2);
        // Light thrown down onto the floor under the beam.
        gc.setGlobalAlpha(0.35 * swell);
        gc.drawImage(floorLight(core), b.left(), FLOOR - 4, b.length(), 26);
        gc.restore();
    }

    private void drawCharge(OnFootStage s, int tick) {
        gc.save();
        for (Fighter f : s.pilots()) {
            if (f.state() != Fighter.State.CHARGE) {
                continue;
            }
            double p = f.charge() / (double) Fighter.CHARGE_MAX;
            double r = 18 + 70 * p + (settings.reducedFlash() ? 0 : 6 * Math.sin(tick * 0.8));
            double hx = f.x() - f.facing() * f.kind.width() * 0.2, hy = f.y() - f.kind.height() * 0.5;
            gc.setGlobalAlpha(0.6 + 0.4 * p);
            glow(TEAL_HALO, hx - r, hy - r, 2 * r, 2 * r);
            disc(Color.WHITE, 1, hx - r * 0.18, hy - r * 0.18, r * 0.36, r * 0.36);
            // An aura around the whole body, the ki made visible.
            gc.setGlobalAlpha(0.25 * p);
            disc(Color.WHITE, 1, f.x() - 60, f.y() - f.kind.height() - 30, 120, f.kind.height() + 40);
        }
        gc.restore();
    }

    private void drawShock(OnFootStage.Shock s, int tick) {
        gc.save();
        glow(MOLTEN_HALO, s.x() - 50, FLOOR - 70, 100, 90);
        gc.setFill(MOLTEN);
        gc.fillPolygon(new double[] {s.x() - 22, s.x(), s.x() + 22},
                new double[] {FLOOR, FLOOR - 46 - 8 * Math.sin(tick * 0.9), FLOOR}, 3);
        gc.restore();
    }

    /**
     * A signature's footprint. While it only warns it is an outline that tightens; once it bites it
     * fills: slag glowing on the floor, spikes standing up out of the mark, the dash line lit hot.
     */
    private void drawHazard(OnFootStage.Hazard h, int tick) {
        double half = h.width() / 2;
        double left = h.x() - half;
        double warn = h.armed() ? 1 : 0.35 + 0.35 * Math.abs(Math.sin(tick * 0.25));
        gc.save();
        switch (h.kind()) {
            case OnFootStage.Hazard.SLAG -> {
                double fade = Math.min(1, h.live() / 30.0);
                gc.setGlobalAlpha(warn * fade);
                glow(MOLTEN_HALO, left - 30, FLOOR - 40, h.width() + 60, 70);
                gc.setFill(Color.web("#ff5a1a", (h.armed() ? 0.85 : 0.35) * fade));
                gc.fillOval(left, FLOOR - 8, h.width(), 16);
                gc.setFill(Color.web("#ffd27a", 0.7 * fade));
                gc.fillOval(left + h.width() * 0.25, FLOOR - 4, h.width() * 0.5, 7);
            }
            case OnFootStage.Hazard.SPIKE -> {
                if (!h.armed()) {
                    // Dark under a bright ring: the Under-Ice floor is nearly white, so a pale mark alone vanished.
                    double shrink = 1 - 0.5 * (1 - h.arm() / 45.0);
                    disc(SPIKE_SHADE, 0.75, left, FLOOR - 12, h.width(), 24);
                    gc.setGlobalAlpha(warn);
                    Image ring = ring((int) Math.round(h.width() * shrink / RING_STEP) * RING_STEP);
                    gc.drawImage(ring, h.x() - half * shrink - 2, FLOOR - 10 * shrink - 2,
                            h.width() * shrink + 4, 20 * shrink + 4);
                } else {
                    double rise = Math.min(1, (h.maxLive() - h.live() + 1) / 4.0);
                    for (int i = 0; i < 5; i++) {
                        double cx = left + h.width() * (i + 0.5) / 5;
                        double tall = (60 + 30 * ((i * 37) % 3)) * rise;
                        gc.drawImage(spike(), cx - 11, FLOOR - tall, 22, tall);
                    }
                }
            }
            default -> {
                double y = FLOOR - 50;
                gc.setStroke(Color.web("#9fd8ff", h.armed() ? 0.95 : warn));
                gc.setLineWidth(h.armed() ? 8 : 3);
                gc.setLineDashes(h.armed() ? null : new double[] {18, 12});
                gc.strokeLine(left, y, left + h.width(), y);
                gc.setLineDashes(null);
            }
        }
        gc.restore();
    }

    /**
     * The Null Revenant's pull, made visible: violet rings closing in on it for as long as it drags,
     * so a pilot sliding toward it knows why, and which way to run.
     */
    private void drawPull(Fighter boss, int tick) {
        if (boss == null || boss.move() != Move.GRAVITY_WELL || boss.state() != Fighter.State.ATTACK) {
            return;
        }
        double cx = boss.x(), cy = boss.y() - boss.kind.height() * 0.55;
        gc.save();
        for (int i = 0; i < 4; i++) {
            double phase = ((tick * 0.012 + i * 0.25) % 1.0);
            double r = PULL_RADIUS + 520 * (1 - phase);
            int size = (int) Math.round(Math.log(r / PULL_RADIUS) / Math.log(PULL_STEP));
            gc.setGlobalAlpha(0.55 * phase);
            gc.drawImage(pullRing(Math.min(PULL_RINGS - 1, size)), cx - r - 2, cy - r * 0.45 - 2, 2 * r + 4, r * 0.9 + 4);
        }
        gc.setGlobalAlpha(1);
        glow(KEY_HALO, cx - 70, cy - 70, 140, 140);
        gc.restore();
    }

    /** Dust and debris first, then every spark and ki mote over them. */
    private void drawParticles(OnFootStage s) {
        for (OnFootStage.Particle p : s.particles()) {
            double a = p.life() / (double) p.maxLife();
            switch (p.kind()) {
                case OnFootStage.Particle.DUST -> {
                    double r = 10 + (1 - a) * 26;
                    disc(DUST, 0.28 * a, p.x() - r, p.y() - r, 2 * r, 2 * r);
                }
                case OnFootStage.Particle.DEBRIS -> {
                    gc.setFill(Color.rgb(30, 26, 24, Math.min(1, a * 2)));
                    gc.fillRect(p.x() - 3, p.y() - 3, 6, 5);
                    gc.setFill(Color.rgb(255, 120, 40, 0.6 * a));
                    gc.fillRect(p.x() - 1, p.y() - 2, 2, 2);
                }
                default -> { }
            }
        }
        gc.save();
        gc.setLineWidth(2.5);
        for (OnFootStage.Particle p : s.particles()) {
            int kind = p.kind();
            if (kind == OnFootStage.Particle.DUST || kind == OnFootStage.Particle.DEBRIS) {
                continue;
            }
            double a = p.life() / (double) p.maxLife();
            if (kind == OnFootStage.Particle.SPARK) {
                gc.setGlobalAlpha(a);
                gc.setStroke(SPARK);
                gc.strokeLine(p.x(), p.y(), p.x() - p.vx() * 2.2, p.y() - p.vy() * 2.2);
            } else {
                gc.setGlobalAlpha(a);
                gc.drawImage(Baked.disc(KI), p.x() - 2.5, p.y() - 2.5, 5, 5);
            }
        }
        gc.restore();
    }

    private void drawKey(OnFootStage s, int tick) {
        double bob = Math.sin(tick * 0.08) * 6;
        double x = s.keyX(), y = s.keyY() + bob;
        gc.save();
        double r = 80 + 10 * Math.sin(tick * 0.15);
        glow(KEY_HALO, x - r, y - r, 2 * r, 2 * r);
        gc.restore();
        Image key = art.still("rift-key");
        if (key != null) {
            double h = 64, w = key.getWidth() * h / key.getHeight();
            drawAdjusted(key, tint(true), 0, x - w / 2, y - h / 2, w, h);
        } else {
            gc.setFill(VIOLET);
            gc.fillPolygon(new double[] {x, x + 16, x, x - 16}, new double[] {y - 26, y, y + 26, y}, 4);
        }
    }

    // ---- screen space

    private void drawHud(OnFootStage s, int tick) {
        if (s.beat() == OnFootStage.Beat.LANDING || s.beat() == OnFootStage.Beat.LIFTOFF) {
            return;
        }
        for (Fighter p : s.pilots()) {
            boolean right = p.player == 2;
            double x = right ? OnFootStage.VIEW - 24 - 260 : 24, y = 24;
            gc.setFill(Color.rgb(0, 0, 0, 0.5));
            gc.fillRoundRect(x - 8, y - 8, 276, 54, 10, 10);
            gc.setFill(Tokens.TRACK);
            gc.fillRect(x, y + 14, 260, 12);
            gc.setFill(p.healthFraction() > 0.25 ? Tokens.BRAND : Tokens.DANGER_BAR);
            gc.fillRect(right ? x + 260 * (1 - p.healthFraction()) : x, y + 14, 260 * p.healthFraction(), 12);
            gc.setFill(Tokens.TRACK);
            gc.fillRect(x, y + 32, 260, 6);
            double ki = p.ki() / Fighter.MAX_KI;
            gc.setFill(ki >= Fighter.NEEDLE_COST / (double) Fighter.MAX_KI ? TEAL : Color.web("#2d6a72"));
            gc.fillRect(right ? x + 260 * (1 - ki) : x, y + 32, 260 * ki, 6);
            gc.setFont(CAPTION);
            gc.setFill(Tokens.TEXT);
            gc.setTextAlign(right ? TextAlignment.RIGHT : TextAlignment.LEFT);
            gc.setTextBaseline(VPos.TOP);
            gc.fillText("P" + p.player + (p.alive() ? "" : "  DOWN"), right ? x + 260 : x, y - 4);
        }
        Fighter boss = s.boss();
        if (boss != null && boss.alive()) {
            double w = 560, x = (OnFootStage.VIEW - w) / 2, y = GameConfig.HEIGHT - 58;
            gc.setFill(Color.rgb(0, 0, 0, 0.6));
            gc.fillRoundRect(x - 10, y - 26, w + 20, 46, 10, 10);
            gc.setFill(Tokens.TRACK_DANGER);
            gc.fillRect(x, y, w, 12);
            gc.setFill(boss.rage() ? MOLTEN : Tokens.DANGER_BAR);
            gc.fillRect(x, y, w * boss.healthFraction(), 12);
            gc.setFont(CAPTION);
            gc.setFill(Tokens.TEXT);
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setTextBaseline(VPos.BOTTOM);
            gc.fillText(mission.bossName(), OnFootStage.VIEW / 2, y - 4);
        }
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        if (s.goPrompt() && (tick / 20) % 2 == 0) {
            gc.setFont(TITLE);
            gc.setFill(FURNACE);
            gc.fillText("GO  →", OnFootStage.VIEW - 130, GameConfig.HEIGHT * 0.42);
        }
        if (s.retrying() > 0) {
            gc.setFont(TITLE);
            gc.setFill(Tokens.DANGER_SOFT);
            gc.fillText("PILOTS DOWN", OnFootStage.VIEW / 2, GameConfig.HEIGHT * 0.42);
        }
        if (s.beat() == OnFootStage.Beat.KEY) {
            gc.setFont(CAPTION);
            gc.setFill(VIOLET);
            gc.fillText("TAKE " + mission.prize(), OnFootStage.VIEW / 2, GameConfig.HEIGHT * 0.3);
        }
        gc.setTextBaseline(VPos.BASELINE);
    }

    /** Letterbox and title card for the arrival, and again on the way out. */
    private void drawCinema(OnFootStage s) {
        double bars = switch (s.beat()) {
            case LANDING -> 1;
            case EXIT -> Math.max(0, 1 - s.beatTicks() / (double) OnFootStage.EXIT_TICKS);
            case PICKUP -> Math.min(1, s.beatTicks() / 40.0);
            case LIFTOFF, DONE -> 1;
            default -> 0;
        };
        if (bars > 0) {
            double bar = 72 * bars;
            gc.setFill(Color.BLACK);
            gc.fillRect(0, 0, OnFootStage.VIEW, bar);
            gc.fillRect(0, GameConfig.HEIGHT - bar, OnFootStage.VIEW, bar);
        }
        if (s.beat() == OnFootStage.Beat.LANDING || s.beat() == OnFootStage.Beat.EXIT) {
            double t = s.beat() == OnFootStage.Beat.LANDING ? s.beatTicks() : OnFootStage.LANDING_TICKS + s.beatTicks();
            double in = Math.min(1, t / 30.0), out = Math.min(1, (OnFootStage.LANDING_TICKS + OnFootStage.EXIT_TICKS - t) / 30.0);
            gc.setGlobalAlpha(Math.max(0, Math.min(in, out)));
            drawTitle(mission);
            gc.setGlobalAlpha(1);
            gc.setTextBaseline(VPos.BASELINE);
        }
    }

    private void drawTitle(Mission mission) {
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setFont(cinemaTitle());
        gc.setFill(Color.rgb(0, 0, 0, 0.6));
        gc.fillText(mission.title(), OnFootStage.VIEW / 2 + 3, GameConfig.HEIGHT * 0.3 + 4);
        gc.setFill(Color.WHITE);
        gc.fillText(mission.title(), OnFootStage.VIEW / 2, GameConfig.HEIGHT * 0.3);
        gc.setFont(cinemaObjective());
        gc.setFill(VIOLET);
        gc.fillText(mission.objective(), OnFootStage.VIEW / 2, GameConfig.HEIGHT * 0.3 + 46);
    }
}
