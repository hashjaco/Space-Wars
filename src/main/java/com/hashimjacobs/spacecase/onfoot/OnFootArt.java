package com.hashimjacobs.spacecase.onfoot;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;

import com.hashimjacobs.spacecase.asset.Assets;
import com.hashimjacobs.spacecase.asset.Baked;

/**
 * One stage's pictures: everybody who will be in it, decoded and dyed before they walk on.
 *
 * Frames used to be decoded the first time a move was drawn, a whole clip at once on the FX thread,
 * and dyed there too: on the Raspberry Pi 5 every new move and enemy stopped the fight for up to
 * 76 ms. Here one background thread does it during
 * the level before. To keep a whole cast in memory
 * the frames are made at the size they are drawn, and cut down to the part with something in it:
 * the art is twice as big as it is ever shown, and two thirds of it is clear.
 *
 * Asked and drawn on the FX thread. As with {@link Baked}, only the arithmetic is done elsewhere
 * and the images are made here.
 */
final class OnFootArt {

    /** Second seat: same pilot, re-dyed, so two players are told apart at a glance and art costs nothing. */
    private static final double SECOND_SEAT_HUE = -0.55, SECOND_SEAT_SATURATION = 0.1;

    /** Every clip a set may have, the ones a stage opens with first. A set without one has no frames for it. */
    private static final List<String> CLIPS = List.of("idle", "combat_idle", "jump", "run", "walk", "combo_1",
            "combo_2", "combo_3", "dodge", "flourish", "special", "hurt", "victory", "death");

    private static final List<String> STILLS = List.of("backdrop", "floor", "crate", "rift-key");

    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "on-foot-art");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    /** Somebody in their colours. */
    record Look(Fighter.Kind kind, double hue, double saturation) {

        static Look of(Fighter fighter, Mission mission) {
            return fighter.kind == Fighter.Kind.PILOT ? pilot(fighter.player) : enemy(fighter.kind, mission);
        }

        private static Look pilot(int seat) {
            return seat == 2 ? new Look(Fighter.Kind.PILOT, SECOND_SEAT_HUE, SECOND_SEAT_SATURATION)
                    : new Look(Fighter.Kind.PILOT, 0, 0);
        }

        /** The borrowed crowd is dyed to the galaxy; a boss is the galaxy's own. */
        private static Look enemy(Fighter.Kind kind, Mission mission) {
            return new Look(kind, kind.boss() ? 0 : mission.hue(), 0);
        }
    }

    /** A picture and the box it goes in, in stage units from the middle of the fighter's feet. */
    record Frame(Image image, double x, double y, double w, double h) {
    }

    /** The part of a {@code fullWidth} by {@code fullHeight} picture with something in it. */
    record Cut(int[] argb, int x, int y, int w, int h, int fullWidth, int fullHeight) {

        static Cut of(int[] argb, int width, int height) {
            int left = width, top = height, right = -1, bottom = -1;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (argb[y * width + x] >>> 24 != 0) {
                        left = Math.min(left, x);
                        right = Math.max(right, x);
                        top = Math.min(top, y);
                        bottom = y;
                    }
                }
            }
            if (right < 0) {
                return new Cut(new int[1], 0, 0, 1, 1, width, height);
            }
            int w = right - left + 1, h = bottom - top + 1;
            int[] kept = new int[w * h];
            for (int y = 0; y < h; y++) {
                System.arraycopy(argb, (top + y) * width + left, kept, y * w, w);
            }
            return new Cut(kept, left, top, w, h, width, height);
        }
    }

    private record Clip(Look look, String name) {
    }

    final Mission mission;
    final int players;
    /** Canvas pixels to a stage unit. */
    final double scale;
    private final Map<Clip, FutureTask<List<Cut>>> loading = new LinkedHashMap<>();
    private final Map<Clip, List<Frame>> frames = new HashMap<>();
    private final Map<String, FutureTask<Image>> stills = new HashMap<>();

    /** Starts loading everything, in the order it will be needed. */
    OnFootArt(Mission mission, int players, double scale) {
        this.mission = mission;
        this.players = players;
        this.scale = scale;
        for (String name : STILLS) {
            begin(name);
            begin(mission.artFolder() + "/" + name);
        }
        for (Look look : cast(mission, players)) {
            for (String clip : CLIPS) {
                begin(new Clip(look, clip));
            }
        }
    }

    /** Everybody in the stage: pilots, then the crowd, then the boss. */
    static List<Look> cast(Mission mission, int players) {
        List<Look> cast = new ArrayList<>();
        for (int seat = 1; seat <= players; seat++) {
            cast.add(Look.pilot(seat));
        }
        cast.add(Look.enemy(Fighter.Kind.THRALL, mission));
        cast.add(Look.enemy(Fighter.Kind.RIVETEER, mission));
        cast.add(Look.enemy(Fighter.Kind.BRUTE, mission));
        cast.add(Look.enemy(mission.boss, mission));
        return cast;
    }

    /** Makes the images of one clip that has finished loading. Once a frame, so they never pile up. */
    void pump() {
        for (Map.Entry<Clip, FutureTask<List<Cut>>> entry : loading.entrySet()) {
            if (entry.getValue().isDone()) {
                frames(entry.getKey());
                return;
            }
        }
    }

    /** A clip's frames, none if the set lacks it. Loads it here and now if it is not in yet. */
    List<Frame> frames(Look look, String clip) {
        return frames(new Clip(look, clip));
    }

    private List<Frame> frames(Clip clip) {
        List<Frame> ready = frames.get(clip);
        if (ready != null) {
            return ready;
        }
        FutureTask<List<Cut>> task = loading.containsKey(clip) ? loading.get(clip) : begin(clip);
        List<Frame> made = new ArrayList<>();
        for (Cut cut : now(task)) {
            double unit = drawnHeight(clip.look().kind()) / cut.fullHeight();
            made.add(new Frame(Assets.imageOf(cut.argb(), cut.w(), cut.h()), (cut.x() - cut.fullWidth() / 2.0) * unit,
                    (cut.y() - cut.fullHeight()) * unit, cut.w() * unit, cut.h() * unit));
        }
        loading.remove(clip);
        frames.put(clip, made);
        return made;
    }

    /** A picture under {@code /sprites/onfoot/}, or null if there is none. */
    Image still(String name) {
        FutureTask<Image> task = stills.get(name);
        return now(task != null ? task : begin(name));
    }

    /** Stops whatever has not started. */
    void discard() {
        loading.values().forEach(task -> task.cancel(false));
        stills.values().forEach(task -> task.cancel(false));
    }

    private FutureTask<List<Cut>> begin(Clip clip) {
        FutureTask<List<Cut>> task = new FutureTask<>(() -> load(clip, scale));
        loading.put(clip, task);
        LOADER.execute(task);
        return task;
    }

    private FutureTask<Image> begin(String name) {
        FutureTask<Image> task = new FutureTask<>(() -> {
            try (InputStream in = open(name)) {
                return in == null ? null : new Image(in);
            }
        });
        stills.put(name, task);
        LOADER.execute(task);
        return task;
    }

    /** The result, worked out on this thread if no other has started on it. */
    private static <T> T now(FutureTask<T> task) {
        task.run();
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("On-foot art did not load", e.getCause());
        }
    }

    private static InputStream open(String name) {
        return OnFootArt.class.getResourceAsStream("/sprites/onfoot/" + name + ".png");
    }

    private static List<Cut> load(Clip clip, double scale) throws IOException {
        Look look = clip.look();
        String folder = look.kind().name().toLowerCase(java.util.Locale.ROOT) + "/" + clip.name() + "/";
        List<Cut> cuts = new ArrayList<>();
        // Found by probing for the next number rather than from a table.
        for (int i = 1; ; i++) {
            int source = sourceHeight(folder + i);
            if (source == 0) {
                return cuts;
            }
            double wanted = Math.ceil(drawnHeight(look.kind()) * scale);
            Image image;
            try (InputStream in = open(folder + i)) {
                image = wanted < source ? new Image(in, 0, wanted, true, true) : new Image(in);
            }
            int w = (int) image.getWidth(), h = (int) image.getHeight();
            int[] argb = new int[w * h];
            image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), argb, 0, w);
            Cut cut = Cut.of(argb, w, h);
            cuts.add(look.hue() == 0 && look.saturation() == 0 ? cut
                    : new Cut(Baked.hueRotate(cut.argb(), (float) look.hue(), (float) look.saturation()),
                            cut.x(), cut.y(), cut.w(), cut.h(), w, h));
        }
    }

    /** A PNG's height, from its header; 0 if there is no such picture. */
    private static int sourceHeight(String name) {
        try (InputStream in = open(name)) {
            if (in == null) {
                return 0;
            }
            DataInputStream header = new DataInputStream(in);
            header.skipNBytes(20);
            return header.readInt();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** On-screen height of a whole frame; frames include reach and air, so it is more than the body's. */
    private static double drawnHeight(Fighter.Kind kind) {
        // canvas / standing body, printed by onfoot.py import
        return kind.height * switch (kind) {
            case PILOT -> 1.102;
            case THRALL -> 1.434;
            case FOREMAN -> 1.141;
            case RIVETEER -> 1.008;
            case BRUTE -> 1.033;
            case WARDEN -> 1.477;
            case MATRIARCH -> 1.138;
            case TYRANT -> 1.122;
            case REVENANT -> 1.326;
        };
    }
}
