package com.hashimjacobs.spacecase.asset;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

import javafx.scene.image.Image;
import javafx.scene.image.PixelBuffer;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/**
 * The garage's turning hulls.
 *
 * The frames are 256-colour art, so each is kept as a byte a pixel and its palette. A livery is then
 * a couple of hundred colours through {@link HullPaint} as the frame goes on the pad, and browsing
 * paint costs nothing; and every hull in every kit fits in forty megabytes, where one painted loop
 * kept as images was nine, and the garbage of browsing a few of them stopped a Raspberry Pi 5 for
 * two frames every couple of seconds.
 *
 * That leaves decoding, on two threads and not every core, because the game and JavaFX's render
 * thread need the others. The frame the pad is about to show comes first and the rest follow in
 * turning order, and the hulls either side of the cursor once nothing on show is waiting.
 */
public final class Turntables {

    private static final int FRAMES = ChassisArt.View.TURN.frameCount();
    private static final int SIZE = Assets.TURN_PX;
    private static final int DECODERS = 2;

    /** A hull in a kit, in no paint yet. */
    public record Model(ChassisArt art, String kit) {
    }

    /** One picture: {@code palette[pixels[i] & 0xff]} is pixel i, ARGB. */
    record Frame(byte[] pixels, int[] palette) {

        /** Null if there are more than 256 colours in it. */
        static Frame of(int[] argb) {
            int[] palette = Arrays.stream(argb).distinct().sorted().toArray();
            if (palette.length > 256) {
                return null;
            }
            byte[] pixels = new byte[argb.length];
            for (int i = 0; i < argb.length; i++) {
                // Runs of one colour are most of a frame.
                pixels[i] = i > 0 && argb[i] == argb[i - 1] ? pixels[i - 1]
                        : (byte) Arrays.binarySearch(palette, argb[i]);
            }
            return new Frame(pixels, palette);
        }

        /** Writes the frame in a livery, premultiplied, which is what the GPU takes. */
        void paint(float hue, float saturation, int[] out) {
            int[] painted = new int[palette.length];
            float[] hsb = new float[3];
            for (int i = 0; i < palette.length; i++) {
                int p = palette[i], alpha = p >>> 24;
                int rgb = HullPaint.repaint((p >> 16) & 0xff, (p >> 8) & 0xff, p & 0xff, hue, saturation, hsb);
                painted[i] = alpha << 24 | by((rgb >> 16) & 0xff, alpha) << 16 | by((rgb >> 8) & 0xff, alpha) << 8
                        | by(rgb & 0xff, alpha);
            }
            for (int i = 0; i < out.length; i++) {
                out[i] = painted[pixels[i] & 0xff];
            }
        }

        private static int by(int value, int alpha) {
            return (value * alpha + 127) / 255;
        }
    }

    /** One model's loop. Frames turn up as they are decoded. */
    public static final class Turntable {
        private final Model model;
        private final AtomicReferenceArray<Frame> frames = new AtomicReferenceArray<>(FRAMES);
        private int from;
        private int claimed;

        Turntable(Model model) {
            this.model = model;
        }
    }

    /**
     * Where one bay's hull is painted. The same few images over and over, so a turning hull makes no
     * garbage and no new textures; three, because the render thread may still be drawing the last
     * one while the next is painted. FX thread only, as images have to be (see {@link Baked}).
     */
    public static final class Pad {
        private final List<PixelBuffer<IntBuffer>> buffers = new ArrayList<>();
        private final List<Image> images = new ArrayList<>();
        private int next;

        public Pad() {
            for (int i = 0; i < 3; i++) {
                PixelBuffer<IntBuffer> buffer = new PixelBuffer<>(SIZE, SIZE, IntBuffer.wrap(new int[SIZE * SIZE]),
                        PixelFormat.getIntArgbPreInstance());
                buffers.add(buffer);
                images.add(new WritableImage(buffer));
            }
        }

        /** The frame in a livery, or null if it is still to be decoded. Good until the call after next. */
        public Image show(Turntable table, int index, float hue, float saturation) {
            Frame frame = table.frames.get(index);
            if (frame == null) {
                return null;
            }
            next = (next + 1) % images.size();
            buffers.get(next).updateBuffer(buffer -> {
                frame.paint(hue, saturation, buffer.getBuffer().array());
                return null;    // all of it changed
            });
            return images.get(next);
        }
    }

    /** A frame for a decoder to do. */
    record Job(Turntable table, int index) {
    }

    /**
     * What to decode next. Each {@link #want} replaces the last, which is how a hull browsed past is
     * dropped: nobody asks for its remaining frames. What was decoded of it is kept for a return.
     */
    static final class Queue {
        private List<List<Turntable>> ranks = List.of();

        /** @param index the frame about to be shown, so it and those after it are decoded first */
        synchronized void want(List<Turntable> onShow, List<Turntable> near, int index) {
            for (List<Turntable> rank : List.of(onShow, near)) {
                for (Turntable table : rank) {
                    if (table.claimed == 0) {
                        table.from = index;
                    }
                }
            }
            ranks = List.of(List.copyOf(onShow), List.copyOf(near));
            notifyAll();
        }

        /** The next frame: everything on show before anything near, the least decoded first. Null if none. */
        synchronized Job poll() {
            for (List<Turntable> rank : ranks) {
                Turntable next = null;
                for (Turntable table : rank) {
                    if (table.claimed < FRAMES && (next == null || table.claimed < next.claimed)) {
                        next = table;
                    }
                }
                if (next != null) {
                    return new Job(next, (next.from + next.claimed++) % FRAMES);
                }
            }
            return null;
        }

        synchronized Job take() throws InterruptedException {
            Job job = poll();
            while (job == null) {
                wait();
                job = poll();
            }
            return job;
        }
    }

    private static final Queue QUEUE = new Queue();
    /** FX thread only. */
    private static final Map<Model, Turntable> TABLES = new HashMap<>();
    private static boolean started;

    private Turntables() {
    }

    /**
     * Decodes these models, in place of whatever was asked for before. Never blocks. FX thread only.
     *
     * @return the turntables for {@code onShow}, in order
     */
    public static List<Turntable> want(List<Model> onShow, List<Model> near, int index) {
        List<Turntable> shown = tables(onShow);
        QUEUE.want(shown, tables(near), index);
        if (!started) {
            started = true;
            for (int i = 0; i < DECODERS; i++) {
                Thread decoder = new Thread(Turntables::decode, "turntable-decoder-" + i);
                decoder.setDaemon(true);
                decoder.setPriority(Thread.MIN_PRIORITY);
                decoder.start();
            }
        }
        return shown;
    }

    private static List<Turntable> tables(List<Model> models) {
        List<Turntable> tables = new ArrayList<>(models.size());
        for (Model model : models) {
            tables.add(TABLES.computeIfAbsent(model, Turntable::new));
        }
        return tables;
    }

    private static void decode() {
        while (true) {
            try {
                Job job = QUEUE.take();
                Model model = job.table().model;
                String path = model.art().framePath(model.kit(), ChassisArt.View.TURN, job.index() + 1);
                Frame frame = Frame.of(Assets.pixels(path, SIZE, SIZE));
                if (frame == null) {
                    throw new IllegalStateException("More than 256 colours: " + path);
                }
                job.table().frames.set(job.index(), frame);
            } catch (InterruptedException stopped) {
                return;
            } catch (RuntimeException failed) {
                failed.printStackTrace();   // one frame missing from a loop, not a garage with no decoder
            }
        }
    }
}
