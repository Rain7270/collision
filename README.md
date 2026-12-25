# Collision

Two Minecraft worlds collide. Two groups play in separate worlds and don't know about each
other, until the other world appears upside-down in the sky and a barrier opens between them.

Needs **Paper 26.4.1** and **Java 25**.

## Build it

1. Install JDK 25 and Maven.
2. In this folder run: `mvn package`
3. Put `target/Collision.jar` in your server's `plugins/` folder.

## Upgrading from version 1.0

**Back up the whole server folder first.** Minecraft can't open an upgraded world in an older version.

- Your `config.yml` keeps its values and gains the new settings.
- `auto-build` is gone. The sky is now built by the incursion. `/collision auto on` still
  builds it as chunks load, until the next restart.
- Skies built by 1.0 are recognised. Real mountain tops inside them are kept, and the cut-off
  parts are filled in the next time that chunk is built.

## Set it up

1. List the players of Group B under `group-b` in `plugins/Collision/config.yml`.
   Everyone else is Group A.
2. To use a world from another server as the second world, copy its folder into your server
   folder as `world_b` before the first start. Otherwise a new one is made, with its spawn
   close to the X/Z of the first world's spawn.
3. Start the server. The countdown begins when the first player joins.

## What happens

| Phase | What players notice |
| --- | --- |
| Normal | Nothing, for 90 minutes. The countdown pauses while nobody is online. |
| Warning | "Something is coming", 5 minutes ahead. |
| Darkness | The light fades over 30 seconds. The world's real time doesn't change. |
| Construction | The other world appears overhead, chunk by chunk. |
| Open | The purple barrier at Y 160 can be crossed, and the groups can see each other. Chat stays separate. |

The phase survives a restart.

## Commands

These need `collision.admin` (operators have it).

| Command | What it does |
| --- | --- |
| `/collision incursion status` | Show the phase and progress |
| `/collision incursion start` | Start the warning now |
| `/collision incursion skip` | Go to the next phase (construction can't be skipped) |
| `/collision incursion stop` | Close the barrier, hide the groups again, bring everyone home |
| `/collision incursion reset` | Start the countdown again |
| `/collision build [radius]`, `clear [radius]` | Build or remove the sky around you |
| `/collision status` | Builder and sync progress |
| `/collision flip` | Go to the other world right now |
| `/collision auto on\|off`, `speed <1-45>`, `reload` | Builder settings |

## Good to know

- The sky is made of real blocks but can't be broken or used. It is only a picture of the other world.
- It blocks sunlight, so monsters spawn by day under it and crops need torches.
  Players get night vision there (`incursion.night-vision`).
- Block changes show up overhead a few seconds later. Changes made by commands such as
  `/fill`, or by other plugins, show up when the slow check reaches that chunk (within about
  10 minutes, or longer when many chunks are loaded).
- The groups can still notice each other's blocks and portals in the shared Nether.
- `/collision clear` only removes the copied sky, never real blocks.
- After a restart, chunks that were half built or half cleared are finished by themselves.
  The rest of a long `build` or `clear` has to be started again.
- Paper sets the difficulty per world. To change both, also run
  `/execute in minecraft:world_b run difficulty <level>`.
