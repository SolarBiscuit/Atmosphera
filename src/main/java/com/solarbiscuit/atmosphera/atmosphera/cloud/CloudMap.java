package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.mixin.BiomeManagerAccessor;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.Textures;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import com.solarbiscuit.atmosphera.lib.util.AtmosMath;
import com.solarbiscuit.atmosphera.lib.wind.AtmosClock;
import com.solarbiscuit.atmosphera.lib.world.Weather;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.biome.BiomeManager;
import org.lwjgl.opengl.GL11C;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The sky's clouds, decided once and kept in step with the world's clock (0.23.0). A map ({@link CloudBuilder}) is drawn
 * for every fourth second of world time, on a thread of its own; the two round the present are shown, mixed by the time
 * between them. The mix changes every frame, the maps every four seconds: nothing jumps, and every player sees the same.
 * <p>
 * Three textures of 1 MB: the two shown and the next one, filled a few rows a frame. A new world, a jump in time or a
 * teleport draws both at once. Render thread, except the drawing of a map.
 */
public final class CloudMap {
    /** World seconds between two maps. */
    static final double STEP = 4.0;
    /** How long before it is needed the next map is ordered: late, so that it knows the newest weather. */
    private static final double LEAD = 1.5;
    /** A larger jump in time than this many seconds is a cut. */
    private static final double CUT = 8.0;
    private static final int ROWS_PER_FRAME = 64;
    private static final long NONE = Long.MIN_VALUE;
    /** Blocks round the camera in which clouds are shown at most; the maps reach a little farther. */
    static final float REACH = 5200f;
    /** The player's choice, {@link #REACH} at most. */
    private static float farthest = REACH;

    private static final class Key {
        int texture;
        long number = NONE;
        long cellX;
        long cellZ;
        float highest;
    }

    /** The drawing thread with its memory. Closed as a whole; a map being drawn then is finished first. */
    private static final class Worker {
        final ExecutorService thread = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Atmosphera cloud map");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 2);
            return t;
        });
        final CloudBuilder builder = new CloudBuilder();
        final CloudBiomes biomes = new CloudBiomes();
        final ByteBuffer pixels = NativeMemory.alloc(CloudBuilder.BYTES);
        /** The order being worked on, or null. */
        CloudBuilder.Input order;
        long number;
        volatile boolean done;
        volatile boolean failed;
        volatile long nanos;
        volatile float cover;
        volatile float highest;
        int rowsUp;

        void start(CloudBuilder.Input input, long number) {
            order = input;
            this.number = number;
            done = false;
            rowsUp = 0;
            thread.execute(() -> {
                try {
                    long t0 = System.nanoTime();
                    builder.build(input, pixels);
                    nanos = System.nanoTime() - t0;
                    cover = builder.meanCover();
                    highest = builder.highest();
                } catch (Throwable t) {
                    failed = true;
                    Atmosphera.LOGGER.error("[Atmosphera] clouds: off, the cloud map could not be drawn", t);
                } finally {
                    done = true;
                }
            });
        }

        void close(boolean wait) {
            thread.execute(() -> NativeMemory.free(pixels));
            thread.shutdown();
            if (wait) {
                try {
                    thread.awaitTermination(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final Key[] KEYS = {new Key(), new Key(), new Key()};
    private static final CloudBiomes BIOMES = new CloudBiomes();
    private static final Weather.Sample WEATHER = new Weather.Sample();
    private static final double[] DRIFT = new double[2];
    private static Worker worker;
    private static Key from;
    private static Key to;
    private static double mixStart;
    private static float mix;
    private static float reach;
    private static WeakReference<ClientLevel> seenLevel = new WeakReference<>(null);
    private static CloudClimate.Settings settings = CloudClimate.Settings.DEFAULT;
    private static long seed;
    private static double heading;
    private static double last = Double.NaN;
    private static double nextLook;
    /** The front of the newest map ordered, and that map's number. */
    private static CloudClimate.Front front = CloudClimate.Front.NONE;
    private static long ordered = NONE;
    private static int cuts;
    /** A held time for tests (NaN: the clock runs). */
    private static double held = Double.NaN;
    private static double cameraU;
    private static double cameraV;

    private CloudMap() {
    }

    /**
     * Brings the maps to this frame's time and place. False while there is nothing to show yet (the first frames in a
     * world) or no more (a map failed).
     */
    static boolean update(ClientLevel level, double cameraX, double cameraZ, float partialTick, CloudClimate.Settings wanted) {
        if (worker != null && worker.failed) {
            return false;
        }
        double now = Double.isNaN(held) ? AtmosClock.worldSeconds(level, partialTick) : held;
        boolean other = seenLevel.get() != level;
        if (other) {
            seenLevel = new WeakReference<>(level);
            BIOMES.forget();
            int dimension = level.dimension().location().hashCode();
            BiomeManager manager = level.getBiomeManager();
            seed = AtmosMath.mix(((BiomeManagerAccessor) manager).atmosphera$zoomSeed() ^ dimension * 0x9E3779B97F4A7C15L);
            // the mean direction of the family's wind (Gale's, and the library's own)
            heading = (dimension & 0xFFFF) / 65536.0 * Math.PI * 2.0;
        }
        if (other || !wanted.equals(settings) || !(Math.abs(now - last) < CUT)) {
            settings = wanted;
            cut();
        }
        last = now;
        CloudClimate.drift(heading, now, settings.drift(), DRIFT);
        double airX = cameraX - DRIFT[0];
        double airZ = cameraZ - DRIFT[1];
        if (from != null && Math.min(edge(from, airX, airZ), edge(to, airX, airZ)) < 1500.0
                || to != null && now > time(to.number) + 3 * STEP) {
            cut();
        }
        if (now >= nextLook || nextLook > now + 2.0) {
            nextLook = now + 1.0;
            BIOMES.look(level, cameraX, cameraZ, Minecraft.getInstance().options.getEffectiveRenderDistance(), now);
        }
        if (worker == null) {
            worker = new Worker();
        }
        take();
        order(level, partialTick, now, airX, airZ);
        return show(now, airX, airZ);
    }

    private static double time(long number) {
        return number * STEP;
    }

    private static Key ready(long number) {
        for (Key key : KEYS) {
            if (key.number == number) {
                return key;
            }
        }
        return null;
    }

    /** Blocks from an air coordinate to the nearest edge of a map's window; negative outside it. */
    private static double edge(Key key, double airX, double airZ) {
        double size = CloudBuilder.SIZE * (double) CloudBuilder.CELL;
        double x = airX - key.cellX * (double) CloudBuilder.CELL;
        double z = airZ - key.cellZ * (double) CloudBuilder.CELL;
        return Math.min(Math.min(x, size - x), Math.min(z, size - z));
    }

    /** Everything shown is out of date: the next maps are drawn for here and now. */
    private static void cut() {
        for (Key key : KEYS) {
            key.number = NONE;
        }
        from = to = null;
        ordered = NONE;
        BIOMES.settle();
        nextLook = 0.0;
        cuts++;
    }

    /** Takes a drawn map to the graphics card: a few rows a frame, or whole while nothing is shown. */
    private static void take() {
        Worker w = worker;
        if (w.order == null || !w.done) {
            return;
        }
        if (w.failed || ordered == NONE) {
            w.order = null; // drawn before a cut
            return;
        }
        Key key = null;
        for (Key k : KEYS) {
            if (k != from && k != to && k.number == NONE) {
                key = k;
            }
        }
        if (key == null) {
            for (Key k : KEYS) {
                if (k != from && k != to && (key == null || k.number < key.number)) {
                    key = k;
                }
            }
            key.number = NONE;
        }
        if (key.texture == 0) {
            key.texture = Textures.create2D("Atmosphera cloud map", CloudBuilder.SIZE, CloudBuilder.SIZE, GL11C.GL_RGBA8,
                    GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, GL11C.GL_LINEAR, GL11C.GL_REPEAT);
        }
        int first = w.rowsUp;
        int rows = from == null ? CloudBuilder.SIZE - first : Math.min(ROWS_PER_FRAME, CloudBuilder.SIZE - first);
        ByteBuffer part = w.pixels.slice(first * CloudBuilder.SIZE * 4, rows * CloudBuilder.SIZE * 4);
        Textures.with2D(PostUnits.LAST, key.texture, () -> {
            Uploads.begin(4);
            try {
                GlCalls.texSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, first, CloudBuilder.SIZE, rows, GL11C.GL_RGBA,
                        GL11C.GL_UNSIGNED_BYTE, part);
            } finally {
                Uploads.end();
            }
        });
        w.rowsUp = first + rows;
        if (w.rowsUp >= CloudBuilder.SIZE) {
            key.number = w.number;
            key.cellX = w.order.cellX();
            key.cellZ = w.order.cellZ();
            key.highest = w.highest;
            w.order = null;
        }
    }

    /** Orders the next map that is missing, when it is due and the thread is free. */
    private static void order(ClientLevel level, float partialTick, double now, double airX, double airZ) {
        if (worker.order != null) {
            return;
        }
        long number;
        if (ordered == NONE) {
            number = (long) Math.floor(now / STEP);
        } else if (from == null || now > time(ordered) - LEAD) {
            number = ordered + 1;
            if (from == null && number > (long) Math.floor(now / STEP) + 1) {
                return; // both of the first two are on their way
            }
        } else {
            return;
        }
        Weather.current(level, partialTick, WEATHER);
        CloudClimate.Forecast forecast = CloudClimate.forecast(WEATHER, WEATHER.ticksSince < 0 ? -1f : WEATHER.ticksSince / 20f);
        if (!settings.gather()) {
            forecast = forecast.blind();
        }
        front = ordered == NONE ? CloudClimate.enter(forecast) : CloudClimate.step(front, forecast, (float) STEP);
        ordered = number;
        BIOMES.copyTo(worker.biomes);
        double at = time(number);
        double[] then = new double[2];
        CloudClimate.drift(heading, at, settings.drift(), then);
        worker.start(new CloudBuilder.Input(settings.seed() == 0 ? seed : AtmosMath.mix(seed + settings.seed()), at, then[0], then[1], CloudBuilder.origin(airX), CloudBuilder.origin(airZ),
                front, Weather.state(level), settings, worker.biomes), number);
    }

    private static boolean show(double now, double airX, double airZ) {
        if (from == null) {
            long number = (long) Math.floor(now / STEP);
            Key a = ready(number);
            Key b = ready(number + 1);
            if (a == null || b == null) {
                if (ordered != NONE && ordered < number) {
                    ordered = NONE; // too slow for the first pair: begin again with the present one
                }
                return false;
            }
            from = a;
            to = b;
            mixStart = time(number);
            reach = 0f;
        }
        while (now >= time(to.number)) {
            Key next = ready(to.number + 1);
            if (next == null) {
                break; // late: the newest map stays until it comes
            }
            from = to;
            to = next;
            // on time, the mix is the same for everyone; after a delay it starts where the picture is
            mixStart = now - time(from.number) < 0.5 ? time(from.number) : now;
        }
        double end = Math.max(time(to.number), mixStart + 1.5);
        mix = AtmosMath.clamp01((float) ((now - mixStart) / (end - mixStart)));
        float wide = (float) Math.min(farthest, Math.min(edge(from, airX, airZ), edge(to, airX, airZ)) - 100.0);
        reach = reach <= 0f || wide < reach ? wide : Math.min(wide, reach + 8f);
        double size = CloudBuilder.SIZE * (double) CloudBuilder.CELL;
        cameraU = airX / size - Math.floor(airX / size);
        cameraV = airZ / size - Math.floor(airZ / size);
        return true;
    }

    static int fromTexture() {
        return from == null ? 0 : from.texture;
    }

    static int toTexture() {
        return to == null ? 0 : to.texture;
    }

    /** The top of the highest cloud of the two maps on show, 0..1 of the deck's thickness. */
    static float highest() {
        return from == null ? 1f : Math.max(from.highest, to.highest);
    }

    static float cameraU() {
        return (float) cameraU;
    }

    static float cameraV() {
        return (float) cameraV;
    }

    static float mix() {
        return mix;
    }

    /** How far clouds are drawn at most (blocks). */
    static void farthest(float blocks) {
        farthest = Math.min(REACH, blocks);
    }

    static float reach() {
        return reach;
    }

    /** World minus air coordinates now (blocks). */
    static double driftX() {
        return DRIFT[0];
    }

    static double driftZ() {
        return DRIFT[1];
    }

    static CloudClimate.Front front() {
        return front;
    }

    static double seconds() {
        return last;
    }

    /** Whether a map and the one after it are still whole on the graphics card. */
    static boolean holds(long number) {
        return number != NONE && ready(number) != null && ready(number + 1) != null;
    }

    static long shown() {
        return from == null ? -1L : from.number;
    }

    static int cuts() {
        return cuts;
    }

    static float meanCover() {
        return worker == null ? 0f : worker.cover;
    }

    static double buildMillis() {
        return worker == null ? 0.0 : worker.nanos / 1e6;
    }

    /** Tests: holds the clouds' clock at a time (NaN lets it run again). */
    static void hold(double seconds) {
        held = seconds;
    }

    static double held() {
        return held;
    }

    /** Lets go of the level (its light, blocks and biomes are never held). */
    static void forgetLevel() {
        seenLevel = new WeakReference<>(null);
    }

    /** Frees the textures, the thread and its memory; the next {@link #update} begins again. */
    static void release(boolean wait) {
        if (worker != null) {
            worker.close(wait);
            worker = null;
        }
        for (Key key : KEYS) {
            if (key.texture != 0) {
                GpuResources.deleteTexture(key.texture);
                key.texture = 0;
            }
        }
        cut();
        last = Double.NaN;
    }

    static boolean allocated() {
        return worker != null;
    }
}
