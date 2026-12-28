package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraftforge.fml.InterModComms;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;

import java.util.Map;
import java.util.function.Function;

/** The clouds' operations for RatTest Driver, as {@code atmosphera:*} (0.23.0). Without that mod nobody reads them. */
public final class CloudTestOps {
    private CloudTestOps() {
    }

    public static void send(InterModEnqueueEvent event) {
        op("clouds", "the cloud map: shown map, mix, drift, reach, weather front, mean cover, how often it was cut, ms to draw one; if the clouds"
                        + " are drawn, if the game draws its own, if the near ones are drawn, and the newest dome's age in seconds",
                args -> state());
        op("clouds_freeze", "on: true holds the clouds' clock where it is (or at seconds), false lets it run", CloudTestOps::freeze);
        op("clouds_flash", "dx, dz: lightning that stays, so many blocks from the camera; without them it goes", CloudTestOps::flash);
        op("clouds_step", "seconds: moves the held clock on by that much (under 8 without a cut)", CloudTestOps::step);
    }

    private static void op(String name, String help, Function<JsonObject, JsonObject> handler) {
        InterModComms.sendTo("rattest", "register_op",
                () -> Map.of("name", name, "timeout_ms", 10_000, "help", help, "handler", handler));
    }

    private static JsonObject freeze(JsonObject args) {
        boolean on = !args.has("on") || args.get("on").getAsBoolean();
        CloudMap.hold(!on ? Double.NaN : args.has("seconds") ? number(args, "seconds") : CloudMap.seconds());
        return state();
    }

    private static JsonObject flash(JsonObject args) {
        CloudBolts.hold(args.has("dx") ? number(args, "dx") : Double.NaN, args.has("dz") ? number(args, "dz") : 0.0);
        return state();
    }

    private static JsonObject step(JsonObject args) {
        if (Double.isNaN(CloudMap.held())) {
            throw new IllegalStateException("the clouds' clock runs: clouds_freeze first");
        }
        CloudMap.hold(CloudMap.held() + number(args, "seconds"));
        return state();
    }

    private static double number(JsonObject args, String name) {
        JsonElement value = args.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !Double.isFinite(value.getAsDouble())) {
            throw new IllegalArgumentException(name + " must be a number");
        }
        return value.getAsDouble();
    }

    private static JsonObject state() {
        JsonObject out = new JsonObject();
        out.addProperty("registered", CloudPass.registered());
        out.addProperty("on", CloudMap.shown() >= 0);
        out.addProperty("held", !Double.isNaN(CloudMap.held()));
        double seconds = CloudMap.seconds();
        out.addProperty("seconds", Double.isNaN(seconds) ? -1.0 : seconds);
        out.addProperty("map", CloudMap.shown());
        out.addProperty("mix", CloudMap.mix());
        out.addProperty("drift_x", CloudMap.driftX());
        out.addProperty("drift_z", CloudMap.driftZ());
        out.addProperty("reach", CloudMap.reach());
        out.addProperty("front", CloudMap.front().front());
        out.addProperty("rain", CloudMap.front().rain());
        out.addProperty("storm", CloudMap.front().storm());
        out.addProperty("mean_cover", CloudMap.meanCover());
        out.addProperty("cuts", CloudMap.cuts());
        out.addProperty("draw_ms", CloudMap.buildMillis());
        out.addProperty("drawing", CloudPass.drawing());
        out.addProperty("game_draws", CloudPass.gameDrew());
        out.addProperty("near", CloudPass.nearDrawn());
        out.addProperty("quality", CloudPass.qualityShown());
        out.addProperty("game_picture", GameClouds.state());
        out.addProperty("allocated", CloudMap.allocated());
        out.addProperty("dome_age", CloudDome.age());
        out.addProperty("domes", CloudDome.drawn());
        float[] place = new float[4];
        out.addProperty("shadow", CloudShade.INSTANCE.shadow(place, new float[4]) ? place[3] : 0f);
        out.addProperty("flash", CloudPass.flash());
        out.addProperty("mirror", CloudMirror.texture() != 0);
        out.addProperty("sun_cover", com.solarbiscuit.atmosphera.lib.world.CloudCover.cover());
        out.addProperty("sun_light", com.solarbiscuit.atmosphera.lib.world.CloudCover.light());
        return out;
    }
}
