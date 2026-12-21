# WSE2 Android (`radfed6-bit/openwse2-mali`)

**Play Mount & Blade: Warband with WSE2 on your Android phone — including ARM Mali devices,
online multiplayer, and Napoleonic Wars DLC.**

This repository is the [`radfed6-bit/openwse2-mali`](https://github.com/radfed6-bit/openwse2-mali) fork of
[WSE2 Android (`dariusaTUFFjr/openwse2`)](https://github.com/dariusaTUFFjr/openwse2). It runs your
own 64-bit Windows copy of Warband with WSE2 (Warband Script Enhancer 2) natively on Android via
ahead-of-time x86-64-to-ARM64 translation, Vulkan rendering, and AAudio, and extends upstream with
ARM Mali & 4 GB RAM optimizations, online multiplayer networking, and dedicated Napoleonic Wars
support.

> You need your own copy of Mount & Blade: Warband with WSE2 (and any DLC/mods you want to play).
> The app contains no game files, and it is not made by or affiliated with TaleWorlds Entertainment.

## What's added in this fork

### ARM Mali & low-RAM (4 GB) device support
- **System Mali Vulkan path:** full support for Mali GPUs without desktop BC texture compression,
  AHB import, foreign queue transfers, or external semaphore FDs (developed and tested on a
  **Samsung Galaxy A07 4G** — MediaTek Helio G99, ARM Mali-G57 MC2, Vulkan 1.1, 4 GB RAM,
  Android 15).
- **Low-memory Mali/Vulkan profile:** automatically activates on devices with `<= 4800 MiB` RAM
  to cap texture resolution and keep graphics allocations within budget.
- **Faster low-RAM on-device AOT translation:** uses a fast-cold GlobalISel / hot `-O1` pipeline
  across 3 workers with 64 KiB batches, proper big.LITTLE core detection (including Helio G99
  topology), and a zero-CPU loading progress bar so 4 GB phones translate cleanly without OOM or UI
  stutter.

### Online multiplayer networking
- **Winsock2, WinHTTP & UDP transport:** POSIX-backed networking with Android cleartext HTTP
  support and a POSIX HTTP/1.1 fallback so WSE2's master server list
  (`warbandmain.taleworlds.com`) and HTTP FastDL downloads work on Android 10–15.
- **CD-key manager in Settings:** store your own Warband and Napoleonic Wars serial keys locally
  on the device for online servers (`WarbandKeysStore`).
- **Multiplayer HUD:** quick access to All Chat (`T`), Team Chat (`Y`), and Scoreboard (`Tab`).

### Napoleonic Wars DLC support
- **Rendering & shaders:** added Shader Model 2 `EXPP`, `LOGP`, `LIT`, and `DST` support, PostFX
  root `#include` fallback, and a clean-room TGA/BMP texture decoder (fixing solid white fallback
  rectangles such as `chr_win_shadow.tga` on the profile screen).
- **Dedicated Napoleonic Wars touch & controller layout** (auto-detected when launching the
  `Napoleonic Wars` module, and customizable in the Touch Controls Editor):
  - **Direct Battle HUD buttons:** **Cheer (`C`)**, **Bayonet / Weapon Mode (`X`)** with gold
    active indicator in melee mode, **Kick (`E`)**, **Crouch (`Z`)** single-tap toggle,
    **Walk (`Shift`)**, **All Chat (`T`)**, and **Team Chat (`Y`)**.
  - **Expandable `NW` drawer:** **Surrender (`P`)**, **Salute (`V`)**, **Volley (`F4`)**,
    **Officer Chat (`O`)**, **Action B (`B`)**, and a 4-way **Artillery / Ship Helm Cross D-Pad**
    (`↑ ↓ ← →`).
  - **Commander Battle orders & radial wheels:** full **`F1`–`F6`** Orders sub-pad plus
    NW-adapted **Orders** (`Charge`, `Follow`, `Hold`, `Volley`, `Hold Fire`, `Fire at Will`) and
    **Weapon** (`Bayonet`, `Kick`, `Drop`, `Sheath`) radial wheels.

### Fork-native updates
- The built-in launcher update checker queries
  [`radfed6-bit/openwse2-mali` Releases](https://github.com/radfed6-bit/openwse2-mali/releases) rather than
  upstream.

## What it is

Warband was made for Windows PCs. Its only official ARM port was built for the NVIDIA Shield on top
of original Warband without WSE2, so heavy mods simply crash. Traditional Windows emulators imitate
a PC at runtime and lose significant performance.

WSE2 Android takes a different approach: before you play, it **translates the game's own x86-64
program into ARM64 code your phone's processor runs directly**, once (either on a Windows PC in
about 15 minutes, or directly on the phone). After that, the game runs natively on Android:
- game logic, AI, and scripts run as translated ARM64 code;
- Direct3D 9 graphics go straight to the phone's GPU through Vulkan;
- sound goes to Android's AAudio system.

Nothing is emulated while you play. Mods behave as they do on Windows, and save files are the game's
own files so you can move them between PC and phone.

## Features on phones

**Same as Windows:**
- campaign, battles, multiplayer, scripts, AI, and save files;
- mods and DLC in `Modules/` load directly from your Warband folder;
- rendering targets Windows visual fidelity, including shadows and WSE2 shaders.

**Added for Android:**
- **Context-aware touch controls** across battle, world map, menus, trade, dialogue, and
  Napoleonic Wars.
- **Touch & controls editor** (from the launcher and in-game) to reposition/resize buttons, change
  icons, and configure on-screen or external keyboard typing.
- **Gamepad / controller support** with vibration, stick sensitivity, deadzone, and mod bindings.
- **Opt-in gyro aiming** in battle and **pinch-to-zoom** on the world map.
- **Performance & visual tuning:** frame-rate cap, FSR sharpening, FXAA anti-aliasing, texture size
  limits, and thermal headroom throttling.
- **Save manager** with backups, and **per-mod profiles** keeping controls and settings separate for
  each module.

**Known limitations:**
- Early version (`0.1.x`) — expect bugs; the launcher saves detailed logs (`report.txt` /
  `rgl_log.txt`) to help diagnose issues.
- Large battles remain GPU fill-rate bound on budget and midrange mobile GPUs; lowering resolution
  scale or texture size helps substantially on 4 GB / Mali devices.
- Optional PC-prepared PostFX shader packs for Napoleonic Wars and Viking Conquest can be generated
  with `tools/compile_post_effects.ps1`.

## Reference benchmarks (upstream)

Measured upstream on `dariusaTUFFjr/openwse2` running **World of Vasnar** (a large Warband mod) on
an OPPO Reno 11 (MediaTek Dimensity 7050, Mali-G68, 12 GB RAM, 2412 × 1080) vs an HP EliteBook
840 G3 (Intel Core i5-6300U, Intel HD 520, 8 GB RAM, 1920 × 1080):

| Metric | Phone (Mali-G68, WSE2 Android) | Laptop (HD 520, Windows) |
| --- | --- | --- |
| Menus | 60 fps (cap) | — |
| World map | ~50 fps steady | — |
| Big battle | 18–35 fps | ~29 fps |
| Loading (Paradigm Chronotest) | ~90 s | ~99–103 s |

On lower-tier devices like the **Samsung Galaxy A07 4G** (Helio G99, Mali-G57 MC2, 4 GB RAM,
1600 × 720), the fork's low-memory Mali profile keeps RAM usage within the 4 GB envelope while
running Mount & Blade: Warband and Napoleonic Wars.

## What you need

- An Android phone with **Android 10 or newer**, a **64-bit (`arm64-v8a`) processor**, and
  **Vulkan** graphics (Adreno or Mali).
- Your own **Mount & Blade: Warband** installation with **WSE2** (`mb_warband_wse2_x64.exe`), plus
  any DLC (e.g., `Modules/Napoleonic Wars`) or mods.
- At least **350 MB** of free storage for the translated game cache, plus space for your Warband
  folder.
- Optional (recommended for fastest setup): a **Windows PC with WSL** to pre-translate the game in
  about 15 minutes instead of translating on the phone.

## Getting started

1. **Install the APK:** download the latest release from this fork's
   [Releases](https://github.com/radfed6-bit/openwse2-mali/releases) page (or grab the latest CI build
   artifact from [GitHub Actions](https://github.com/radfed6-bit/openwse2-mali/actions)).
2. **Copy your Warband folder to the phone,** including `Modules/` (DLC and mods).
3. **Open the app and select that folder.** Installed modules are detected automatically.
4. *(Optional, for online multiplayer)* Open **Settings** and enter your own Warband / Napoleonic
   Wars serial keys.
5. **Prepare the game, once:**
   - **On a PC (fast):** run `tools\prepare_for_phone.bat`, which creates
     `wse2-prepared-for-phone.zip` in your Downloads folder. Copy that zip into your Warband folder
     on the phone.
   - **On the phone:** press **Play** and let on-device translation finish. Progress is saved
     incrementally, so you can pause and resume later.
6. **Press Play.** If you previously saved a custom Napoleonic Wars touch layout on an older build,
   tap **Reset** in the Controls Editor to load the new NW defaults.

To speed up gameplay further on your own phone, enable **Advanced > Record performance profile**,
play a few battles and spend some time on the world map, then re-prepare on PC with that profile.

## For developers

Architecture notes, build instructions, test suites, and engineering history live in
[docs/DEVELOPERS.md](docs/DEVELOPERS.md).

## Credits & License

- Based on upstream [`dariusaTUFFjr/openwse2`](https://github.com/dariusaTUFFjr/openwse2).
- The app's own code and tools are licensed under the MIT License (see [LICENSE](LICENSE)).
- Mount & Blade: Warband and Napoleonic Wars belong to TaleWorlds Entertainment / Flying Squirrel
  Entertainment, and WSE2 belongs to its authors. None of their game files or binaries are included
  in this repository.
