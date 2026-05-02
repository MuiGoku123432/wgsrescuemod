package io.cfanch.wgsrescue.mixin;

import com.mojang.logging.LogUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.PrimaryLevelData;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PrimaryLevelData.class, priority = 2000)
public abstract class PrimaryLevelDataMixin {
    @Shadow
    public abstract WorldOptions worldGenOptions();

    private static final Logger WGSRESCUE$LOGGER = LogUtils.getLogger();

    @Inject(method = "setTagData", at = @At("TAIL"))
    private void wgsrescue$ensureWorldGenSettings(
            RegistryAccess registries,
            CompoundTag dataTag,
            CompoundTag playerTag,
            CallbackInfo ci) {
        if (dataTag.contains("WorldGenSettings", Tag.TAG_COMPOUND)
                && !dataTag.getCompound("WorldGenSettings").isEmpty()) {
            return;
        }

        Tag encoded = WorldGenSettings.encode(NbtOps.INSTANCE, worldGenOptions(), registries)
                .resultOrPartial(err -> WGSRESCUE$LOGGER.error("[WgsRescue] partial encode: {}", err))
                .orElse(null);

        if (encoded instanceof CompoundTag c && !c.isEmpty()) {
            dataTag.put("WorldGenSettings", c);
            WGSRESCUE$LOGGER.warn("[WgsRescue] Restored missing WorldGenSettings on save");
        } else {
            WGSRESCUE$LOGGER.error(
                    "[WgsRescue] CRITICAL: codec produced no usable tag; level.dat will still be broken");
        }
    }
}
