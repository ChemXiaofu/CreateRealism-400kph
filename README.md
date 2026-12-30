# Create Realism

A Create addon that makes trains behave more realistically.

[Wiki](https://github.com/stacode123/CreateRealism/wiki) · [Download on Modrinth](https://modrinth.com/mod/create-realism) · [Issues](https://github.com/ChemXiaofu/CreateRealism-400kph/issues) · [CBTC guide (Chinese)](CBTC-使用说明.md)

> ⚠️ **Always back up your world before updating this or any other mod.**

## Features

- **ETCS onboard display** — signal and speed supervision with a braking curve, track overview and onboard messages. Press `V` for the interactive cab display.
- **ETCS Hybrid Level 3** — keeps fixed blocks as the safety backbone and splits a block closed only by a train ahead into virtual sub-sections, stopping at the start of the occupied one. Supervised like TVM430: once the displayed braking curve or the cruise speed is exceeded it brakes at full rate. Click the level marker in the cab display to switch (AFB required, 10 s confirmation); sub-section length is a server config.
- **AFB brake intervention** — per-train automatic braking against the lower of the cruise speed, the speed limit and the braking curve, across ETCS, LZB, CBTC and TVM430 (and Hybrid L3), braking at full rate once over the curve. It never brakes below a 45 km/h release speed, so stopping at a platform and shunting past a red signal stay manual.
- **CBTC** — an urban rail control mode with quasi-moving block, CBTC moving block and ATO, with its own cab display and settings menu. The optional front-line schematic shows signals, trains ahead, the stop target, the shortest safe-stop band at the current speed and the minimum safety margin (two carriage lengths by default).
- **Route guidance** — pick a destination station and the train follows the route through junctions; the ETCS scans ahead to the destination and can reserve signal blocks along the way.
- **Realistic acceleration** — acceleration depends on train weight and locomotive power, with per-train Standard, Custom and None modes.
- **Banking & tilting** — trains lean into curves, with per-train Disabled, None, Passive, Active and Custom tilt modes. The player camera tilts too on Forge/NeoForge.
- **Track placement overlay** — see the estimated maximum curve speed and track grade while building track.
- **Realistic timetables** — a timetable-aware "Time of Day Realistic" schedule condition that handles delays instead of missing its departure window.
- **Simplified Chinese** — full `zh_cn` translation covering the ETCS display, station search and all settings.

## Requirements

- Minecraft 1.20.1 (Forge or Fabric)
- Create 6.0+
- Architectury API and DragonLib
- Fabric API on Fabric
- Optional: [Create: Tramways](https://modrinth.com/mod/tramways) for ETCS speed-limit signs

The client and server must run the same Create Realism version.

## Links

- [Wiki](https://github.com/stacode123/CreateRealism/wiki)
- [Config](https://github.com/stacode123/CreateRealism/wiki/Config)
- [Per-train settings](https://github.com/stacode123/CreateRealism/wiki/TrainSettings)
- [CBTC, ATO, AFB and L3 guide (Chinese)](CBTC-使用说明.md)
- [Fork repository](https://github.com/ChemXiaofu/CreateRealism-400kph)

Created by Stacode · Fork maintained by ChemXiaofu · MIT License
