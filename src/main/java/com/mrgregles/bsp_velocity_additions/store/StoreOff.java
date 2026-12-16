package com.mrgregles.bsp_velocity_additions.store;

import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;

/**
 * B18: a store that is switched on but cannot start (a broken {@code store-rewards.toml} or {@code store.toml}, missing
 * secrets, unusable database settings) stays off, as before, so nothing is given wrongly. It no longer disappears:
 * {@code /store} answers "not available", {@code /storeadmin} gives staff the reason, and staff with
 * {@link StoreAdminCommand#PERMISSION} are told when they join the network.
 */
public final class StoreOff {

    static final String KEY = StoreAdminCommand.P + "storeOff";
    private static final int MAX_REASON = 300;

    private final Messages messages;
    private final String reason;

    private StoreOff(Messages messages, String reason) {
        this.messages = messages;
        this.reason = reason;
    }

    /** The first line of a reason, cut to {@link #MAX_REASON} characters (a TOML error can be long). */
    static String shorten(String reason) {
        String r = reason == null ? "unknown reason" : reason.strip();
        int nl = r.indexOf('\n');
        if (nl > 0) {
            r = r.substring(0, nl).strip();
        }
        return r.length() > MAX_REASON ? r.substring(0, MAX_REASON) + "…" : r;
    }

    static void register(Object plugin, ProxyServer proxy, Messages messages, String why, Logger logger) {
        String reason = shorten(why);
        logger.error("Store: OFF: {}. /store answers \"not available\" and staff are told when they join; fix it and restart "
                + "the proxy.", reason);
        StoreOff off = new StoreOff(messages, reason);
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("store").plugin(plugin).build(),
                (SimpleCommand) inv -> inv.source().sendMessage(messages.render(StoreCommand.P + "unavailable")));
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("storeadmin").plugin(plugin).build(),
                new SimpleCommand() {
                    @Override
                    public void execute(Invocation inv) {
                        inv.source().sendMessage(off.line());
                    }

                    @Override
                    public boolean hasPermission(Invocation inv) {
                        return isStaff(inv.source());
                    }
                });
        proxy.getEventManager().register(plugin, off);
    }

    private static boolean isStaff(CommandSource s) {
        return s instanceof ConsoleCommandSource || s.hasPermission(StoreAdminCommand.PERMISSION);
    }

    Component line() {
        return messages.render(KEY, Placeholder.unparsed("reason", reason));
    }

    /** Staff joining the network (not switching servers) are told the store is off and why. */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        if (event.getPreviousServer() == null && event.getPlayer().hasPermission(StoreAdminCommand.PERMISSION)) {
            event.getPlayer().sendMessage(line());
        }
    }
}
