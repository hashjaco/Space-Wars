package com.hashimjacobs.spacecase.asset;

import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.IntFunction;

import javafx.application.Platform;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

import com.hashimjacobs.spacecase.GameConfig;

/**
 * Decodes and caches every image the game draws.
 *
 * Everything resolves through the classloader, so the game no longer depends on being launched
 * from the project directory and can run from a packaged jar.
 *
 * Most sprites are decoded once at startup, across every core (see {@link #DECODERS}). Backdrop layers and boss frames are not: there are
 * twenty-four arena-sized layers and only three are ever on screen, so they fault in on request and
 * {@link #preload} warms the next level's set while the game covers the wait.
 */
public final class Assets {

    private static final Map<Sprite, Image> IMAGES = new EnumMap<>(Sprite.class);
    private static final Map<Explosion, List<Image>> EXPLOSION_FRAMES = new EnumMap<>(Explosion.class);
    /** One list per state an art has; states it lacks are never asked for. */
    private static final Map<BossArt, Map<BossArt.State, List<Image>>> BOSS_FRAMES = new EnumMap<>(BossArt.class);
    private static final Map<Round, List<Image>> ROUND_FRAMES = new EnumMap<>(Round.class);
    private static final Map<EnemyArt, List<Image>> ENEMY_FRAMES = new EnumMap<>(EnemyArt.class);
    private static final Map<MapArt, List<Image>> PLANET_FRAMES = new EnumMap<>(MapArt.class);
    private static final Map<MapArt, Image> SKIES = new EnumMap<>(MapArt.class);
    private static final Map<PoseKey, List<Image>> CHASSIS_FRAMES = new HashMap<>();

    private record PoseKey(ChassisArt art, String kit, ChassisArt.View view, float hue, float saturation,
                           int pose, boolean hit) {
    }

    private record BaseKey(ChassisArt art, String kit, ChassisArt.View view) {
    }

    /**
     * Each CG hull's straight green loop as ARGB, decoded once; every paint and pose derives from it.
     * Concurrent because the garage's turntable decodes on {@link #PAINTER} while a fight's hulls
     * decode on the FX thread.
     */
    private static final Map<BaseKey, List<int[]>> CHASSIS_BASE = new ConcurrentHashMap<>();

    /**
     * Turntable loops ready to draw, the most recently shown last. Bounded: every paint browsed is
     * 36 frames of 256 px -- nine megabytes of image and as much again of texture -- and a pilot
     * flipping through the catalogue would otherwise keep every one. FX thread only.
     */
    private static final int TURNS_KEPT = 8;
    private static final Map<PoseKey, List<Image>> TURNS = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<PoseKey, List<Image>> eldest) {
            return size() > TURNS_KEPT;
        }
    };
    /** Turntables queued or being painted. FX thread only. */
    private static final Set<PoseKey> TURNS_PENDING = new HashSet<>();
    /** When each look was last asked for, so a paint browsed past before its turn is skipped. */
    private static final Map<PoseKey, Long> TURNS_ASKED = new ConcurrentHashMap<>();
    private static final long STALE_NANOS = 1_000_000_000L;
    /**
     * Decodes and paints turntables off the FX thread: one look is 36 PNG decodes and 2.4 million
     * pixels through {@link HullPaint}, which on a Pi 5 stalled the garage for up to two thirds of a
     * second per bay and per paint browsed. One low-priority thread, so it never competes with
     * the frame for more than a core.
     */
    private static final ExecutorService PAINTER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "turntable-painter");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    /** Twice the drawn box, so a hull stays sharp on a 2x display. */
    private static final int HULL_W = (int) (Sprite.P1_STRAIGHT.width() * 2), HULL_H = (int) (Sprite.P1_STRAIGHT.height() * 2);
    /** The turntable frames' own size: the garage shows the hull far bigger than it flies. */
    private static final int TURN_PX = 256;

    /** Images the last {@link #preload} started, still decoding on a JavaFX loader thread. */
    private static final List<Image> WARMING = new ArrayList<>();

    /**
     * Every bundled face, under {@code /fonts/}. All SIL Open Font License, each with its licence
     * file beside it -- {@code AssetProvenanceTest} holds both to that. Registering them is what makes
     * the family names in {@code Tokens.BODY}, {@link #DISPLAY_FAMILY} and {@code Galaxy.titleFace()}
     * resolve; nothing holds the returned Font.
     */
    static final List<String> FONTS = List.of(
            "Exo2-Regular.ttf", "Exo2-Bold.ttf", "Exo2-ExtraBoldItalic.ttf",
            "Creepster-Regular.ttf", "BlackOpsOne-Regular.ttf", "Iceberg-Regular.ttf",
            "Audiowide-Regular.ttf", "Nosifer-Regular.ttf");

    /**
     * Exo 2 ExtraBold Italic. The file names its family "Exo 2 ExtraBold", and that is the name
     * JavaFX registers it under; asking for it bold still lands on this one face.
     */
    private static final String DISPLAY_FAMILY = "Exo 2 ExtraBold";

    /** Set by whichever thread ran {@link #load}, read by the JavaFX thread. */
    private static volatile boolean loaded;

    private Assets() {
    }

    /**
     * Decoding is spread over every core. A JavaFX Image may be made on any thread, and each one
     * here is independent, so the six hundred or so decoded at startup take a quarter of the time on
     * a four-core Raspberry Pi, where one after another they were most of a ten-second blank window.
     * Daemon threads, so an idle pool never holds the game open.
     */
    private static final ExecutorService DECODERS = Executors.newFixedThreadPool(
            Math.max(1, Runtime.getRuntime().availableProcessors()), work -> {
                Thread thread = new Thread(work, "asset-decoder");
                thread.setDaemon(true);
                return thread;
            });

    /**
     * Decodes everything the game draws without warning, and registers the fonts. Idempotent.
     *
     * Any thread may call it: {@code Main} runs it in the background behind the loading screen, so
     * the window is up and the JavaFX thread free while it works. Nothing may ask for an image
     * until it has returned.
     */
    public static synchronized void load() {
        if (loaded) {
            return;
        }
        List<Sprite> eager = new ArrayList<>();
        for (Sprite sprite : Sprite.values()) {
            if (!sprite.decodedOnDemand()) {
                eager.add(sprite);
            }
        }
        // Everything is queued before anything is waited on, so all the cores stay busy throughout.
        List<Future<Image>> sprites = new ArrayList<>(eager.size());
        for (Sprite sprite : eager) {
            sprites.add(DECODERS.submit(() -> decode(sprite)));
        }
        Map<Explosion, List<Future<Image>>> explosions = new EnumMap<>(Explosion.class);
        for (Explosion explosion : Explosion.values()) {
            // Zero size means the explosion frames keep their natural dimensions; the size an
            // explosion draws at varies per hit, so it is applied at draw time instead.
            explosions.put(explosion, submitFrames(explosion.frameCount(), explosion::framePath, 0, 0));
        }
        Map<Round, List<Future<Image>>> rounds = new EnumMap<>(Round.class);
        for (Round round : Round.values()) {
            Sprite still = round.sprite();
            rounds.put(round, submitFrames(round.frameCount(), round::framePath, still.width(), still.height()));
        }
        Map<Sprite, List<Future<Image>>> tumbles = new EnumMap<>(Sprite.class);
        for (Sprite rock : ROCKS) {
            tumbles.put(rock, submitFrames(TUMBLE_FRAMES,
                    i -> rock.resourcePath().replace("/1.png", "/" + i + ".png"), rock.width() * 2, rock.height() * 2));
        }
        // The fonts on this thread meanwhile.
        for (String font : FONTS) {
            loadFont("/fonts/" + font);
        }
        for (int at = 0; at < eager.size(); at++) {
            IMAGES.put(eager.get(at), await(sprites.get(at)));
        }
        explosions.forEach((explosion, frames) -> EXPLOSION_FRAMES.put(explosion, awaitAll(frames)));
        rounds.forEach((round, frames) -> ROUND_FRAMES.put(round, awaitAll(frames)));
        tumbles.forEach((rock, frames) -> TUMBLES.put(rock, awaitAll(frames)));
        loaded = true;
    }

    private static List<Future<Image>> submitFrames(int frameCount, IntFunction<String> framePath,
                                                    double width, double height) {
        List<Future<Image>> frames = new ArrayList<>(frameCount);
        for (int index = 1; index <= frameCount; index++) {
            String path = framePath.apply(index);
            frames.add(DECODERS.submit(() -> decode(path, width, height)));
        }
        return frames;
    }

    private static List<Image> awaitAll(List<Future<Image>> frames) {
        List<Image> images = new ArrayList<>(frames.size());
        for (Future<Image> frame : frames) {
            images.add(await(frame));
        }
        return Collections.unmodifiableList(images);
    }

    /** Runs every task on the decoder threads and answers their results in order. */
    private static <T> List<T> inParallel(List<Callable<T>> tasks) {
        List<Future<T>> running = new ArrayList<>(tasks.size());
        for (Callable<T> task : tasks) {
            running.add(DECODERS.submit(task));
        }
        List<T> results = new ArrayList<>(running.size());
        for (Future<T> result : running) {
            results.add(await(result));
        }
        return results;
    }

    /** Runs every task on the calling thread, with failures thrown as {@link #inParallel} throws them. */
    private static <T> List<T> inTurn(List<Callable<T>> tasks) {
        List<T> results = new ArrayList<>(tasks.size());
        for (Callable<T> task : tasks) {
            FutureTask<T> running = new FutureTask<>(task);
            running.run();
            results.add(await(running));
        }
        return results;
    }

    /** A decode's result, with its failure -- a missing resource, say -- thrown here as it was there. */
    private static <T> T await(Future<T> result) {
        try {
            return result.get();
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(cause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while decoding", interrupted);
        }
    }

    /** Frames in an asteroid's tumble loop, one full turn, rendered by {@code tools/blender/asteroids.py}. */
    public static final int TUMBLE_FRAMES = 32;
    private static final List<Sprite> ROCKS = List.of(Sprite.ASTEROID_SMALL, Sprite.ASTEROID_BIG, Sprite.ASTEROID_HUGE);
    private static final Map<Sprite, List<Image>> TUMBLES = new EnumMap<>(Sprite.class);

    /** An asteroid's 3D tumble, decoded up front at twice its box: rocks arrive mid-fight, so no hitch on the first. */
    public static List<Image> tumbleFrames(Sprite rock) {
        List<Image> frames = TUMBLES.get(rock);
        if (frames == null) {
            throw new IllegalStateException("Assets.load() must run before requesting " + rock);
        }
        return frames;
    }

    public static Image image(Sprite sprite) {
        requireLoaded(sprite);
        Image image = IMAGES.computeIfAbsent(sprite, Assets::decode);
        return image;
    }

    public static List<Image> explosionFrames(Explosion explosion) {
        List<Image> frames = EXPLOSION_FRAMES.get(explosion);
        if (frames == null) {
            throw new IllegalStateException("Assets.load() must run before requesting " + explosion);
        }
        return frames;
    }

    public static List<Image> roundFrames(Round round) {
        List<Image> frames = ROUND_FRAMES.get(round);
        if (frames == null) {
            throw new IllegalStateException("Assets.load() must run before requesting " + round);
        }
        return frames;
    }

    public static List<Image> bossFrames(BossArt art) {
        return bossFrames(art, BossArt.State.IDLE);
    }

    /** The frames of one of an art's loops. Ask only for a state the art {@link BossArt#has}. */
    public static List<Image> bossFrames(BossArt art, BossArt.State state) {
        requireLoaded(art);
        Map<BossArt.State, List<Image>> states = BOSS_FRAMES.computeIfAbsent(art,
                missing -> new EnumMap<>(BossArt.State.class));
        List<Image> frames = states.computeIfAbsent(state, missing ->
                decodeFrames(art.frameCount(missing), index -> art.framePath(missing, index),
                        art.width(), art.height()));
        return frames;
    }

    /** A regular hostile's loop at its natural size; the box scales per wave, so it is applied at draw time. */
    /** A galaxy's turning planet for the universe map, decoded the first time the map shows it. */
    public static List<Image> planetFrames(MapArt art) {
        requireLoaded(art);
        return PLANET_FRAMES.computeIfAbsent(art,
                missing -> decodeFrames(MapArt.FRAMES, missing::planetFramePath, 0, 0));
    }

    /** The sky behind a galaxy's route. */
    public static Image mapSky(MapArt art) {
        requireLoaded(art);
        return SKIES.computeIfAbsent(art, missing -> decode(missing.skyPath(), 0, 0));
    }

    public static List<Image> enemyFrames(EnemyArt art) {
        requireLoaded(art);
        List<Image> frames = ENEMY_FRAMES.computeIfAbsent(art,
                missing -> decodeFrames(missing.frameCount(), missing::framePath, 0, 0));
        return frames;
    }

    /**
     * A player hull's loop in one view, kit, paint and pose, derived from its green loop by
     * {@link HullPaint} on first request. Top and side are twice the stock hull's box (transposed
     * for the profile); the renderer draws them into the ship's box. The turntable keeps its size.
     *
     * @param kit {@code Kit.slug()}, or null for the bare hull
     */
    public static List<Image> chassisFrames(ChassisArt art, String kit, ChassisArt.View view, float hue,
                                            float saturation, int pose, boolean hit) {
        requireLoaded(art);
        return CHASSIS_FRAMES.computeIfAbsent(new PoseKey(art, kit, view, hue, saturation, pose, hit),
                key -> paintChassis(key, true));
    }

    /**
     * The garage's turntable for a look, or null while it is still being painted -- the caller keeps
     * showing whatever it showed last. Never blocks: the first ask queues the work on
     * {@link #PAINTER} and the frames turn up a few frames later.
     */
    public static List<Image> turntableIfReady(ChassisArt art, String kit, float hue, float saturation) {
        requireLoaded(art);
        PoseKey key = new PoseKey(art, kit, ChassisArt.View.TURN, hue, saturation, 2, false);
        List<Image> frames = TURNS.get(key);
        if (frames != null) {
            return frames;
        }
        TURNS_ASKED.put(key, System.nanoTime());
        if (TURNS_PENDING.add(key)) {
            PAINTER.execute(() -> {
                Long asked = TURNS_ASKED.get(key);
                // Browsed past while it waited behind other paints: nobody is looking at it now.
                List<Image> painted = asked == null || System.nanoTime() - asked > STALE_NANOS
                        ? null : paintChassis(key, false);
                Platform.runLater(() -> {
                    TURNS_PENDING.remove(key);
                    if (painted != null) {
                        TURNS.put(key, painted);
                    }
                });
            });
        }
        return null;
    }

    /** Starts painting a look's turntable now, so the garage opens on it rather than waiting for it. */
    public static void warmTurntable(ChassisArt art, String kit, float hue, float saturation) {
        turntableIfReady(art, kit, hue, saturation);
    }

    /**
     * Decodes (once per hull, kit and view) and paints one loop. Safe off the FX thread: the images
     * are built here but not shown until whoever asked hands them to the canvas.
     *
     * @param everyCore one frame per decoder thread, for a caller that is waiting (the title screen
     *                  waits on the turntable's 36). Otherwise all on the calling thread: the garage
     *                  paints while the game draws, and must leave the other cores to it.
     */
    private static List<Image> paintChassis(PoseKey key, boolean everyCore) {
        ChassisArt art = key.art();
        String kit = key.kit();
        ChassisArt.View view = key.view();
        int w = view == ChassisArt.View.TURN ? TURN_PX : view == ChassisArt.View.SIDE ? HULL_H : HULL_W;
        int h = view == ChassisArt.View.TURN ? TURN_PX : view == ChassisArt.View.SIDE ? HULL_W : HULL_H;
        List<int[]> base = CHASSIS_BASE.computeIfAbsent(new BaseKey(art, kit, view), missing -> {
            List<Callable<int[]>> decoding = new ArrayList<>(view.frameCount());
            for (int index = 1; index <= view.frameCount(); index++) {
                String path = art.framePath(kit, view, index);
                decoding.add(() -> {
                    Image image = decode(path, w, h);
                    int[] argb = new int[w * h];
                    image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), argb, 0, w);
                    return argb;
                });
            }
            return everyCore ? inParallel(decoding) : inTurn(decoding);
        });
        List<Callable<Image>> painting = new ArrayList<>(base.size());
        for (int[] argb : base) {
            painting.add(() -> {
                WritableImage frame = new WritableImage(w, h);
                frame.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(),
                        HullPaint.derive(argb, w, h, key.hue(), key.saturation(), key.pose(), key.hit(),
                                view == ChassisArt.View.SIDE), 0, w);
                return frame;
            });
        }
        return Collections.unmodifiableList(everyCore ? inParallel(painting) : inTurn(painting));
    }

    /**
     * Starts decoding a level's art without blocking the caller.
     *
     * JavaFX decodes background-loaded images on its own loader thread, so the game can keep drawing
     * while this runs and poll {@link #warmedUp}. Takes the pieces rather than a level because the
     * asset package cannot depend on {@code mode}, which depends on it.
     */
    public static void preload(List<Sprite> layers, List<EnemyArt> hostiles, BossArt... arts) {
        WARMING.clear();
        // Only the level ahead stays decoded: a flagship's loops at 512 px run to tens of megabytes,
        // and fifty of them would not fit. Called from the debrief, when the last one is dead and
        // swept, so nothing on screen is dropped.
        Set<BossArt> keep = new HashSet<>();
        for (BossArt art : arts) {
            if (art != null) {
                keep.add(art);
            }
        }
        BOSS_FRAMES.keySet().retainAll(keep);
        ENEMY_FRAMES.keySet().retainAll(new HashSet<>(hostiles));
        for (Sprite layer : layers) {
            Image image = IMAGES.computeIfAbsent(layer, Assets::decodeInBackground);
            WARMING.add(image);
        }
        for (EnemyArt art : hostiles) {
            requireLoaded(art);
            List<Image> frames = ENEMY_FRAMES.computeIfAbsent(art, missing -> {
                List<Image> decoding = new ArrayList<>(missing.frameCount());
                for (int index = 1; index <= missing.frameCount(); index++) {
                    decoding.add(decodeInBackground(missing.framePath(index), 0, 0));
                }
                return Collections.unmodifiableList(decoding);
            });
            WARMING.addAll(frames);
        }
        // Varargs because a multi-part flagship has more than one set of frames, and its heads
        // are on screen from the same tick the torso is.
        for (BossArt art : keep) {
            requireLoaded(art);
            Map<BossArt.State, List<Image>> states = BOSS_FRAMES.computeIfAbsent(art,
                    missing -> new EnumMap<>(BossArt.State.class));
            for (BossArt.State state : BossArt.State.values()) {
                if (!art.has(state)) {
                    continue;
                }
                List<Image> frames = states.computeIfAbsent(state, missing -> {
                    List<Image> decoding = new ArrayList<>(art.frameCount(missing));
                    for (int index = 1; index <= art.frameCount(missing); index++) {
                        decoding.add(decodeInBackground(art.framePath(missing, index), art.width(), art.height()));
                    }
                    return Collections.unmodifiableList(decoding);
                });
                WARMING.addAll(frames);
            }
        }
    }

    /**
     * Whether every image the last {@link #preload} started has finished.
     *
     * A failed decode counts as finished: its progress never reaches 1, and waiting on it would hang
     * the caller rather than surface the problem.
     */
    public static boolean warmedUp() {
        for (Image image : WARMING) {
            if (image.getProgress() < 1 && image.getException() == null) {
                return false;
            }
        }
        return true;
    }

    private static void requireLoaded(Object requested) {
        if (!loaded) {
            throw new IllegalStateException("Assets.load() must run before requesting " + requested);
        }
    }

    /**
     * The family at {@code size}, or scaled down so {@code text} fits in {@code maxWidth}. The galaxy
     * faces run up to twice the width of Exo 2, so a long level name in Nosifer would otherwise leave
     * the stage.
     */
    public static Font fitted(String family, double size, String text, double maxWidth) {
        // Asked every frame a title card is up; measuring builds a Text node, so remember the answer.
        return FITTED.computeIfAbsent(new FitKey(family, size, text, maxWidth),
                key -> measureFitted(family, size, text, maxWidth));
    }

    private record FitKey(String family, double size, String text, double maxWidth) {
    }

    private static final Map<FitKey, Font> FITTED = new HashMap<>();

    private static Font measureFitted(String family, double size, String text, double maxWidth) {
        Font font = Font.font(family, size);
        Text probe = new Text(text);
        probe.setFont(font);
        double width = probe.getLayoutBounds().getWidth();
        return width <= maxWidth ? font : Font.font(family, size * maxWidth / width);
    }

    /** Family name of the bundled display face, for headings, scores and cards. */
    public static String displayFontFamily() {
        return DISPLAY_FAMILY;
    }

    /** Decodes a numbered frame sequence on every core, for the loops decoded on first request. */
    private static List<Image> decodeFrames(int frameCount, IntFunction<String> framePath,
                                            double width, double height) {
        return awaitAll(submitFrames(frameCount, framePath, width, height));
    }

    /**
     * A sprite at twice its box, so the game canvas, which rasterizes at window resolution, has the
     * pixels to stay sharp up to a 2x window or a Retina screen; the sources are cut at 3x. Arena-
     * sized backdrops stay 1:1: their sources are 996x864, and doubling would only cost memory.
     */
    private static Image decode(Sprite sprite) {
        double k = sprite.width() >= GameConfig.WIDTH ? 1 : 2;
        return decode(sprite.resourcePath(), sprite.width() * k, sprite.height() * k);
    }

    /** A zero width or height means "decode at the image's natural size". */
    private static Image decode(String resourcePath, double width, double height) {
        InputStream stream = Assets.class.getResourceAsStream(resourcePath);
        if (stream == null) {
            throw new IllegalStateException("Missing bundled resource: " + resourcePath);
        }
        Image image = new Image(stream, width, height, true, true);
        return image;
    }

    private static Image decodeInBackground(Sprite sprite) {
        Image image = decodeInBackground(sprite.resourcePath(), sprite.width(), sprite.height());
        return image;
    }

    /**
     * Hands a decode off to JavaFX's loader thread.
     *
     * Addressed by URL rather than by stream: the background-loading constructor opens the source
     * itself, on its own thread, and cannot do that from a stream this method has already opened.
     */
    private static Image decodeInBackground(String resourcePath, double width, double height) {
        URL url = Assets.class.getResource(resourcePath);
        if (url == null) {
            throw new IllegalStateException("Missing bundled resource: " + resourcePath);
        }
        Image image = new Image(url.toExternalForm(), width, height, true, true, true);
        return image;
    }

    /**
     * Registers one bundled face. A file that is missing is a packaging bug and fails like a missing
     * sprite; one that is present but will not parse leaves JavaFX on its default face, which is
     * ugly but playable.
     */
    private static void loadFont(String resourcePath) {
        try (InputStream stream = Assets.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("Missing bundled resource: " + resourcePath);
            }
            // The size only applies to the Font returned, which is dropped; the family is what sticks.
            if (Font.loadFont(stream, 12) == null) {
                System.err.println("Could not register font " + resourcePath);
            }
        } catch (java.io.IOException e) {
            System.err.println("Could not read font " + resourcePath + ": " + e.getMessage());
        }
    }
}
