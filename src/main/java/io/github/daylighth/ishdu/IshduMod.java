package io.github.daylighth.ishdu;

import net.fabricmc.api.ModInitializer;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;


public final class IshduMod implements ModInitializer {
    private static final Logger LOGGER = LogManager.getLogger("ishdu");

    @Override
    public void onInitialize() {
        LOGGER.info("Ishdu initialized");
    }
}