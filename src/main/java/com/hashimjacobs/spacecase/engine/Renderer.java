package com.hashimjacobs.spacecase.engine;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.effect.Glow;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.ImagePattern;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.Paint;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import com.hashimjacobs.spacecase.GameConfig;
import com.hashimjacobs.spacecase.OnAndroid;
import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.Baked;
import com.hashimjacobs.spacecase.asset.BossArt;
import com.hashimjacobs.spacecase.asset.EnemyArt;
import com.hashimjacobs.spacecase.asset.Explosion;
import com.hashimjacobs.spacecase.asset.ChassisArt;
import com.hashimjacobs.spacecase.asset.Round;
import com.hashimjacobs.spacecase.asset.Sprite;
import com.hashimjacobs.spacecase.entity.Asteroid;
import com.hashimjacobs.spacecase.entity.Boss;
import com.hashimjacobs.spacecase.entity.BossHead;
import com.hashimjacobs.spacecase.entity.Bullet;
import com.hashimjacobs.spacecase.entity.BurrowingWorm;
import com.hashimjacobs.spacecase.entity.Core;
import com.hashimjacobs.spacecase.entity.EnemyShip;
import com.hashimjacobs.spacecase.entity.Entity;
import com.hashimjacobs.spacecase.entity.Facing;
import com.hashimjacobs.spacecase.entity.Orientation;
import com.hashimjacobs.spacecase.entity.PlayerShip;
import com.hashimjacobs.spacecase.entity.PowerUp;
import com.hashimjacobs.spacecase.garage.GarageSession;
import com.hashimjacobs.spacecase.mode.Debrief;
import com.hashimjacobs.spacecase.mode.HelperBonus;
import com.hashimjacobs.spacecase.mode.Level;
import com.hashimjacobs.spacecase.onfoot.OnFootRenderer;
import com.hashimjacobs.spacecase.onfoot.OnFootStage;
import com.hashimjacobs.spacecase.prefs.Settings;
import com.hashimjacobs.spacecase.prefs.Standing;
import com.hashimjacobs.spacecase.ui.Meter;
import com.hashimjacobs.spacecase.ui.Tokens;

/**
 * Draws the arena onto a single full-window canvas.
 *
 * The old engine rendered the same world twice, into two canvases inside two ScrollPanes that each
 * showed half the window, even though the world was exactly one window wide.
 */
public final class Renderer {

    /** Scroll multipliers, matched to the layer order in {@code Level.layers()}: far, mid, near. */
    private static final double[] LAYER_SPEEDS = {0.35, 0.75, 1.5};

    private static final Paint PLAYER_HALO = halo(Color.web("#7ce8ff"));
    private static final Paint ENEMY_HALO = halo(Color.web("#ff8a5a"));

    /** Burst of red around a ship that just took damage; pairs with the scorched hull frames. */
    private static final Paint HIT_HALO = halo(Color.web("#ff3b3b"));

    /**
     * Acid gets its own glow, in the same murky yellow-green as the blob.
     *
     * Not the bright green of the ordinary bolt's halo -- the whole point of the separate art is
     * that the two must not read as the same projectile.
     */
    private static final Paint ACID_HALO = halo(Color.web("#a8b81e"));

    /** The mega laser's glow, and the two hotter cores drawn inside it. */
    private static final Paint BEAM_HALO = halo(Color.web("#ff2a2a"));
    private static final Color BEAM_OUTER = Color.web("#ff2a2a");
    private static final Color BEAM_INNER = Color.web("#ff8a6a");

    /** A soft wash behind a floating pickup, so it reads as an object with power in it. */
    private static final Paint PICKUP_HALO = halo(Color.web("#ffe9a8"));

    /** Each creature round glows in its own color, so a spike and a fang differ at the edge of vision. */
    private static final Map<Round, Paint> ROUND_HALOS = new EnumMap<>(Round.class);

    static {
        for (Round round : Round.values()) {
            ROUND_HALOS.put(round, halo(Color.web(round.haloHex())));
        }
    }

    /** Hydra necks: a dark edge under a hide-coloured core, matching the generated torso. */
    private static final Color NECK_OUTLINE = Color.web("#131c10");
    private static final Color NECK_HIDE = Color.web("#24361f");
    private static final Color NECK_SINEW = Color.web("#7a1c16");
    private static final Color STUMP_MEAT = Color.web("#b3261e");
    private static final double STUMP_LENGTH = 42;
    private static final Paint CHARGE_GLOW = halo(Color.web("#ffd27a"));

    private static final Font PILOT_NAME_FONT = Font.font(Tokens.BODY, FontWeight.BOLD, Tokens.SIZE_CAPTION);

    /** One frame at 60Hz. Above this the readout goes red. */
    private static final double FRAME_BUDGET_MS = 1000.0 / 60;

    /** A soft radial glow of one colour; public so the on-foot stage lights the same way. */
    public static Paint halo(Color core) {
        RadialGradient gradient = new RadialGradient(
                0, 0, 0.5, 0.5, 0.5, true, CycleMethod.NO_CYCLE,
                new Stop(0, core.deriveColor(0, 1, 1, 0.5)),
                new Stop(0.45, core.deriveColor(0, 1, 1, 0.22)),
                new Stop(1, Color.TRANSPARENT));
        return gradient;
    }

    /** A {@link #halo} paint as an image, to draw in place of filling an oval with it. */
    public static Image haloImage(Paint halo) {
        return haloSprite(halo);
    }

    /** Each halo paint as a picture of itself, made the first time it is wanted. */
    private static final Map<Paint, Image> HALO_SPRITES = new java.util.IdentityHashMap<>();

    /**
     * A {@link #halo} drawn as an image instead of filled as a gradient under a blend mode.
     *
     * Measured on the Android build with the scene frozen: a save, a blend mode, a gradient fill
     * and a restore for every bullet cost about 1.6 KB of garbage each, close to 3 MB a second in
     * an ordinary fight, where drawing an image costs nothing measurable. Plain alpha over the
     * arena rather than SCREEN, which on a soft glow this faint is the same picture.
     */
    private static Image haloSprite(Paint halo) {
        return HALO_SPRITES.computeIfAbsent(halo, paint -> {
            List<Stop> stops = ((RadialGradient) paint).getStops();
            int size = 64;
            WritableImage image = new WritableImage(size, size);
            PixelWriter out = image.getPixelWriter();
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    double d = Math.hypot(x + 0.5 - size / 2.0, y + 0.5 - size / 2.0) / (size / 2.0);
                    Color colour = Color.TRANSPARENT;
                    for (int i = 0; i + 1 < stops.size() && d < 1; i++) {
                        Stop from = stops.get(i);
                        Stop to = stops.get(i + 1);
                        if (d >= from.getOffset() && d <= to.getOffset()) {
                            double t = (d - from.getOffset()) / Math.max(1e-9, to.getOffset() - from.getOffset());
                            // Towards transparent the colour holds and only the alpha falls, as a
                            // premultiplied gradient does; interpolating to transparent black greys it.
                            Color a = from.getColor();
                            Color b = to.getColor().getOpacity() == 0 ? a.deriveColor(0, 1, 1, 0) : to.getColor();
                            colour = a.interpolate(b, t);
                            break;
                        }
                    }
                    out.setColor(x, y, colour);
                }
            }
            return image;
        });
    }

    /** A {@link #halo} of one colour as an image, for glows whose colour is only known at draw time. */
    private static final Map<Color, Image> COLOUR_HALOS = new java.util.HashMap<>();

    private static Image haloSprite(Color core) {
        return COLOUR_HALOS.computeIfAbsent(core, c -> haloSprite(halo(c)));
    }

    /**
     * One soft glow under something, as an image everywhere.
     *
     * It was a gradient fill under SCREEN off Android. On the Raspberry Pi 5 each such fill is a
     * render to a scratch texture and back, one for every bullet on screen, and that is what made
     * the frame rate fall as a fight filled up; the image is one ordinary draw.
     */
    private void drawHalo(Paint halo, double x, double y, double size) {
        gc.drawImage(haloSprite(halo), x, y, size, size);
    }

    /**
     * The corner falloff, built once because it never changes.
     *
     * Clear across the middle two thirds -- nothing that matters to a fight may be dimmed -- then
     * down to a little over half black in the corners, which is where the arena has nothing in it
     * anyway. Proportional, so it stretches to the arena's shape rather than staying circular.
     */
    private static final Paint VIGNETTE = new RadialGradient(
            0, 0, 0.5, 0.5, 0.78, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.TRANSPARENT),
            new Stop(0.62, Color.TRANSPARENT),
            new Stop(1, Color.web("#05070c", 0.55)));

    /** The falloff itself, so {@code tools/preview} can draw the real one rather than a copy. */
    static Paint vignettePaint() {
        return VIGNETTE;
    }

    /** How far past the canvas the sky is painted, so a camera throw never runs off the paint. */
    private static final double SHAKE_MARGIN = 16;

    /**
     * Not final for one reason: {@link #drawBars} points it at the side-bar canvas for the length of
     * a sky draw, so the bars are painted by the same code that paints the arena's sky.
     */
    private GraphicsContext gc;

    /** The bar canvas, or null when the window is the arena's own shape and there are no bars. */
    private GraphicsContext bars;
    /** Arena units of bar on each side of the arena, and above and below it. Never both. */
    private double side;
    private double band;
    /**
     * How wide the arena being drawn is: {@link GameConfig#WIDTH}, or wider for a side-view level.
     * Everything in this class that used to say WIDTH says this; the height never changes.
     */
    private double arenaW = GameConfig.WIDTH;
    private Runnable onArenaResized = () -> {
    };
    /** Over the bars' sky, so they read as the frame around the fight and not as more of it. */
    private static final Color BAR_VEIL = Color.color(0, 0, 0, 0.62);
    private final Settings settings;
    private final Hud hud;
    private final DebriefOverlay debriefOverlay;
    private final GarageOverlay garageOverlay;
    private final OnFootRenderer onFoot;

    /** Built once: per-draw effects on a handful of images, never a whole-canvas pass. */
    private static final Glow GLOW = new Glow(0.35);
    /** Brightness all the way down: the image's own silhouette, in black, for a cast shadow. */
    private static final ColorAdjust SILHOUETTE = new ColorAdjust(0, 0, -1, 0);
    /**
     * A flagship's sky, as a wash: within about 5 levels in 255 of multiplying by (70, 80, 120) at 0.55,
     * on anything up to half brightness, and the skies are all darker than that. Without that blend's
     * full-screen pass, which was 3 ms of every boss frame on the Raspberry Pi 5.
     */
    private static final Color MOOD = Color.rgb(0, 0, 10);
    private static final double MOOD_DEPTH = 0.36;
    private final WritableImage grain = grain(128);

    /** Seeded noise for the film grain; built here rather than shipped, so there is nothing to reproduce. */
    private static WritableImage grain(int size) {
        WritableImage image = new WritableImage(size, size);
        PixelWriter pixels = image.getPixelWriter();
        long seed = 0x5DEECE66DL;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                int v = (int) ((seed >>> 40) & 0xFF);
                pixels.setArgb(x, y, (0xFF << 24) | (v << 16) | (v << 8) | v);
            }
        }
        return image;
    }

    public Renderer(GraphicsContext gc, Settings settings) {
        this.gc = gc;
        this.settings = settings;
        this.hud = new Hud(gc, settings);
        this.debriefOverlay = new DebriefOverlay(gc);
        this.garageOverlay = new GarageOverlay(gc);
        this.onFoot = new OnFootRenderer(gc, settings);
    }

    /**
     * Where to paint the room around the arena on a screen that is not the arena's shape.
     *
     * @param bars a canvas whose origin is the arena's top-left corner, in arena units, reaching
     *             {@code side} past its left and right edges and {@code band} past its top and
     *             bottom; null for none
     */
    public void setBars(GraphicsContext bars, double side, double band) {
        this.bars = side > 0 || band > 0 ? bars : null;
        this.side = this.bars == null ? 0 : side;
        this.band = this.bars == null ? 0 : band;
        hud.setBars(this.side > 0 ? this.bars : null, this.side);
        garageBars = null;      // resizing a canvas wipes it
    }

    /** The width of the arena being drawn, in arena units, for whoever sizes the canvas. */
    public double arenaWidth() {
        return arenaW;
    }

    /** Runs when a level of a different shape starts being drawn, so the screen can refit. */
    public void setOnArenaResized(Runnable onArenaResized) {
        this.onArenaResized = onArenaResized;
    }

    private void arena(double width) {
        if (width != arenaW) {
            arenaW = width;
            hud.setArenaWidth(width);
            onArenaResized.run();
        }
    }

    /** The overlays are laid out for the 996 arena; in a wider one they sit in the middle of it. */
    private void centered(Runnable overlay) {
        gc.save();
        gc.translate((arenaW - GameConfig.WIDTH) / 2, 0);
        overlay.run();
        gc.restore();
    }

    private void fillBars(Color colour) {
        double w = arenaW, h = GameConfig.HEIGHT;
        gc.setFill(colour);
        if (side > 0) {
            gc.fillRect(-side, 0, side, h);
            gc.fillRect(w, 0, side, h);
        } else {
            gc.fillRect(0, -band, w, band);
            gc.fillRect(0, h, w, band);
        }
    }

    /**
     * Fills the bars: the level's sky mirrored about the arena's edges, so it meets the arena edge
     * to identical edge, under a veil. Left and right of a top-down level on a wide screen; above
     * and below a side-view level on a screen too narrow for its 16:9 arena. Presentation only --
     * nothing here reads or moves the simulation, and the arena is drawn exactly as it is without.
     *
     * @param level the level whose sky to continue, or null for plain space (the on-foot stages)
     */
    private void drawBars(Level level, int tick) {
        if (bars == null) {
            return;
        }
        GraphicsContext arena = gc;
        gc = bars;
        try {
            double w = arenaW;
            double h = GameConfig.HEIGHT;
            gc.clearRect(-side, -band, w + 2 * side, h + 2 * band);
            if (level != null && settings.mirroredSides()) {
                // About x = 0 and x = w for side bars, about y = 0 and y = h for bands.
                for (int edge = 0; edge < 2; edge++) {
                    gc.save();
                    // Only the strip the bar shows, in the sky's own (unmirrored) coordinates: the
                    // rest was drawn and then cleared again, close to two whole skies a frame.
                    if (side > 0) {
                        gc.translate(edge * 2 * w, 0);
                        gc.scale(-1, 1);
                        double strip = Math.min(side, w);
                        skyWindow(edge == 0 ? 0 : w - strip, edge == 0 ? strip : w, 0, h);
                    } else {
                        gc.translate(0, edge * 2 * h);
                        gc.scale(1, -1);
                        double strip = Math.min(band, h);
                        skyWindow(0, w, edge == 0 ? 0 : h - strip, edge == 0 ? strip : h);
                    }
                    drawScrollingBackground(level, tick, false);
                    gc.restore();
                }
            } else {
                fillBars(Tokens.SPACE);
            }
            // The bars alone, never the middle: this canvas lies over the arena, and tinting all of it
            // only to clear the middle again was a screen and a half drawn for nothing. The sky keeps
            // to its strip by itself.
            fillBars(BAR_VEIL);
            gc.setStroke(Tokens.EDGE_STRONG);
            gc.setLineWidth(Tokens.STROKE_HAIR);
            if (side > 0) {
                gc.strokeLine(-0.5, 0, -0.5, h);
                gc.strokeLine(w + 0.5, 0, w + 0.5, h);
            } else {
                gc.strokeLine(0, -0.5, w, -0.5);
                gc.strokeLine(0, h + 0.5, w, h + 0.5);
            }
        } finally {
            gc = arena;
        }
    }

    /**
     * What goes under the debrief: the level's sky and rock, still scrolling, and nothing else.
     *
     * The report veils the arena at nearly 80%, so the ships, sparks and HUD under it were drawn
     * every frame to be all but painted out -- and the sparks are SCREEN passes of their own on the
     * Pi. What still reads through the veil is the backdrop, so that is what is kept.
     */
    public void drawUnderDebrief(World world, SpawnDirector director) {
        arena(director.level().orientation().arenaWidth());
        drawBars(director.level(), world.tick());
        gc.save();
        skyWindow(-SHAKE_MARGIN, arenaW + SHAKE_MARGIN, -SHAKE_MARGIN, GameConfig.HEIGHT + SHAKE_MARGIN);
        drawScrollingBackground(director.level(), world.tick(), false);
        drawTerrain(world);
        gc.restore();
        drawVignette();
    }

    public void draw(World world, SpawnDirector director) {
        arena(director.level().orientation().arenaWidth());
        drawBars(director.level(), world.tick());
        // The arena is thrown about; the HUD is not, so it stays readable through a hit. Popped
        // before hud.draw and therefore before the debrief, garage and warp veil the game loop
        // draws after this method returns.
        double throwDistance = settings.reducedFlash() ? 0 : world.shakeRemaining();
        gc.save();
        if (throwDistance > 0) {
            int tick = world.tick();
            gc.translate(throwDistance * Math.sin(tick * 2.7), throwDistance * Math.cos(tick * 3.9));
        }
        PlayerShip caster = specialCaster(world);
        double windup = caster == null ? -1 : caster.specialWindup(world.tick());
        if (windup >= 0 && settings.cinematic()) {
            zoomOn(caster, specialZoom(windup));
        }
        Level level = director.level();
        skyWindow(-SHAKE_MARGIN, arenaW + SHAKE_MARGIN, -SHAKE_MARGIN, GameConfig.HEIGHT + SHAKE_MARGIN);
        drawScrollingBackground(level, world.tick(), throwDistance > 0);
        double mood = bossMood(world, director);
        if (mood > 0) {
            // A flagship darkens the sky and cools it: the fight reads as something going wrong.
            gc.save();
            gc.setGlobalAlpha(MOOD_DEPTH * mood);
            gc.setFill(MOOD);
            gc.fillRect(-SHAKE_MARGIN, -SHAKE_MARGIN, arenaW + 2 * SHAKE_MARGIN, GameConfig.HEIGHT + 2 * SHAKE_MARGIN);
            gc.restore();
        }
        // After the sky and before everything solid, so rock sits behind the fight but in front of
        // the parallax. Inside the shake, so it is thrown with the arena rather than against it.
        drawTerrain(world);

        for (Asteroid asteroid : world.asteroids()) {
            drawTumble(asteroid, world.tick());
        }
        for (PowerUp powerUp : world.powerUps()) {
            drawPowerUp(powerUp);
        }
        for (Core core : world.cores()) {
            drawCore(core, world.tick(), world.coreKnown(core.index()));
        }
        for (World.Wreck wreck : world.wrecks()) {
            Image frame = Assets.bossFrames(wreck.art(), BossArt.State.DEATH).get(wreck.frameAt(world.tick()));
            drawFitted(frame, wreck.x(), wreck.y(), wreck.width(), wreck.height());
        }
        for (EnemyShip enemy : world.enemies()) {
            if (enemy.isBoss()) {
                drawBoss(enemy, world.tick());
            } else {
                drawHostile(enemy, level, world.tick());
            }
            if (enemy.hitFlashing() && !settings.reducedFlash()) {
                drawHitFlash(enemy, level, world.tick());
            }
            drawHitBar(enemy);
        }
        for (Bullet bullet : world.bullets()) {
            drawBullet(bullet, world.tick());
        }
        // Between the bullets and the hulls, so a ship is drawn over its own muzzle rather than
        // sitting behind the beam it is firing.
        for (PlayerShip player : world.players()) {
            drawBeam(player, world.tick());
        }
        for (PlayerShip player : world.players()) {
            drawPlayer(player, world.tick());
        }
        for (ActiveExplosion explosion : world.explosions()) {
            Image frame = explosion.currentFrame();
            gc.drawImage(frame, explosion.drawX(), explosion.drawY(), explosion.size(), explosion.size());
        }
        drawParticles(world);
        if (windup >= 0) {
            drawSpecialCharge(caster, windup, world.tick());
        }
        gc.restore();

        // Screen space: a flagship's last moment whites the whole arena out, HUD excepted.
        double flash = settings.reducedFlash() ? 0 : world.flashRemaining();
        if (flash > 0) {
            gc.setFill(Color.color(1, 1, 1, flash * 0.75));
            gc.fillRect(0, 0, arenaW, GameConfig.HEIGHT);
        }
        drawVignette();
        if (mood > 0 && !settings.reducedFlash()) {
            gc.setGlobalAlpha(mood);
            gc.drawImage(Baked.paint(VIGNETTE, 256, 256), 0, 0, arenaW, GameConfig.HEIGHT);
            gc.setGlobalAlpha(1);
        }
        drawGrain(world.tick());
        if (settings.cinematic() && director.bossWarning() && world.bossPresent()) {
            drawArrival(world.boss(), director);
        }
        if (windup >= 0 && settings.cinematic()) {
            drawSpecialCard(caster, windup);
        }
        hud.draw(world, director);
        onFoot.upload();
    }

    /**
     * Darkens the corners, so the arena reads as lit rather than as a flat rectangle.
     *
     * Outside the shake and before the HUD: it belongs to the screen, not to the world. Thrown
     * with the arena it would slide its dark corners across the play area on every hit, and baked
     * into a backdrop it would scroll with that layer -- which is also the rule that an occluding
     * backdrop owns every parallax layer, and this owns none of them.
     *
     * Off with reducedFlash, which already governs everything else that dims or pulses the arena.
     */
    private void drawGrain(int tick) {
        if (!settings.filmGrain()) {
            return;
        }
        gc.save();
        gc.setGlobalBlendMode(BlendMode.OVERLAY);
        gc.setGlobalAlpha(0.08);
        gc.setFill(new ImagePattern(grain, (tick * 37) % 128, (tick * 53) % 128, 128, 128, false));
        gc.fillRect(0, 0, arenaW, GameConfig.HEIGHT);
        gc.restore();
    }

    /** Loads an on-foot stage's pictures ahead of it; see {@link OnFootRenderer#warm}. */
    public void warmOnFoot(com.hashimjacobs.spacecase.onfoot.Mission mission, int pilots) {
        onFoot.warm(mission, pilots);
    }

    public void releaseOnFoot() {
        onFoot.release();
    }

    /** The on-foot stage in place of the arena, finished with the same vignette and grain. */
    public void drawOnFoot(OnFootStage stage) {
        // The stage on foot is its own place, 16:9 like a side-view arena whatever level led to it.
        arena(OnFootStage.VIEW);
        drawBars(null, 0);
        onFoot.draw(stage);
        drawVignette();
        drawGrain(stage.tick());
    }

    private void drawVignette() {
        if (settings.reducedFlash()) {
            return;
        }
        gc.drawImage(Baked.paint(VIGNETTE, 256, 256), 0, 0, arenaW, GameConfig.HEIGHT);
    }

    /**
     * Worst frame of the last second, in milliseconds, with the step count that came with it.
     *
     * Toggled with F3 and drawn last so it sits over every overlay. Green while the worst frame
     * still fits in a 60Hz budget, red once it does not -- the point is to be readable at a glance
     * mid-fight, not to be precise.
     */
    /** A held match says why, over the arena: the pilots it waits for, or that this machine is rejoining. */
    public void drawNetBanner(String line) {
        hud.drawNetBanner(line);
    }

    public void drawFrameMeter(double worstMs, int steps) {
        gc.setFont(PILOT_NAME_FONT);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(VPos.BOTTOM);
        gc.setFill(worstMs <= FRAME_BUDGET_MS ? Tokens.BRAND : Tokens.DANGER);
        gc.fillText(String.format("worst %.1f ms  x%d", worstMs, steps), 16, GameConfig.HEIGHT - 12);
    }

    /** A quiet corner tag while the mute hotkey is on, so silence never reads as a fault. */
    public void drawMuted() {
        gc.setFont(PILOT_NAME_FONT);
        // Bottom centre: the corners belong to the seat panels once four pilots are flying.
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.BOTTOM);
        gc.setFill(Tokens.TEXT_DIM);
        gc.fillText("MUTED  (M)", arenaW / 2.0, GameConfig.HEIGHT - 12);
    }

    /** The between-levels report, over a frozen world. */
    public void drawDebrief(Level level, List<Debrief> debriefs, List<Standing> standings,
                            int tick, boolean armed, int challengesMet, int challengesNew,
                            int challengesHeld, HelperBonus helperBonus) {
        centered(() -> {
            debriefOverlay.draw(level, debriefs, standings, tick, armed);
            if (challengesHeld >= 0) {
                debriefOverlay.drawChallenges(tick, debriefs, challengesMet, challengesNew, challengesHeld);
            }
            if (helperBonus != null) {
                debriefOverlay.drawHelperBonus(tick, debriefs, helperBonus);
            }
        });
    }

    /** What the bars around the garage were last drawn for; null once they need drawing again. */
    private Object garageBars;

    /**
     * The between-levels garage. Nothing of the level is drawn: the hangar is opaque and reaches the
     * arena's edges, and the bars past them hold still. Only what changed is drawn at all; see
     * {@link GarageOverlay#draw}.
     *
     * @param over what the caller will draw over it, compared by equals; null if that must be redrawn
     *             every frame, and the garage under it
     * @return whether the garage was drawn whole, and so whatever goes over it needs drawing again
     */
    public boolean drawGarage(Level level, GarageSession session, int tick, Object over) {
        arena(level.orientation().arenaWidth());
        List<Object> around = List.of(System.identityHashCode(session), settings.mirroredSides());
        if (!around.equals(garageBars)) {
            drawBars(level, 0);
            garageBars = around;
            garageOverlay.invalidate();
        }
        if (over == null) {
            garageOverlay.invalidate();
        }
        double wing = (arenaW - GameConfig.WIDTH) / 2;
        boolean[] whole = new boolean[1];
        centered(() -> whole[0] = garageOverlay.draw(session, tick, wing, over == null ? "" : over));
        return whole[0];
    }

    /** Blackout during the warp, at the given 0..1 opacity. */
    public void drawWarpVeil(double opacity) {
        if (opacity <= 0) {
            return;
        }
        gc.setFill(Tokens.veil(Math.min(1, opacity)));
        gc.fillRect(0, 0, arenaW, GameConfig.HEIGHT);
    }

    /**
     * The current level's parallax starfield.
     *
     * The offsets are a function of the simulation tick rather than something accumulated per draw,
     * because draws happen once per display refresh while the simulation steps at a fixed rate --
     * accumulating here scrolled the sky twice as fast on a 120 Hz monitor. Flooring the result also
     * keeps each layer on whole pixels, which stops JavaFX interpolating a faint seam into the wrap.
     */
    /**
     * The tunnel walls: two filled shapes, one per side.
     *
     * The vertices are the terrain's own lattice nodes, which is the whole reason this reads
     * honestly -- the outline drawn here <em>is</em> the surface collision resolves against, so
     * there is no "looks like I cleared it but took damage anyway". If {@link Terrain#PITCH} is ever
     * read in only one of the two places, that guarantee quietly goes away.
     *
     * Opaque fill, because everything else at this depth is a dim parallax layer and the rock has to
     * read as solid at a glance. The lighter inner stroke is the important part: it is the edge the
     * player is actually flying against, so it gets the contrast.
     */
    /** The rock's outline, kept between frames rather than made twice a frame. */
    private double[] terrainXs = new double[0], terrainYs = new double[0];

    private static final Color SHIELD_FILL = Color.web("#9fd0ff");
    private static final Color SHIELD_TRACK = Color.web("#0d1626", 0.75);

    /** Colours named by hex in the level data, parsed once each rather than every frame. */
    private static final Map<String, Color> WEB = new java.util.HashMap<>();

    private static Color web(String hex) {
        return WEB.computeIfAbsent(hex, Color::web);
    }

    private void drawTerrain(World world) {
        Terrain terrain = world.terrain();
        if (terrain.isEmpty()) {
            return;
        }
        Orientation facing = terrain.orientation();
        Color rock = web(terrain.template().rockHex());
        Color edge = web(terrain.template().edgeHex());

        // Overrun the arena on all sides so a thrown camera never shows daylight past the rock,
        // the same reason the sky fill above is drawn oversized.
        double margin = 24;
        double depthTo = facing.arenaDepth() + margin;
        double breadth = facing.arenaBreadth();
        int steps = (int) Math.ceil((depthTo + margin) / Terrain.PITCH) + 1;

        if (terrainXs.length < steps + 2) {
            terrainXs = new double[steps + 2];
            terrainYs = new double[steps + 2];
        }
        double[] xs = terrainXs, ys = terrainYs;
        for (int side = -1; side <= 1; side += 2) {
            for (int i = 0; i < steps; i++) {
                double depth = -margin + i * Terrain.PITCH;
                double across = side < 0 ? terrain.laneLow(depth) : terrain.laneHigh(depth);
                xs[i] = facing.atX(depth, across, 0, 0);
                ys[i] = facing.atY(depth, across, 0, 0);
            }
            // Close the shape off along the outer edge of the arena.
            double outer = side < 0 ? -margin : breadth + margin;
            xs[steps] = facing.atX(depthTo, outer, 0, 0);
            ys[steps] = facing.atY(depthTo, outer, 0, 0);
            xs[steps + 1] = facing.atX(-margin, outer, 0, 0);
            ys[steps + 1] = facing.atY(-margin, outer, 0, 0);

            gc.setFill(rock);
            gc.fillPolygon(xs, ys, steps + 2);
            gc.setStroke(edge);
            gc.setLineWidth(3);
            gc.strokePolyline(xs, ys, steps);
        }
        gc.setLineWidth(1);
    }

    /** The part of the sky the next {@link #drawScrollingBackground} must cover, in sky units. */
    private double skyX0, skyX1, skyY0, skyY1;

    private void skyWindow(double x0, double x1, double y0, double y1) {
        skyX0 = x0;
        skyX1 = x1;
        skyY0 = y0;
        skyY1 = y1;
    }

    /**
     * One copy of a sky layer, cut to the sky window: a copy wholly outside it is not drawn, and
     * one across its edge draws only the part inside. A negative width or height mirrors the copy,
     * as {@code drawImage} does; the source rectangle runs the same way, so the cut piece is the
     * same pixels the whole copy would have put there.
     */
    private void drawSkyTile(Image image, double dx, double dy, double dw, double dh) {
        double left = Math.max(skyX0, Math.min(dx, dx + dw));
        double right = Math.min(skyX1, Math.max(dx, dx + dw));
        double top = Math.max(skyY0, Math.min(dy, dy + dh));
        double bottom = Math.min(skyY1, Math.max(dy, dy + dh));
        if (left >= right || top >= bottom) {
            return;
        }
        // Start and end of the cut piece in the direction the copy is drawn.
        double ax = dw > 0 ? left : right, bx = dw > 0 ? right : left;
        double ay = dh > 0 ? top : bottom, by = dh > 0 ? bottom : top;
        double iw = image.getWidth(), ih = image.getHeight();
        gc.drawImage(image, (ax - dx) / dw * iw, (ay - dy) / dh * ih, (bx - ax) / dw * iw, (by - ay) / dh * ih,
                ax, ay, bx - ax, by - ay);
    }

    /** The farthest layer last drawn, and that layer with the void behind it painted in, once it is. */
    private Sprite groundedSky;
    private Image grounded;

    /** The far layer on {@link Tokens#SPACE}, or null until that is made. */
    private Image grounded(Sprite far) {
        if (far != groundedSky) {
            grounded = null;
            if (Baked.onGround(Assets.image(far), Tokens.SPACE, made -> {
                if (far == groundedSky) {
                    grounded = made;
                }
            })) {
                groundedSky = far;
            }
        }
        return grounded;
    }

    private void drawScrollingBackground(Level level, int tick, boolean thrown) {
        // Fill first where anything shows through to the previous frame: a far layer that is not
        // solid, or, when the camera is thrown, the band past the arena's edge. That one is overdrawn
        // by the shake margin, as no layer reaches it. Otherwise it is a full screen drawn for nothing.
        Image solid = grounded(level.skyLayers().get(0));
        if (solid == null || thrown) {
            gc.setFill(Tokens.SPACE);
            gc.fillRect(skyX0, skyY0, skyX1 - skyX0, skyY1 - skyY0);
        }

        Orientation facing = level.orientation();
        boolean horizontal = facing.vx(1, 0) != 0;
        // The skies are painted at the top-down arena's size. One copy is a tile; a side-view
        // arena is wider than a tile and simply takes more of them.
        double w = GameConfig.WIDTH;
        double h = GameConfig.HEIGHT;
        double tile = horizontal ? w : h;
        List<Sprite> layers = level.skyLayers();
        for (int layer = 0; layer < layers.size(); layer++) {
            Image image = layer == 0 && solid != null ? solid : Assets.image(layers.get(layer));
            double scrolled = tick * GameConfig.BACKGROUND_SCROLL_SPEED * LAYER_SPEEDS[layer];
            // Most of the CG skies were painted as single frames, not tiles -- measured, a third jump
            // at the join by over four times their own row-to-row change, and that jump scrolled down
            // the screen as a hard line. So every other copy is mirrored along the scroll axis (as the
            // on-foot backdrop does), which meets edge to identical edge for any painting. The period
            // is two tiles, so the mirrored copy is always the same one and nothing flips mid-scroll.
            double travelled = Math.floor(scrolled % (2 * tile));
            if (horizontal) {
                // Scrolling left: copies from the one sliding off the left edge to past the right.
                for (int copy = 0; -travelled + copy * w < arenaW + SHAKE_MARGIN; copy++) {
                    double x = -travelled + copy * w;
                    if (copy % 2 == 1) {
                        drawSkyTile(image, x + w, 0, -w, h);
                    } else {
                        drawSkyTile(image, x, 0, w, h);
                    }
                }
            } else {
                drawSkyTile(image, 0, travelled - 2 * h, w, h);
                drawSkyTile(image, 0, travelled - h + h, w, -h);
                drawSkyTile(image, 0, travelled, w, h);
            }
        }
    }

    /**
     * Bosses run an idle animation, so they are the one entity whose image comes from a frame
     * sequence rather than from {@code entity.sprite()}. Driving the frame off the world tick rather
     * than off a counter on the ship keeps every boss on screen in step and needs no per-entity state.
     */
    /**
     * The hull again, additively and translucent, for the few ticks after a hit: the frame reads as
     * lit from inside rather than tinted. A flagship flashes its body art only; the neck and the
     * worm segments are drawn live and are not the thing that was hit.
     */
    private void drawHitFlash(EnemyShip enemy, Level level, int tick) {
        gc.save();
        gc.setGlobalBlendMode(BlendMode.ADD);
        gc.setGlobalAlpha(0.65);
        if (enemy.isBoss()) {
            drawFitted(bossFrame(enemy, tick), enemy.x(), enemy.y(), enemy.width(), enemy.height());
        } else {
            drawHostile(enemy, level, tick);
        }
        gc.restore();
    }

    /**
     * A regular hostile: its galaxy's CG loop fitted into its box, offset by its own phase so a
     * wave does not animate in lockstep, or the level's static sprite while that loop has not landed.
     */
    private void drawHostile(EnemyShip enemy, Level level, int tick) {
        EnemyArt art = level.enemyArt(enemy.kind());
        if (art == null) {
            drawSprite(enemy);
            return;
        }
        if (art.profile()) {
            drawProfile(enemy, art, tick);
            return;
        }
        Image frame = Assets.enemyFrames(art).get(art.frameIndexAt(tick + enemy.weavePhase()));
        drawFitted(frame, enemy.x(), enemy.y(), enemy.width(), enemy.height());
    }

    /** tools/tripo/enemies.py SIDE_MARGIN: clear room round a profile's idle hull, in hull lengths. */
    static final double SIDE_MARGIN = 0.16;

    /**
     * A hostile on a side-on level: a true profile, nose left. A hit takes its flinch loop, a shot
     * its lunge, otherwise it idles; the nose follows the climb, and a hull with no plume of its
     * own gets the player's at the stern.
     *
     * The frame is bigger than the hull by {@link #SIDE_MARGIN} on every side so a lunge fits in
     * it, and it is the hull that is fitted to the box, not the frame: the box is the hitbox.
     */
    private void drawProfile(EnemyShip enemy, EnemyArt art, int tick) {
        int index = enemy.flinchTicks() > 0 ? art.hurtFrameAt(enemy.flinchTicks())
                : enemy.firedTicks() > 0 ? art.attackFrameAt(enemy.firedTicks())
                : art.frameIndexAt(tick + enemy.weavePhase());
        Image frame = Assets.enemyFrames(art).get(index);
        double hullLength = frame.getWidth() / (1 + 2 * SIDE_MARGIN);
        double hullHeight = frame.getHeight() - 2 * SIDE_MARGIN * hullLength;
        double scale = Math.min(enemy.width() / hullLength, enemy.height() / hullHeight);
        gc.save();
        gc.translate(enemy.centerX(), enemy.centerY());
        gc.rotate(enemy.pitch());
        if (art.flame()) {
            List<Image> plume = Assets.explosionFrames(Explosion.ENGINE_FLAME);
            Image flame = plume.get((tick / Explosion.ENGINE_FLAME.ticksPerFrame()) % plume.size());
            double size = hullHeight * scale * 0.55;
            double length = size * (1.5 + 0.12 * Math.sin(tick * 0.7 + enemy.weavePhase()));
            gc.save();
            flame = screenLit(flame);
            // The art is a plume pointing down from its top edge; a quarter turn streams it right, astern.
            gc.translate(hullLength * scale * 0.46, 0);
            gc.rotate(-90);
            gc.drawImage(flame, -size / 2, 0, size, length);
            gc.restore();
        }
        gc.drawImage(frame, -frame.getWidth() * scale / 2, -frame.getHeight() * scale / 2,
                frame.getWidth() * scale, frame.getHeight() * scale);
        gc.restore();
    }

    /** The flagship's frame for this tick in the loop its hull fraction calls for. */
    private static Image bossFrame(EnemyShip boss, int tick) {
        BossArt art = boss.bossArt();
        BossArt.State state = boss.artState();
        return Assets.bossFrames(art, state).get(art.frameIndexAt(state, tick));
    }

    /**
     * Sparks and embers as small discs that shrink and fade with their remaining life.
     *
     * Two passes: everything else, then the arcs, lit as if under SCREEN. Under SCREEN itself each arc
     * was a render pass of its own: on the Raspberry Pi 5 a damaged ship's crackle took the victory
     * lap from about 30 fps to 20.
     */
    private void drawParticles(World world) {
        boolean arcs = false;
        for (Particle particle : world.particles()) {
            if (particle.kind() == Particle.Kind.ARC) {
                arcs = true;
            } else {
                drawParticle(particle, null);
            }
        }
        if (arcs) {
            Image arc = screenLit(Baked.disc(ARC));
            for (Particle particle : world.particles()) {
                if (particle.kind() == Particle.Kind.ARC) {
                    drawParticle(particle, arc);
                }
            }
            gc.setGlobalBlendMode(BlendMode.SRC_OVER);
        }
        gc.setGlobalAlpha(1);
    }

    /** One particle, as {@code disc} or, if that is null, a disc of its kind's colour. */
    private void drawParticle(Particle particle, Image disc) {
        double life = particle.remaining();
        if (life <= 0) {
            return;     // invisible, and an arc would still cost a SCREEN pass
        }
        Color color = switch (particle.kind()) {
            case SPARK -> SPARK;
            case MUZZLE -> Color.WHITE;
            case EMBER -> EMBER;
            case ARC -> ARC;
            case SMOKE -> SMOKE;
        };
        gc.setGlobalAlpha(particle.kind() == Particle.Kind.SMOKE ? life * 0.5 : life);
        double radius = switch (particle.kind()) {
            case MUZZLE -> 5 * (0.4 + 0.6 * life);
            case ARC -> 2.5 + 2.5 * life;
            case SMOKE -> 4 + 10 * (1 - life); // grows as it fades
            default -> 2.5 * (0.4 + 0.6 * life);
        };
        // A disc image, not fillOval: every filled oval is a mask rasterized and uploaded on its own.
        gc.drawImage(disc != null ? disc : Baked.disc(color), particle.x() - radius, particle.y() - radius, radius * 2, radius * 2);
    }

    private static final Color SPARK = Color.web("#ffb347");
    private static final Color ARC = Color.web("#bfe8ff");
    private static final Color SMOKE = Color.web("#55575e");
    private static final Color EMBER = Color.web("#ff6b3d");

    private void drawBoss(EnemyShip boss, int tick) {
        if (boss instanceof BossHead head) {
            // Under the head, so the neck disappears behind the skull rather than crossing it.
            drawNeck(head);
        } else if (boss instanceof BurrowingWorm worm) {
            drawWormBody(worm);
        }
        Image frame = bossFrame(boss, tick);
        // A hydra head faces down its own neck, so a lunge arrives jaws first. The art is drawn
        // jaws-down; the rotation is about the head's centre, which is where the neck ends.
        boolean turned = boss instanceof BossHead head && boss.boss() == Boss.HYDRA;
        if (turned) {
            BossHead head = (BossHead) boss;
            double degrees = -Math.toDegrees(Math.atan2(head.centerX() - head.neckRootX(),
                    head.centerY() - head.neckRootY()));
            gc.save();
            gc.translate(head.centerX(), head.centerY());
            gc.rotate(degrees);
            gc.translate(-head.centerX(), -head.centerY());
        }
        // The body breathes on its mounts; parts keep their true anchors so necks and arms meet them.
        boolean body = !boss.isBossPart() && !settings.reducedFlash();
        double x = boss.x() + (body ? 3 * Math.sin(tick * 0.045) : 0);
        double y = boss.y() + (body ? 2 * Math.sin(tick * 0.03 + 1.3) : 0);
        boolean lit = settings.cinematic();
        if (lit) {
            castShadow(frame, x, y, boss.width(), boss.height(), 14);
        }
        drawFittedLit(frame, x, y, boss.width(), boss.height(), lit);
        // A slow loop (the rendered ones hold each frame for a fraction of a second) cross-fades
        // into its next frame, so the motion flows instead of stepping.
        BossArt art = boss.bossArt();
        BossArt.State state = boss.artState();
        if (art.ticksPerFrame() >= 8 && art.frameCount(state) > 1) {
            double blend = (tick % art.ticksPerFrame()) / (double) art.ticksPerFrame();
            List<Image> frames = Assets.bossFrames(art, state);
            Image next = frames.get((art.frameIndexAt(state, tick) + 1) % frames.size());
            double alpha = gc.getGlobalAlpha();
            gc.setGlobalAlpha(alpha * blend);
            drawFittedLit(next, x, y, boss.width(), boss.height(), lit);
            gc.setGlobalAlpha(alpha);
        }
        if (turned) {
            gc.restore();
        }
        if (!boss.isBossPart() && boss.boss() == Boss.HYDRA) {
            drawStumps(boss, tick);
        }
        if (boss.charge() > 0) {
            drawCharge(boss, boss.charge());
        }
    }

    /**
     * A flagship winding up its special: a hot glow swelling over it, so the big attack is seen
     * coming three quarters of a second before it lands.
     */
    private void drawCharge(EnemyShip boss, double charge) {
        double size = Math.max(boss.width(), boss.height()) * (0.7 + 0.8 * charge);
        gc.save();
        gc.setGlobalAlpha(0.25 + 0.55 * charge);
        drawHalo(CHARGE_GLOW, boss.centerX() - size / 2, boss.centerY() - size / 2, size);
        gc.restore();
    }

    /**
     * The hydra's severed necks: a short stump of the same hide where each dead head was, capped
     * with raw meat that pulses, so the fight shows how far it has come and the torso shows where
     * it can now be hurt.
     */
    private void drawStumps(EnemyShip torso, int tick) {
        gc.save();
        gc.setLineCap(StrokeLineCap.ROUND);
        for (EnemyShip part : torso.parts()) {
            if (part.isAlive() || !(part instanceof BossHead head)) {
                continue;
            }
            double rootX = head.neckRootX(), rootY = head.neckRootY();
            double tipX = head.stumpX(STUMP_LENGTH), tipY = head.stumpY(STUMP_LENGTH);
            for (int pass = 0; pass < 3; pass++) {
                gc.setStroke(pass == 0 ? NECK_OUTLINE : pass == 1 ? NECK_HIDE : NECK_SINEW);
                gc.setLineWidth(pass == 0 ? 30 : pass == 1 ? 22 : 7);
                gc.strokeLine(rootX, rootY, tipX, tipY);
            }
            double pulse = 13 + 3 * Math.sin(tick * 0.25 + head.neckRootX());
            gc.setFill(STUMP_MEAT);
            gc.fillOval(tipX - pulse, tipY - pulse, pulse * 2, pulse * 2);
            gc.setFill(NECK_SINEW);
            gc.fillOval(tipX - pulse * 0.5, tipY - pulse * 0.5, pulse, pulse);
        }
        gc.restore();
    }

    /** The image's silhouette dropped down-right onto the sky, as if lit from above-left. */
    private void castShadow(Image frame, double x, double y, double width, double height, double drop) {
        Image shadow = BAKE_BOSSES ? Baked.shadowOf(frame) : null;
        gc.save();
        if (shadow == null) {
            gc.setEffect(SILHOUETTE);
        }
        gc.setGlobalAlpha(0.45);
        drawFitted(shadow == null ? frame : shadow, x + drop * 0.6, y + drop, width, height);
        gc.restore();
    }

    /**
     * Whether a flagship's glow and shadow are baked. Not on Android: its frames at 512 px run to
     * tens of megabytes a loop already, and two baked copies of each would not fit the Shield's heap.
     */
    private static final boolean BAKE_BOSSES = !OnAndroid.ACTIVE;

    /** {@link #drawFitted}, under the hull glow when {@code lit}: baked where it can be, live where not. */
    private void drawFittedLit(Image frame, double x, double y, double width, double height, boolean lit) {
        Image glow = lit && BAKE_BOSSES ? Baked.glowOf(frame) : null;
        if (glow == null) {
            if (lit) {
                gc.setEffect(GLOW);
            }
            drawFitted(frame, x, y, width, height);
            gc.setEffect(null);
            return;
        }
        double scale = Math.min(width / frame.getWidth(), height / frame.getHeight());
        double w = frame.getWidth() * scale, h = frame.getHeight() * scale, pad = Baked.GLOW_PAD * scale;
        gc.drawImage(glow, x + (width - w) / 2 - pad, y + (height - h) / 2 - pad, w + 2 * pad, h + 2 * pad);
    }

    /** 0 with no flagship, rising to 1 over its arrival, so the arena darkens as it comes in. */
    private double bossMood(World world, SpawnDirector director) {
        if (!settings.cinematic() || !world.bossPresent()) {
            return 0;
        }
        return 1 - director.bossWarningFraction();
    }

    /**
     * The flagship's arrival: letterbox bars close in, its name slides across in the galaxy's
     * colour, and both clear before the fight opens. Under reduced flash the bars hold and the
     * card does not move.
     */
    // ---- the special's cinematic ------------------------------------------------------------------
    // All of it is drawn off the ship's windup, which is sim state frozen in place by World.freeze,
    // so it is a picture of the hold rather than a timeline of its own: nothing here can desync.

    /** How far the camera pushes in on a ship charging its special. */
    private static final double SPECIAL_ZOOM = 2.2;

    /** The ship holding its breath, if any. Two on one tick is a tie the lower seat wins. */
    private static PlayerShip specialCaster(World world) {
        for (PlayerShip player : world.players()) {
            if (!player.isOut() && player.specialWindup(world.tick()) >= 0) {
                return player;
            }
        }
        return null;
    }

    /** In over the first third of the hold, held, and back out over the last quarter. */
    static double specialZoom(double windup) {
        double in = smooth(Math.min(1, windup / 0.35));
        double out = smooth(Math.min(1, (1 - windup) / 0.25));
        return 1 + (SPECIAL_ZOOM - 1) * Math.min(in, out);
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    /**
     * Scales the arena about the ship and slides it toward the middle of the screen, clamped so the
     * view never leaves the arena -- zooming in only, so there is never an edge to show.
     */
    private void zoomOn(PlayerShip ship, double zoom) {
        if (zoom <= 1.0001) {
            return;
        }
        double viewW = arenaW / zoom;
        double viewH = GameConfig.HEIGHT / zoom;
        double left = Math.max(0, Math.min(arenaW - viewW, ship.centerX() - viewW / 2));
        double top = Math.max(0, Math.min(GameConfig.HEIGHT - viewH, ship.centerY() - viewH / 2));
        gc.scale(zoom, zoom);
        gc.translate(-left, -top);
    }

    /** Light pulled in to the nose: a swelling halo and motes spiralling inward. World space. */
    private void drawSpecialCharge(PlayerShip ship, double windup, int tick) {
        Color tint = web(ship.loadout().chassis().specialColor());
        double noseX = ship.centerX() + ship.facing().xDirection() * ship.width() / 2;
        double noseY = ship.centerY() + ship.facing().yDirection() * ship.height() / 2;
        double grow = Math.min(1, windup / 0.8);
        gc.save();
        double glow = 30 + 150 * grow;
        gc.drawImage(haloSprite(tint), noseX - glow / 2, noseY - glow / 2, glow, glow);
        double core = 10 + 40 * grow;
        gc.drawImage(haloSprite(Color.WHITE), noseX - core / 2, noseY - core / 2, core, core);
        Image mote = Baked.disc(tint.brighter());
        for (int i = 0; i < 18; i++) {
            // Each mote runs a 22-tick loop inward from 150 px, staggered, on its own spoke.
            double phase = ((tick + i * 7) % 22) / 22.0;
            double angle = Math.toRadians(i * 20 + tick * 3);
            double r = 150 * (1 - phase);
            double size = 2 + 4 * phase;
            gc.setGlobalAlpha(0.3 + 0.7 * phase);
            gc.drawImage(mote, noseX + Math.cos(angle) * r - size / 2, noseY + Math.sin(angle) * r - size / 2, size, size);
        }
        gc.restore();
    }

    /** Letterbox bars and the special's name, screen space, the boss arrival's grammar. */
    private void drawSpecialCard(PlayerShip ship, double windup) {
        double in = Math.min(1, windup / 0.15);
        double out = Math.min(1, (1 - windup) / 0.15);
        double bars = settings.reducedFlash() ? 1 : Math.min(in, out);
        double bar = 72 * bars;
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, arenaW, bar);
        gc.fillRect(0, GameConfig.HEIGHT - bar, arenaW, bar);

        Color accent = web(ship.loadout().chassis().specialColor());
        double slide = settings.reducedFlash() ? 0 : (1 - Math.min(1, windup / 0.25)) * arenaW * 0.4;
        double cx = arenaW / 2 + slide;
        double cy = GameConfig.HEIGHT - 36;
        gc.setGlobalAlpha(Math.min(in, out));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setFont(Font.font(Assets.displayFontFamily(), FontWeight.BOLD, 40));
        gc.setFill(accent);
        gc.fillText(ship.loadout().chassis().specialLabel().toUpperCase() + "!", cx, cy);
        gc.setFont(Font.font(Assets.displayFontFamily(), FontWeight.NORMAL, 16));
        gc.setFill(Color.WHITE);
        gc.fillText(ship.name().toUpperCase() + "  ·  CHARGING", cx, 58);
        gc.setGlobalAlpha(1);
        gc.setTextBaseline(VPos.BASELINE);
    }

    /**
     * The level's title as it begins, in the boss arrival's grammar but entering from the other
     * side: letterbox bars, the galaxy and number small, the level's name large in its galaxy's face.
     *
     * @param done 0 as the level begins, 1 when the card has gone
     */
    public void drawLevelCard(Level level, double done) {
        double in = Math.min(1, done / 0.12);
        double out = Math.min(1, (1 - done) / 0.2);
        double bars = settings.reducedFlash() ? 1 : Math.min(in, out);
        double bar = 72 * bars;
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, arenaW, bar);
        gc.fillRect(0, GameConfig.HEIGHT - bar, arenaW, bar);

        Color accent = web(level.galaxy().accent());
        String name = level.label().toUpperCase();
        double slide = settings.reducedFlash() ? 0 : (1 - Math.min(1, done / 0.2)) * arenaW * 0.4;
        double cx = arenaW / 2 + slide;
        double cy = GameConfig.HEIGHT * 0.4;
        gc.setGlobalAlpha(Math.min(in, out));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        // The galaxy's painted wordmark over the level number; the plain name where there is none.
        Sprite wordmark = Sprite.header(level.galaxy().label());
        String number = "LEVEL " + level.indexInGalaxy();
        if (wordmark != null) {
            Image mark = Assets.image(wordmark);
            double h = 58;
            double w = mark.getWidth() * h / mark.getHeight();
            gc.drawImage(mark, cx - w / 2, cy - 136, w, h);
        } else {
            number = level.galaxy().label().toUpperCase() + "   ·   " + number;
        }
        gc.setFont(Font.font(Assets.displayFontFamily(), 20));
        gc.setFill(Color.WHITE);
        gc.fillText(number, cx, cy - 52);
        gc.setFont(Assets.fitted(level.galaxy().titleFace(), 58, name, arenaW - 80));
        gc.setFill(Color.rgb(0, 0, 0, 0.6));
        gc.fillText(name, cx + 3, cy + 4);
        gc.setFill(accent);
        gc.fillText(name, cx, cy);
        gc.fillRect(cx - 180, cy + 40, 360, 3);
        gc.setGlobalAlpha(1);
        gc.setTextBaseline(VPos.BASELINE);
    }

    private void drawArrival(EnemyShip boss, SpawnDirector director) {
        double left = director.bossWarningFraction();       // 1 -> 0 across the arrival
        double done = 1 - left;
        double in = Math.min(1, done / 0.12);
        double out = Math.min(1, left / 0.18);
        double bars = settings.reducedFlash() ? 1 : Math.min(in, out);
        double bar = 72 * bars;
        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, arenaW, bar);
        gc.fillRect(0, GameConfig.HEIGHT - bar, arenaW, bar);

        String name = boss.boss().label().toUpperCase();
        Color accent = web(director.level().galaxy().accent());
        double slide = settings.reducedFlash() ? 0 : (1 - Math.min(1, done / 0.2)) * -arenaW * 0.4;
        double cx = arenaW / 2 + slide;
        double cy = GameConfig.HEIGHT * 0.44;
        gc.setGlobalAlpha(Math.min(in, out));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setFont(Assets.fitted(director.level().galaxy().titleFace(), 54, name, arenaW - 80));
        gc.setFill(Color.rgb(0, 0, 0, 0.6));
        gc.fillText(name, cx + 3, cy + 4);
        gc.setFill(Color.WHITE);
        gc.fillText(name, cx, cy);
        gc.setFill(accent);
        gc.fillRect(cx - 180, cy + 38, 360, 3);
        gc.setFont(Font.font(Assets.displayFontFamily(), FontWeight.NORMAL, 18));
        gc.setFill(accent);
        gc.fillText(director.level().galaxy().label().toUpperCase() + " FLAGSHIP", cx, cy - 46);
        gc.setGlobalAlpha(1);
        gc.setTextBaseline(VPos.BASELINE);
    }

    /**
     * A frame inside a box, as large as it fits, centred: the generated flagships were drawn to
     * their boxes exactly, the Sprixen ones were not, and the box is the hitbox either way.
     */
    private void drawFitted(Image frame, double x, double y, double width, double height) {
        double scale = Math.min(width / frame.getWidth(), height / frame.getHeight());
        double w = frame.getWidth() * scale, h = frame.getHeight() * scale;
        gc.drawImage(frame, x + (width - w) / 2, y + (height - h) / 2, w, h);
    }

    /**
     * A neck, as two stroked passes of one curve: dark outline, then flesh over it.
     *
     * Drawn live rather than baked into the boss frames, so it follows the head at sixty steps a
     * second instead of the eight frames the torso animates through. The control point is pushed
     * out sideways from the midpoint so the neck bows instead of reading as a stick.
     *
     * ponytail: no taper. If it looks like plumbing, stroke it as four segments of falling width.
     */
    private void drawNeck(BossHead head) {
        double rootX = head.neckRootX();
        double rootY = head.neckRootY();
        double tipX = head.centerX();
        double tipY = head.centerY();
        double controlX = (rootX + tipX) / 2 + (tipY - rootY) * 0.18;
        double controlY = (rootY + tipY) / 2 + (rootX - tipX) * 0.18;

        gc.save();
        gc.setLineCap(StrokeLineCap.ROUND);
        // The hydra's necks are flayed: a raw red sinew runs down the hide.
        int passes = head.boss() == Boss.HYDRA ? 3 : 2;
        for (int pass = 0; pass < passes; pass++) {
            gc.setStroke(pass == 0 ? NECK_OUTLINE : pass == 1 ? NECK_HIDE : NECK_SINEW);
            gc.setLineWidth(pass == 0 ? 30 : pass == 1 ? 22 : 7);
            gc.beginPath();
            gc.moveTo(rootX, rootY);
            gc.quadraticCurveTo(controlX, controlY, tipX, tipY);
            gc.stroke();
        }
        gc.restore();
    }

    /**
     * The worm's body, trailing back into its burrow.
     *
     * Furthest ring first so each overlaps the one behind it, and tapering toward the tail. The
     * positions are a pure function of the worm's age, so none of this is simulated or stored.
     */
    private void drawWormBody(BurrowingWorm worm) {
        Sprite segment = worm.segmentSprite();
        Image ring = Assets.image(segment);
        double widest = segment.width();
        for (int k = BurrowingWorm.SEGMENTS; k >= 1; k--) {
            // Tapering toward the tail, but never so far that the last rings read as pebbles.
            double size = widest * (1 - 0.055 * k);
            gc.drawImage(ring, worm.trailX(k) - size / 2, worm.trailY(k) - size / 2, size, size);
        }
    }

    /**
     * The mega laser: a red column from the nose to the far wall.
     *
     * Three rectangles under SCREEN rather than one -- wide and dim, narrower and warmer, then a
     * white-hot core -- because that is what makes a flat fill read as something burning. The
     * geometry is {@code PlayerShip.beamBox}, the same box the collision pass burns things in, so
     * what is drawn and what is lethal cannot drift apart.
     *
     * The width breathes on the tick, which is the one flicker here; under reduced flash it is
     * held at the middle of that breath, like {@code Hud.drawLowHealthGlow}.
     */
    private void drawBeam(PlayerShip player, int tick) {
        if (player.isOut() || !player.isFiringBeam()) {
            return;
        }
        double[] beam = player.beamBox();
        double pulse = settings.reducedFlash() ? 1 : 1 + 0.12 * Math.sin(tick * 0.9);
        // Off the facing, not off which side of the box is longer: a ship pressed against the far
        // wall fires a beam shorter than it is wide, and that must not flip the layout.
        boolean vertical = !player.facing().horizontal();

        gc.save();
        gc.setGlobalBlendMode(BlendMode.SCREEN);
        drawBeamCore(beam, vertical, 1.9 * pulse, BEAM_OUTER, 0.5);
        drawBeamCore(beam, vertical, 1.0 * pulse, BEAM_INNER, 0.75);
        drawBeamCore(beam, vertical, 0.35 * pulse, Color.WHITE, 0.95);
        // A bloom at the muzzle end, where the energy is leaving the hull.
        double bloom = GameConfig.BEAM_WIDTH * 3.4;
        gc.setGlobalAlpha(1);
        Image beamHalo = haloSprite(BEAM_HALO);
        gc.drawImage(beamHalo, player.centerX() - bloom / 2, player.centerY() - bloom / 2, bloom, bloom);
        // And one where it lands, when it lands on something. This is the whole point of the beam
        // ending at a hull rather than at the wall -- without it the shortened column reads as the
        // beam having failed rather than as it burning through something.
        if (player.beamStopped()) {
            double impact = bloom * (settings.reducedFlash() ? 1.15 : 1.15 + 0.2 * Math.sin(tick * 0.6));
            double[] end = beamImpactPoint(player, beam, vertical);
            gc.drawImage(beamHalo, end[0] - impact / 2, end[1] - impact / 2, impact, impact);
            gc.setGlobalAlpha(0.85);
            double core = GameConfig.BEAM_WIDTH * 0.8;
            gc.drawImage(Baked.disc(Color.WHITE), end[0] - core / 2, end[1] - core / 2, core, core);
        }
        gc.restore();
    }

    /**
     * Where a shortened beam ends: the far end of its box, on whichever side the ship is not.
     *
     * Off {@code beamBox} rather than off the thing that stopped the beam, so the bloom sits exactly
     * where the burn does even if the target moved between the collision pass and this one.
     */
    private static double[] beamImpactPoint(PlayerShip player, double[] beam, boolean vertical) {
        if (vertical) {
            double y = player.facing().yDirection() < 0 ? beam[1] : beam[1] + beam[3];
            return new double[] {beam[0] + beam[2] / 2, y};
        }
        double x = player.facing().xDirection() < 0 ? beam[0] : beam[0] + beam[2];
        return new double[] {x, beam[1] + beam[3] / 2};
    }

    /** One layer of the beam, scaled about its own centre line so all three stay concentric. */
    private void drawBeamCore(double[] beam, boolean vertical, double scale, Color colour,
                              double alpha) {
        double across = (vertical ? beam[2] : beam[3]) * scale;
        gc.setGlobalAlpha(alpha);
        gc.setFill(colour);
        if (vertical) {
            gc.fillRect(beam[0] + beam[2] / 2 - across / 2, beam[1], across, beam[3]);
        } else {
            gc.fillRect(beam[0], beam[1] + beam[3] / 2 - across / 2, beam[2], across);
        }
    }

    /** A pickup, with a soft wash behind it so it reads as powered rather than as flat clip-art. */
    private void drawPowerUp(PowerUp powerUp) {
        double glow = Math.max(powerUp.width(), powerUp.height()) * 2.1;
        drawHalo(PICKUP_HALO, powerUp.centerX() - glow / 2, powerUp.centerY() - glow / 2, glow);
        drawSprite(powerUp);
    }

    /**
     * A hidden core: a slowly turning hexagon with a halo. One found on an earlier run is drawn
     * faint, so a returning pilot can see which ones they still need.
     */
    private void drawCore(Core core, int tick, boolean known) {
        double cx = core.centerX();
        double cy = core.centerY();
        double r = Core.SIZE / 2;
        double pulse = settings.reducedFlash() ? 1 : 0.85 + 0.15 * Math.sin(tick * 0.12);
        gc.save();
        gc.setGlobalAlpha(known ? 0.4 : 1);
        double glow = r * 4.2 * pulse;
        drawHalo(PICKUP_HALO, cx - glow / 2, cy - glow / 2, glow);
        double[] xs = new double[6];
        double[] ys = new double[6];
        for (int i = 0; i < 6; i++) {
            double angle = tick * 0.02 + i * Math.PI / 3;
            xs[i] = cx + Math.cos(angle) * r * pulse;
            ys[i] = cy + Math.sin(angle) * r * pulse;
        }
        gc.setFill(Hud.CORE.deriveColor(0, 1, 0.55, 1));
        gc.fillPolygon(xs, ys, 6);
        gc.setStroke(Hud.CORE);
        gc.setLineWidth(2.5);
        gc.strokePolygon(xs, ys, 6);
        gc.setFill(Color.WHITE);
        gc.fillOval(cx - 3, cy - 3, 6, 6);
        gc.restore();
    }

    private void drawPlayer(PlayerShip player, int tick) {
        if (player.isOut()) {
            return;
        }
        // Blink while the respawn grace period is running. Under reduced flash the same window is
        // shown as a steady fade instead: the grace period is the only thing telling a player they
        // are briefly untouchable, so the signal has to survive even when the strobe does not.
        boolean fadeInstead = settings.reducedFlash();
        boolean blinkedOut = player.isInvulnerable() && !fadeInstead && (tick / 6) % 2 == 0;
        if (blinkedOut) {
            return;
        }
        boolean faded = player.isInvulnerable() && fadeInstead;
        if (player.hasEffect(PowerUp.Kind.SHIELD)) {
            Image aura = Assets.image(Sprite.SHIELD_AURA);
            double size = Math.max(player.width(), player.height()) * 1.5;
            // The shield art is near-opaque, so fade it to keep the ship underneath readable.
            gc.setGlobalAlpha(0.45);
            gc.drawImage(aura, player.centerX() - size / 2, player.centerY() - size / 2, size, size);
            gc.setGlobalAlpha(1.0);
            drawShieldBar(player);
        }
        // Under the hull rather than over it, so the flash frames the ship instead of hiding it.
        // Only the halo is gated: hitFlashTicks itself is the ram-damage grace window that
        // CollisionSystem reads, so the timer keeps running whatever this setting says.
        if (player.justHit() && !settings.reducedFlash()) {
            double flash = Math.max(player.width(), player.height()) * 1.6;
            drawHalo(HIT_HALO, player.centerX() - flash / 2, player.centerY() - flash / 2, flash);
        }
        // After the aura, which sets its own alpha and puts it back.
        if (faded) {
            gc.setGlobalAlpha(0.45);
        }
        double hullDegrees = hullDegrees(player.facing());
        // A failing hull shorts out: the scorched frame cuts in for a tick or two at a time, on a
        // hash of the tick so it never settles into a rhythm. Held off under reduced flash.
        boolean shorting = player.inDistress() && !settings.reducedFlash()
                && ((tick * 0x9E3779B97F4A7C15L) >>> 60) < 3;
        ChassisArt hull = player.loadout().chassisArt();
        int pose = player.lean().ordinal();
        boolean sideOn = player.facing().horizontal();
        ChassisArt.View view = sideOn ? ChassisArt.View.SIDE : ChassisArt.View.TOP;
        Image frame = hull == null
                ? Assets.image(shorting ? player.scorchedSprite() : player.sprite())
                : Assets.chassisFrames(hull, player.loadout().kit().slug(), view, player.loadout().livery().hue(),
                        player.loadout().livery().saturation(), pose, shorting || player.justHit())
                        .get(view.frameIndexAt(tick));
        if (hull != null) {
            // Behind the hull, so the nozzles sit over the root of the flame.
            drawFlame(player, hull, sideOn, hullDegrees, tick);
        }
        if (settings.cinematic()) {
            // The hull's shadow on the sky, then the hull lit: baked images, or the live effects
            // for the few frames before a new pose's bakes come back.
            Image shadow = Baked.shadowOf(frame);
            gc.save();
            if (shadow == null) {
                gc.setEffect(SILHOUETTE);
            }
            gc.setGlobalAlpha(gc.getGlobalAlpha() * 0.28);
            gc.translate(12, 20);
            drawImage(shadow == null ? frame : shadow, player, hullDegrees);
            gc.restore();
            Image glow = Baked.glowOf(frame);
            if (glow == null) {
                gc.setEffect(GLOW);
                drawImage(frame, player, hullDegrees);
                gc.setEffect(null);
            } else {
                drawImage(glow, player, hullDegrees, Baked.GLOW_PAD * player.width() / frame.getWidth(),
                        Baked.GLOW_PAD * player.height() / frame.getHeight());
            }
        } else {
            drawImage(frame, player, hullDegrees);
        }
        // A CG hull wears its kit in its own frames; only the drawn fallback hulls take the decal.
        Sprite kit = player.kitOverlay();
        if (kit != null && hull == null) {
            drawSprite(kit, player, hullDegrees);
        }
        if (faded) {
            gc.setGlobalAlpha(1.0);
        }
        drawPilotName(player);
    }

    /**
     * The engine flame, a loop of its own anchored at the hull's tail.
     *
     * The hull models have no flame, so it can flicker, stretch with the pose and turn with the
     * ship without being baked into every frame. Drawn in the hull's own frame -- nose up, or nose
     * right in profile -- and turned with it, so battle mode's far seat gets it too. The art is a
     * plume pointing down from its top edge; in profile it is turned a quarter to point left.
     */
    /**
     * A flame frame to draw as if under SCREEN: its baked equivalent under plain alpha, or the
     * frame itself with SCREEN set, for the frames before the bake comes back. Call inside a save.
     */
    private Image screenLit(Image flame) {
        Image baked = Baked.screenLike(flame);
        if (baked != null) {
            return baked;
        }
        gc.setGlobalBlendMode(BlendMode.SCREEN);
        return flame;
    }

    private void drawFlame(PlayerShip player, ChassisArt hull, boolean sideOn, double hullDegrees, int tick) {
        List<Image> frames = Assets.explosionFrames(Explosion.ENGINE_FLAME);
        Image flame = frames.get((tick / Explosion.ENGINE_FLAME.ticksPerFrame()) % frames.size());
        // Box in the hull's own orientation: nose up for top-down, nose right in profile.
        double w = player.width(), h = player.height();
        double size = (sideOn ? h : w) * 0.42;
        double length = size * (1.5 + 0.12 * Math.sin(tick * 0.7));
        gc.save();
        gc.translate(player.centerX(), player.centerY());
        gc.rotate(hullDegrees);
        flame = screenLit(flame);
        if (sideOn) {
            // Nozzles at the left end, sideTailY down the profile; the plume streams left.
            double ax = -w / 2 + w * 0.06, ay = (hull.sideTailY() - 0.5) * h;
            gc.translate(ax, ay);
            gc.rotate(90);
            gc.drawImage(flame, -size / 2, 0, size, length);
        } else {
            double ax = (hull.tailX() - 0.5) * w, ay = (hull.tailY() - 0.5) * h - size * 0.15;
            gc.drawImage(flame, ax - size / 2, ay, size, length);
        }
        gc.restore();
    }

    /**
     * The pilot's name under the hull.
     *
     * Below the ship whichever way it faces, so a battle-mode player two reads it the same way up as
     * player one, and drawn after the sprite so the hull never covers it.
     */
    private void drawPilotName(PlayerShip player) {
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.TOP);
        gc.setFont(PILOT_NAME_FONT);
        gc.setFill(Tokens.TEXT_SECONDARY);
        gc.fillText(player.name(), player.centerX(), player.y() + player.height() + 3);
    }

    /**
     * Bullets get a soft halo behind them. The projectile art is the author's own and did not need
     * redrawing; a glow reads better than new sprites would.
     *
     * The gradient matters: a flat oval under a screen blend paints a solid disc that swallows the
     * sprite instead of haloing it.
     */
    private void drawBullet(Bullet bullet, int tick) {
        Round round = Round.of(bullet.sprite());
        // ponytail: keyed off the sprite. If a third hostile projectile colour turns up, put the
        // halo on Sprite itself rather than growing this chain.
        Paint halo = round != null ? ROUND_HALOS.get(round)
                : bullet.firedByPlayer() ? PLAYER_HALO
                : bullet.sprite() == Sprite.ACID_BALL ? ACID_HALO
                : ENEMY_HALO;
        double size = Math.max(bullet.width(), bullet.height()) * 1.35;

        drawHalo(halo, bullet.centerX() - size / 2, bullet.centerY() - size / 2, size);

        if (round == null) {
            drawSprite(bullet.sprite(), bullet, bullet.headingDegrees());
            return;
        }
        // ponytail: every round of a kind animates in phase; offset by bullet if a spread looks mechanical.
        List<Image> frames = Assets.roundFrames(round);
        drawImage(frames.get((tick / Round.TICKS_PER_FRAME) % frames.size()), bullet,
                bullet.headingDegrees() + tick * round.spinDegreesPerTick());
    }

    private void drawSprite(Entity entity) {
        drawSprite(entity.sprite(), entity, 0);
    }

    /**
     * A rock's pre-rendered 3D tumble. Bigger rocks turn slower, as mass would have it; each starts
     * at its own point in the loop and half turn the other way, so a field never spins in lockstep.
     * Render-only, so the identity hash cannot reach the simulation or a replay.
     */
    private void drawTumble(Asteroid asteroid, int tick) {
        List<Image> frames = Assets.tumbleFrames(asteroid.sprite());
        int seed = System.identityHashCode(asteroid);
        int step = tick / Math.max(2, (int) (asteroid.width() / 18)) + seed;
        int n = frames.size();
        int index = Math.floorMod((seed & 1) == 0 ? step : -step, n);
        drawImage(frames.get(index), asteroid, 0);
    }

    /**
     * How far a hull has to turn on screen, given the way its pilot faces.
     *
     * The horizontal pair need no quarter turn: those levels are flown on hulls the generator
     * already cut pointing right, which is what lets the collision box turn with the art. Only the
     * far seat -- battle mode's player two, at either end of either axis -- is turned about.
     */
    private static double hullDegrees(Facing facing) {
        if (!facing.horizontal()) {
            return facing.rotationDegrees();
        }
        return facing == Facing.RIGHT ? 0 : 180;
    }

    /**
     * Draws any sprite at an entity's box, so a hull and its kit decal share one transform.
     *
     * Degrees rather than a {@link Facing} because a projectile's heading is not one of the four:
     * see {@code Bullet.headingDegrees()}.
     */
    private void drawSprite(Sprite sprite, Entity entity, double degrees) {
        drawImage(Assets.image(sprite), entity, degrees);
    }

    /** An image over an entity's box, turned about its centre by {@code degrees}. */
    private void drawImage(Image image, Entity entity, double degrees) {
        drawImage(image, entity, degrees, 0, 0);
    }

    /**
     * The same, over the entity's box grown by {@code padX} and {@code padY} on every side: for a
     * baked glow, whose spill reaches past the sprite. Grown evenly, so it still turns about the
     * entity's centre.
     */
    private void drawImage(Image image, Entity entity, double degrees, double padX, double padY) {
        double w = entity.width() + 2 * padX, h = entity.height() + 2 * padY;
        if (degrees == 0) {
            gc.drawImage(image, entity.x() - padX, entity.y() - padY, w, h);
            return;
        }
        // Rotate about the sprite's centre so a downward-facing ship points at its opponent.
        gc.save();
        gc.translate(entity.centerX(), entity.centerY());
        gc.rotate(degrees);
        gc.drawImage(image, -w / 2, -h / 2, w, h);
        gc.restore();
    }

    /**
     * How much more the shield will deflect, above the ship it is protecting.
     *
     * Over the arena rather than in the HUD panel because the number matters at the moment
     * something is about to hit you, and that is not where your eyes are. No pulse and no flash:
     * it is a quantity, not an alarm.
     */
    /**
     * How much is left in an enemy that was shot in the last three seconds.
     *
     * Over the hull rather than in the HUD, because the question it answers is "is this one nearly
     * dead", and that is asked while looking at the ship rather than at the panel. The same green,
     * gold and red as the player's own bar, so a bar means one thing wherever it appears.
     *
     * That is also what keeps this from reading as a second copy of the HUD's boss bar. This one
     * always describes the box underneath it; that one always describes the fight. On a multi-part
     * flagship the difference is the whole point -- the heads drain their own bars while the torso
     * sits at a full one that will not move, which teaches the guard rather than duplicating it.
     *
     * Not gated on reduced flash, and that is deliberate. Nothing here oscillates: it appears, it
     * holds, and it fades once in one direction. Every existing reduced-flash site holds an
     * animation still rather than deleting a signal, and gating this would delete the whole feature
     * for anyone who has the setting on.
     */
    private void drawHitBar(EnemyShip enemy) {
        double alpha = enemy.hitBarAlpha();
        if (alpha <= 0) {
            return;
        }
        // Capped so a 210-pixel flagship does not grow a bar half the width of the HUD's, floored
        // so a 64-pixel hydra head still gets one that can be read.
        double width = Math.min(96, Math.max(36, enemy.width()));
        double x = enemy.centerX() - width / 2;
        // Screen-horizontal above the hull in every level. Enemy hulls are drawn at zero degrees
        // even in the side-on levels, so a bar turned to the arena axis would be the only rotated
        // thing on screen -- and this is a readout, which is read the way the HUD is read.
        double y = enemy.y() - 12;
        double fraction = enemy.hullFraction();

        // ponytail: no anti-overlap pass. Two ships stacked and both shot inside the same three
        // seconds will stack their bars. If it ever shows, offset y by the enemy's list index.
        gc.setGlobalAlpha(alpha);
        Meter.draw(gc, x, y, width, 5, fraction, fraction, Tokens.healthColor(fraction), Tokens.TRACK,
                0, fraction <= 0.25);
        gc.setGlobalAlpha(1);
    }

    private void drawShieldBar(PlayerShip player) {
        double width = Math.max(player.width(), 36);
        double x = player.centerX() - width / 2;
        double y = player.centerY() - player.height() / 2 - 12;
        double fraction = Math.min(1, player.shieldRemaining() / (double) GameConfig.SHIELD_CAPACITY);

        Meter.draw(gc, x, y, width, 5, fraction, fraction, SHIELD_FILL, SHIELD_TRACK,
                0, false);
    }

    public void drawPausedVeil() {
        gc.setFill(Tokens.veil(0.55));
        gc.fillRect(0, 0, arenaW, GameConfig.HEIGHT);
    }
}
