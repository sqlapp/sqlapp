/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class OceanBaseMySqlTriggerReaderTest {

	@Test
	void removesOceanBaseHeaderFromActionStatement() {
		// Observed on OceanBase CE 4.3.5.6.
		assertEquals("set NEW.code = concat('t:', NEW.code)", OceanBaseMySqlTriggerReader.body("tt_t",
				"trigger tt_t before insert on tt for each row set NEW.code = concat('t:', NEW.code)"));
		assertEquals("BEGIN\n  SET NEW.a = 1;\nEND", OceanBaseMySqlTriggerReader.body("x",
				"TRIGGER `db`.`my trigger` AFTER UPDATE ON `db`.`Order` FOR EACH ROW\nBEGIN\n  SET NEW.a = 1;\nEND"));
		assertEquals("set @a = 1", OceanBaseMySqlTriggerReader.body("t2",
				"trigger t2 before delete on t for each row follows t1 set @a = 1"));
	}

	@Test
	void keepsMySqlStyleBodiesAndRejectsUnknownHeaders() {
		assertEquals("SET NEW.a = 1", OceanBaseMySqlTriggerReader.body("t", "SET NEW.a = 1"));
		assertEquals("BEGIN END", OceanBaseMySqlTriggerReader.body("t", "BEGIN END"));
		var failure = assertThrows(IllegalStateException.class,
				() -> OceanBaseMySqlTriggerReader.body("t", "trigger t instead of insert on v for each row set @a=1"));
		assertTrue(failure.getMessage().contains("instead of"), failure.getMessage());
	}
}
