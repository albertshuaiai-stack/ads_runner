package com.admire.cars.runner.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AdsClickTrackServiceTest {

    @Test
    void unreplacedMacrosAreStoredAsEmpty() {
        assertNull(AdsClickTrackService.macroValue("{gclid}", 255));
        assertNull(AdsClickTrackService.macroValue(" ", 255));
        assertEquals("abc", AdsClickTrackService.macroValue(" abc ", 255));
        assertEquals("ab", AdsClickTrackService.macroValue("abc", 2));
    }
}
