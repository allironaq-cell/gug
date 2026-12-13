package com.arlegendz.anchorcharge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Optional settings file: .minecraft/config/anchorcharge.json (edit while the game is closed). */
public final class AnchorChargeConfig {

    /**
     * Ticks between the two steps of key 3 (1 tick = 50 ms).
     * 1 = fastest where you still SEE the hotbar jump (anchor slot, then glowstone slot).
     * 0 = both steps in the same tick (instant, but the first slot never shows on screen).
     */
    public int stepDelayTicks = 1;

    /** Key 1 with a bow: 0 = keep drawing while you hold key 1, shoot when you let go.
     *  Above 0 = release (shoot) automatically after that many ticks (20 = full draw). */
    public int bowAutoReleaseTicks = 0;

    /** true = key 1 only switches to the bow after a rail + cart run. false = whenever a bow is in the hotbar. */
    public boolean bowNeedsCartRun = true;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("anchorcharge.json");
    }

    public static AnchorChargeConfig load() {
        Path file = path();
        AnchorChargeConfig config = new AnchorChargeConfig();
        try {
            if (Files.exists(file)) {
                AnchorChargeConfig read = GSON.fromJson(Files.readString(file), AnchorChargeConfig.class);
                if (read != null) config = read;
            }
            config.stepDelayTicks = Math.max(0, config.stepDelayTicks);
            config.bowAutoReleaseTicks = Math.max(0, config.bowAutoReleaseTicks);
            Files.writeString(file, GSON.toJson(config));
        } catch (IOException | RuntimeException e) {
            System.err.println("[AnchorCharge] Could not read/write config, using defaults: " + e);
        }
        return config;
    }
}
