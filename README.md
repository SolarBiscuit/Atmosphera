<p align="center">
  <img src="docs/img/showcase/banner.png" alt="Atmosphera: sky and air for Minecraft Forge 1.20.1" width="100%">
</p>

# Atmosphera

Sky and air for the [Atmosphera](https://github.com/SolarBiscuit/Atmosphera) suite on Minecraft Forge 1.20.1: a
physically based sky with sunsets, stars, night photos, nebulae, auroras, halos and rainbows, biome fog and distant
haze, **without a shaderpack**.

**Current version: 0.24.7.** The jar is 20 MB: the pictures are sized for a 4K screen (night skies 4096 pixels,
nebulae and the moon map 2048).

> **Client-only.** Never required on a server, never blocks joining one. Off while a shaderpack is active (packs draw
> their own sky). Under Fabulous graphics the distant haze and rainbows are off.

Atmosphera draws its own clouds in place of vanilla's: heaped fair-weather clouds with depth, light and shade, and a gray cover
in rain. Turn them off under Atmosphera > Clouds and vanilla's clouds come back, or none, as you choose. Rain hides the sun, the
stars, the moon and the nebulae.

## Features

### Sky
- **Its own sky:** light scattering, sunsets and twilight, the sun and moon, stars with twinkle, the Milky Way and
  airglow. Stars have separate amount, brightness, twinkle and speed options.
- **A real sun:** white-hot, with light round it that turns gold as it sinks. Lumis's "Sun style" also offers a golden sun, the
  resource pack's own and a plain disc.
- **Moon:** NASA's Lunar Reconnaissance Orbiter map of the near side on a sphere, with Lommel-Seeliger shading and
  earthshine.
- **Night skies:** eight styles grown from real photographs (violet, blue, teal, ember and more) that fill the whole sky: the
  Milky Way or bright clouds on one side, softer color and glow all around. A style lasts about 21 nights. Resource packs can
  replace the pictures.
- **In water:** Torrente's water reflects this sky.

### Sky events
Every player on a server sees the same events on the same night. The settings have switches for them.
- **Optics:** halos, sun dogs, the circumzenithal arc, the green flash, light pillars, and a rare rainbow after rain,
  moonbow and fogbow.
- **Night:** auroras, Aurora Australis (a very rare band over icy biomes), noctilucent clouds, zodiacal light, meteor
  showers and blood moons.
- **Nebulae:** 8 telescope images from ESA/Hubble and ESA/Webb (CC BY 4.0), up to three on one night. They light the
  night, show in water and, with Lumis, tint the night's sky light. Resource packs can add images in
  `assets/<namespace>/textures/nebula/` (JPEG or PNG). Credits: `THIRD_PARTY_NOTICES.md` (in the jar, and in
  `src/main/resources/`).

### Air
- **Biome fog** color and distance from data files in `assets/atmosphera/air` (resource packs can replace them).
- **Weather fog**, and mist at dawn over water and wet ground.
- **Distant haze** over terrain and LODs that thins out with a longer view, and a percentage for each kind of weather fog.
- **Sandstorm air** in deserts and badlands, in step with Stratos's sandstorms.
- It defers to Atmospherics while that is installed.

## Settings
- Options are on the "Atmosphera" page in Video Settings (with Xenon or Embeddium), and in
  `config/Atmosphera/atmosphera-client.toml`. Settings are grouped in dropdowns (closed by default, and remembered).
  Without Xenon or Embeddium, the library's own settings screen (the "Atmosphera..." button in Video Settings, or Config
  in the Mods list) shows the same groups.
- `/atmosphera reload` re-reads the settings; `/atmosphera reload shaders` (and the "Reload Atmosphera" key) also
  rebuilds Atmosphera's shaders.
- `/atmosphera skyeffect nebula on <n> [count]` shows nebula image n.

## Requirements
- Minecraft **1.20.1** with Forge **47.x**
- [AtmospheraLib](https://github.com/SolarBiscuit/AtmospheraLib) **0.23.1** or newer
- An Embeddium-based terrain renderer (developed and tested with Xenon 0.3.31)
- Optional: Torrente (reflections), Lumis (nebula light, sun style), Stratos (weather kinds and sandstorms)

## License
**All Rights Reserved.** Copyright (C) 2026 SolarBiscuit. The source is public so it can be read. Unmodified jars may be
included in modpacks with credit; everything else needs permission. See [`LICENSE`](LICENSE). The Atmosphera sky mod needs
AtmospheraLib, which is a separate GPL-3.0 work.

The Atmosphera sky mod is an independent project, not affiliated with Mojang Studios, Microsoft, Minecraft Forge, or the authors of any
mod, resource pack or shaderpack it works with.
