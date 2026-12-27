package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.mojang.blaze3d.platform.NativeImage;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * The game's own clouds, for while Atmosphera's are off (0.25.0). Resource packs with painted skies (Dramatic Skies) replace the
 * cloud picture with an empty one, and then the game draws clouds that nobody sees. If the player wants Minecraft's clouds, the
 * resource manager hands out Minecraft's picture instead ({@code ResourceCloudsMixin}); a pack's picture with clouds in it stays.
 */
public final class GameClouds {
    public static final ResourceLocation PICTURE = new ResourceLocation("textures/environment/clouds.png");

    private static volatile boolean restored;
    /** Whether the resource packs' picture is empty; null: not looked at yet. */
    private static Boolean empty;

    private GameClouds() {
    }

    /** Read by every thread that loads resources. */
    public static boolean restored() {
        return restored;
    }

    /** Each frame: whether the player wants to see the game's clouds now. Render thread. */
    static void update(boolean wanted) {
        Minecraft game = Minecraft.getInstance();
        if (!wanted && !restored || game.getOverlay() != null) {
            return; // nothing to do, or resources are being loaded
        }
        if (wanted && empty == null) {
            empty = isEmpty(game);
        }
        boolean now = wanted && empty;
        if (now == restored) {
            return;
        }
        restored = now;
        // everybody who holds the picture reads it again: the texture at its next use, the renderer mods in the level renderer's reload
        game.getTextureManager().release(PICTURE);
        game.levelRenderer.onResourceManagerReload(game.getResourceManager());
        Atmosphera.LOGGER.info("[Atmosphera] the game's clouds: {}", now ? "Minecraft's picture, as a resource pack has emptied it" : "the resource packs' picture");
    }

    /** The resource packs were loaded anew. */
    public static void packsChanged() {
        empty = null;
    }

    private static boolean isEmpty(Minecraft game) {
        // not getResource, which may already give Minecraft's own
        List<Resource> all = game.getResourceManager().getResourceStack(PICTURE);
        if (all.isEmpty()) {
            return false;
        }
        try (InputStream in = all.get(all.size() - 1).open(); NativeImage image = NativeImage.read(in)) {
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getPixelRGBA(x, y) >>> 24 != 0) {
                        return false;
                    }
                }
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Atmosphera.LOGGER.warn("[Atmosphera] the cloud picture could not be read: {}", e.toString());
            return false;
        }
    }

    /** Minecraft's own picture, or null. */
    public static Resource minecrafts() {
        PackResources pack = Minecraft.getInstance().getVanillaPackResources();
        IoSupplier<InputStream> file = pack.getResource(PackType.CLIENT_RESOURCES, PICTURE);
        return file == null ? null : new Resource(pack, file);
    }

    /** For tests. */
    static String state() {
        return restored ? "minecraft" : "packs";
    }
}
