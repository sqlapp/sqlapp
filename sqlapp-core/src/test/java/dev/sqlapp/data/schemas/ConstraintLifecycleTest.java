package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConstraintLifecycleTest {
	@Test
	void roundTripsEveryLifecyclePairForEveryConstraintKind() throws Exception {
		for (Boolean enforced : new Boolean[] { null, true, false }) {
			for (Boolean validated : new Boolean[] { null, true, false }) {
				Table table = new Table("items");
				table.getColumns().add(new Column("id"));
				for (Constraint constraint : List.of(new UniqueConstraint("pk", true),
						new UniqueConstraint("uk", false), new CheckConstraint("ck", "id > 0"),
						new ForeignKeyConstraint("fk"), new NotNullConstraint("nn"), new ExcludeConstraint("ex"))) {
					constraint.setEnforced(enforced).setValidated(validated);
					table.getConstraints().add(constraint);
				}
				Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
				for (Constraint constraint : restored.getConstraints()) {
					assertEquals(enforced, constraint.getEnforced(), constraint.getName());
					assertEquals(validated, constraint.getValidated(), constraint.getName());
				}
				assertEquals(table, restored);
				assertEquals(table, table.clone());
				for (Boolean next : new Boolean[] { null, true, false }) {
					CheckConstraint changed = ((CheckConstraint) table.getConstraints().get("ck")).clone();
					changed.setValidated(next);
					assertEquals(!java.util.Objects.equals(validated, next), table.getConstraints().get("ck").diff(changed).getState().isChanged());
				}
			}
		}
	}

	@Test
	void preservesDomainStatesAndInheritance() throws Exception {
		for (Boolean value : new Boolean[] { null, true, false }) {
			Domain domain = new Domain("positive");
			domain.getChecks().add(new DomainCheckConstraint("ck", "VALUE > 0").setEnforced(value).setValidated(value));
			Domain restored = SchemaUtils.readXml(new StringReader(domain.asXml()));
			assertEquals(value, restored.getChecks().getFirst().getValidated());
			assertEquals(value, restored.getChecks().getFirst().getEnforced());
			assertEquals(domain, domain.clone());
			assertEquals(domain, restored);
		}
		Table table = new Table("items");
		table.getConstraints().add(new CheckConstraint("ck", "id > 0").setNoInherit(true));
		Table restored = SchemaUtils.readXml(new StringReader(table.asXml()));
		assertTrue(((CheckConstraint) restored.getConstraints().get("ck")).isNoInherit());
		assertEquals(table, table.clone());
	}

	@Test
	void rejectsRemovedEnabledAttributesInsteadOfLosingDisabledState() throws Exception {
		for (String attribute : List.of("enabled", "enable")) {
			for (String xml : List.of(new CheckConstraint("ck", "id > 0").asXml(), new DomainCheckConstraint("ck", "VALUE > 0").asXml())) {
				String old = xml.replace("name=", attribute + "=\"false\" name=");
				Exception error = assertThrows(Exception.class, () -> SchemaUtils.readXml(new StringReader(old)));
				assertTrue(error.toString().contains("enforced"), error.toString());
			}
		}
	}

	@Test
	void rejectsInvalidPropertyValues() {
		CheckConstraint check = new CheckConstraint("ck", "id > 0");
		assertThrows(IllegalArgumentException.class, () -> SchemaProperties.VALIDATED.setValue(check, "maybe"));
		assertThrows(IllegalArgumentException.class, () -> SchemaProperties.NO_INHERIT.setValue(check, "maybe"));
	}
}
