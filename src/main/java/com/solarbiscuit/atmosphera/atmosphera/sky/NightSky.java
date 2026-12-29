package com.solarbiscuit.atmosphera.atmosphera.sky;

import com.solarbiscuit.atmosphera.lib.gpu.StreamedImage;
import com.solarbiscuit.atmosphera.lib.gpu.StreamedImage.Decoded;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.mix;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.unit;

import com.google.gson.JsonObject;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.util.AtmosJson;
import com.solarbiscuit.atmosphera.lib.util.JsonPresets;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * 0.14.0 "Night skies": night-sky styles from photographs (docs/Research/Atmosphera/sky images, prepared by
 * tools/Atmosphera/scripts/nightsky/grow_nightsky.py into {@code textures/night/<style>.jpg} and {@code night_styles/<style>.json}).
 * Since AR-19 a picture covers the whole sky ({@code "projection": "dome"}: straight up in its middle, the horizon near its
 * rim), grown from the photo, which keeps its place on one side. A style without that key (an older resource pack) is laid on
 * the sky as one large patch, its edge color round it. The procedural stars stay on top, thinned inside it. 0.17.2 (AR-13): the patch stands still in the sky (upright, at a
 * hashed bearing, 40 to 55 degrees up) instead of rising and setting with the stars, and it is about 20% larger.
 * <p>
 * A style lasts 14 to 28 nights (about 21), changing at noon; which and how long come from a hash of the dimension
 * and the period's number, so every player on a server sees the same sky. The option "Night sky style" forces one.
 * The photo is decoded off the render thread and uploaded in strips (as {@link MoonMap}). Render thread.
 */
public final class NightSky {
    /** The built-in styles (resource packs may replace their images and numbers). */
    public enum Style {
        AUTO("auto"), CLASSIC("classic"), VIOLET_CORE("violet_core"), LINEALIS("linealis"), AMETHYST("amethyst"),
        TEAL_DUSK("teal_dusk"), FROSTED_SPACE("frosted_space"), ELECTRIC_BLUE("electric_blue"), ARCH("arch"), EMBER("ember");

        public final String id;

        Style(String id) {
            this.id = id;
        }
    }

    /** Photo detail: the photo's largest side. */
    public enum Detail {
        LOW(1024), MEDIUM(2048), HIGH(4096), ULTRA(6144);

        final int maxSide;

        Detail(int maxSide) {
            this.maxSide = maxSide;
        }
    }

    private record Meta(String id, ResourceLocation image, float fov, float[] tint, float exposure, boolean milkyWay,
                        float weight, boolean dome) {
    }

    /** The angle from straight up at the rim of a dome picture (RIM_DEG in grow_nightsky.py): a little below the horizon. */
    static final double DOME_RIM_DEGREES = 93.0;


    private static final Style[] PHOTOS = {Style.VIOLET_CORE, Style.LINEALIS, Style.AMETHYST, Style.TEAL_DUSK,
            Style.FROSTED_SPACE, Style.ELECTRIC_BLUE, Style.ARCH, Style.EMBER};
    private static final int ROWS_PER_FRAME = 128;
    private static final Meta[] META = new Meta[PHOTOS.length];
    /** 0.19.0 (ATMOS-005): photos that could not be decoded; their nights are classic, and the other nights stay as they were. */
    private static final boolean[] FAILED = new boolean[PHOTOS.length];
    /** 0.19.0: the photo starts to load when the sun is this low (sine, about 14 degrees): some 50 s before it can show. */
    private static final float LOAD_BELOW = 0.25f;
    private static volatile boolean metaLoaded;

    private static int texture;
    private static int width;
    private static int height;
    private static int loadedIndex = -1;
    private static Detail loadedDetail;
    private static int pendingIndex = -1;
    private static Detail pendingDetail;
    private static CompletableFuture<Decoded> pending;
    private static Decoded uploading;
    private static int uploadedRows;
    private static long readyNanos;
    /** 0.20.0 (CN-ATM-3): the photo is freed this long after the option last asked for one (up to 90 MB of video memory). */
    private static final long KEEP_NANOS = 60_000_000_000L;
    private static long lastWanted;

    /** The style shown now: index into PHOTOS, or -1 (classic); the period it belongs to and how far into it. */
    private static int current = -1;
    private static long periodStart;
    private static int periodLength;
    private static int periodNumber;
    /** Later than any night, so the period is looked up again (Long.MIN_VALUE until 0.19.0: never earlier than a night). */
    private static final long UNKNOWN_NIGHT = Long.MAX_VALUE;
    /** Cache of the period walk: the period containing night {@code cacheNight}. */
    private static long cacheNight = UNKNOWN_NIGHT;
    private static long cacheSeed;
    /** The patch's placement on the sky dome (world frame) for the current period: center, long axis. */
    private static final float[] CENTER = new float[3];
    private static final float[] AXIS = new float[3];

    private NightSky() {
    }

    /** Render thread, once a frame while the sky is drawn: picks the style and loads its photo. */
    public static void update(ClientLevel level) {
        if (!metaLoaded) {
            loadMeta();
        }
        current = pick(level);
        int want = current;
        Detail detail = AtmospheraConfig.nightDetail.get();
        if (want >= 0) {
            lastWanted = System.nanoTime();
        } else if (texture != 0 && uploading == null && System.nanoTime() - lastWanted > KEEP_NANOS) {
            freeTexture();
            Atmosphera.LOGGER.info("[Atmosphera] Night sky photos off for a minute: the photo was freed");
        }
        if (uploading != null) {
            uploadStrip();
            return;
        }
        if (pending != null) {
            if (!pending.isDone()) {
                return;
            }
            Decoded decoded = pending.getNow(null);
            pending = null;
            if (decoded == null) {
                FAILED[pendingIndex] = true;
                return;
            }
            if (pendingIndex != want || pendingDetail != detail) {
                decoded.free();
                return;
            }
            beginUpload(decoded, want, detail);
            return;
        }
        if (want < 0 || META[want] == null || (texture != 0 && loadedIndex == want && loadedDetail == detail)) {
            return;
        }
        if (!loadNow(com.solarbiscuit.atmosphera.lib.world.SunSource.dirY())) {
            return; // it took up to 90 MB of video memory from the first morning on
        }
        pendingIndex = want;
        pendingDetail = detail;
        ResourceLocation image = META[want].image();
        int maxSide = detail.maxSide;
        ResourceManager manager = Minecraft.getInstance().getResourceManager(); // asked here, on the render thread
        pending = CompletableFuture.supplyAsync(() -> StreamedImage.decode(manager, image, 3, maxSide, Atmosphera.LOGGER,
                "night sky photo"), Util.backgroundExecutor());
    }

    /** Whether a photo that is not there yet is worth loading. One that is there stays, day and night. */
    static boolean loadNow(float sunY) {
        return !(sunY > LOAD_BELOW);
    }

    // ------------------------------------------------------------------ the style of the night

    private static int pick(ClientLevel level) {
        if (!AtmospheraConfig.nightStyles.get()) {
            return -1;
        }
        return choose(AtmospheraConfig.nightStyle.get(), dimHash(level), level.getDayTime());
    }

    /** The photo for a style option, a dimension and a day time (index into PHOTOS, -1 classic), and its place in the sky. */
    static int choose(Style forced, int dimension, long dayTime) {
        if (forced == Style.CLASSIC) {
            return -1;
        }
        if (forced != Style.AUTO) {
            for (int i = 0; i < PHOTOS.length; i++) {
                if (PHOTOS[i] == forced) {
                    placeFor(dimension, 0);
                    cacheNight = UNKNOWN_NIGHT; // 0.19.0: back on AUTO, the night's own photo stood where the forced one had been
                    return shown(i);
                }
            }
        }
        long night = nightIndex(dayTime);
        long seed = dimension * 0x9E3779B97F4A7C15L ^ 0x6E69676874L;
        if (seed != cacheSeed || night < cacheNight || night >= periodStart + periodLength) {
            findPeriod(seed, night, PERIOD);
            periodStart = PERIOD[0];
            periodLength = (int) PERIOD[1];
            periodNumber = (int) PERIOD[2];
            cacheSeed = seed;
            cacheNight = night;
            placeFor(dimension, periodNumber);
        }
        int raw = weighted(seed, periodNumber);
        if (periodNumber > 0 && raw == weighted(seed, periodNumber - 1)) {
            raw = (raw + 1) % PHOTOS.length;
        }
        return shown(raw);
    }

    private static int shown(int i) {
        return META[i] != null && !FAILED[i] ? i : -1;
    }

    /**
     * 0.18.6 (deep-dive ATMOS-001): the walk below starts at night 0, so it is cut at this many nights (about 2,700
     * years of play, some 50,000 steps). A later night counts from 0 again, so a world with a huge day time (a command or
     * an edited save) no longer hangs the render thread. Below the cap the photo of every night is what it was.
     */
    static final long NIGHT_CAP = 1_000_000L;
    private static final long[] PERIOD = new long[3];

    /** The night a day time belongs to, folded under {@link #NIGHT_CAP}; no overflow for any long. */
    public static long nightIndex(long dayTime) {
        long night = dayTime <= 6000L ? 0L : (dayTime - 6000L) / 24000L;
        return night < NIGHT_CAP ? night : night % NIGHT_CAP;
    }

    /** The photo period holding {@code night}: out[0] its first night, out[1] its length, out[2] its number. */
    public static void findPeriod(long seed, long night, long[] out) {
        long start = 0L;
        int k = 0;
        long target = Math.max(0L, Math.min(night, NIGHT_CAP - 1));
        while (true) {
            int length = 14 + (int) (15 * unit(mix(seed ^ (k + 1L) * 0xBF58476D1CE4E5B9L)));
            if (target < start + length) {
                out[0] = start;
                out[1] = length;
                out[2] = k;
                return;
            }
            start += length;
            k++;
        }
    }

    private static int weighted(long seed, int k) {
        float total = 0f;
        for (Meta m : META) {
            total += m != null ? m.weight() : 0f;
        }
        if (total <= 0f) {
            return 0;
        }
        float u = unit(mix(seed ^ k * 0x94D049BB133111EBL ^ 0x5354594CL)) * total;
        for (int i = 0; i < META.length; i++) {
            float w = META[i] != null ? META[i].weight() : 0f;
            if (u < w) {
                return i;
            }
            u -= w;
        }
        return META.length - 1;
    }

    /**
     * Where the period's photo stands. 0.17.2 (AR-13): fixed on the sky dome (world frame, y up), no longer in the stars'
     * frame: the center at a hashed bearing, 40 to 55 degrees up, the photo upright (its top towards the zenith, its
     * bottom, where the horizon was cut away, towards the horizon). The same hash for every player. Uses the loaded
     * photo's shape (landscape or portrait); {@link #uniforms} places it again once the photo is in.
     */
    private static void placeFor(int dimension, int k) {
        long h = mix(dimension * 31L + k * 0xD6E8FEB86659FD93L);
        double bearing = 2.0 * Math.PI * unit(h);
        double elevation = Math.toRadians(40 + 15 * unit(mix(h + 1)));
        double ce = Math.cos(elevation);
        CENTER[0] = (float) (ce * Math.sin(bearing));
        CENTER[1] = (float) Math.sin(elevation);
        CENTER[2] = (float) (ce * Math.cos(bearing));
        orient();
    }

    /** The long axis for the photo's shape: upright, its top towards the zenith (0.17.2). */
    private static void orient() {
        // "Up" on the photo: the zenith in the tangent plane at the center.
        double ux = -CENTER[0] * CENTER[1];
        double uy = 1.0 - CENTER[1] * CENTER[1];
        double uz = -CENTER[2] * CENTER[1];
        double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
        ux /= ul;
        uy /= ul;
        uz /= ul;
        if (width >= height) {
            // Landscape: the long axis is horizontal (up x center), so that center x axis, the photo's top, is up.
            AXIS[0] = (float) (uy * CENTER[2] - uz * CENTER[1]);
            AXIS[1] = (float) (uz * CENTER[0] - ux * CENTER[2]);
            AXIS[2] = (float) (ux * CENTER[1] - uy * CENTER[0]);
        } else {
            // Portrait: the long axis is the photo's height, pointing to its top.
            AXIS[0] = (float) ux;
            AXIS[1] = (float) uy;
            AXIS[2] = (float) uz;
        }
    }

    /** 0.15.1: the dimension id's string hash, kept per dimension key (the id string was built every frame). */
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> hashedDimension;
    private static int dimensionHash;

    private static int dimHash(ClientLevel level) {
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension = level.dimension();
        if (dimension != hashedDimension) {
            hashedDimension = dimension;
            dimensionHash = dimension.location().toString().hashCode();
        }
        return dimensionHash;
    }

    // ------------------------------------------------------------------ for the sky pass

    /** The photo's texture, or 0 (none, or still loading). */
    public static int texture() {
        return uploading == null && loadedIndex == current && current >= 0 ? texture : 0;
    }

    /**
     * The four uniform vectors: u_Photo0 (center, 1 / tan of half the long side), u_Photo1 (long axis, short / long
     * side, negative when the long side is the image's height), u_Photo2 (the night sky's color, w strength:
     * exposure x option x fade-in; 0 without a photo), u_Photo3 (x 1 hides the procedural Milky Way inside the photo,
     * y 1 a dome picture: u_Photo0 is then {@link #placeDome}'s, z its fade-in).
     */
    public static void uniforms(float[] out) {
        java.util.Arrays.fill(out, 0f);
        int i = current;
        Meta m = i >= 0 ? META[i] : null;
        if (m == null) {
            return;
        }
        float strength = AtmospheraConfig.nightStrength.get().floatValue();
        // Round a patch the sky is much darker than the photo; under a dome picture it shows only low on the horizon.
        float around = m.dome() ? 0.6f : 0.35f;
        out[8] = m.tint()[0] * around;
        out[9] = m.tint()[1] * around;
        out[10] = m.tint()[2] * around;
        if (texture() == 0) {
            return;
        }
        float fade = Math.min(1f, (System.nanoTime() - readyNanos) / 2e9f);
        out[11] = m.exposure() * strength * fade;
        out[12] = m.milkyWay() ? 1f : 0f;
        if (m.dome()) {
            placeDome(CENTER, out);
            out[13] = 1f;
            out[14] = fade;
            return;
        }
        out[0] = CENTER[0];
        out[1] = CENTER[1];
        out[2] = CENTER[2];
        // Larger than the lens saw: the soft edge takes the outer part. 0.17.2 (AR-13): 1.55 times (was 1.3).
        out[3] = (float) (1.0 / Math.tan(Math.toRadians(Math.min(150.0, m.fov() * 1.55) * 0.5)));
        orient();
        out[4] = AXIS[0];
        out[5] = AXIS[1];
        out[6] = AXIS[2];
        out[7] = width >= height ? (float) height / width : -(float) width / height;
    }

    /**
     * The turn that brings the photo's side of a dome picture (its bottom edge, north) to the bearing of {@code center}:
     * out[0], out[1] the bearing's x and z, out[3] one over the rim's angle in radians. Only the bearing counts; how high the
     * photo stands is part of the picture.
     */
    static void placeDome(float[] center, float[] out) {
        float flat = (float) Math.sqrt(center[0] * center[0] + center[2] * center[2]);
        out[0] = center[0] / flat;
        out[1] = center[2] / flat;
        out[2] = 0f;
        out[3] = (float) (1.0 / Math.toRadians(DOME_RIM_DEGREES));
    }

    /** For /atmosphera nightsky and status: "amethyst, night 3 of 21". */
    public static String describe(ClientLevel level) {
        if (level == null) {
            return "Night sky: no level";
        }
        int i = pick(level);
        if (i < 0) {
            return "Night sky: classic (procedural)";
        }
        long night = nightIndex(level.getDayTime()); // 0.20.0 (CN-ATM-5): folded as the photo's own period is
        boolean forced = AtmospheraConfig.nightStyle.get() != Style.AUTO;
        return forced ? "Night sky: " + PHOTOS[i].id + " (forced)"
                : String.format(Locale.ROOT, "Night sky: %s, night %d of %d", PHOTOS[i].id, night - periodStart + 1,
                periodLength);
    }

    // ------------------------------------------------------------------ loading

    private static void loadMeta() {
        metaLoaded = true;
        var manager = Minecraft.getInstance().getResourceManager();
        for (int i = 0; i < PHOTOS.length; i++) {
            ResourceLocation id = new ResourceLocation(Atmosphera.MOD_ID, "night_styles/" + PHOTOS[i].id + ".json");
            META[i] = null;
            FAILED[i] = false;
            try {
                Resource resource = manager.getResource(id).orElse(null);
                if (resource == null) {
                    continue;
                }
                META[i] = parse(PHOTOS[i].id, AtmosJson.read(resource));
            } catch (Exception e) {
                Atmosphera.LOGGER.warn("[Atmosphera] Night sky style {} is unreadable: {}", id, e.toString());
            }
        }
    }

    /** 0.19.0 (ATMOS-005): in range whatever a pack writes (a field of view of 0 gave infinity, a negative weight no photo). */
    private static Meta parse(String id, JsonObject o) {
        float[] tint = new float[3];
        if (!AtmosJson.floats(o, "tint", 0f, 4f, tint)) {
            throw new IllegalArgumentException("\"tint\" is not three numbers");
        }
        return new Meta(id, new ResourceLocation(o.get("image").getAsString()), JsonPresets.f(o, "fov", 90f, 5f, 170f), tint,
                JsonPresets.f(o, "exposure", 1f, 0f, 16f), o.has("milky_way") && o.get("milky_way").getAsBoolean(),
                JsonPresets.f(o, "weight", 1f, 0f, 1000f), o.has("projection") && "dome".equals(o.get("projection").getAsString()));
    }

    private static void beginUpload(Decoded decoded, int index, Detail detail) {
        freeTexture();
        // 0.14.2: AtmospheraLib's image streaming (0.11.0).
        texture = StreamedImage.allocate("Atmosphera night sky photo", decoded, SkyPass.SCRATCH_UNIT, GL11C.GL_RGB8, GL11C.GL_RGB);
        // RGB8 is padded to four bytes a texel by most drivers; the mip chain adds a third.
        GpuResources.textureBytes(texture, (long) decoded.width * decoded.height * 4 * 4 / 3);
        width = decoded.width;
        height = decoded.height;
        uploading = decoded;
        uploadedRows = 0;
        loadedIndex = index;
        loadedDetail = detail;
    }

    private static void uploadStrip() {
        Decoded image = uploading;
        uploadedRows += StreamedImage.uploadRows(texture, image, uploadedRows, ROWS_PER_FRAME, SkyPass.SCRATCH_UNIT, GL11C.GL_RGB);
        if (uploadedRows >= image.height) {
            image.free();
            uploading = null;
            readyNanos = System.nanoTime();
            Atmosphera.LOGGER.info("[Atmosphera] Night sky {} ready ({}x{}, {})", PHOTOS[loadedIndex].id, width, height,
                    loadedDetail);
        }
    }

    private static void freeTexture() {
        if (texture != 0) {
            GpuResources.deleteTexture(texture);
            texture = 0;
        }
        loadedIndex = -1;
        loadedDetail = null;
    }

    /** Frees the photo (resource reload, shutdown); the next frame loads it again. */
    public static void release() {
        if (uploading != null) {
            uploading.free();
            uploading = null;
        }
        if (pending != null) {
            pending.thenAccept(decoded -> {
                if (decoded != null) {
                    decoded.free();
                }
            });
            pending = null;
        }
        freeTexture();
        metaLoaded = false;
        cacheNight = UNKNOWN_NIGHT;
    }

    /** Reloads the styles with the resource packs (a pack may replace them). */
    public static final class Loader implements ResourceManagerReloadListener {
        @Override
        public void onResourceManagerReload(ResourceManager manager) {
            Minecraft.getInstance().execute(NightSky::release);
        }
    }
}
