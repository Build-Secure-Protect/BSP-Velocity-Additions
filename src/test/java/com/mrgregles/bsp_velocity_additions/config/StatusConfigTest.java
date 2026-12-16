package com.mrgregles.bsp_velocity_additions.config;

import com.moandjiezana.toml.Toml;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D47: the [status] section of config.toml. */
class StatusConfigTest {

    @Test
    void theBundledFileAndAFileWithoutTheSectionBothLeaveItOffWithTheWebsitesOrigins() throws Exception {
        try (var in = new InputStreamReader(PluginConfig.class.getResourceAsStream("/config.toml"), StandardCharsets.UTF_8)) {
            PluginConfig.Status bundled = PluginConfig.parse(new Toml().read(in)).status();
            assertEquals(PluginConfig.Status.DEFAULTS, bundled);
        }
        PluginConfig.Status missing = PluginConfig.parse(new Toml().read("[lastServer]\nenabled = true\n")).status();
        assertFalse(missing.enabled());
        assertEquals("/status", missing.path());
        assertEquals(List.of("https://buildsecureprotect.com", "https://www.buildsecureprotect.com"), missing.allowedOrigins());
    }

    @Test
    void valuesAreReadAndAPathGetsItsSlash() {
        PluginConfig.Status s = PluginConfig.parse(new Toml().read("""
                [status]
                enabled = true
                path = "players"
                allowedOrigins = ["https://example.com", " ", "https://b.example.com"]
                """)).status();

        assertTrue(s.enabled());
        assertEquals("/players", s.path());
        assertEquals(List.of("https://example.com", "https://b.example.com"), s.allowedOrigins());
    }
}
