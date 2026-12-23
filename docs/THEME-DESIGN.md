# Android Themes and Colors

**Colors** changes existing palette choices. **Themes** changes surface material, panel geometry and control/launcher icon treatment, and preserves the active color selection. The default **Classic** uses the familiar Lyra controls; previously saved color IDs still work.

The supplied references are numbered in original attachment order:

| Ref. | Role in Lyra | Adaptation |
| --- | --- | --- |
| 1 | Layout reference; optional **Botanical Gloss** | Icon-led settings entry points; soft layered cards and leaf-like edge marks. The botanical color scheme is not forced. |
| 2 | **Chrome** | Raised silver-widget styling translated into beveled light and dark edges, layered controls and a chrome-framed Lyra mark. |
| 3 | **Ink** | The restrained illustrated game reference becomes paper-like panels, crisp irregular-edge accents, serif headings and ink-weight icons. No game artwork is included. |
| 4 | **Futuristic / System OS** | Angular geometry, technical headings, squared edges and instrument-like control glyphs. It uses the selected palette rather than hard-coding orange and teal. |
| 5 | **Liquid Glass** | Rounded translucent surfaces, a highlight layer, softer glyphs and a vitreous launcher mark. This is simulated translucency, not live optical refraction. |
| 6 | **Workflows** | Dashboard rails, compact rectangular panels, and precise line icons. Lyra retains its own navigation and features instead of copying the dashboard's contents. |
| 7 | **Wallpaper Overlay** | Translucent panels sit above the selected wallpaper/backdrop. A fresh Android configuration defaults to the phone wallpaper for this theme; explicitly selected backdrop settings are respected. The original screenshot's illustration is not shipped. |
| 8–9 | Outside the requested theme range | Not implemented as separate themes. |

Additional references for execution: [Apple Icon Composer](https://developer.apple.com/icon-composer/) and [Apple's app-icon material design presentation](https://developer.apple.com/videos/play/wwdc2025/220/) informed Glossy's bright edges and layered translucency. [Streamline's Sharp design study](https://www.streamlinehq.com/discover/sharp) informed Futuristic's square strokes and sharp cuts. Lyra's vector paths are original. Glossy and Futuristic each have a distinct control alphabet; the other themes use a matching alphabet with their own framing, weight, spacing or edge details. The Android vectors are generated from shared semantic icon definitions. Windows keeps its original QML style.

To regenerate or verify the vectors from the repository root:

```sh
python tests/generate_theme_icons.py
python tests/generate_theme_icons.py --check
```
