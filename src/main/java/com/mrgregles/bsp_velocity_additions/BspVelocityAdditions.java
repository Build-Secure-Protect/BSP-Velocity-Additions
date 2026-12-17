package com.mrgregles.bsp_velocity_additions;

import com.google.inject.Inject;
import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import com.mrgregles.bsp_velocity_additions.access.AccessFeature;
import com.mrgregles.bsp_velocity_additions.chat.ChatHistory;
import com.mrgregles.bsp_velocity_additions.chat.ChatRelayFeature;
import com.mrgregles.bsp_velocity_additions.discord.DiscordFeature;
import com.mrgregles.bsp_velocity_additions.kick.NetworkKickFeature;
import com.mrgregles.bsp_velocity_additions.journeymap.WorldIdFeature;
import com.mrgregles.bsp_velocity_additions.journeymap.WorldIds;
import com.mrgregles.bsp_velocity_additions.joinleave.JoinLeaveFeature;
import com.mrgregles.bsp_velocity_additions.players.PlayersCommand;
import com.mrgregles.bsp_velocity_additions.reset.PlayerResetFeature;
import com.mrgregles.bsp_velocity_additions.reset.SeasonResetFeature;
import com.mrgregles.bsp_velocity_additions.store.StoreConfig;
import com.mrgregles.bsp_velocity_additions.store.StoreFeature;
import com.mrgregles.bsp_velocity_additions.web.StatusEndpoint;
import com.mrgregles.bsp_velocity_additions.web.WebServer;
import com.mrgregles.bsp_velocity_additions.tablist.LuckPermsPrefixes;
import com.mrgregles.bsp_velocity_additions.tablist.NameFormatter;
import com.mrgregles.bsp_velocity_additions.tablist.PrefixProvider;
import com.mrgregles.bsp_velocity_additions.tablist.RankRefresher;
import com.mrgregles.bsp_velocity_additions.tablist.TabListFeature;
import com.velocitypowered.api.command.CommandMeta;
import com.mrgregles.bsp_velocity_additions.lastserver.InitialServerChooser;
import com.mrgregles.bsp_velocity_additions.lastserver.JsonLastServerStore;
import com.mrgregles.bsp_velocity_additions.lastserver.LastServerFeature;
import com.mrgregles.bsp_velocity_additions.lastserver.LastServerStore;
import com.mrgregles.bsp_velocity_additions.lastserver.ServerReachability;
import com.mrgregles.bsp_velocity_additions.lastserver.VelocityRememberServerImport;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * Entry point of BSP-Velocity Additions, a plugin for the Velocity proxy of the Build Secure Protect network.
 * Features arrive one task at a time; see docs/ and the vault section "BSP-Velocity Additions".
 */
@Plugin(
        id = BspVelocityAdditions.ID,
        name = "BSP-Velocity Additions",
        version = BuildConstants.VERSION,
        description = "Last server, shared chat, network tab list, join/leave messages, JourneyMap world ids, the Discord bot, the Fourthwall store, and maintenance mode with a network whitelist for the BSP proxy.",
        url = "https://github.com/Build-Secure-Protect",
        authors = {"Mrgregles"},
        dependencies = {@Dependency(id = "luckperms", optional = true)}
)
public final class BspVelocityAdditions {

    public static final String ID = "bsp_velocity_additions";

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;

    private PluginConfig config = PluginConfig.defaults();
    private Messages messages = Messages.defaults();
    private LastServerStore lastServers;
    private LastServerFeature lastServerFeature;
    private DiscordFeature discord;
    private PlayerResetFeature playerReset;
    private StoreFeature storeFeature;
    private AccessFeature access;
    /** The shared web server, when the status endpoint is on (D47); otherwise the store opens its own. */
    private WebServer web;
    private ExecutorService webThreads;

    @Inject
    public BspVelocityAdditions(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        config = PluginConfig.load(dataDirectory, logger);
        messages = Messages.load(dataDirectory, logger);
        logger.info("BSP-Velocity Additions {} starting; {} backend server(s) registered; data in {}",
                BuildConstants.VERSION, proxy.getAllServers().size(), dataDirectory);
        if (config.lastServer().enabled()) {
            startLastServer(config.lastServer());
        } else {
            logger.info("lastServer.enabled is false; players start where velocity.toml sends them");
        }
        if (config.joinLeave().enabled()) {
            proxy.getEventManager().register(this, new JoinLeaveFeature(proxy, config.joinLeave(), messages, logger));
            logger.info("Join and leave lines: on, silent permission {}",
                    config.joinLeave().hasSilentPermission() ? config.joinLeave().silentPermission() : "none");
        } else {
            logger.info("joinLeave.enabled is false; no network join or leave lines");
        }
        if (config.chat().enabled()) {
            proxy.getChannelRegistrar().register(ChatRelayFeature.IDENTIFIER);
            ChatHistory history = ChatHistory.of(config.chatHistory(), Clock.systemUTC());
            proxy.getEventManager().register(this, new ChatRelayFeature(proxy, config.chat(), config.players(), messages, history, logger));
            logger.info("Shared chat: on, listening on {} (needs proxy.relayChat = true in BSP-Core on every backend)",
                    ChatRelayFeature.CHANNEL);
            if (config.chatHistory().enabled()) {
                logger.info("Chat history: on, the last {} line(s) of the last {} min for players joining the network",
                        config.chatHistory().lines(), config.chatHistory().maxAgeMinutes());
            } else {
                logger.info("chatHistory.enabled is false; joining players see no earlier chat");
            }
        } else {
            logger.info("chat.enabled is false; no shared chat");
        }
        if (config.tabList().enabled() || config.players().enabled()) {
            PrefixProvider prefixes = LuckPermsPrefixes.detect(logger);
            NameFormatter names = new NameFormatter(config.tabList(), messages, prefixes);
            if (prefixes != PrefixProvider.NONE && config.tabList().rankRefreshSeconds() > 0) {
                RankRefresher ranks = new RankRefresher(proxy, prefixes);
                proxy.getScheduler().buildTask(this, ranks::reloadAll)
                        .repeat(Duration.ofSeconds(config.tabList().rankRefreshSeconds()))
                        .schedule();
                logger.info("Ranks: reloaded from LuckPerms every {} s", config.tabList().rankRefreshSeconds());
            }
            if (config.tabList().enabled()) {
                TabListFeature tabList = new TabListFeature(proxy, messages, names);
                proxy.getEventManager().register(this, tabList);
                proxy.getScheduler().buildTask(this, tabList::refreshAll)
                        .repeat(Duration.ofSeconds(config.tabList().refreshSeconds()))
                        .schedule();
                logger.info("Network tab list: on, refreshing every {} s", config.tabList().refreshSeconds());
            }
            if (config.players().enabled()) {
                CommandMeta meta = proxy.getCommandManager().metaBuilder("players").aliases("online").plugin(this).build();
                proxy.getCommandManager().register(meta, new PlayersCommand(proxy, config.players(), messages, names));
                logger.info("/players: on, server breakdown for {}", config.players().hasServersPermission()
                        ? config.players().serversPermission() : "the console only");
            }
        }
        // Registered either way, so the channel never passes through to clients (see NetworkKickFeature)
        proxy.getChannelRegistrar().register(NetworkKickFeature.IDENTIFIER);
        proxy.getEventManager().register(this, new NetworkKickFeature(proxy, config.networkKick().enabled(), logger));
        if (config.networkKick().enabled()) {
            logger.info("Network kicks: on, listening on {} (BSP-Server Utilities)", NetworkKickFeature.CHANNEL);
        } else {
            logger.info("networkKick.enabled is false; {} is dropped and BSP-Server Utilities kicks players itself",
                    NetworkKickFeature.CHANNEL);
        }
        if (config.journeyMap().enabled()) {
            startJourneyMap(config.journeyMap());
        } else {
            logger.info("journeyMap.enabled is false; JourneyMap world ids come from the servers, if any");
        }
        access = AccessFeature.start(this, proxy, dataDirectory, config.discord(), messages, System::getenv, logger).orElse(null);
        discord = DiscordFeature.start(config.discord(), messages, dataDirectory, System::getenv, logger).orElse(null);
        web = startStatus(config.status());
        storeFeature = StoreFeature.start(this, proxy, dataDirectory, System::getenv, messages, logger, web).orElse(null);
        SeasonResetFeature seasonReset = null;
        if (config.seasonReset().enabled()) {
            seasonReset = SeasonResetFeature.create(lastServerFeature == null ? null : lastServerFeature::forgetAll,
                    proxy::getAllPlayers, messages, dataDirectory, logger);
        } else {
            logger.info("seasonReset.enabled is false; a season reset by BSP-Core does not disconnect players or forget last servers here");
        }
        playerReset = PlayerResetFeature.start(config.playerReset(),
                lastServerFeature == null ? null : lastServerFeature::forget,
                seasonReset, proxy::getPlayer, System::getenv, logger).orElse(null);
    }

    /** The website's player count (D47): on the shared web server, at the address in store.toml's [http]. */
    private WebServer startStatus(PluginConfig.Status status) {
        if (!status.enabled()) {
            logger.info("status.enabled is false; no public player count");
            return null;
        }
        StoreConfig.Http http = StoreConfig.load(dataDirectory, logger).http();
        if (status.path().equals(http.path())) {
            logger.error("status.path {} is the Fourthwall webhook's path; the player count stays off", status.path());
            return null;
        }
        ExecutorService threads = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "BSP Web");
            t.setDaemon(true);
            return t;
        });
        try {
            WebServer server = WebServer.start(http.bind(), http.port(), threads, logger);
            String silent = config.joinLeave().hasSilentPermission() ? config.joinLeave().silentPermission() : "";
            StatusEndpoint endpoint = new StatusEndpoint(() -> StatusEndpoint.count(proxy.getAllPlayers(), silent),
                    () -> proxy.getConfiguration().getShowMaxPlayers(), status.allowedOrigins(), logger);
            server.route(status.path(), endpoint::handle);
            webThreads = threads;
            logger.info("Public player count: on, GET {} on {}:{} for {}", status.path(), http.bind(), http.port(),
                    String.join(", ", status.allowedOrigins()));
            return server;
        } catch (IOException | RuntimeException e) {
            threads.shutdown();
            logger.error("Public player count: could not listen on {}:{} ({}); it stays off", http.bind(), http.port(),
                    e.toString());
            return null;
        }
    }

    private void startJourneyMap(PluginConfig.JourneyMap settings) {
        WorldIds ids = new WorldIds(settings.worldIds(), logger);
        WorldIdFeature.Later later = (millis, task) -> proxy.getScheduler().buildTask(this, task)
                .delay(Duration.ofMillis(millis)).schedule();
        proxy.getChannelRegistrar().register(WorldIdFeature.IDENTIFIER);
        proxy.getEventManager().register(this, new WorldIdFeature(settings, ids, later, logger));
        logger.info("JourneyMap world ids: on, answered by the proxy on {}, sent again {} ms after a switch{}{}",
                WorldIdFeature.CHANNEL, settings.switchResendDelayMs(),
                settings.debug() ? ", debug on" : "", settings.debugAllChannels() ? ", channel debug on" : "");
        for (RegisteredServer server : proxy.getAllServers()) {
            String name = server.getServerInfo().getName();
            logger.info("JourneyMap world id for {}: {}{}", name, ids.idOf(name), ids.isOverridden(name) ? " (from config)" : "");
        }
    }

    private void startLastServer(PluginConfig.LastServer settings) {
        JsonLastServerStore store = new JsonLastServerStore(dataDirectory.resolve(JsonLastServerStore.FILE_NAME),
                task -> proxy.getScheduler().buildTask(this, task).schedule(), logger);
        lastServers = store;
        if (settings.importVelocityRememberServer()) {
            Path pluginsFolder = dataDirectory.toAbsolutePath().getParent();
            if (pluginsFolder != null) {
                VelocityRememberServerImport.importOnce(store, pluginsFolder.resolve(VelocityRememberServerImport.RELATIVE_PATH),
                        dataDirectory.resolve(VelocityRememberServerImport.DONE_MARKER), logger);
            }
        }
        ServerReachability reachability = new ServerReachability(logger,
                task -> proxy.getScheduler().buildTask(this, task).schedule(), proxy);
        InitialServerChooser chooser = new InitialServerChooser(settings, this::server, reachability::isReachable,
                () -> proxy.getConfiguration().getAttemptConnectionOrder());
        lastServerFeature = new LastServerFeature(settings, store, reachability, chooser, logger);
        proxy.getEventManager().register(this, lastServerFeature);
        proxy.getScheduler().buildTask(this, () -> reachability.refresh(proxy))
                .repeat(Duration.ofSeconds(settings.pingSeconds()))
                .schedule();
        logger.info("Last server: on, {} player(s) remembered, pinging servers every {} s, fallback {}",
                store.size(), settings.pingSeconds(),
                settings.hasFallbackServer() ? settings.fallbackServer() : "the first reachable 'try' server");
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (playerReset != null) {
            playerReset.stop();
        }
        if (lastServers != null) {
            lastServers.flush();
        }
        if (discord != null) {
            discord.stop();
        }
        if (storeFeature != null) {
            storeFeature.stop();
        }
        if (access != null) {
            access.stop();
        }
        if (web != null) {
            web.close();
        }
        if (webThreads != null) {
            webThreads.shutdown();
        }
        logger.info("BSP-Velocity Additions stopped");
    }

    private Optional<RegisteredServer> server(String name) {
        return proxy.getServer(name);
    }

    public ProxyServer proxy() {
        return proxy;
    }

    public Path dataDirectory() {
        return dataDirectory;
    }

    public PluginConfig config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }
}
