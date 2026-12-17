package com.mrgregles.bsp_velocity_additions.access;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mrgregles.bsp_velocity_additions.config.Messages;
import com.mrgregles.bsp_velocity_additions.config.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** D48 point 1: the Staff Panel's Redis contract (docs/API.md). */
class AccessRedisTest {

    static final class ListSink implements AccessRedis.Sink {
        final List<String> keys = new ArrayList<>();
        final List<String> published = new ArrayList<>();
        boolean broken;

        @Override
        public void setExpiring(String key, String value, long seconds) throws IOException {
            if (broken) {
                throw new IOException("down");
            }
            assertEquals(180L, seconds);
            keys.add(key + "=" + value);
        }

        @Override
        public void publish(String channel, String message) throws IOException {
            if (broken) {
                throw new IOException("down");
            }
            published.add(channel + "=" + message);
        }

        JsonObject last() {
            String s = published.get(published.size() - 1);
            return JsonParser.parseString(s.substring(s.indexOf('=') + 1)).getAsJsonObject();
        }
    }

    @TempDir
    Path dir;
    final Logger logger = mock(Logger.class);
    final ListSink sink = new ListSink();
    AccessFeature feature;
    AccessRedis link;

    @BeforeEach
    void setUp() {
        AccessSettings s = AccessSettings.defaults(PluginConfig.Discord.DEFAULTS);
        AccessState state = AccessState.load(dir.resolve(AccessState.FILE_NAME), List.of("bspadmin"), 1L, logger);
        feature = new AccessFeature(List::of, s, Messages.defaults(), state, (ms, t) -> () -> { }, () -> 5_000L,
                () -> s, Messages::defaults, logger);
        link = new AccessRedis(feature, s.redis(), sink, () -> 7, () -> 5_000L, logger);
        feature.onChange(link::publishChange);
    }

    @Test
    void maintenanceOnFromThePanelIsDoneAndAnsweredOnceWithItsResult() {
        assertTrue(link.onMessage("{\"v\":1,\"id\":\"abc\",\"kind\":\"maintenance_on\",\"minutes\":120,\"by\":\"Greg\"}"));
        assertEquals(1, sink.published.size(), "one publish: the state with the result");
        assertTrue(sink.published.get(0).startsWith("bsp_velocity_additions:access_state="));
        assertTrue(sink.keys.get(0).startsWith("bsp_velocity_additions:access_state="));
        JsonObject s = sink.last();
        assertEquals(1, s.get("v").getAsInt());
        JsonObject m = s.getAsJsonObject("maintenance");
        assertTrue(m.get("on").getAsBoolean());
        assertEquals(5_000L + 7_200_000L, m.get("until").getAsLong());
        assertEquals("Greg (Staff Panel)", m.get("by").getAsString());
        assertEquals(5_000L + 60_000L, m.get("warningEndsAt").getAsLong());
        assertEquals(7, s.get("online").getAsInt());
        assertEquals("bspadmin", s.getAsJsonArray("allowed").get(0).getAsJsonObject().get("name").getAsString());
        JsonObject r = s.getAsJsonObject("result");
        assertEquals("abc", r.get("id").getAsString());
        assertTrue(r.get("ok").getAsBoolean());
        assertTrue(r.get("message").getAsString().startsWith("[Access] Maintenance is on for 2 h."));
    }

    @Test
    void aCommandThatChangesNothingIsAnsweredNotOk() {
        link.onMessage("{\"v\":1,\"id\":\"x\",\"kind\":\"maintenance_off\"}");
        assertFalse(sink.last().getAsJsonObject("result").get("ok").getAsBoolean());
    }

    @Test
    void stateAsksForTheStateWithoutAResult() {
        assertTrue(link.onMessage("{\"v\":1,\"kind\":\"state\"}"));
        assertFalse(sink.last().has("result"));
    }

    @Test
    void allowListCommandsWork() {
        link.onMessage("{\"v\":1,\"id\":\"1\",\"kind\":\"allow_add\",\"name\":\"Steve\"}");
        assertEquals(2, sink.last().getAsJsonArray("allowed").size());
        link.onMessage("{\"v\":1,\"id\":\"2\",\"kind\":\"allow_remove\",\"name\":\"steve\"}");
        assertEquals(1, sink.last().getAsJsonArray("allowed").size());
        link.onMessage("{\"v\":1,\"id\":\"3\",\"kind\":\"whitelist_on\"}");
        assertTrue(sink.last().getAsJsonObject("whitelist").get("on").getAsBoolean());
    }

    @Test
    void otherVersionsKindsAndJunkAreIgnored() {
        assertFalse(link.onMessage("{\"v\":2,\"kind\":\"maintenance_on\"}"));
        assertFalse(link.onMessage("{\"v\":1,\"kind\":\"restart_everything\"}"));
        assertFalse(link.onMessage("{\"v\":1,\"kind\":\"maintenance_on\",\"minutes\":-5}"));
        assertFalse(link.onMessage("not json"));
        assertFalse(link.onMessage("[1,2]"));
        assertTrue(sink.published.isEmpty());
        assertFalse(feature.state().maintenance().on());
    }

    @Test
    void aChangeMadeOnTheProxyIsPublishedWithoutAResult() {
        feature.maintenanceOn(0L, "console");
        assertEquals(1, sink.published.size());
        assertFalse(sink.last().has("result"));
    }

    @Test
    void controlCharactersInByAreRemoved() {
        link.onMessage("{\"v\":1,\"id\":\"i\",\"kind\":\"maintenance_on\",\"by\":\"Gr\\neg\"}");
        assertEquals("Greg (Staff Panel)", sink.last().getAsJsonObject("maintenance").get("by").getAsString());
    }

    @Test
    void redisFailingIsLoggedOnceAndRecoveryOnce() {
        sink.broken = true;
        link.publish(null);
        link.publish(null);
        verify(logger, times(1)).warn(anyString(), any(Object.class));
        sink.broken = false;
        link.publish(null);
        verify(logger).info("Access: publishing the state to Redis works again");
    }
}
