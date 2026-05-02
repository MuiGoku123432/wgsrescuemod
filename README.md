# wgsrescuemod

A defensive NeoForge 1.21.1 mixin mod that prevents `level.dat` corruption when a worldgen-modifying mod's codec returns `Optional.empty` from `WorldGenSettings.CODEC.encodeStart`.

## Why

Vanilla `PrimaryLevelData#setTagData` writes `WorldGenSettings` like this:

```java
WorldGenSettings.CODEC.encodeStart(...).result().ifPresent(write);
```

`result()` discards partials silently. When a stack of worldgen mods (lithostitched, terrablender, biolith, biome_replacer, simulated, sky_archipelago, ...) wraps `MultiNoiseBiomeSource.CODEC`, at least one can return a runtime instance the codec can't encode — and the entire `WorldGenSettings` tag is dropped from `level.dat`. The next server start crashes with:

```
IllegalStateException: No key dimensions in MapLike[{}]; No key seed in MapLike[{}]
```

See [NeoForge Discussion #2986](https://github.com/neoforged/NeoForge/discussions/) and [MinecraftForge #8915](https://github.com/MinecraftForge/MinecraftForge/) for the upstream issue.

## What it does

A single-class mixin injects at `TAIL` of `PrimaryLevelData#setTagData`. If `WorldGenSettings` is missing or empty after vanilla finishes, it re-encodes from the live in-memory `WorldOptions` + `RegistryAccess` using `resultOrPartial` (which captures partials vanilla drops) and splices the result back into the data tag.

The fix runs on every autosave and shutdown, so the world self-heals — no per-restart manual intervention.

## Build

Requires JDK 21. The wrapper pins Gradle 8.14.3 (NeoGradle 7.1.25 isn't compatible with Gradle 9.x).

```sh
./gradlew build
```

Output: `build/libs/wgsrescuemod-1.0.0.jar` (~4 KB — two `.class` files plus mod metadata).

NeoForge 1.21.1 is shipped with Mojang Mappings at runtime and dev-time, so this mod does **not** use the spongepowered mixin gradle plugin or refmaps. The mixin config is loaded by NeoForge directly via the `[[mixins]]` block in `neoforge.mods.toml`.

Optional smoke test (boots a vanilla NeoForge server with the mod loaded):

```sh
./gradlew runServer
```

## Deploy

Drop `wgsrescuemod-1.0.0.jar` into your server's `mods/` folder. No config — it activates automatically.

## Verify after deploy

1. Delete the corrupt `world/`, start the server, log in, place a block, log out.
2. From the console: `/save-all flush`, then stop the server cleanly.
3. Confirm the tag was written:
   ```sh
   zcat world/level.dat | strings | grep -E '(WorldGenSettings|dimensions|seed)'
   ```
   All three strings must appear.
4. Confirm the mixin fired:
   ```sh
   grep WgsRescue logs/latest.log
   ```
   Expect one `[WgsRescue] Restored missing WorldGenSettings on save` line per save.
5. Restart the server 2–3 times — must boot cleanly each time.

## Optional belt-and-suspenders pre-flight

After the mod has produced at least one good save, you can add this to `start.sh` so the server falls back to `level.dat_old` if the current `level.dat` is somehow still missing the tag:

```sh
if ! zcat -f world/level.dat 2>/dev/null | grep -q WorldGenSettings; then
  if zcat -f world/level.dat_old 2>/dev/null | grep -q WorldGenSettings; then
    echo "[start.sh] Restoring level.dat from level.dat_old (WorldGenSettings missing)"
    cp world/level.dat_old world/level.dat
  fi
fi
```

## Known limitations

- **Mohist/Youer hybrid loaders**: Youer is a NeoForge fork. The Minecraft target classes are still present, so the mixin should apply, but verify with `grep -i 'mixing.*PrimaryLevelData' logs/debug.log` after first launch.
- **Mixin ordering vs. lithostitched**: this mixin uses `priority = 2000` so it runs after lithostitched/terrablender/simulated mixins targeting the same class. If any of them `@Overwrite` `setTagData` rather than `@Inject`, this fix won't fire.
- **Codec failure depth**: if every dimension's encode produces nothing — not even a partial — `resultOrPartial` returns empty and we log `[WgsRescue] CRITICAL`. The world will still be broken on next start. A last-resort fallback that writes a vanilla overworld+nether+end stub via `WorldDimensions.replaceOverworldGenerator` is intentionally not shipped in v1; add it only if production logs show this case.

## License

MIT — see `LICENSE`.
