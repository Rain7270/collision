# Collision

Two Minecraft worlds collide. Each world hangs upside-down in the other's sky.
Fly or build up until your head touches it and you flip onto the other world.

## Build it

1. Install JDK 21 and Maven.
2. In this folder run:  `mvn package`
3. Take `target/Collision.jar` and put it in your server's `plugins/` folder.
4. Start the server (Paper 1.21.x). It creates `plugins/Collision/config.yml`.

If your server isn't on 1.21.10, change the `paper-api` version in `pom.xml`
(and `api-version` in `plugin.yml` if needed) to match.

## Use it

1. Stop the server. If you want the second world to be a map from another server,
   copy that world folder into your server folder and name it `world_b`
   (or change `world-b` in the config). Otherwise it makes a fresh world.
2. Start the server, join, and run `/collision build 8` to pre-build the sky
   around you (radius in chunks). Wait for `/collision status` to hit 0.
3. Look up. Fly or pillar up to the sky, touch it, and you flip.

Commands (need `collision.admin`, default op):
`/collision build [radius]`, `clear [radius]`, `flip`, `status`, `reload`

## Notes

- The sky is real blocks saved in the chunks, so build it BEFORE filming.
- Changed `slice-bottom-y`, `sky-top-y` or `sky-min-y`? Run `/collision clear` first, then build again.
- `fluid-mode: REAL` gives waterfalls/lavafalls from the sky but they flow and flood.
