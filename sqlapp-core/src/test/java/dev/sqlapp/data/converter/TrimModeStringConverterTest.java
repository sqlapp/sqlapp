/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class TrimModeStringConverterTest {
	@Test void trimsConsistentlyInBothDirections() {
		String value = " \tvalue\r\n";
		assertEquals(value, new TrimModeStringConverter("NONE").format(value));
		assertEquals("value\r\n", new TrimModeStringConverter("START").format(value));
		assertEquals(" \tvalue", new TrimModeStringConverter("END").format(value));
		assertEquals("value", new TrimModeStringConverter("BOTH").convertObject(value));
		assertEquals("", new TrimModeStringConverter("BOTH").format(" \t"));
		assertNull(new TrimModeStringConverter("BOTH").convertObject(null));
		assertEquals("\u3000value\u3000", new TrimModeStringConverter("BOTH").format("\u3000value\u3000"));
		assertThrows(IllegalArgumentException.class, () -> new TrimModeStringConverter("invalid"));
	}
}
