package com.mrgregles.bsp_velocity_additions.access;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;

import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code /maintenance on [time]|off|status|reload} and {@code /netwhitelist on|off|add <name>|remove <name>|list}
 * (D48 point 5): the console, or staff with {@code adminPermission}. {@code /netwhitelist} rather than
 * {@code /whitelist}, so the game servers' own command is not hidden. {@code /bspmaintenance} is an alias that stays ours
 * even if another plugin (VelocityWhitelist, while both are installed) registers {@code /maintenance} after us.
 */
public final class AccessCommands {

    /** 30m, 2h, 1h30m, 1d: at least a minute, at most 7 days. */
    private static final Pattern TIME = Pattern.compile("^(?:(\\d{1,3})d)?(?:(\\d{1,4})h)?(?:(\\d{1,5})m)?$");
    private static final long MAX_MS = 7L * 24L * 3_600_000L;

    private AccessCommands() {
    }

    static OptionalLong parseTime(String text) {
        Matcher m = TIME.matcher(text.toLowerCase(Locale.ROOT));
        if (text.isEmpty() || !m.matches() || (m.group(1) == null && m.group(2) == null && m.group(3) == null)) {
            return OptionalLong.empty();
        }
        long ms = num(m.group(1)) * 86_400_000L + num(m.group(2)) * 3_600_000L + num(m.group(3)) * 60_000L;
        return ms < 60_000L || ms > MAX_MS ? OptionalLong.empty() : OptionalLong.of(ms);
    }

    private static long num(String g) {
        return g == null ? 0L : Long.parseLong(g);
    }

    static String who(CommandSource source) {
        return source instanceof Player p ? p.getUsername() : "console";
    }

    private static boolean admin(CommandSource source, AccessFeature feature) {
        return source instanceof ConsoleCommandSource || source.hasPermission(feature.settings().adminPermission());
    }

    public static final class Maintenance implements SimpleCommand {
        private final AccessFeature feature;

        public Maintenance(AccessFeature feature) {
            this.feature = feature;
        }

        @Override
        public void execute(Invocation invocation) {
            CommandSource source = invocation.source();
            String[] a = invocation.arguments();
            String sub = a.length == 0 ? "status" : a[0].toLowerCase(Locale.ROOT);
            AccessFeature.Reply reply;
            switch (sub) {
                case "on" -> {
                    if (a.length > 2) {
                        reply = usage();
                    } else if (a.length == 2) {
                        OptionalLong ms = parseTime(a[1]);
                        reply = ms.isEmpty() ? new AccessFeature.Reply(false, feature.messages().render("access.staffBadTime"))
                                : feature.maintenanceOn(ms.getAsLong(), who(source));
                    } else {
                        reply = feature.maintenanceOn(0L, who(source));
                    }
                }
                case "off" -> reply = a.length == 1 ? feature.maintenanceOff(who(source)) : usage();
                case "status" -> reply = a.length <= 1 ? feature.status() : usage();
                case "reload" -> reply = a.length == 1 ? feature.reload() : usage();
                default -> reply = usage();
            }
            source.sendMessage(reply.text());
        }

        private AccessFeature.Reply usage() {
            return new AccessFeature.Reply(false, feature.messages().render("access.staffUsageMaintenance"));
        }

        @Override
        public boolean hasPermission(Invocation invocation) {
            return admin(invocation.source(), feature);
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] a = invocation.arguments();
            if (a.length <= 1) {
                String start = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
                return List.of("on", "off", "status", "reload").stream().filter(s -> s.startsWith(start)).toList();
            }
            if (a.length == 2 && a[0].equalsIgnoreCase("on")) {
                return List.of("30m", "1h", "2h", "6h").stream().filter(s -> s.startsWith(a[1].toLowerCase(Locale.ROOT))).toList();
            }
            return List.of();
        }
    }

    public static final class NetWhitelist implements SimpleCommand {
        private final AccessFeature feature;

        public NetWhitelist(AccessFeature feature) {
            this.feature = feature;
        }

        @Override
        public void execute(Invocation invocation) {
            CommandSource source = invocation.source();
            String[] a = invocation.arguments();
            String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
            AccessFeature.Reply reply = switch (sub) {
                case "on" -> a.length == 1 ? feature.whitelist(true, who(source)) : usage();
                case "off" -> a.length == 1 ? feature.whitelist(false, who(source)) : usage();
                case "add" -> a.length == 2 ? feature.allow(a[1], who(source)) : usage();
                case "remove" -> a.length == 2 ? feature.disallow(a[1], who(source)) : usage();
                case "list" -> a.length == 1 ? feature.list() : usage();
                default -> usage();
            };
            source.sendMessage(reply.text());
        }

        private AccessFeature.Reply usage() {
            return new AccessFeature.Reply(false, feature.messages().render("access.staffUsageWhitelist"));
        }

        @Override
        public boolean hasPermission(Invocation invocation) {
            return admin(invocation.source(), feature);
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] a = invocation.arguments();
            if (a.length <= 1) {
                String start = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
                return List.of("on", "off", "add", "remove", "list").stream().filter(s -> s.startsWith(start)).toList();
            }
            if (a.length == 2 && a[0].equalsIgnoreCase("remove")) {
                String start = a[1].toLowerCase(Locale.ROOT);
                return feature.state().allowed().stream().map(AccessState.Allowed::name)
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(start)).toList();
            }
            return List.of();
        }
    }
}
