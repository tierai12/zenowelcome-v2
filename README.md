# ZenoBanBox

Standalone Paper plugin. It does not hook into LightBans or modify ZenoWelcome.

## Build
Requires Java 25 and Gradle 9.2.1:
```bash
gradle clean build
```
The jar is `build/libs/ZenoBanBox.jar`. A GitHub Actions workflow is included to build it and publish the jar as an artifact.

## Install
1. Put `ZenoBanBox.jar` in the server's `plugins` folder.
2. Start the server once.
3. Stand at the exact spot where banned players should be held and run `/zenobanbox set`.
4. Configure the five sound event keys in `plugins/ZenoBanBox/config.yml`.
5. Run `/zenobanbox reload`.

## Commands
- `/zenoban <player> <reason...> <duration>` — e.g. `/zenoban Steve cheating 2d`
- `/zenoban <player> <reason...> permanent` — e.g. `/zenoban Steve severe cheating permanent`
- `/zenounban <player>`
- `/zenobanbox set`
- `/zenobanbox delete`
- `/zenobanbox sound <1-5> <namespace:sound_event>` — set one voice
- `/zenobanbox sound <1-5>` — test one voice
- `/zenobanbox reload`

Durations: `30s`, `10m`, `2h`, `3d`, `1w`, or `permanent`.

## Sound setup
The config stores *sound event names*, not audio binaries. The actual `.ogg` files must be in the resource pack and registered in `assets/<namespace>/sounds.json`. Configure matching keys such as `zeno:ban_voice_1` through `zeno:ban_voice_5`. The pack must be hosted and offered to players separately (for example by your existing welcome/resource-pack setup).

## Behavior
- The plugin stores active bans in `plugins/ZenoBanBox/bans.yml`.
- Online banned players are moved to the configured Ban Box and remain there instead of being kicked.
- Banned players cannot move, chat, use commands, interact, break/place blocks, use inventory, drop or pick up items.
- Five configured voice keys are selected randomly and played privately to the banned player every 30 seconds.
- Bans survive restarts. If a banned player reconnects, they are moved back to the Ban Box.
- `/zenounban` releases an online player and returns them to their saved pre-ban location. If no saved location is available, they go to the world spawn.
- Temporary bans expire automatically.

**Important:** Set the Ban Box in a safe, enclosed location. This plugin does not create the physical room for you.

## Included Ban Box voice resource pack
The `resourcepack/` directory contains the five uploaded OGG Vorbis files, registered as:
- `zeno:ban_voice_1`
- `zeno:ban_voice_2`
- `zeno:ban_voice_3`
- `zeno:ban_voice_4`
- `zeno:ban_voice_5`

Zip the *contents* of `resourcepack/` (so `pack.mcmeta` is at the ZIP root) to create the resource pack. Host it and distribute it to players. The server plugin itself cannot force custom client sounds without the players accepting/downloading the resource pack.
