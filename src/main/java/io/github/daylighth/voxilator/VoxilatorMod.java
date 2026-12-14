package io.github.daylighth.voxilator;

import net.fabricmc.api.ModInitializer;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;


public final class VoxilatorMod implements ModInitializer {
    private static final Logger LOGGER = LogManager.getLogger("voxilator");
    
    @Override
    public void onInitialize() {
        LOGGER.info("Voxilator initialized");
    }
}