package com.mrgregles.bsp_velocity_additions.access;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * What is switched on, kept in {@code access-state.json} so it survives a restart (D48 point 2): maintenance (since
 * when, until when, by whom), the network whitelist, and the allow list. Every change is written at once, atomically.
 * All methods are synchronized: commands, the Staff Panel's Redis link and the login check use it from different
 * threads.
 */
public final class AccessState {

    public static final String FILE_NAME = "access-state.json";

    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Maintenance as it is now. {@code until} 0 means no end set. */
    public record Maintenance(boolean on, long since, long until, String by) {
        static final Maintenance OFF = new Maintenance(false, 0L, 0L, "");

        public boolean activeAt(long now) {
            return on && (until <= 0L || now < until);
        }
    }

    /** The whitelist as it is now. */
    public record Whitelist(boolean on, long since, String by) {
        static final Whitelist OFF = new Whitelist(false, 0L, "");
    }

    /** One allowed player. {@code uuid} is empty until they first join, when it is learnt from the name. */
    public record Allowed(String name, String uuid, String addedBy, long at) {
    }

    /** The JSON file's shape. */
    static final class FileForm {
        MaintenanceForm maintenance = new MaintenanceForm();
        WhitelistForm whitelist = new WhitelistForm();
        List<AllowedForm> allowed = new ArrayList<>();
    }

    /** Plain classes, not records, so any Gson the proxy ships reads them. */
    static final class MaintenanceForm {
        boolean on;
        long since;
        long until;
        String by = "";
    }

    static final class WhitelistForm {
        boolean on;
        long since;
        String by = "";
    }

    static final class AllowedForm {
        String name;
        String uuid;
        String addedBy;
        long at;
    }

    private final Path file;
    private final Logger logger;
    private Maintenance maintenance = Maintenance.OFF;
    private Whitelist whitelist = Whitelist.OFF;
    private final List<Allowed> allowed = new ArrayList<>();

    private AccessState(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /**
     * Reads the file; when there is none yet, starts with maintenance and the whitelist off and {@code startingAllowList}
     * as the allow list, and writes it.
     *
     * @throws IllegalArgumentException when the file exists but cannot be read (it is left as it is)
     */
    public static AccessState load(Path file, List<String> startingAllowList, long now, Logger logger) {
        AccessState state = new AccessState(file, logger);
        if (Files.notExists(file)) {
            for (String name : startingAllowList) {
                state.allowed.add(new Allowed(name, "", "access.toml", now));
            }
            state.save();
            return state;
        }
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            FileForm form = GSON.fromJson(in, FileForm.class);
            if (form == null) {
                throw new IllegalArgumentException(FILE_NAME + " is empty");
            }
            MaintenanceForm m = form.maintenance;
            state.maintenance = m == null || !m.on ? Maintenance.OFF
                    : new Maintenance(true, m.since, Math.max(0L, m.until), nz(m.by));
            WhitelistForm w = form.whitelist;
            state.whitelist = w == null || !w.on ? Whitelist.OFF : new Whitelist(true, w.since, nz(w.by));
            if (form.allowed != null) {
                for (AllowedForm a : form.allowed) {
                    if (a != null && a.name != null && isValidName(a.name)) {
                        state.allowed.add(new Allowed(a.name, uuidOrEmpty(a.uuid), nz(a.addedBy), a.at));
                    }
                }
            }
            return state;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            throw new IllegalArgumentException(FILE_NAME + " could not be read: " + e.getMessage(), e);
        }
    }

    public static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public synchronized Maintenance maintenance() {
        return maintenance;
    }

    public synchronized Whitelist whitelist() {
        return whitelist;
    }

    public synchronized List<Allowed> allowed() {
        return List.copyOf(allowed);
    }

    /** @return false when maintenance was already on (nothing changes, not even the end time) */
    public synchronized boolean maintenanceOn(long now, long until, String by) {
        if (maintenance.activeAt(now)) {
            return false;
        }
        maintenance = new Maintenance(true, now, Math.max(0L, until), nz(by));
        save();
        return true;
    }

    /** @return false when maintenance was already off */
    public synchronized boolean maintenanceOff() {
        if (!maintenance.on()) {
            return false;
        }
        maintenance = Maintenance.OFF;
        save();
        return true;
    }

    /**
     * Switches maintenance off only if its time limit has passed, in one step, so a maintenance switched on again
     * meanwhile is never ended by the old time limit. @return the maintenance that ended
     */
    public synchronized Optional<Maintenance> endIfExpired(long now) {
        if (!maintenance.on() || maintenance.until() <= 0L || now < maintenance.until()) {
            return Optional.empty();
        }
        Maintenance ended = maintenance;
        maintenance = Maintenance.OFF;
        save();
        return Optional.of(ended);
    }

    /** @return false when the whitelist was already in that state */
    public synchronized boolean whitelist(boolean on, long now, String by) {
        if (whitelist.on() == on) {
            return false;
        }
        whitelist = on ? new Whitelist(true, now, nz(by)) : Whitelist.OFF;
        save();
        return true;
    }

    /** @return false when a player with that name (any case) is already listed */
    public synchronized boolean add(String name, Optional<UUID> uuid, String by, long now) {
        if (find(name).isPresent()) {
            return false;
        }
        allowed.add(new Allowed(name, uuid.map(UUID::toString).orElse(""), nz(by), now));
        save();
        return true;
    }

    /** Removes the entry with that name (any case) or uuid. @return the removed entry's name */
    public synchronized Optional<String> remove(String nameOrUuid) {
        for (int i = 0; i < allowed.size(); i++) {
            Allowed a = allowed.get(i);
            if (a.name().equalsIgnoreCase(nameOrUuid) || (!a.uuid().isEmpty() && a.uuid().equalsIgnoreCase(nameOrUuid))) {
                allowed.remove(i);
                save();
                return Optional.of(a.name());
            }
        }
        return Optional.empty();
    }

    /**
     * True when this player is on the allow list. An entry with a uuid matches only that uuid (so a name that changes
     * hands is not let in); an entry without one matches the name, any case, and learns the uuid then. A matched
     * entry's name is updated to the player's current one.
     */
    public synchronized boolean isAllowed(UUID uuid, String name) {
        String id = uuid.toString();
        for (int i = 0; i < allowed.size(); i++) {
            Allowed a = allowed.get(i);
            boolean match = a.uuid().isEmpty() ? a.name().equalsIgnoreCase(name) : a.uuid().equalsIgnoreCase(id);
            if (match) {
                if (a.uuid().isEmpty() || !a.name().equals(name)) {
                    allowed.set(i, new Allowed(name, id, a.addedBy(), a.at()));
                    save();
                }
                return true;
            }
        }
        return false;
    }

    private Optional<Allowed> find(String name) {
        return allowed.stream().filter(a -> a.name().equalsIgnoreCase(name)).findFirst();
    }

    private void save() {
        FileForm form = new FileForm();
        form.maintenance.on = maintenance.on();
        form.maintenance.since = maintenance.since();
        form.maintenance.until = maintenance.until();
        form.maintenance.by = maintenance.by();
        form.whitelist.on = whitelist.on();
        form.whitelist.since = whitelist.since();
        form.whitelist.by = whitelist.by();
        for (Allowed a : allowed) {
            AllowedForm f = new AllowedForm();
            f.name = a.name();
            f.uuid = a.uuid();
            f.addedBy = a.addedBy();
            f.at = a.at();
            form.allowed.add(f);
        }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(form, out);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            logger.error("Access: could not write {} ({}); the change applies until the proxy restarts", file, e.toString());
        }
    }

    private static String uuidOrEmpty(String s) {
        if (s == null || s.isBlank()) {
            return "";
        }
        try {
            return UUID.fromString(s.trim()).toString();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
