package com.mrgregles.bsp_velocity_additions.access;

import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** D48 point 5 (commands) and point 10 (the optional time). */
class AccessCommandsTest {

    @TempDir
    Path dir;
    AccessFeature feature;
    AccessState state;

    @BeforeEach
    void setUp() {
        Logger logger = mock(Logger.class);
        AccessSettings s = AccessSettings.defaults(PluginConfig.Discord.DEFAULTS);
        state = AccessState.load(dir.resolve(AccessState.FILE_NAME), List.of(), 1L, logger);
        feature = new AccessFeature(List::of, s, Messages.defaults(), state, (ms, t) -> () -> { }, () -> 1_000L,
                () -> s, Messages::defaults, logger);
    }

    static SimpleCommand.Invocation call(CommandSource source, String... args) {
        SimpleCommand.Invocation i = mock(SimpleCommand.Invocation.class);
        when(i.source()).thenReturn(source);
        when(i.arguments()).thenReturn(args);
        return i;
    }

    static String reply(CommandSource source) {
        ArgumentCaptor<Component> c = ArgumentCaptor.forClass(Component.class);
        verify(source).sendMessage(c.capture());
        return PlainTextComponentSerializer.plainText().serialize(c.getValue());
    }

    @Test
    void timesParseAndAreBounded() {
        assertEquals(OptionalLong.of(30L * 60_000L), AccessCommands.parseTime("30m"));
        assertEquals(OptionalLong.of(2L * 3_600_000L), AccessCommands.parseTime("2H"));
        assertEquals(OptionalLong.of(90L * 60_000L), AccessCommands.parseTime("1h30m"));
        assertEquals(OptionalLong.of(86_400_000L), AccessCommands.parseTime("1d"));
        assertTrue(AccessCommands.parseTime("0m").isEmpty());
        assertTrue(AccessCommands.parseTime("8d").isEmpty());
        assertTrue(AccessCommands.parseTime("soon").isEmpty());
        assertTrue(AccessCommands.parseTime("").isEmpty());
    }

    @Test
    void onlyTheConsoleOrStaffWithTheAdminPermissionMayUseThem() {
        SimpleCommand cmd = new AccessCommands.Maintenance(feature);
        assertTrue(cmd.hasPermission(call(mock(ConsoleCommandSource.class))));
        Player p = mock(Player.class);
        assertFalse(cmd.hasPermission(call(p)));
        when(p.hasPermission("bspva.access.admin")).thenReturn(true);
        assertTrue(cmd.hasPermission(call(p)));
    }

    @Test
    void maintenanceOnWithATimeSetsTheEnd() {
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        new AccessCommands.Maintenance(feature).execute(call(console, "on", "2h"));
        assertEquals(1_000L + 7_200_000L, state.maintenance().until());
        assertEquals("console", state.maintenance().by());
        assertTrue(reply(console).startsWith("[Access] Maintenance is on for 2 h."));
    }

    @Test
    void aBadTimeChangesNothing() {
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        new AccessCommands.Maintenance(feature).execute(call(console, "on", "forever"));
        assertFalse(state.maintenance().on());
        assertTrue(reply(console).contains("Times look like"));
    }

    @Test
    void netWhitelistAddsAndSwitchesByWho() {
        Player greg = mock(Player.class);
        when(greg.getUsername()).thenReturn("Greg");
        new AccessCommands.NetWhitelist(feature).execute(call(greg, "add", "Steve"));
        assertEquals("Greg", state.allowed().get(0).addedBy());
        Player greg2 = mock(Player.class);
        when(greg2.getUsername()).thenReturn("Greg");
        new AccessCommands.NetWhitelist(feature).execute(call(greg2, "on"));
        assertTrue(state.whitelist().on());
        assertEquals("[Access] The network whitelist is on.", reply(greg2));
    }

    @Test
    void wrongArgumentsShowUsageWithTheNameTagShownLiterally() {
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        new AccessCommands.NetWhitelist(feature).execute(call(console, "add"));
        assertEquals("[Access] Usage: /netwhitelist on | off | add <name> | remove <name> | list", reply(console));
    }

    @Test
    void suggestionsCoverTheSubcommands() {
        assertEquals(List.of("on", "off"), new AccessCommands.Maintenance(feature).suggest(call(mock(ConsoleCommandSource.class), "o")));
        state.add("Steve", java.util.Optional.empty(), "x", 1L);
        assertEquals(List.of("Steve"), new AccessCommands.NetWhitelist(feature).suggest(call(mock(ConsoleCommandSource.class), "remove", "st")));
    }
}
