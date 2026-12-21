package com.admire.cars.runner.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdsSyncConfigServiceTest {

    @Test
    void normalizesScriptStatuses() {
        assertEquals("APPLIED", AdsSyncConfigService.normalizeStatus("applied"));
        assertEquals("SKIPPED", AdsSyncConfigService.normalizeStatus("SKIPPED"));
        assertEquals("PARTIAL", AdsSyncConfigService.normalizeStatus("partial"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus("FAILED"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus("weird"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus(null));
    }
}
