package com.mrgregles.bsp_velocity_additions.access;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** D48 point 2: the state survives a restart; the allow list's name and UUID rules. */
class AccessStateTest {

    @TempDir
    Path dir;
    final Logger logger = mock(Logger.class);

    AccessState fresh(List<String> start) {
        return AccessState.load(dir.resolve(AccessState.FILE_NAME), start, 1000L, logger);
    }

    @Test
    void theStartingAllowListIsUsedOnlyWhenThereIsNoFileYet() {
        AccessState s = fresh(List.of("bspadmin", "mrgregles"));
        assertEquals(2, s.allowed().size());
        assertTrue(Files.exists(dir.resolve(AccessState.FILE_NAME)));
        s.remove("mrgregles");
        AccessState again = fresh(List.of("bspadmin", "mrgregles", "someone"));
        assertEquals(List.of("bspadmin"), again.allowed().stream().map(AccessState.Allowed::name).toList());
    }

    @Test
    void maintenanceAndTheWhitelistSurviveARestart() {
        AccessState s = fresh(List.of());
        assertTrue(s.maintenanceOn(5000L, 9000L, "Greg"));
        assertTrue(s.whitelist(true, 5000L, "Greg"));
        AccessState again = fresh(List.of());
        assertEquals(new AccessState.Maintenance(true, 5000L, 9000L, "Greg"), again.maintenance());
        assertTrue(again.whitelist().on());
        assertTrue(again.maintenance().activeAt(8999L));
        assertFalse(again.maintenance().activeAt(9000L));
    }

    @Test
    void switchingOnTwiceKeepsTheFirstEndTime() {
        AccessState s = fresh(List.of());
        assertTrue(s.maintenanceOn(1000L, 0L, "a"));
        assertFalse(s.maintenanceOn(2000L, 5000L, "b"));
        assertEquals(0L, s.maintenance().until());
        assertTrue(s.maintenanceOff());
        assertFalse(s.maintenanceOff());
    }

    @Test
    void aNameEntryLearnsTheUuidAtFirstJoinAndThenOnlyThatUuidMatches() {
        AccessState s = fresh(List.of("BSPAdmin"));
        UUID real = UUID.randomUUID();
        assertTrue(s.isAllowed(real, "bspadmin"));
        assertEquals(real.toString(), s.allowed().get(0).uuid());
        assertFalse(s.isAllowed(UUID.randomUUID(), "bspadmin"), "the name changed hands");
        assertTrue(s.isAllowed(real, "NewName"), "the same player after a name change");
        assertEquals("NewName", fresh(List.of()).allowed().get(0).name());
    }

    @Test
    void addAndRemoveIgnoreCaseAndRemoveTakesAUuid() {
        AccessState s = fresh(List.of());
        UUID id = UUID.randomUUID();
        assertTrue(s.add("Steve", Optional.of(id), "console", 1L));
        assertFalse(s.add("STEVE", Optional.empty(), "console", 1L));
        assertEquals(Optional.of("Steve"), s.remove(id.toString()));
        assertTrue(s.add("Alex", Optional.empty(), "console", 1L));
        assertEquals(Optional.of("Alex"), s.remove("alex"));
        assertEquals(Optional.empty(), s.remove("alex"));
    }

    @Test
    void anUnreadableFileIsRefusedAndLeftAsItIs() throws Exception {
        Files.writeString(dir.resolve(AccessState.FILE_NAME), "{not json");
        assertThrows(IllegalArgumentException.class, () -> fresh(List.of()));
        assertEquals("{not json", Files.readString(dir.resolve(AccessState.FILE_NAME)));
    }

    @Test
    void namesMustBeMinecraftNames() {
        assertTrue(AccessState.isValidName("a_B9"));
        assertFalse(AccessState.isValidName("no name"));
        assertFalse(AccessState.isValidName("seventeen_chars_x"));
        assertFalse(AccessState.isValidName(""));
    }
}
