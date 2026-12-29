<p align="center">
  <img src="docs/img/showcase/banner.png" alt="Atmosphera: sky and air for Minecraft Forge 1.20.1" width="100%">
</p>

<p align="center">
  <a href="https://github.com/SolarBiscuit/AtmospheraLib"><img src="docs/img/family/requires-atmospheralib.png" width="220" alt="Requires AtmospheraLib"></a>
</p>

<p align="center">
  <a href="https://github.com/SolarBiscuit/Atmosphera"><img src="docs/img/family/atmosphera.png" width="108" alt="Atmosphera: sky"></a>
  <a href="https://github.com/SolarBiscuit/Lumis"><img src="docs/img/family/lumis.png" width="108" alt="Lumis: light"></a>
  <a href="https://github.com/SolarBiscuit/Torrente"><img src="docs/img/family/torrente.png" width="108" alt="Torrente: water"></a>
  <a href="https://github.com/SolarBiscuit/Gale"><img src="docs/img/family/gale.png" width="108" alt="Gale: wind"></a>
  <a href="https://github.com/SolarBiscuit/Stratos"><img src="docs/img/family/stratos.png" width="108" alt="Stratos: weather"></a>
  <a href="https://github.com/SolarBiscuit/AtmospheraLib"><img src="docs/img/family/atmospheralib.png" width="108" alt="AtmospheraLib: the shared library"></a>
</p>

# Atmosphera

Sky, clouds and air for the [Atmosphera](https://github.com/SolarBiscuit/Atmosphera) suite on Minecraft Forge 1.20.1: a
physically based sky with sunsets, eight night skies in blue, violet, purple, red and teal, nebulae, auroras, blood moons,
halos and rainbows, clouds with real depth, biome fog and distant haze. It needs **no shaderpack**, and it is
**compatible with shaderpacks** when you use one.

**Current version: 0.25.12.** The jar is 20 MB: the pictures are sized for a 4K screen (night skies 4096 pixels,
nebulae and the moon map 2048).

<p align="center">
  <img src="docs/img/showcase/sky-tour.gif" alt="Animated tour of the sky with each sight named in the corner: sun dogs, halo, rainbow, sunset, noctilucent clouds, aurora, Aurora Australis, a nebula and a blood moon" width="100%">
</p>

> **Client-only.** Never required on a server, never blocks joining one.

## Works with shaderpacks
Atmosphera runs next to [Visus](https://github.com/SolarBiscuit/Visus) or Oculus and any shaderpack, and there is nothing to set up:
- **No pack:** Atmosphera draws the sky, the clouds and the air.
- **A pack is on:** the pack draws its own sky, sun and clouds, so Atmosphera's step aside instead of drawing over them.
- **The pack is off again:** Atmosphera's sky and clouds come straight back, without a restart.

Checked in the game with Complementary Unbound and Photon. The sights shown on this page are Atmosphera's own, so they show while no
pack is on. `/atmosphera status` says what is resting and why.

## Features

### Night skies that change
<p align="center">
  <img src="docs/img/showcase/night-timelapse.gif" alt="Animated timelapse with a day counter: every few weeks the night sky over the same village changes, from electric blue to red, violet, purple, teal and gray" width="100%">
</p>

*The same place over about 150 days. Which sky you get, and for how long, varies: each stays 14 to 28 nights, then another takes over.*

- **Eight skies grown from real photographs,** from deep blue to violet, purple, ember red, teal and silver. Each fills the whole sky:
  the Milky Way or bright clouds on one side, softer color and glow all around.
- **Everyone on a server sees the same one.** Like one best? "Night sky style" keeps it. Resource packs can replace the pictures.
- **Stars** twinkle and turn with the night, with options for their amount, brightness, twinkle and speed.

<p align="center">
  <img src="docs/img/showcase/night-skies.jpg" alt="The eight night skies side by side: ember, violet core, amethyst, electric blue, arch, teal dusk, frosted space and linealis" width="100%">
</p>

### Sky events
Every player on a server sees the same events on the same night. Each has a switch, and many a chance of their own.

<p align="center">
  <img src="docs/img/showcase/blood-moon.gif" alt="Animated: the Earth's shadow creeps over the full moon until it glows copper red, with a close-up of the moon in the corner" width="100%">
</p>

| Sight | When | How often |
|---|---|---|
| Blood moon | full moon, around midnight | 1 in 100 full moons |
| Nebulae | dark, clear nights | 1 night in 5, up to three at once |
| Aurora | dark nights in snowy biomes and high up; elsewhere only in the strongest storms | rises and falls over several days |
| Aurora Australis | dark nights in icy biomes, low in the south | 1 night in 25 |
| Meteor shower | dark, clear nights | about 1 night in 12 |
| Noctilucent clouds | deep twilight in snowy biomes | about 1 twilight in 12 |
| Zodiacal light | dark, clear nights | 1 night in 4 |
| Light pillars | cold, clear nights in snowy biomes | 1 night in 10 |
| Halo | clear days | about 1 day in 7 |
| Sun dogs | a low sun on clear days | 1 day in 100 |
| Circumzenithal arc | a low sun on clear days | 1 day in 20 |
| Green flash | the last sliver of the sun | 1 sunset in 10 |
| Rainbow, moonbow | when a shower ends, opposite a low sun or a bright moon | 1 shower in 40 |
| Fogbow | dawn mist | about 1 morning in 16 |

- **Nebulae** are 8 telescope images from ESA/Hubble and ESA/Webb (CC BY 4.0). They light the night, show in water and, with
  Lumis, tint the night's sky light. Resource packs can add images in `assets/<namespace>/textures/nebula/` (JPEG or PNG).
  Credits: `THIRD_PARTY_NOTICES.md` (in the jar, and in `src/main/resources/`).
- **Do not want to wait?** `/atmosphera skyeffect <name> on` shows one now, `/atmosphera skyeffect list` names them all, and
  `/atmosphera skyeffect nebula on <n> [count]` picks nebula image n.

### Sky and clouds
<p align="center">
  <img src="docs/img/showcase/sunset-clouds.gif" alt="Animated: the sun sets behind low islands while the clouds turn gold and then red" width="100%">
</p>

- **Light scattering** as in real air: blue at noon, true sunsets and twilight, the Earth's shadow, airglow.
- **A real sun:** white-hot, with light round it that turns gold as it sinks. Lumis's "Sun style" also offers a golden sun, the
  resource pack's own and a plain disc.
- **Moon:** NASA's Lunar Reconnaissance Orbiter map of the near side on a sphere, with phases and earthshine. "Resource pack
  moon" is on by default and shows the pack's moon; turn it off for this one.
- **Clouds** with depth, light and shade in place of vanilla's: heaped fair-weather clouds you can fly through, a gray cover in rain.
  They throw drifting shadows (with Lumis), mirror in water (with Torrente) and light up with lightning. Turn them off under
  Atmosphera > Clouds and vanilla's come back, or none, as you choose.
- **In water:** Torrente's water reflects this sky.

### Air
- **Biome fog** color and distance from data files in `assets/atmosphera/air` (resource packs can replace them).
- **Weather fog**, and mist at dawn over water and wet ground.
- **Distant haze** over terrain and LODs that thins out with a longer view, and a percentage for each kind of weather fog.
- **Sandstorm air** in deserts and badlands and whiteout in blizzards, in step with Stratos's weather.
- It defers to Atmospherics while that is installed.

*The pictures were taken in the game with the whole family installed. In the night pictures and the daytime sights the clouds are switched off,
and most of the rare sights were called up with the command above; the blood moon, the nebula and the timelapse are what those days show by
themselves.*

## Settings
- Options are on the "Atmosphera" page in Video Settings (with Xenon or Embeddium), and in
  `config/Atmosphera/atmosphera-client.toml`. Settings are grouped in dropdowns (closed by default, and remembered).
  Without Xenon or Embeddium, the library's own settings screen (the "Atmosphera..." button in Video Settings, or Config
  in the Mods list) shows the same groups.
- `/atmosphera reload` re-reads the settings; `/atmosphera reload shaders` (and the "Reload Atmosphera" key) also
  rebuilds Atmosphera's shaders.

## Requirements
- Minecraft **1.20.1** with Forge **47.x**
- [AtmospheraLib](https://github.com/SolarBiscuit/AtmospheraLib) **0.23.6** or newer
- An Embeddium-based terrain renderer (developed and tested with Xenon 0.3.31)
- Optional: Torrente (reflections), Lumis (cloud shadows, nebula light, sun style), Stratos (weather kinds, sandstorms and
  blizzards)
- Under Fabulous graphics the clouds, the distant haze and rainbows are off.

## License
**LGPL-3.0-only.** Copyright (C) 2026 SolarBiscuit. You may use, change and share it, also in modpacks. If you distribute a changed
version, its source has to stay open under the same license, with credit to SolarBiscuit and a link to this page. See
[`LICENSE`](LICENSE), [`LICENSE.GPL-3.0`](LICENSE.GPL-3.0) and [`NOTICE`](NOTICE).

The night sky photographs, telescope images and moon map are not covered by the LGPL: their terms and credits are in
[`THIRD_PARTY_NOTICES.md`](src/main/resources/THIRD_PARTY_NOTICES.md). AtmospheraLib, which Atmosphera needs, is a separate mod under
GPL-3.0-only.

The Atmosphera sky mod is an independent project, not affiliated with Mojang Studios, Microsoft, Minecraft Forge, or the authors of any
mod, resource pack or shaderpack it works with.
