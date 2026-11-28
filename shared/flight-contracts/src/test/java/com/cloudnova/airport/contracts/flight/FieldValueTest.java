package com.cloudnova.airport.contracts.flight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FieldValueTest {

    @Test
    void statesAreDistinct() {
        assertEquals(FieldValue.State.PRESENT, FieldValue.present("X").state());
        assertEquals(FieldValue.State.MISSING, FieldValue.<String>missing().state());
        assertEquals(FieldValue.State.CLEARED, FieldValue.<String>cleared().state());
        FieldValue<String> invalid = FieldValue.invalid("bad");
        assertEquals(FieldValue.State.INVALID, invalid.state());
        assertEquals("bad", invalid.invalidReason());
    }

    @Test
    void presentRequiresValue() {
        assertThrows(NullPointerException.class, () -> FieldValue.present(null));
    }

    @Test
    void valueOrNullOnlyForPresent() {
        assertNull(FieldValue.<String>missing().valueOrNull());
        assertEquals("X", FieldValue.present("X").valueOrNull());
    }

    @Test
    void equalityDistinguishesMissingAndCleared() {
        assertTrue(!FieldValue.<String>missing().equals(FieldValue.<String>cleared()));
    }
}
