package io.papermc.paper.antixray;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkPacketBlockControllerAntiXrayTest {

    @Test
    void hiddenBlocksRemainVisibleWhenExposedToAir() {
        assertTrue(ChunkPacketBlockControllerAntiXray.isExposedToAir(true, false, false, false, false, false));
        assertTrue(ChunkPacketBlockControllerAntiXray.isExposedToAir(false, false, true, false, false, false));
        assertTrue(ChunkPacketBlockControllerAntiXray.isExposedToAir(false, false, false, true, false, false));
        assertTrue(ChunkPacketBlockControllerAntiXray.isExposedToAir(false, false, false, false, true, false));
        assertTrue(ChunkPacketBlockControllerAntiXray.isExposedToAir(false, false, false, false, false, true));
    }

    @Test
    void hiddenBlocksStayHiddenWhenFullySurrounded() {
        assertFalse(ChunkPacketBlockControllerAntiXray.isExposedToAir(false, false, false, false, false, false));
    }
}
