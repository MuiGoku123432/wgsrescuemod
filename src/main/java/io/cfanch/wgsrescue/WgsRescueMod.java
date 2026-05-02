package io.cfanch.wgsrescue;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

@Mod(WgsRescueMod.MOD_ID)
public final class WgsRescueMod {
    public static final String MOD_ID = "wgsrescuemod";
    private static final Logger LOGGER = LogUtils.getLogger();

    public WgsRescueMod() {
        LOGGER.info("[WgsRescue] WorldGenSettings Rescue initialized");
    }
}
