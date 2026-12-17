package com.mrgregles.bsp_velocity_additions.access;

import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.ServerPing;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T32 / D48: joins, the warning before maintenance, the server list, the time limit, reload. */
class AccessFeatureTest {

    /** Runs tasks only when asked. */
    static final class ManualTicker implements AccessFeature.Ticker {
        final List<Runnable> tasks = new ArrayList<>();
        final List<Boolean> live = new ArrayList<>();

        @Override
        public Runnable every(long millis, Runnable task) {
            int i = tasks.size();
            tasks.add(task);
            live.add(true);
            return () -> live.set(i, false);
        }

        void runAll() {
            for (int i = 0; i < tasks.size(); i++) {
                if (live.get(i)) {
                    tasks.get(i).run();
                }
            }
        }

        long running() {
            return live.stream().filter(b -> b).count();
        }
    }

    static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @TempDir
    Path dir;
    final Logger logger = mock(Logger.class);
    final AtomicLong now = new AtomicLong(1_000_000L);
    final ManualTicker ticker = new ManualTicker();
    final List<Player> online = new ArrayList<>();
    AccessSettings settings;
    AccessState state;
    AccessFeature feature;
    final AtomicInteger changes = new AtomicInteger();

    @BeforeEach
    void setUp() {
        settings = AccessSettings.defaults(PluginConfig.Discord.DEFAULTS);
        state = AccessState.load(dir.resolve(AccessState.FILE_NAME), List.of("bspadmin"), now.get(), logger);
        feature = new AccessFeature(() -> online, settings, Messages.defaults(), state, ticker, now::get,
                () -> settings, Messages::defaults, logger);
        feature.onChange(changes::incrementAndGet);
        feature.startTimers();
    }

    static Player player(String name, boolean bypass) {
        Player p = mock(Player.class);
        when(p.getUsername()).thenReturn(name);
        when(p.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes(name.getBytes()));
        when(p.hasPermission(anyString())).thenReturn(false);
        when(p.hasPermission("bspva.access.bypass")).thenReturn(bypass);
        when(p.getRemoteAddress()).thenReturn(new InetSocketAddress("10.1.2.3", 50000));
        return p;
    }

    String login(Player p) {
        LoginEvent e = new LoginEvent(p);
        feature.onLogin(e);
        return e.getResult().isAllowed() ? null : PLAIN.serialize(e.getResult().getReasonComponent().orElseThrow());
    }

    @Test
    void withNothingOnEveryoneGetsIn() {
        assertEquals(null, login(player("Steve", false)));
    }

    @Test
    void maintenanceRefusesWithScreen1BAndLetsStaffIn() {
        feature.maintenanceOn(0L, "Greg");
        String screen = login(player("Steve", false));
        assertTrue(screen.startsWith("Build Secure Protect"), screen);
        assertTrue(screen.contains("Down for maintenance"));
        assertTrue(screen.contains("Please try again later."));
        assertEquals(null, login(player("Mod", true)), "bypass permission");
        assertEquals(null, login(player("BSPAdmin", false)), "allow list, any case");
    }

    @Test
    void aTimeLimitShowsWhenMaintenanceEnds() {
        feature.maintenanceOn(105L * 60_000L, "Greg");
        assertTrue(login(player("Steve", false)).contains("Back in about 1 h 45 min."));
    }

    @Test
    void theWhitelistRefusesWithScreen2B() {
        feature.whitelist(true, "Greg");
        assertTrue(login(player("Steve", false)).contains("Staff only right now"));
        assertEquals(null, login(player("Mod", true)));
    }

    @Test
    void aJoinAlreadyRefusedByAnotherPluginIsLeftAlone() {
        feature.maintenanceOn(0L, "Greg");
        LoginEvent e = new LoginEvent(player("Steve", false));
        e.setResult(ResultedEvent.ComponentResult.denied(Component.text("other")));
        feature.onLogin(e);
        assertEquals("other", PLAIN.serialize(e.getResult().getReasonComponent().orElseThrow()));
    }

    @Test
    void theSixthTryGetsTheLockoutScreen() {
        feature.whitelist(true, "Greg");
        Player steve = player("Steve", false);
        for (int i = 0; i < 5; i++) {
            login(steve);
        }
        assertTrue(login(steve).contains("Please wait 10 minutes before joining again."));
        feature.whitelist(false, "Greg");
        feature.whitelist(true, "Greg");
        assertTrue(login(steve).contains("Staff only"), "switching both off forgets lockouts");
    }

    @Test
    void theWarningTitlesAndChatsOnlyPlayersWithoutBypassThenDisconnectsThem() {
        Player steve = player("Steve", false);
        Player mod = player("Mod", true);
        online.add(steve);
        online.add(mod);
        AccessFeature.Reply r = feature.maintenanceOn(0L, "Greg");
        assertTrue(r.ok());
        assertTrue(r.plain().contains("disconnected in 60 seconds"), r.plain());
        verify(steve).showTitle(any(Title.class));
        ArgumentCaptor<Component> chat = ArgumentCaptor.forClass(Component.class);
        verify(steve).sendMessage(chat.capture());
        assertEquals("[BSP] Maintenance starts in 60 seconds. You will be disconnected.", PLAIN.serialize(chat.getValue()));
        verify(mod, never()).showTitle(any(Title.class));
        ArgumentCaptor<Component> staff = ArgumentCaptor.forClass(Component.class);
        verify(mod).sendMessage(staff.capture());
        assertEquals("[Access] Maintenance is on; players without bypass are disconnected in 60 seconds.",
                PLAIN.serialize(staff.getValue()));

        now.addAndGet(30_000L);
        ticker.runAll();
        now.addAndGet(20_000L);
        ticker.runAll(); // 10 s left: chat and the second title
        verify(steve, times(2)).showTitle(any(Title.class));
        now.addAndGet(9_000L);
        ticker.runAll(); // 1 s left
        verify(steve, never()).disconnect(any());
        now.addAndGet(1_000L);
        ticker.runAll();
        ArgumentCaptor<Component> screen = ArgumentCaptor.forClass(Component.class);
        verify(steve).disconnect(screen.capture());
        assertTrue(PLAIN.serialize(screen.getValue()).contains("Down for maintenance"));
        verify(mod, never()).disconnect(any());
        verify(steve, times(4)).sendMessage(any(Component.class)); // 60, 30, 10, 1 (5..2 skipped by the big step)
    }

    @Test
    void switchingOffDuringTheWarningCallsItOff() {
        Player steve = player("Steve", false);
        online.add(steve);
        feature.maintenanceOn(0L, "Greg");
        assertTrue(feature.maintenanceOff("Greg").ok());
        ArgumentCaptor<Component> lines = ArgumentCaptor.forClass(Component.class);
        verify(steve, times(2)).sendMessage(lines.capture());
        assertEquals("[BSP] Maintenance was called off. You can keep playing.", PLAIN.serialize(lines.getValue()));
        now.addAndGet(120_000L);
        ticker.runAll();
        verify(steve, never()).disconnect(any());
        assertEquals(0L, feature.countdownEndsAt());
    }

    @Test
    void warnSecondsZeroDisconnectsAtOnce() {
        settings = new AccessSettings(true, "bspva.access.bypass", "bspva.access.admin", List.of(), 0, true,
                AccessSettings.Lockout.DEFAULTS, settings.redis());
        feature = new AccessFeature(() -> online, settings, Messages.defaults(), state, ticker, now::get,
                () -> settings, Messages::defaults, logger);
        Player steve = player("Steve", false);
        online.add(steve);
        feature.maintenanceOn(0L, "Greg");
        verify(steve).disconnect(any());
    }

    @Test
    void theTimeLimitSwitchesMaintenanceOffByItself() {
        feature.maintenanceOn(30L * 60_000L, "Greg");
        int before = changes.get();
        now.addAndGet(29L * 60_000L);
        feature.checkExpiry();
        assertTrue(state.maintenance().on());
        now.addAndGet(60_000L);
        feature.checkExpiry();
        assertFalse(state.maintenance().on());
        assertEquals(before + 1, changes.get());
        assertEquals(null, login(player("Steve", false)));
    }

    @Test
    void anEndedTimeLimitLetsPlayersInEvenBeforeTheCheckRuns() {
        feature.maintenanceOn(60_000L, "Greg");
        now.addAndGet(60_000L);
        assertEquals(null, login(player("Steve", false)));
    }

    @Test
    void repeatedSwitchesSayAlreadyAndChangeNothing() {
        feature.maintenanceOn(0L, "Greg");
        int before = changes.get();
        assertFalse(feature.maintenanceOn(0L, "Greg").ok());
        assertFalse(feature.whitelist(false, "Greg").ok());
        assertEquals(before, changes.get());
    }

    @Test
    void theServerListShowsMaintenanceInRedWithTheReasonOnHover() {
        ServerPing ping = ServerPing.builder().version(new ServerPing.Version(763, "Velocity 1.20.1"))
                .onlinePlayers(3).maximumPlayers(100).description(Component.text("Welcome to BSP!")).build();
        ProxyPingEvent off = new ProxyPingEvent(mock(InboundConnection.class), ping);
        feature.onPing(off);
        assertEquals(763, off.getPing().getVersion().getProtocol());

        feature.maintenanceOn(105L * 60_000L, "Greg");
        ProxyPingEvent on = new ProxyPingEvent(mock(InboundConnection.class), ping);
        feature.onPing(on);
        ServerPing p = on.getPing();
        assertEquals(-1, p.getVersion().getProtocol());
        assertEquals("§cMaintenance", p.getVersion().getName());
        assertEquals(List.of("§cDown for maintenance", "§7Back in about 1 h 45 min."),
                p.getPlayers().orElseThrow().getSample().stream().map(ServerPing.SamplePlayer::getName).toList());
        assertEquals("Welcome to BSP!", PLAIN.serialize(p.getDescriptionComponent()), "the MOTD is untouched");
        assertEquals(3, p.getPlayers().orElseThrow().getOnline());
    }

    @Test
    void allowAndDisallowNameTheirPlayer() {
        Player alex = player("Alex", false);
        online.add(alex);
        assertTrue(feature.allow("alex", "Greg").ok());
        assertEquals(alex.getUniqueId().toString(), state.allowed().stream()
                .filter(a -> a.name().equals("alex")).findFirst().orElseThrow().uuid(), "an online player's uuid is taken at once");
        assertFalse(feature.allow("no name", "Greg").ok());
        assertTrue(feature.disallow("ALEX", "Greg").plain().contains("alex is off the allow list"));
        assertFalse(feature.disallow("alex", "Greg").ok());
    }

    @Test
    void reloadKeepsTheOldSettingsWhenTheFileIsBroken() {
        feature = new AccessFeature(() -> online, settings, Messages.defaults(), state, ticker, now::get,
                () -> { throw new IllegalArgumentException("access.toml could not be read: warnSeconds must be between 0 and 600 (it is 9000)"); },
                Messages::defaults, logger);
        AccessFeature.Reply r = feature.reload();
        assertFalse(r.ok());
        assertEquals("[Access] access.toml could not be read: warnSeconds must be between 0 and 600 (it is 9000). The old settings stay.",
                r.plain(), "the reason is not repeated");
        assertEquals(60, feature.settings().warnSeconds());
    }

    @Test
    void aMaintenanceSwitchedOnAgainIsNotEndedByTheOldTimeLimit() {
        feature.maintenanceOn(60_000L, "Greg");
        now.addAndGet(61_000L);
        // the old one has run out but the 5-second check has not seen it yet; staff switch it on again, with no end
        assertTrue(feature.maintenanceOn(0L, "Mod").ok());
        feature.checkExpiry();
        assertTrue(state.maintenance().on());
        assertEquals("Mod", state.maintenance().by());
        assertTrue(state.endIfExpired(now.get() + 86_400_000L).isEmpty(), "no end set, so it never expires");
    }

    @Test
    void aWarningWhoseMaintenanceWasSwitchedOffElsewhereStops() {
        Player steve = player("Steve", false);
        online.add(steve);
        feature.maintenanceOn(0L, "Greg");
        state.maintenanceOff(); // off without the countdown being told (a race between two threads)
        now.addAndGet(1_000L);
        ticker.runAll();
        assertEquals(0L, feature.countdownEndsAt(), "the Staff Panel no longer sees a warning");
        now.addAndGet(120_000L);
        ticker.runAll();
        verify(steve, never()).disconnect(any());
    }

    @Test
    void theEndOfTheWarningIsPublished() {
        online.add(player("Steve", false));
        feature.maintenanceOn(0L, "Greg");
        int before = changes.get();
        now.addAndGet(60_000L);
        ticker.runAll();
        assertEquals(before + 1, changes.get());
        assertEquals(0L, feature.countdownEndsAt());
    }

    @Test
    void staffAreToldZeroSecondsWhenThereIsNoWarning() {
        settings = new AccessSettings(true, "bspva.access.bypass", "bspva.access.admin", List.of(), 0, true,
                AccessSettings.Lockout.DEFAULTS, settings.redis());
        feature = new AccessFeature(() -> online, settings, Messages.defaults(), state, ticker, now::get,
                () -> settings, Messages::defaults, logger);
        Player mod = player("Mod", true);
        online.add(mod);
        feature.maintenanceOn(0L, "Greg");
        ArgumentCaptor<Component> line = ArgumentCaptor.forClass(Component.class);
        verify(mod).sendMessage(line.capture());
        assertTrue(PLAIN.serialize(line.getValue()).endsWith("disconnected in 0 seconds."), PLAIN.serialize(line.getValue()));
    }

    @Test
    void statusSaysWhatIsOn() {
        feature.maintenanceOn(2L * 3_600_000L, "Greg");
        now.addAndGet(5L * 60_000L);
        String s = feature.status().plain();
        assertTrue(s.contains("Maintenance: on since 5 minutes ago (Greg), ends in 1 h 55 min."), s);
        assertTrue(s.contains("Whitelist: off."));
        verify(logger).info("Access: maintenance on by {}{}", "Greg", ", ends by itself in 2 h");
    }
}
