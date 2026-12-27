# Third-party material in Atmosphera

## Nebula images (`assets/atmosphera/textures/nebula/`)

The nebulae in Atmosphera's night sky are real telescope images from ESA/Hubble and ESA/Webb, used under the
[Creative Commons Attribution 4.0 International licence](https://creativecommons.org/licenses/by/4.0/) (CC BY 4.0).
They are not covered by Atmosphera's own licence. ESA, NASA, CSA and STScI do not endorse Atmosphera.

Changes made for Atmosphera: each image was re-saved as a JPEG (quality 95) with its darkest 1.5% set to black (a black-point
change, so the sky shows through); in the game it is drawn on the night sky, turned, with its edges faded.

| File | Image | Credit | Source |
|---|---|---|---|
| `01_lagoon.jpg` | Hubble's 28th birthday picture: The Lagoon Nebula (heic1808a) | NASA, ESA, STScI | https://esahubble.org/images/heic1808a/ |
| `02_pillars_of_creation.jpg` | New view of the Pillars of Creation, visible (heic1501a) | NASA, ESA/Hubble and the Hubble Heritage Team | https://esahubble.org/images/heic1501a/ |
| `03_orion.jpg` | Hubble's sharpest view of the Orion Nebula (heic0601a) | NASA, ESA, M. Robberto (Space Telescope Science Institute/ESA) and the Hubble Space Telescope Orion Treasury Project Team | https://esahubble.org/images/heic0601a/ |
| `04_crab.jpg` | Most detailed image of the Crab Nebula (heic0515a) | NASA, ESA and Allison Loll/Jeff Hester (Arizona State University). Acknowledgement: Davide De Martin (ESA/Hubble) | https://esahubble.org/images/heic0515a/ |
| `05_omega.jpg` | A perfect storm of turbulent gases, Messier 17 (heic0305a) | European Space Agency, NASA, and J. Hester (Arizona State University) | https://esahubble.org/images/heic0305a/ |
| `06_cosmic_cliffs.jpg` | NIRCam Image of the "Cosmic Cliffs" in Carina (weic2205a) | NASA, ESA, CSA, and STScI | https://esawebb.org/images/weic2205a/ |
| `07_carina.jpg` | Star birth in the extreme, the Carina Nebula (heic0707a) | NASA, ESA, N. Smith (University of California, Berkeley), and The Hubble Heritage Team (STScI/AURA) | https://esahubble.org/images/heic0707a/ |
| `08_southern_ring.jpg` | Southern Ring Nebula's Spokes, NIRCam and MIRI composite (southernring3) | NASA, ESA, CSA, STScI, O. De Marco (Macquarie University), J. DePasquale (STScI) | https://esawebb.org/images/southernring3/ |

Usage terms: https://esahubble.org/copyright/ and https://esawebb.org/copyright/.

Resource packs can add their own images to `assets/<namespace>/textures/nebula/` (JPEG or PNG, any shape); their
credits are the pack's to give.

## Moon map (0.12.0)
`assets/atmosphera/textures/moon/near_side.jpg`: the near side (longitude -90 to +90 degrees) of the Lunar Reconnaissance Orbiter colour map "lroc_color_poles_8k.tif" from the CGI Moon Kit, converted to greyscale. Credit: NASA's Scientific Visualization Studio (visualizer Ernie Wright, scientist Noah Petro), https://svs.gsfc.nasa.gov/4720/, from data of the LRO camera and laser altimeter teams. NASA imagery is generally not subject to copyright in the United States; see NASA's media usage guidelines.

## Night sky photographs (0.14.0)
`assets/atmosphera/textures/night/*.jpg`: cropped (ground and trees removed), resized and, since 0.24.7, extended by a script to a picture of the whole sky (the added parts are made from the same photograph's colors, glow and small stars; meteors and trails were painted over) from photographs supplied by the mod's author, who confirmed the right to use them (2026-11-12). Unsplash photographs (Unsplash License): violet_core by Andy Holmes, amethyst by Ferenc Horvath, teal_dusk by Gantavya Bhatt, electric_blue by Joshua Woroniecki, arch by Nathan Anderson, ember by Zoltan Tasi. silver_river and frost: photographs supplied by the author (source files diirn1czb97e1.jpeg and hls2clq8o8701.jpg). Prepared by grow_nightsky.py (up to 0.24.3: prep_nightsky.py).
