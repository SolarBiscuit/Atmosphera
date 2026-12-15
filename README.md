<p align="center">
  <img src="https://raw.githubusercontent.com/SolarBiscuit/Atmosphera/main/docs/logo/atmosphera-icon.svg" width="160" alt="Atmosphera">
</p>

# Atmosphera

Sky and air for the [Atmosphera](https://github.com/SolarBiscuit/Atmosphera) suite on Minecraft Forge 1.20.1: a
physically based sky with sunsets, stars, night photos, nebulae, auroras, halos and rainbows, biome fog and distant
haze, **without a shaderpack**.

**Current version: 0.18.2** (needs AtmospheraLib 0.17.2 or newer). Since 0.18.1 the jar is 19 MB: the pictures are
sized for a 4K screen (night photos up to 4096 pixels, the purple ones full size, nebulae and the moon map 2048).

> **Client-only.** Never required on a server, never blocks joining one. Off while a shaderpack is active (packs draw
> their own sky) and under Fabulous graphics.

## Clouds removed (0.18.0)
Atmosphera draws no clouds since 0.18.0: vanilla's clouds are back, or those of any cloud mod you have. Its own
volumetric clouds (0.1.0 to 0.17.20, below for the record) are kept in `LegacyCode/Atmosphera/0.17.20-clouds/` in the
Atmosphera repository. Rain now hides the sun, the stars, the moon and the nebulae, as the cloud deck did.

## What it did (0.1.0, removed in 0.18.0)
- **Three cloud decks.** A volumetric low deck of fair-weather cumulus; thin altocumulus above it; high, wispy cirrus
  that the faster wind aloft drags sideways.
- **Weather.** Rain turns the sky into a low grey sheet, thunder builds towering storm clouds, dry biomes have fewer
  clouds and cold ones flatter ones. Clouds drift with the shared wind (Gale's, when installed).
- **Light.** A silver lining towards the sun, dark storm bases, clouds glowing after sunset, moonlight at night, haze
  with distance, and a curved layer that sinks to the horizon.
- **Distant terrain.** NeoVoxy and Voxy LODs hide the clouds behind them; Distant Horizons too (not yet tested in
  game).
- **Works with Lumis.** Lumis draws no clear-sky light rays or lens flare through Atmosphera's clouds.
- **One look, three costs (0.17.1).** The clouds have a single realistic style; a resource pack can replace it
  (`assets/atmosphera/styles/atmosphera.json`). MEDIUM and HIGH draw the same clouds as LOW, sharper (see "Cost").
  The SOFT and BLOCKY styles were removed in 0.17.1.

## Added in 0.17.5 to 0.17.13 (clouds removed in 0.18.0)
- **A new cloud look.** Rounder billows, more variety from cloud to cloud, and more depth in the light.
- **Far cheaper MEDIUM and HIGH.** They draw one pixel in four each frame and rebuild the rest from the frames before
  ("Quarter march" in Advanced; off draws every pixel every frame).
- **A switch for every cloud type** in Cloud layers: Cumulus, Stratocumulus, Stratus, Nimbostratus, Cumulonimbus,
  Altocumulus, Cirrus and Cirrocumulus. With Nimbostratus off, rain falls from whatever other clouds are on.
- **Cirrocumulus.** A real mackerel sky: packed cloudlets of mixed sizes in broken ripples, lit on the sun side.
- **Fixed:** patches of high cloud no longer jump as you travel or as they drift.

## Added in 0.17.2 to 0.17.4 (clouds removed in 0.18.0; the halo and night photo stay)
- **Steady clouds under the weather field.** With Stratos, clouds no longer swell and shrink back every few seconds
  (the cloud streets' rows slid with every small turn of the wind, and the towers' lean followed every gust). Clouds
  grow for about 10 minutes and fade for 10, and change shape only a little as they do.
- **Cumulus switch.** "Cumulus" in Cloud layers turns the heaped low clouds off; rain decks, stratus and storm clouds
  still form with the weather.
- **Halo.** A faint ring about 19 degrees round the sun on some days with cirrus, never round the moon.
- **Night photo.** The night-sky style's photograph stands still in the sky, upright, larger (1.55 times its angle)
  and sharper (up to 6144 px; "Night sky detail" ULTRA, about 90 MB of video memory, HIGH 4096 for smaller GPUs).

## Added in 0.4.0 to 0.6.0
Released together as 0.6.0; 0.6.1 fixes an AMD driver crash and 0.6.2-0.6.3 have the audit fixes. Every feature has its own
switch and is on by default. Since 0.18.0 the mirror shows the sky alone, and the storm features are gone with the clouds.
- **Mirror:** clouds and the sky in water. Atmosphera keeps a small map of the whole sky (128x64) and Torrente's water
  reflects it (sunsets, twilight, clouds).
- **Storm:**
  - anvils, mammatus pouches and shelf clouds on thunder storms;
  - rain shafts and virga under raining clouds;
  - lightning inside the clouds, the same flashes for every player on a server;
  - regional clouds: fewer over deserts, flatter over snow, gathered on windward slopes and clear on lee sides.
- **Air:**
  - biome fog colour and distance from data files in `assets/atmosphera/air` (resource packs can replace them);
  - weather fog, and mist at dawn over water and wet ground;
  - a distant haze over terrain and LODs;
  - it defers to Atmospherics while that is installed.
- **Stars:** a "Star amount" option (0-300%) beside "Star brightness". Since 0.12.0, 100% is what 30% was before; older settings are rescaled.
- **Reload in game:** `/atmosphera reload` re-reads the settings; `/atmosphera reload shaders` (and the "Reload
  Atmosphera" key) also rebuilds Atmosphera's shaders.
- **Option sections** in `atmosphera-client.toml`: "storm" (storm clouds, rain shafts, lightning, regional clouds) and
  "air" (biome fog, haze, weather fog, dawn mist).

## Nebulae (0.9.0)
- **Real images.** Nebulae are 8 telescope images from ESA/Hubble and ESA/Webb (CC BY 4.0), one per nebula night. Each
  is 18 to 72 degrees across (most about 34).
- **They light the night.** A glow in the sky round the nebula, a reflection in water and, with Lumis, a tint and lift
  of the night's sky light, strongest at new moon.
- **Resource packs** can add images in `assets/<namespace>/textures/nebula/` (JPEG or PNG).
- **High, nearly still, up to three (0.10.0).**
  - They stand high in the sky: 35 to 80 degrees up at midnight, faded in above 25 degrees.
  - They stay nearly still against the land through the night (their frame turns at a tenth of the stars' rate).
  - Up to three can show on one night: a second on about 30% of nebula nights, a third on 10%. The option "Nebula
    count" sets the most.
- **Stars (0.10.0):** the options "Star twinkle" and "Twinkle speed" set how much and how fast stars twinkle.
- **Command:** `/atmosphera skyeffect nebula on <n> [count]` shows image n, and count nebulae.
- **Credits:** see `THIRD_PARTY_NOTICES.md` (in the jar, and in `src/main/resources/`).

## Golden hour (0.12.0)
- **Moon:** NASA's Lunar Reconnaissance Orbiter map of the near side on a sphere, with Lommel-Seeliger shading and
  earthshine. The option "Moon detail" sets the map size (LOW 1024; HIGH and MEDIUM 2048, the map's size since 0.18.1).
- **Sunrise and sunset:** cloud light comes from the sky model's transmittance at each deck's height, and clouds no
  longer burn white towards the sun.
- **Aurora Australis:** a very rare band of pink, red and violet light over the southern horizon in icy biomes on dark,
  clear nights (option "Aurora Australis" and its chance).
- **With Stratos 0.4.0:** sandstorm air in deserts and badlands, and clouds by kind of rain.
- The resource pack's sun and moon are on by default for new settings.

## Cost of the old clouds (removed in 0.18.0)
One post pass at a fraction of the screen's resolution, smoothed over frames. Every tier drew the same clouds;
the higher tiers were sharper. On an NVIDIA RTX 2080 Ti at 1280x720, LOW took 0.29-0.40 ms (2026-12-14).

| Quality | Resolution | March steps | Cloud GPU time, 0.17.5 | Cloud GPU time, 0.17.12 |
|---|---|---|---|---|
| LOW (default) | 1/2 (up to 720 lines), temporal | 18 | 0.50 ms | 0.50 ms |
| MEDIUM | full (up to 1440 lines), a quarter of the pixels per frame | 18 | 1.64 ms | 0.77 ms |
| HIGH | full (up to 1440 lines), a quarter of the pixels per frame | 36 | 2.62 ms | 1.08 ms |

Fair weather at noon, 2560x1440, on one AMD GPU (the only hardware tested so far). 0.17.5 was measured on 2026-12-11;
0.17.12 on 2026-12-12 in another batch (HIGH: median of three runs, MEDIUM: one run). LOW was measured on 0.17.10; its
drawing has not changed since, apart from the cirrocumulus. The cloud time includes the march, the rebuild and the
composite.

## Install
1. Forge 1.20.1 (47.x) and [AtmospheraLib](https://github.com/SolarBiscuit/AtmospheraLib) 0.17.0 or newer.
2. Put the Atmosphera jar in `mods/`.
3. Options are on the "Atmosphera" page in Video Settings (with Xenon or Embeddium), and in
   `config/Atmosphera/atmosphera-client.toml`.
   Settings are grouped in dropdowns (closed by default, and remembered). Without Xenon or Embeddium, the library's own settings screen (the "Atmosphera..." button in Video Settings, or Config in the Mods list) shows the same groups.

## Roadmap
| Release | Theme |
|---|---|
| 0.1.0 "Deck" | Clouds (removed in 0.18.0) |
| 0.2.0 "Shade" | Cloud shadows on the ground and light beams through cloud breaks (with Lumis) (built) |
| 0.3.0 "Firmament" | Atmosphera's own sky: scattering, sun and moon, stars, twilight (built) |
| 0.4.0 "Mirror" | Clouds in Torrente's water reflections (built) |
| 0.5.0 "Storm" | Anvils, rain shafts, lightning inside clouds, clouds on mountains (built) |
| 0.6.0 "Air" | Biome fog and haze (built; 0.4.0 to 0.6.0 released together as 0.6.x, last 0.6.3) |
| 0.7.0 "Optics" | Halos, sun dogs, rainbows, the green flash |
| 0.8.0 "Night" | Aurora, Aurora Australis (0.12.0), noctilucent clouds, meteors |
| 0.18.0 "Open sky" | Custom clouds removed (built) |

Details: `docs/roadmaps/ATMOSPHERA-MOD-ROADMAP.md` and `docs/Atmosphera/ATMOSPHERA-MOD-DESIGN.md` in the Atmosphera repository.

## Licence
**All Rights Reserved.** Copyright (C) 2026 SolarBiscuit. The source is public so it can be read. Unmodified jars may be
included in modpacks with credit; everything else needs permission. See [`LICENSE`](LICENSE). The Atmosphera sky mod needs
AtmospheraLib, which is a separate GPL-3.0 work.

The Atmosphera sky mod is an independent project, not affiliated with Mojang Studios, Microsoft, Minecraft Forge, or the authors of any
mod, resource pack or shaderpack it works with.
