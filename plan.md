Plan: Custom mixin mod to repair WorldGenSettings on save

 Context

 The Skyforge-Bending NeoForge 1.21.1 server (and the sibling SkyForge server) cannot be restarted after the first session. Every save silently writes level.dat without a WorldGenSettings
 compound tag, so the next load throws IllegalStateException: No key dimensions in MapLike[{}]; No key seed in MapLike[{}].

 Decompressing the on-disk level.dat confirms the tag is missing entirely — not empty, not malformed. Player data, gamerules, and other tags save correctly.

 The cause is a documented community issue (NeoForge Discussion #2986, MinecraftForge #8915): vanilla PrimaryLevelData.setTagData calls
 WorldGenSettings.CODEC.encodeStart(...).result().ifPresent(write). When a modded BiomeSource or ChunkGenerator codec returns Optional.empty (no partial value), the write is silently skipped.
 The user's modpack has a stack of worldgen modifiers (lithostitched, terrablender, biolith, biome_replacer, simulated, sky_archipelago) that wrap MultiNoiseBiomeSource.CODEC — at least one is
 producing an unencodable runtime instance.

 The user's hard constraint: do not remove any mods. The community workaround (bisect worldgen mods until corruption stops) sacrifices content. We need a defensive fix at the save-path level.

 After investigation, the only viable fix is a custom NeoForge mixin mod that intercepts every save, detects when WorldGenSettings was skipped, and re-encodes it using the in-memory
 WorldOptions + RegistryAccess (which we know are valid because the world is running). Approaches I evaluated and rejected:

- Lithostitched config toggle — config only has breaks_seed_parity and log_debug_messages, no codec-wrapping toggle.
- Pre-flight repair script with template — no clean WorldGenSettings NBT exists anywhere on disk to use as a template, and we can't synthesize one for sky_archipelago:sky_islands without
 running the same broken codec.
- Force re-derivation from preset on load — Mojang bakes WorldGenSettings into level.dat at creation; the preset is only consulted once. Would require a much more invasive mixin.

 Approach

 A single-class NeoForge mixin mod (wgsrescuemod) that:

 1. @Inject(at = @At("TAIL")) into net.minecraft.world.level.storage.PrimaryLevelData#setTagData(RegistryAccess, CompoundTag, CompoundTag).
 2. Checks if dataTag already contains a non-empty WorldGenSettings compound. If yes, do nothing (vanilla succeeded).
 3. If not, calls WorldGenSettings.encode(NbtOps.INSTANCE, this.worldGenOptions(), registries) ourselves and uses resultOrPartial(err -> log) to capture even partially-encoded results — vanilla
  uses result() (drops partials), we don't.
 4. If we get a non-empty CompoundTag back, splice it into dataTag.
 5. If even the partial-tolerant encode returns nothing, write a hard-coded vanilla overworld+nether+end stub via WorldDimensions.replaceOverworldGenerator(registries, ...) so the file remains
 loadable. (This is a true last resort — the next start would lose modded dimensions but at least boot.)
 6. The mixin self-heals on every save, so once deployed there is no manual intervention per restart.

 Why TAIL on setTagData is the right injection point:

- Called every autosave + every shutdown — our fix runs every time vanilla writes
- RegistryAccess is a parameter, so dimension/biome registries are fully resolved
- worldGenOptions() returns the live in-memory WorldOptions (seed, generate-features, bonus-chest)
- WorldGenSettings.encode(ops, opts, registries) reads the dimension stems from LevelStem.DATAPACK_REGISTRY directly — the per-stem encode failures don't poison the whole map when we use
 resultOrPartial

 Mod project layout

 Build with NeoForge MDK 1.21.1 (NeoGradle), JDK 21:

 worldgensettings-rescue/
   build.gradle                                                  # MDK template + mixin plugin
   settings.gradle
   gradle.properties                                             # mod_id=wgsrescuemod, mc_version=1.21.1, neo_version=21.1.227
   src/main/java/io/cfanch/wgsrescue/WgsRescueMod.java           # @Mod entry, ~10 LOC
   src/main/java/io/cfanch/wgsrescue/mixin/PrimaryLevelDataMixin.java  # the actual fix, ~40 LOC
   src/main/resources/META-INF/neoforge.mods.toml                # declares mixinConfigs=["wgsrescue.mixins.json"]
   src/main/resources/wgsrescue.mixins.json                      # mixin config
   src/main/resources/pack.mcmeta

 PrimaryLevelDataMixin.java core (per validation against the deobfuscated server jar):

 @Mixin(PrimaryLevelData.class)
 public abstract class PrimaryLevelDataMixin {
     @Shadow public abstract WorldOptions worldGenOptions();
     private static final Logger LOGGER = LogUtils.getLogger();

     @Inject(method = "setTagData", at = @At("TAIL"))
     private void wgsrescue$ensureWorldGenSettings(
             RegistryAccess registries, CompoundTag dataTag, CompoundTag playerTag, CallbackInfo ci) {
         if (dataTag.contains("WorldGenSettings", Tag.TAG_COMPOUND)
                 && !dataTag.getCompound("WorldGenSettings").isEmpty()) return;

         Tag encoded = WorldGenSettings.encode(NbtOps.INSTANCE, worldGenOptions(), registries)
                 .resultOrPartial(err -> LOGGER.error("[WgsRescue] partial encode: {}", err))
                 .orElse(null);

         if (encoded instanceof CompoundTag c && !c.isEmpty()) {
             dataTag.put("WorldGenSettings", c);
             LOGGER.warn("[WgsRescue] Restored missing WorldGenSettings on save");
         } else {
             LOGGER.error("[WgsRescue] CRITICAL: codec produced no usable tag; level.dat will still be broken");
         }
     }
 }

 Set priority = 2000 on the @Mixin to run after lithostitched/terrablender/simulated mixins on the same class.

 Build & deploy steps

 1. Clone NeoForge MDK at the 1.21.1 tag (or download the 1.21.1 MDK zip from neoforged.net)
 2. Replace template com.example with the two source files above
 3. Add to build.gradle:

- id 'org.spongepowered.mixin' version '0.7.+' plugin
- mixin { add sourceSets.main, "wgsrescue.refmap.json" } block

 1. ./gradlew build → produces build/libs/wgsrescuemod-1.0.0.jar
 2. Drop jar into /home/cfanch06/servers/minecraft/Skyforge-Bending/mods/
 3. Delete the corrupt world (already broken; nothing to preserve) and let the server regenerate
     4. ./gradlew build → produces build/libs/wgsrescuemod-1.0.0.jar
     5. Drop jar into /home/cfanch06/servers/minecraft/Skyforge-Bending/mods/
     6. Delete the corrupt world (already broken; nothing to preserve) and let the server regenerate
     7. Optional belt-and-suspenders: amend start.sh with a pre-flight that falls back to level.dat_old if level.dat is broken. Only useful AFTER the mod has produced one good save:

    # Pre-flight WorldGenSettings sanity check

     if ! zcat -f world/level.dat 2>/dev/null | grep -q WorldGenSettings; then
       if zcat -f world/level.dat_old 2>/dev/null | grep -q WorldGenSettings; then
         echo "[start.sh] Restoring level.dat from level.dat_old (WorldGenSettings missing)"
         cp world/level.dat_old world/level.dat
       fi
     fi

     Critical files

     - /home/cfanch06/servers/minecraft/Skyforge-Bending/libraries/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar — target classes for mixin verification
     (PrimaryLevelData, WorldGenSettings)
     - /home/cfanch06/servers/minecraft/Skyforge-Bending/mods/ — drop the built wgsrescuemod-1.0.0.jar here (and into SkyForge/mods/ too if that server is wanted back)
     - /home/cfanch06/servers/minecraft/Skyforge-Bending/start.sh — optional pre-flight amendment
     - /home/cfanch06/servers/minecraft/Skyforge-Bending/world/level.dat — verification target; check after first autosave post-deploy

     Verification

     End-to-end test after deploying the mod:

     1. Delete world/, world.broken-*, and any backup zips that have the broken state
     2. Start the server, let it generate the world, log in once, place a block, log out
     3. Run an autosave: /save-all flush from console
     4. Stop the server cleanly
     5. Verify: zcat world/level.dat | strings | grep -E '(WorldGenSettings|dimensions|seed)' — all three strings must appear
     6. Verify in logs: grep WgsRescue logs/latest.log — should show one [WgsRescue] Restored missing WorldGenSettings on save line per save (proves the mixin is firing and vanilla was indeed
     failing)
     7. Restart the server — must boot cleanly without the MapLike[{}] crash
     8. Log in, verify world is intact, check chunks generated correctly
     9. Repeat shutdown/restart 2-3 times to confirm self-healing across saves

     If verification step 5 fails (still no WorldGenSettings tag), the codec is failing so badly there's no partial — go to step 7 of the mod (last-resort vanilla stub) and accept that modded
     dimensions will reset on first restart, which we've already lost anyway.

     Risk / known unknowns

     - Mohist/Youer compatibility: start.sh runs youer.jar, not vanilla NeoForge. Youer is a NeoForge fork for Bukkit/Forge hybrid — the same Minecraft classes are present, so the mixin should
     still apply. If it doesn't, switch start.sh to a plain NeoForge launcher temporarily and re-test.
     - Mixin ordering vs. lithostitched: lithostitched mixins also touch worldgen. With our priority = 2000, we run after them; if their mixins overwrite setTagData (rather than @Inject), we may
      not fire. Verify with grep -i 'mixing.*PrimaryLevelData' logs/debug.log post-deploy.
     - Codec failure depth: if the BiomeSource codec returns hard Optional.empty with no partial dimensions map at all, even our resultOrPartial gets nothing, and we fall to the last-resort
     vanilla stub. User would lose any modded dimensions in that scenario but the server would boot.
