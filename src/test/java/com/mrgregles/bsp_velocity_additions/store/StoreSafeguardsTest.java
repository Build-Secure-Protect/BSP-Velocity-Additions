package com.mrgregles.bsp_velocity_additions.store;

import com.moandjiezana.toml.Toml;
import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B18, the owner's two safeguards: a store that cannot start keeps its commands (saying why), and the rewards file's
 * worst mistakes are caught when it loads.
 */
class StoreSafeguardsTest {

    // ---------------------------------------------------------------- 1. a store that cannot start still answers

    private final Map<String, SimpleCommand> registered = new HashMap<>();
    private final List<Object> listeners = new java.util.ArrayList<>();

    private ProxyServer proxy() {
        ProxyServer proxy = mock(ProxyServer.class);
        CommandManager commands = mock(CommandManager.class);
        when(proxy.getCommandManager()).thenReturn(commands);
        when(commands.metaBuilder(anyString())).thenAnswer(inv -> {
            String name = inv.getArgument(0);
            CommandMeta.Builder b = mock(CommandMeta.Builder.class);
            CommandMeta meta = mock(CommandMeta.class);
            when(meta.getAliases()).thenReturn(Set.of(name));
            when(b.plugin(any())).thenReturn(b);
            when(b.aliases(any(String[].class))).thenReturn(b);
            when(b.build()).thenReturn(meta);
            return b;
        });
        org.mockito.Mockito.doAnswer(inv -> {
            CommandMeta meta = inv.getArgument(0);
            registered.put(meta.getAliases().iterator().next(), inv.getArgument(1));
            return null;
        }).when(commands).register(any(CommandMeta.class), any(SimpleCommand.class));
        EventManager events = mock(EventManager.class);
        when(proxy.getEventManager()).thenReturn(events);
        org.mockito.Mockito.doAnswer(inv -> listeners.add(inv.getArgument(1))).when(events).register(any(), any());
        when(proxy.getAllServers()).thenReturn(List.of());
        return proxy;
    }

    private static String said(com.velocitypowered.api.command.CommandSource who) {
        ArgumentCaptor<Component> c = ArgumentCaptor.forClass(Component.class);
        verify(who, atLeastOnce()).sendMessage(c.capture());
        return PlainTextComponentSerializer.plainText().serialize(c.getValue());
    }

    private static SimpleCommand.Invocation run(com.velocitypowered.api.command.CommandSource who, String... args) {
        SimpleCommand.Invocation inv = mock(SimpleCommand.Invocation.class);
        when(inv.source()).thenReturn(who);
        when(inv.arguments()).thenReturn(args);
        return inv;
    }

    @Test
    void aBrokenRewardsFileKeepsTheCommandsWhichSayWhyAndStaffAreToldOnJoin(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(StoreConfig.FILE_NAME), "enabled = true\n");
        Files.writeString(dir.resolve(RewardsConfig.FILE_NAME),
                "[products.\"x\"]\ngrant = [\"/give @p a{Kind:\"b\"}\"]\n"); // the owner's quotes inside quotes

        StoreFeature.start(new Object(), proxy(), dir, name -> "set", Messages.defaults(), mock(Logger.class));

        Player player = mock(Player.class);
        registered.get("store").execute(run(player, "status"));
        assertTrue(said(player).startsWith("The store is not available"), said(player));

        Player staff = mock(Player.class);
        when(staff.hasPermission(StoreAdminCommand.PERMISSION)).thenReturn(true);
        registered.get("storeadmin").execute(run(staff, "lookup", "x"));
        assertTrue(said(staff).contains("store-rewards.toml"), said(staff));

        ServerPostConnectEvent join = mock(ServerPostConnectEvent.class);
        when(join.getPlayer()).thenReturn(staff);
        Object notice = listeners.get(0);
        Method on = notice.getClass().getMethod("onServerPostConnect", ServerPostConnectEvent.class);
        org.mockito.Mockito.clearInvocations(staff);
        on.invoke(notice, join);
        assertTrue(said(staff).contains("The store is off"), said(staff));

        Player normal = mock(Player.class);
        when(join.getPlayer()).thenReturn(normal);
        on.invoke(notice, join);
        verify(normal, never()).sendMessage(any(Component.class));
    }

    @Test
    void missingSecretsAndABrokenStoreTomlAlsoKeepTheCommands(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(StoreConfig.FILE_NAME), "enabled = true\n");
        StoreFeature.start(new Object(), proxy(), dir, name -> null, Messages.defaults(), mock(Logger.class));
        assertTrue(registered.containsKey("store"));

        registered.clear();
        Files.writeString(dir.resolve(StoreConfig.FILE_NAME), "enabled = true\n[http\n");
        StoreFeature.start(new Object(), proxy(), dir, name -> "set", Messages.defaults(), mock(Logger.class));
        assertTrue(registered.containsKey("store"), "a broken store.toml no longer counts as switched off");
    }

    @Test
    void aStoreSwitchedOffOnPurposeRegistersNothing(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(StoreConfig.FILE_NAME), "enabled = false\n");
        StoreFeature.start(new Object(), proxy(), dir, name -> "set", Messages.defaults(), mock(Logger.class));
        assertTrue(registered.isEmpty());
    }

    // ---------------------------------------------------------------- 2. mistakes caught when the file loads

    private static RewardsConfig parse(String toml) {
        return RewardsConfig.parse(new Toml().read(toml), Set.of("BSP-SafeRoom")::contains);
    }

    @Test
    void lpvAndPlayerSelectorsAreRefusedWithTheFix() {
        RewardsConfig r = parse("""
                [products."a"]
                displayName = "A"
                grant = ["lpv user {uuid} parent add vip"]
                [products."b"]
                displayName = "B"
                requireOnline = true
                grant = ["give @p dirt 1"]
                [products."c"]
                displayName = "C"
                grant = ["/effect give @a speed"]
                [products."d"]
                displayName = "D"
                grant = ["kill @e[type=zombie]"]
                [products."ok"]
                displayName = "Fine"
                grant = ["say contact me@example.com", "lp user {uuid} parent add vip"]
                """);

        assertEquals(Set.of("ok"), r.products().keySet());
        assertEquals(4, r.problems().size(), r.problems().toString());
        assertTrue(r.problems().stream().anyMatch(p -> p.contains("lpv") && p.contains(" lp ")), r.problems().toString());
        assertTrue(r.problems().stream().anyMatch(p -> p.contains("@p") && p.contains("{player}")), r.problems().toString());
    }

    @Test
    void itemsThatCouldBeLostOrGivenTwiceAndTimeAddedTwiceAreWarnedAboutButKept() {
        RewardsConfig r = parse("""
                [products."offline-item"]
                displayName = "Item"
                requireOnline = false
                safeToRetry = false
                grant = ["give {player} dirt 1"]
                [products."retried-item"]
                displayName = "Item 2"
                requireOnline = true
                safeToRetry = true
                grant = ["give {player} dirt 1"]
                [products."vip"]
                displayName = "VIP"
                safeToRetry = true
                grant = ["lp user {uuid} parent addtemp vip 30d accumulate"]
                [products."good-item"]
                displayName = "Good"
                requireOnline = true
                safeToRetry = false
                grant = ["give {player} dirt 1"]
                [products."good-rank"]
                displayName = "Rank"
                safeToRetry = true
                grant = ["lp user {uuid} parent add vip"]
                """);

        assertEquals(5, r.products().size(), "warnings never leave a reward out");
        assertTrue(r.problems().isEmpty(), r.problems().toString());
        assertEquals(3, r.warnings().size(), r.warnings().toString());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("offline-item") && w.contains("requireOnline")));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("retried-item") && w.contains("safeToRetry")));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("vip") && w.contains("accumulate")));
        assertFalse(r.warnings().stream().anyMatch(w -> w.contains("good-")));
    }
}
