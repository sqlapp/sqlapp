/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.DomainColumn;
import dev.sqlapp.data.schemas.DomainCheckConstraint;
import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;

class OracleDomainDependenciesTest {
	private Domain domain(String name, String dependencies) throws Exception {
		Domain domain = new Domain(name).setSchemaName("APP").setDefinition("CREATE DOMAIN APP." + name + " AS NUMBER");
		if (dependencies != null)
			domain.getSpecifics().put(OracleDomainDependencies.DEPENDENCIES, dependencies);
		return SchemaUtils.readXml(new java.io.StringReader(domain.asXml()));
	}

	@Test
	void createsDependenciesFirstAfterXml() throws Exception {
		var dependent = domain("A", "[[\"APP\",\"Z\"],[\"EXTERNAL\",\"D\"]]");
		var base = domain("Z", null);
		var differentCase = domain("z", null);
		assertEquals(List.of(differentCase, base, dependent),
				OracleDomainDependencies.sort(List.of(dependent, differentCase, base)));
		var factory = new Oracle23aiCreateDomainFactory();
		assertEquals(List.of(base, dependent), factory.sort(List.of(dependent, base)));
	}

	@Test
	void diffCreationAndDeletionFollowOppositeDependencyOrders() throws Exception {
		var dependent = domain("A", "[[\"APP\",\"Z\"]]");
		var base = domain("Z", null);
		var registry = DialectHolder.oracle26aiDialect.createSqlFactoryRegistry();
		dev.sqlapp.data.db.sql.SqlFactory<Domain> create = registry.getSqlFactory(base, SqlType.CREATE);
		dev.sqlapp.data.db.sql.SqlFactory<Domain> drop = registry.getSqlFactory(base, SqlType.DROP);
		var added = List.of(dependent.diff(null).reverse(), base.diff(null).reverse());
		var deleted = List.of(base.diff(null), dependent.diff(null));
		assertEquals(List.of(base, dependent), create.createDiffSql(added).stream().map(o -> o.getOriginal()).toList());
		assertEquals(List.of(dependent, base), drop.createDiffSql(deleted).stream().map(o -> o.getOriginal()).toList());
		assertEquals(List.of(dependent, base),
				drop.createSql(List.of(base, dependent)).stream().map(o -> o.getOriginal()).toList());
	}

	@Test
	void completeDefinitionDoesNotRequireDuplicateComponents() throws Exception {
		var domain = domain("SOURCE", null);
		domain.getColumns().add(new DomainColumn("OPTIONAL"));
		domain.getChecks().add(new DomainCheckConstraint("OPTIONAL_CHECK", null));
		assertEquals("CREATE DOMAIN APP.SOURCE AS NUMBER", DialectHolder.oracle26aiDialect.createSqlFactoryRegistry()
				.createSql(domain, SqlType.CREATE).get(0).getSqlText());
	}

	@Test
	void rejectsCyclesAndMalformedReferences() throws Exception {
		var a = domain("A", "[[\"APP\",\"B\"]]");
		var b = domain("B", "[[\"APP\",\"A\"]]");
		assertTrue(assertThrows(IllegalArgumentException.class, () -> OracleDomainDependencies.sort(List.of(a, b)))
				.getMessage().contains("Cyclic"));
		var invalid = domain("BROKEN", "[[\"APP\"]]");
		assertThrows(IllegalArgumentException.class, () -> OracleDomainDependencies.sort(List.of(invalid)));
	}
}
