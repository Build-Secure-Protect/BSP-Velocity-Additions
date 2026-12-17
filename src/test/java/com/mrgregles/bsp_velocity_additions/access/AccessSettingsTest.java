package com.mrgregles.bsp_velocity_additions.access;

import com.moandjiezana.toml.Toml;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** access.toml (D48): starts off, copies the owner's VelocityWhitelist settings, Redis falls back to [discord]. */
class AccessSettingsTest {

    @TempDir
    Path dir;
    static final PluginConfig.Discord DISCORD = new PluginConfig.Discord(false, 0L, 0L, "10.0.0.5", 6380, "herald",
            "bsp_core:discord", 5);

    @Test
    void theBundledFileStartsOffWithTheOwnersSettings() {
        AccessSettings s = AccessSettings.load(dir, DISCORD, mock(Logger.class));
        assertTrue(Files.exists(dir.resolve(AccessSettings.FILE_NAME)));
        assertFalse(s.enabled());
        assertEquals(List.of("bspadmin", "mrgregles"), s.startingAllowList());
        assertEquals(60, s.warnSeconds());
        assertEquals(AccessSettings.Lockout.DEFAULTS, s.lockout());
        assertEquals(new AccessSettings.Lockout(true, 5, 300, 600, true, true), s.lockout());
        assertEquals("bspva.access.bypass", s.bypassPermission());
        assertEquals("10.0.0.5", s.redis().host());
        assertEquals(6380, s.redis().port());
        assertEquals("herald", s.redis().user());
        assertEquals("bsp_velocity_additions:access", s.redis().commandChannel());
    }

    @Test
    void ownRedisSettingsWinOverDiscords() {
        AccessSettings s = AccessSettings.parse(new Toml().read("[redis]\nredisHost = \"1.1.1.1\"\nredisPort = 7000\nredisUser = \"panel\""), DISCORD);
        assertEquals("1.1.1.1", s.redis().host());
        assertEquals(7000, s.redis().port());
        assertEquals("panel", s.redis().user());
    }

    @Test
    void badValuesAreRefusedWithTheirName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AccessSettings.parse(new Toml().read("warnSeconds = 9000"), DISCORD));
        assertTrue(e.getMessage().contains("warnSeconds"));
        assertThrows(IllegalArgumentException.class,
                () -> AccessSettings.parse(new Toml().read("startingAllowList = [\"no name\"]"), DISCORD));
        assertThrows(IllegalArgumentException.class,
                () -> AccessSettings.parse(new Toml().read("[lockout]\nmaxFailures = 0"), DISCORD));
    }

    @Test
    void anUnreadableFileIsReportedNotSkipped() throws Exception {
        Files.writeString(dir.resolve(AccessSettings.FILE_NAME), "enabled = \"maybe");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AccessSettings.load(dir, DISCORD, mock(Logger.class)));
        assertTrue(e.getMessage().startsWith("access.toml could not be read"));
    }
}
