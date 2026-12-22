package com.perfsage.jmeter.reveal;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UlidTest {

    @Test
    void producesSortableUniqueCrockfordIds() {
        Set<String> seen = new HashSet<>();
        String previous = Ulid.at(1_700_000_000_000L);
        for (int i = 0; i < 1_000; i++) {
            String id = Ulid.next();
            assertEquals(26, id.length());
            assertTrue(id.matches("[0-9A-HJKMNP-TV-Z]{26}"), id);
            assertTrue(seen.add(id));
        }
        assertTrue(previous.compareTo(Ulid.next()) < 0, "later timestamps sort later");
        assertTrue(Ulid.at(0).startsWith("0000000000"));
    }
}
