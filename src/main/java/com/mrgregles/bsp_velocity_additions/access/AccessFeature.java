package com.mrgregles.bsp_velocity_additions.access;

import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Maintenance mode and the network whitelist on the proxy (task T32, decision D48), replacing VelocityWhitelist.
 * Every change applies at once: the login check reads the state on each join, so nothing needs a restart.
 * <ul>
 *   <li>Joins: refused during maintenance or while the whitelist is on, unless the player is on the allow list or has
 *       the bypass permission; repeated refusals lock the IP and name out for a while.</li>
 *   <li>Maintenance switching on: players without bypass get {@code warnSeconds} of warning (a title and chat), then are
 *       disconnected with the maintenance screen. Staff stay. Switched off during the warning, it is called off.</li>
 *   <li>A time limit ({@code /maintenance on 2h}) switches maintenance off by itself.</li>
 *   <li>The server list shows "Maintenance" in red where the player count is, with the reason on hover (look 4A).</li>
 * </ul>
 * Commands ({@link AccessCommands}) and the Staff Panel ({@link AccessRedis}) both change things through the methods
 * here, which return the reply to show.
 */
public final class AccessFeature {

    /** Runs a task every {@code millis}; the returned runnable cancels it. */
    @FunctionalInterface
    public interface Ticker {
        Runnable every(long millis, Runnable task);
    }

    /** A command's or the panel's answer: whether it changed something it was asked to, and the words to show. */
    public record Reply(boolean ok, Component text) {
        public String plain() {
            return PlainTextComponentSerializer.plainText().serialize(text);
        }
    }

    private static final int[] CHAT_POINTS = {30, 10, 5, 4, 3, 2, 1};
    private static final UUID HOVER_ID = new UUID(0L, 0L);
    private static final long EXPIRY_CHECK_MS = 5_000L;

    private final Supplier<Collection<Player>> players;
    private final AccessState state;
    private final AccessRules rules = new AccessRules();
    private final Ticker ticker;
    private final LongSupplier clock;
    private final Logger logger;
    private final Supplier<AccessSettings> settingsReader;
    private final Supplier<Messages> messagesReader;
    private final List<Runnable> onChange = new CopyOnWriteArrayList<>();

    private volatile AccessSettings settings;
    private volatile Messages messages;

    private final Object countdownLock = new Object();
    private Runnable cancelCountdown;
    private long countdownEndsAt;
    private TreeSet<Integer> chatLeft;
    private TreeSet<Integer> titleLeft;
    private Runnable cancelExpiry;
    private AccessRedis redis;

    AccessFeature(Supplier<Collection<Player>> players, AccessSettings settings, Messages messages, AccessState state,
                  Ticker ticker, LongSupplier clock, Supplier<AccessSettings> settingsReader,
                  Supplier<Messages> messagesReader, Logger logger) {
        this.players = players;
        this.settings = settings;
        this.messages = messages;
        this.state = state;
        this.ticker = ticker;
        this.clock = clock;
        this.settingsReader = settingsReader;
        this.messagesReader = messagesReader;
        this.logger = logger;
    }

    /**
     * Reads {@code access.toml} and {@code access-state.json}, then registers the join check, the server list, the two
     * commands, the time-limit check and the Staff Panel's Redis link. Empty when {@code enabled = false} or a file
     * cannot be read (then joins are not checked here: one error line says why).
     */
    public static Optional<AccessFeature> start(Object plugin, ProxyServer proxy, Path dataDirectory,
                                                PluginConfig.Discord discord, Messages messages,
                                                Function<String, String> environment, Logger logger) {
        AccessSettings settings;
        try {
            settings = AccessSettings.load(dataDirectory, discord, logger);
        } catch (IllegalArgumentException e) {
            logger.error("Access: OFF: {}. Joins are not checked for maintenance or the whitelist until it is fixed and the proxy restarts", e.getMessage());
            return Optional.empty();
        }
        if (!settings.enabled()) {
            logger.info("Access: off (enabled = false in {}); joins are not checked for maintenance or the whitelist",
                    AccessSettings.FILE_NAME);
            return Optional.empty();
        }
        AccessState state;
        try {
            state = AccessState.load(dataDirectory.resolve(AccessState.FILE_NAME), settings.startingAllowList(),
                    System.currentTimeMillis(), logger);
        } catch (IllegalArgumentException e) {
            logger.error("Access: OFF: {}. Fix or delete the file (deleting it switches maintenance and the whitelist off) and restart the proxy",
                    e.getMessage());
            return Optional.empty();
        }
        Ticker ticker = (millis, task) -> {
            ScheduledTask t = proxy.getScheduler().buildTask(plugin, task)
                    .delay(Duration.ofMillis(millis)).repeat(Duration.ofMillis(millis)).schedule();
            return t::cancel;
        };
        AccessFeature feature = new AccessFeature(proxy::getAllPlayers, settings, messages, state, ticker,
                System::currentTimeMillis, () -> AccessSettings.load(dataDirectory, discord, logger),
                () -> Messages.load(dataDirectory, logger), logger);
        proxy.getEventManager().register(plugin, feature);
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("maintenance").aliases("bspmaintenance").plugin(plugin).build(),
                new AccessCommands.Maintenance(feature));
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("netwhitelist").plugin(plugin).build(),
                new AccessCommands.NetWhitelist(feature));
        feature.startTimers();
        AccessState.Maintenance m = state.maintenance();
        long now = System.currentTimeMillis();
        logger.info("Access: on; maintenance {}, whitelist {}, {} on the allow list, bypass permission {}, commands for {}",
                m.activeAt(now) ? "ON" + (m.until() > 0L ? " (ends in " + AccessRules.words(m.until() - now) + ")" : "") : "off",
                state.whitelist().on() ? "ON" : "off", state.allowed().size(), settings.bypassPermission(),
                settings.adminPermission());
        feature.redis = AccessRedis.start(feature, settings.redis(), ticker, proxy::getPlayerCount,
                System::currentTimeMillis, environment, logger).orElse(null);
        return Optional.of(feature);
    }

    /** Starts the time-limit check. Called once, after the listeners are registered. */
    void startTimers() {
        cancelExpiry = ticker.every(EXPIRY_CHECK_MS, this::checkExpiry);
    }

    public void stop() {
        if (redis != null) {
            redis.stop();
        }
        if (cancelExpiry != null) {
            cancelExpiry.run();
        }
        synchronized (countdownLock) {
            if (cancelCountdown != null) {
                cancelCountdown.run();
                cancelCountdown = null;
            }
        }
    }

    /** Called after every change (the Staff Panel's state publish). */
    void onChange(Runnable listener) {
        onChange.add(listener);
    }

    public AccessState state() {
        return state;
    }

    public AccessSettings settings() {
        return settings;
    }

    public Messages messages() {
        return messages;
    }

    /** When the warning before maintenance ends, or 0 when there is none. */
    public long countdownEndsAt() {
        synchronized (countdownLock) {
            return cancelCountdown == null ? 0L : countdownEndsAt;
        }
    }

    public int lockedOutCount() {
        return rules.lockedCount(clock.getAsLong());
    }

    // ------------------------------------------------------------------ joins and the server list

    @Subscribe
    public void onLogin(LoginEvent event) {
        if (!event.getResult().isAllowed()) {
            return; // another plugin refused already
        }
        Player player = event.getPlayer();
        long now = clock.getAsLong();
        AccessState.Maintenance m = state.maintenance();
        boolean maintenance = m.activeAt(now);
        boolean whitelist = state.whitelist().on();
        if (!maintenance && !whitelist) {
            return;
        }
        String ip = ip(player);
        AccessRules.Decision d = rules.decide(maintenance, whitelist, isAllowed(player), ip, player.getUsername(),
                settings.lockout(), now);
        switch (d.outcome()) {
            case ALLOW -> { }
            case MAINTENANCE -> {
                event.setResult(ResultedEvent.ComponentResult.denied(maintenanceScreen(now)));
                logger.info("Access: refused {} ({}): maintenance", player.getUsername(), ip);
            }
            case WHITELIST -> {
                event.setResult(ResultedEvent.ComponentResult.denied(messages.render("access.whitelist")));
                logger.info("Access: refused {} ({}): not on the allow list", player.getUsername(), ip);
            }
            case LOCKED_OUT -> event.setResult(ResultedEvent.ComponentResult.denied(
                    messages.render("access.lockedOut", time(d.lockedMs()))));
        }
        if (d.newlyLocked()) {
            logger.info("Access: {} ({}) locked out for {} after {} refused joins", player.getUsername(), ip,
                    AccessRules.words(settings.lockout().lockoutSeconds() * 1000L), settings.lockout().maxFailures());
        }
    }

    /** Late, so it changes what the MOTD plugin built rather than being replaced by it. */
    @Subscribe(order = PostOrder.LATE)
    public void onPing(ProxyPingEvent event) {
        long now = clock.getAsLong();
        if (!settings.serverList() || !state.maintenance().activeAt(now)) {
            return;
        }
        event.setPing(maintenancePing(event.getPing(), now));
    }

    ServerPing maintenancePing(ServerPing ping, long now) {
        LegacyComponentSerializer legacy = LegacyComponentSerializer.legacySection();
        ServerPing.Builder b = ping.asBuilder();
        // A protocol no client speaks makes the list show the version text, in red, instead of the player count
        b.version(new ServerPing.Version(-1, legacy.serialize(messages.render("access.listVersion"))));
        b.clearSamplePlayers();
        List<ServerPing.SamplePlayer> hover = new ArrayList<>();
        TagResolver ends = ends(now);
        for (String line : messages.raw("access.listHover").split("<newline>|<br>")) {
            if (!line.isBlank()) {
                hover.add(new ServerPing.SamplePlayer(legacy.serialize(renderRaw(line, ends)), HOVER_ID));
            }
        }
        b.samplePlayers(hover.toArray(new ServerPing.SamplePlayer[0]));
        return b.build();
    }

    // ------------------------------------------------------------------ changes (commands and the Staff Panel)

    /** @param durationMs 0 for no end */
    public Reply maintenanceOn(long durationMs, String by) {
        long now = clock.getAsLong();
        long until = durationMs > 0L ? now + durationMs : 0L;
        if (!state.maintenanceOn(now, until, by)) {
            return new Reply(false, messages.render("access.staffAlreadyOn"));
        }
        logger.info("Access: maintenance on by {}{}", by, until > 0L ? ", ends by itself in " + AccessRules.words(durationMs) : "");
        int warn = settings.warnSeconds();
        startCountdown(now, warn);
        changed();
        return new Reply(true, messages.render("access.staffOn",
                Placeholder.unparsed("for", until > 0L ? " for " + AccessRules.words(durationMs) : ""),
                Placeholder.unparsed("time", warn == 0 ? "0 seconds" : AccessRules.words(warn * 1000L))));
    }

    public Reply maintenanceOff(String by) {
        if (!state.maintenanceOff()) {
            return new Reply(false, messages.render("access.staffAlreadyOff"));
        }
        logger.info("Access: maintenance off by {}", by);
        boolean wasCounting = cancelCountdown();
        if (wasCounting) {
            for (Player p : players.get()) {
                if (!isAllowed(p)) {
                    p.sendMessage(messages.render("access.warnCancelled"));
                }
            }
        }
        afterSwitchOff();
        changed();
        return new Reply(true, messages.render("access.staffOff"));
    }

    public Reply whitelist(boolean on, String by) {
        if (!state.whitelist(on, clock.getAsLong(), by)) {
            return new Reply(false, messages.render("access.staffWhitelistAlready",
                    Placeholder.unparsed("state", on ? "on" : "off")));
        }
        logger.info("Access: network whitelist {} by {}", on ? "on" : "off", by);
        if (!on) {
            afterSwitchOff();
        }
        changed();
        return new Reply(true, messages.render("access.staffWhitelist", Placeholder.unparsed("state", on ? "on" : "off")));
    }

    public Reply allow(String name, String by) {
        if (!AccessState.isValidName(name)) {
            return new Reply(false, messages.render("access.staffBadName"));
        }
        Optional<UUID> uuid = players.get().stream().filter(p -> p.getUsername().equalsIgnoreCase(name))
                .map(Player::getUniqueId).findFirst();
        if (!state.add(name, uuid, by, clock.getAsLong())) {
            return new Reply(false, messages.render("access.staffAlreadyListed", Placeholder.unparsed("name", name)));
        }
        logger.info("Access: {} added to the allow list by {}", name, by);
        changed();
        return new Reply(true, messages.render("access.staffAdded", Placeholder.unparsed("name", name)));
    }

    public Reply disallow(String nameOrUuid, String by) {
        Optional<String> removed = state.remove(nameOrUuid);
        if (removed.isEmpty()) {
            return new Reply(false, messages.render("access.staffNotListed", Placeholder.unparsed("name", nameOrUuid)));
        }
        logger.info("Access: {} removed from the allow list by {}", removed.get(), by);
        changed();
        return new Reply(true, messages.render("access.staffRemoved", Placeholder.unparsed("name", removed.get())));
    }

    public Reply status() {
        long now = clock.getAsLong();
        AccessState.Maintenance m = state.maintenance();
        String maintenance;
        if (!m.activeAt(now)) {
            maintenance = "off";
        } else {
            maintenance = "on since " + AccessRules.words(now - m.since()) + " ago"
                    + (m.by().isEmpty() ? "" : " (" + m.by() + ")")
                    + (m.until() > 0L ? ", ends in " + AccessRules.words(m.until() - now) : ", no end set");
        }
        AccessState.Whitelist w = state.whitelist();
        return new Reply(true, messages.render("access.staffStatus",
                Placeholder.unparsed("maintenance", maintenance),
                Placeholder.unparsed("whitelist", w.on() ? "on" + (w.by().isEmpty() ? "" : " (" + w.by() + ")") : "off"),
                Placeholder.unparsed("count", Integer.toString(state.allowed().size())),
                Placeholder.unparsed("locked", Integer.toString(lockedOutCount()))));
    }

    public Reply list() {
        List<String> names = state.allowed().stream().map(AccessState.Allowed::name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        return new Reply(true, messages.render("access.staffList",
                Placeholder.unparsed("count", Integer.toString(names.size())),
                Placeholder.unparsed("names", names.isEmpty() ? "nobody" : String.join(", ", names))));
    }

    /** Re-reads access.toml (all but {@code enabled} and {@code [redis]}) and messages.toml. */
    public Reply reload() {
        try {
            AccessSettings fresh = settingsReader.get();
            messages = messagesReader.get();
            settings = new AccessSettings(settings.enabled(), fresh.bypassPermission(), fresh.adminPermission(),
                    fresh.startingAllowList(), fresh.warnSeconds(), fresh.serverList(), fresh.lockout(), settings.redis());
            logger.info("Access: access.toml and messages.toml re-read");
            return new Reply(true, messages.render("access.staffReloaded"));
        } catch (RuntimeException e) {
            logger.error("Access: {}; the old settings stay", e.getMessage());
            return new Reply(false, messages.render("access.staffReloadFailed",
                    Placeholder.unparsed("reason", String.valueOf(e.getMessage()))));
        }
    }

    // ------------------------------------------------------------------ the warning before maintenance

    private void startCountdown(long now, int warnSeconds) {
        synchronized (countdownLock) {
            if (cancelCountdown != null) {
                cancelCountdown.run();
            }
            countdownEndsAt = now + warnSeconds * 1000L;
            chatLeft = new TreeSet<>();
            titleLeft = new TreeSet<>();
            if (warnSeconds > 0) {
                chatLeft.add(warnSeconds);
                titleLeft.add(warnSeconds);
                for (int s : CHAT_POINTS) {
                    if (s < warnSeconds) {
                        chatLeft.add(s);
                    }
                }
                if (warnSeconds > 10) {
                    titleLeft.add(10);
                }
            }
            cancelCountdown = () -> { };
        }
        for (Player p : players.get()) {
            if (isAllowed(p)) {
                p.sendMessage(messages.render("access.warnStaff",
                        Placeholder.unparsed("time", warnSeconds == 0 ? "0 seconds" : AccessRules.words(warnSeconds * 1000L))));
            }
        }
        tick();
        synchronized (countdownLock) {
            if (cancelCountdown != null) {
                cancelCountdown = ticker.every(1_000L, this::tick);
            }
        }
    }

    /** One second of the warning: the chat lines and titles that are due, then the disconnects at zero. */
    void tick() {
        long now = clock.getAsLong();
        int left;
        List<Integer> chats = new ArrayList<>();
        List<Integer> titles = new ArrayList<>();
        synchronized (countdownLock) {
            if (cancelCountdown == null) {
                return;
            }
            left = (int) Math.max(0L, (countdownEndsAt - now + 999L) / 1000L);
            while (!chatLeft.isEmpty() && chatLeft.last() >= left && left > 0) {
                chats.add(chatLeft.pollLast());
            }
            while (!titleLeft.isEmpty() && titleLeft.last() >= left && left > 0) {
                titles.add(titleLeft.pollLast());
            }
            if (left == 0) {
                cancelCountdown.run();
                cancelCountdown = null;
            }
        }
        if (!state.maintenance().activeAt(now)) {
            cancelCountdown(); // switched off (or ended) without the countdown being told: stop it
            return;
        }
        if (left == 0) {
            int count = 0;
            Component screen = maintenanceScreen(now);
            for (Player p : players.get()) {
                if (!isAllowed(p)) {
                    p.disconnect(screen);
                    count++;
                }
            }
            logger.info("Access: maintenance started; {} player(s) disconnected", count);
            changed(); // the Staff Panel sees the warning has ended
            return;
        }
        // only the last due point is shown, so a late tick never sends a burst
        Integer chat = chats.isEmpty() ? null : chats.get(chats.size() - 1);
        Integer title = titles.isEmpty() ? null : titles.get(titles.size() - 1);
        int warnSeconds = settings.warnSeconds();
        for (Player p : players.get()) {
            if (isAllowed(p)) {
                continue;
            }
            if (chat != null) {
                String key = chat == warnSeconds ? "access.warnChat" : "access.warnChatShort";
                p.sendMessage(messages.render(key, Placeholder.unparsed("time", AccessRules.words(chat * 1000L))));
            }
            if (title != null) {
                p.showTitle(Title.title(messages.render("access.warnTitle"),
                        messages.render("access.warnSubtitle", Placeholder.unparsed("time", AccessRules.words(title * 1000L))),
                        Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(3), Duration.ofMillis(750))));
            }
        }
    }

    /** @return true when a warning was running */
    private boolean cancelCountdown() {
        synchronized (countdownLock) {
            if (cancelCountdown == null) {
                return false;
            }
            cancelCountdown.run();
            cancelCountdown = null;
            return true;
        }
    }

    void checkExpiry() {
        Optional<AccessState.Maintenance> ended = state.endIfExpired(clock.getAsLong());
        if (ended.isPresent()) {
            AccessState.Maintenance m = ended.get();
            logger.info("Access: maintenance ended by itself (the time limit set by {})", m.by().isEmpty() ? "staff" : m.by());
            cancelCountdown();
            afterSwitchOff();
            changed();
        }
    }

    private void afterSwitchOff() {
        if (!state.maintenance().on() && !state.whitelist().on()) {
            rules.clear();
        }
    }

    private void changed() {
        for (Runnable r : onChange) {
            try {
                r.run();
            } catch (RuntimeException e) {
                logger.warn("Access: a change listener failed: {}", e.toString());
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    boolean isAllowed(Player p) {
        return p.hasPermission(settings.bypassPermission()) || state.isAllowed(p.getUniqueId(), p.getUsername());
    }

    Component maintenanceScreen(long now) {
        return messages.render("access.maintenance", ends(now));
    }

    private TagResolver ends(long now) {
        AccessState.Maintenance m = state.maintenance();
        Component ends = m.until() > 0L && m.until() > now
                ? messages.render("access.maintenanceEnds", time(m.until() - now))
                : messages.render("access.maintenanceNoEnd");
        return Placeholder.component("ends", ends);
    }

    private static Component renderRaw(String line, TagResolver... resolvers) {
        return MiniMessage.miniMessage().deserialize(line, resolvers);
    }

    private static TagResolver time(long ms) {
        return Placeholder.unparsed("time", AccessRules.words(ms));
    }

    private static String ip(Player p) {
        InetSocketAddress a = p.getRemoteAddress();
        return a == null || a.getAddress() == null ? "" : a.getAddress().getHostAddress();
    }
}
