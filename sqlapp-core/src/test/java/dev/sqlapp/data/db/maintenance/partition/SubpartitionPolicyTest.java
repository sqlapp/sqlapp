/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Table;

class SubpartitionPolicyTest {
	@Test
	void resolvesExactColumnBeforeAnUnambiguousCaseInsensitiveSpelling() {
		Table table = new Table("events");
		table.getColumns().add("tenant_id");
		table.getColumns().add("TENANT_ID");
		assertEquals("tenant_id", new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4)
				.resolveColumn(table).getName());
		assertEquals("TENANT_ID", new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4)
				.resolveColumn(table).getName());
		assertThrows(IllegalArgumentException.class,
				() -> new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "Tenant_Id", 4).resolveColumn(table));
		table.getColumns().remove("tenant_id");
		assertEquals("TENANT_ID", new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4)
				.resolveColumn(table).getName());
		assertThrows(IllegalArgumentException.class,
				() -> new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "missing", 4).resolveColumn(table));
	}
}
