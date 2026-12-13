# Nextbot Loader

A **Source / Garry's Mod-style Nextbot** mod for **Minecraft (Fabric)** with custom sprite & audio loading, Garry's Mod Workshop `.gma`/`.vtf` importing, shortest-path chasing, 3D player ragdolls, and Half-Life 2 flatline death effects.

https://github.com/user-attachments/assets/10077670-309a-48bf-801f-ef7f3fbb2960<!-- Drag & drop your demo .mp4 directly into the GitHub README editor to embed the video player here! -->

## Features

- **In-Game Nextbot Menu** — Open with **`N`** by default (rebindable in *Options → Controls → Key Binds → Nextbot Loader*).
- **Built-in Nextbot** — Includes **Obunga** out of the box (customizable and resettable anytime).
- **Custom Nextbots** — Add your own via file picker or drag-and-drop:
  - **Sprites:** `.png`, `.jpg`, `.gif` (animated), `.mp4` (animated), `.vtf`
  - **Audio:** `.mp3`, `.ogg`, `.wav` (pure Java decoders bundled via Jar-in-Jar; additional formats supported if `ffmpeg` is in `PATH`)
  - Configurable speed, jump strength, size, sound volume/range, and instant-kill toggle.
- **Garry's Mod Workshop Importer (2D Sprites)** — Auto-detects Steam Workshop (`content/4000`) and `garrysmod/addons` folders, unpacks `.gma` archives and `.vtf` textures (including animated multi-frame VTFs), filters out 3D-model nextbots, and caches scan results with live search.
- **Batch & Random Spawning** — Spawn `×1`, `×3`, `×5`, or a custom count (up to `50` at once) of any Nextbot or random Nextbots from your library, plus favorites (`★`) and live search.
- **Smart Chasing & Source Physics** — Hybrid shortest-path navigation, Source-style bhop/drift movement, door opening with a consistent door-friendly hitbox, camera-facing sprites, and full invulnerability.
- **Source Death & Horror Effects** — Articulated 3D player ragdolls, Source death camera roll, Half-Life 2 flatline sound, live ECG cardiogram monitor & accelerating pulse beeps, and escalating proximity camera shake + VHS glitch vignette when a Nextbot closes in.
- **Localization** — English (`en_us`) and Russian (`ru_ru`) built in; easily extendable via standard Minecraft `lang/*.json` files.

## Commands & Controls

| Action | Default |
| --- | --- |
| Open Nextbot Loader menu | `N` (configurable in Controls) |
| Remove all spawned nextbots | `/nextbot clear` |

## Requirements

- **Mod Loader:** Fabric Loader
- **Dependencies:** [Fabric API](https://modrinth.com/mod/fabric-api) (matching your Minecraft version)

## Building from Source

```bash
./gradlew build
```

The compiled mod JAR will be output to `build/libs/`.

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.
