/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.NamedTypeReferenceDiagnostic.Code;

class NamedTypeReferencesTest {

	private static Dialect dialectWithDefault(final DomainReferenceSemantics semantics) {
		return new Dialect(() -> null) {
			private static final long serialVersionUID = 1L;

			@Override
			public DomainReferenceSemantics getDefaultDomainReferenceSemantics() {
				return semantics;
			}
		};
	}

	@Test
	void typeStructureParseAndFormatNamedType() {
		final TypeStructure local = TypeStructure.namedType("address");
		assertEquals("TYPE<\"address\">", local.toString());
		assertEquals(local, TypeStructure.parse("TYPE<\"address\">"));
		assertEquals(local, TypeStructure.parse("  TYPE < \"address\" > "));

		final TypeStructure qualified = TypeStructure.namedType("sales", "address");
		assertEquals("TYPE<\"sales\".\"address\">", qualified.toString());
		assertEquals(qualified, TypeStructure.parse(qualified.toString()));

		final TypeStructure complex = TypeStructure.namedType("sales.v2", "a\"b 東京");
		assertEquals("TYPE<\"sales.v2\".\"a\"\"b 東京\">", complex.toString());
		assertEquals(complex, TypeStructure.parse(complex.toString()));

		final TypeStructure whitespaceOnly = TypeStructure.namedType(" ", "  ");
		assertEquals("TYPE<\" \".\"  \">", whitespaceOnly.toString());
		assertEquals(whitespaceOnly, TypeStructure.parse(whitespaceOnly.toString()));

		// Rejections: empty names, extra parts, trailing tokens, nested TYPE
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.namedType(""));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.namedType("", "address"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("TYPE<\"\">"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("TYPE<\"\".\"a\">"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("TYPE<\"a\".\"b\".\"c\">"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("TYPE<\"a\"> trailing"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("LIST<TYPE<\"a\">>"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.parse("STRUCT<\"f\":TYPE<\"a\">>"));
		assertThrows(IllegalArgumentException.class, () -> TypeStructure.list(TypeStructure.namedType("a")));
		assertThrows(IllegalArgumentException.class,
				() -> TypeStructure.struct(List.of(new TypeStructure.Field("f", TypeStructure.namedType("a")))));
	}

	@Test
	void xmlAndClonePreserveIdentityOmissionAndAttributeOrder() throws Exception {
		final Schema schema = new Schema("sales");
		final Type addr = new Type("address");
		final Domain status = new Domain("status").setDataType(DataType.ENUM);
		status.getValues().addAll(List.of("OPEN", "CLOSED"));
		schema.getTypes().add(addr);
		schema.getDomains().add(status);

		final Type orderType = new Type("order_info");
		final TypeColumn tc1 = new TypeColumn("addr").setTypeStructure(TypeStructure.namedType("address"))
				.setArrayDimension(1);
		final TypeColumn tc2 = new TypeColumn("st").setDomainName("status")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		orderType.getColumns().add(tc1);
		orderType.getColumns().add(tc2);
		schema.getTypes().add(orderType);

		final Table table = new Table("orders");
		final Column c1 = new Column("shipping").setTypeStructure(TypeStructure.namedType("address"));
		final Column c2 = new Column("state").setDomainName("status")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		table.getColumns().add(c1);
		table.getColumns().add(c2);
		schema.getTables().add(table);

		// Calling getters must not qualify omitted schema names
		assertSame(status, c2.getDomain());
		assertNull(c2.getDomainSchemaName());
		assertSame(status, tc2.getDomain());
		assertNull(tc2.getDomainSchemaName());

		final String xml = schema.asXml();
		assertTrue(xml.contains("typeStructure=\"TYPE&lt;&quot;address&quot;&gt;\""));
		assertTrue(xml.contains("domainReferenceSemantics=\"TYPE_NAME\""));

		final Schema restored = SchemaUtils.readXml(new StringReader(xml));
		assertEquals(schema, restored);
		final Column rC2 = restored.getTables().get("orders").getColumns().get("state");
		assertNull(rC2.getDomainSchemaName());
		assertEquals("status", rC2.getDomainName());
		assertEquals(DomainReferenceSemantics.TYPE_NAME, rC2.getDomainReferenceSemantics());
		assertSame(restored.getDomains().get("status"), rC2.getDomain());

		final TypeColumn rTc2 = restored.getTypes().get("order_info").getColumns().get("st");
		assertNull(rTc2.getDomainSchemaName());
		assertEquals("status", rTc2.getDomainName());
		assertEquals(DomainReferenceSemantics.TYPE_NAME, rTc2.getDomainReferenceSemantics());
		assertSame(restored.getDomains().get("status"), rTc2.getDomain());

		// Clone independence
		final Schema cloned = schema.clone();
		final Column clonedC2 = cloned.getTables().get("orders").getColumns().get("state");
		assertSame(cloned.getDomains().get("status"), clonedC2.getDomain());
		assertNotSame(status, clonedC2.getDomain());

		// XML attribute order: domainSchemaName before domainName
		final String reversedXml = "<table name=\"t\"><columns><column name=\"c\" domainSchemaName=\"s1\" domainName=\"d1\"/></columns></table>";
		final Table parsedTable = SchemaUtils.readXml(new StringReader(reversedXml));
		final Column parsedCol = parsedTable.getColumns().get("c");
		assertEquals("s1", parsedCol.getDomainSchemaName());
		assertEquals("d1", parsedCol.getDomainName());
	}

	@Test
	void domainReferenceSemanticsOmissionWithDialectDefault() throws Exception {
		final Schema schema = new Schema("s");
		final Dialect pgLike = dialectWithDefault(DomainReferenceSemantics.TYPE_NAME);
		schema.setDialect(pgLike);
		final Table table = new Table("t");
		final Column col = new Column("c").setDomainName("d")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		table.getColumns().add(col);
		schema.getTables().add(table);

		// Equal to recoverable dialect default -> omitted in XML
		final String xml = schema.asXml();
		assertFalse(xml.contains("domainReferenceSemantics="));
	}

	@Test
	void resolutionDistinguishesTypeAndDomainAndHandlesTypeColumnAndAmbiguity() {
		final Catalog catalog = new Catalog("cat");
		final Schema s1 = new Schema("s1");
		final Schema s2 = new Schema("s2");
		catalog.getSchemas().add(s1);
		catalog.getSchemas().add(s2);

		final Type sameType = new Type("same");
		final Domain sameDomain = new Domain("same").setDataType(DataType.INT);
		s1.getTypes().add(sameType);
		s1.getDomains().add(sameDomain);

		final Type otherType = new Type("only_in_s2");
		s2.getTypes().add(otherType);

		final Table t1 = new Table("t1");
		final Column cType = new Column("c_type").setTypeStructure(TypeStructure.namedType("same"));
		final Column cDomain = new Column("c_domain").setDomainName("same");
		final Column cMissing = new Column("c_missing").setTypeStructure(TypeStructure.namedType("only_in_s2"));
		final Column cConflict = new Column("c_conflict").setTypeStructure(TypeStructure.namedType("same"))
				.setDomainName("same");
		final Column cSchemaOnly = new Column("c_schema_only").setDomainSchemaName("s1");
		t1.getColumns().add(cType);
		t1.getColumns().add(cDomain);
		t1.getColumns().add(cMissing);
		t1.getColumns().add(cConflict);
		t1.getColumns().add(cSchemaOnly);
		s1.getTables().add(t1);

		final NamedTypeReferenceResolution rType = cType.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.RESOLVED, rType.status());
		assertSame(sameType, rType.target());

		final NamedTypeReferenceResolution rDomain = cDomain.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.RESOLVED, rDomain.status());
		assertSame(sameDomain, rDomain.target());

		// Unresolved in s1, suggests s2.only_in_s2 without selecting it
		final NamedTypeReferenceResolution rMissing = cMissing.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.UNRESOLVED, rMissing.status());
		assertNull(rMissing.target());
		assertTrue(rMissing.diagnostics().stream()
				.anyMatch(d -> d.code() == Code.UNRESOLVED && d.candidates().contains("s2.only_in_s2")));

		// Conflicting binding
		final NamedTypeReferenceResolution rConflict = cConflict.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.INVALID, rConflict.status());
		assertTrue(rConflict.hasErrors());
		assertTrue(rConflict.diagnostics().stream().anyMatch(d -> d.code() == Code.CONFLICTING_BINDING));

		// Schema-only Domain binding
		final NamedTypeReferenceResolution rSchemaOnly = cSchemaOnly.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.INVALID, rSchemaOnly.status());
		assertTrue(rSchemaOnly.diagnostics().stream().anyMatch(d -> d.code() == Code.INCOMPLETE_DOMAIN_BINDING));

		// Standalone Schema: TypeColumn explicitly naming its own schema must resolve
		final Schema standalone = new Schema("solo");
		final Type base = new Type("base");
		final Type outer = new Type("outer");
		final TypeColumn attr = new TypeColumn("a").setTypeStructure(TypeStructure.namedType("solo", "base"));
		outer.getColumns().add(attr);
		standalone.getTypes().add(base);
		standalone.getTypes().add(outer);
		assertNull(attr.getSchemaName()); // existing TypeColumn quirk
		final NamedTypeReferenceResolution rAttr = attr.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.RESOLVED, rAttr.status());
		assertSame(base, rAttr.target());

		// Case-insensitive ambiguity (two distinct entries loaded case-sensitively, then queried case-insensitively)
		final Schema ciSchema = new Schema("ci");
		ciSchema.getTypes().add(new Type("Foo"));
		ciSchema.getTypes().add(new Type("foo"));
		ciSchema.getTypes().setCaseSensitive(false);
		final Table ciTable = new Table("t");
		final Column ciCol = new Column("c").setTypeStructure(TypeStructure.namedType("FOO"));
		ciTable.getColumns().add(ciCol);
		ciSchema.getTables().add(ciTable);
		final NamedTypeReferenceResolution rAmb = ciCol.inspectNamedTypeReference();
		assertEquals(NamedTypeReferenceStatus.AMBIGUOUS, rAmb.status());
		assertEquals(2, rAmb.candidates().size());
		assertTrue(rAmb.diagnostics().stream().anyMatch(d -> d.code() == Code.AMBIGUOUS_TARGET));
	}

	@Test
	void comparisonCanonicalProjectionAndOracleAssociationPreservation() {
		// TYPE_NAME: omitted vs explicit owner schema equal; stale dataTypeName & legacy markers ignored
		final Schema s1 = new Schema("sales");
		final Table t1 = new Table("t");
		final Column c1 = new Column("c").setDataType(DataType.DOMAIN).setDataTypeName("sales.mood")
				.setDomainName("mood").setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		t1.getColumns().add(c1);
		s1.getTables().add(t1);

		final Schema s2 = new Schema("sales");
		final Table t2 = new Table("t");
		final Column c2 = new Column("c").setDataType(DataType.ENUM).setDataTypeName("old_mood").setLength(20L)
				.setDomainSchemaName("sales").setDomainName("mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		t2.getColumns().add(c2);
		s2.getTables().add(t2);

		assertEquals(c1, c2);

		// ASSOCIATION (Oracle style): physical length difference MUST remain visible
		final Column o1 = new Column("amt").setDataType(DataType.NUMERIC).setLength(5L).setDomainName("d_amt")
				.setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION);
		final Column o2 = new Column("amt").setDataType(DataType.NUMERIC).setLength(10L).setDomainName("d_amt")
				.setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION);
		assertNotEquals(o1, o2);

		// Detached owners of unknown schema: omitted vs explicit NOT equal
		final Column d1 = new Column("c").setTypeStructure(TypeStructure.namedType("addr"));
		final Column d2 = new Column("c").setTypeStructure(TypeStructure.namedType("sales", "addr"));
		assertNotEquals(d1, d2);

		// Conflicting known modes differ
		final Column m1 = new Column("c").setDataType(DataType.INT).setDomainName("d")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		final Column m2 = new Column("c").setDataType(DataType.INT).setDomainName("d")
				.setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION);
		assertNotEquals(m1, m2);
	}

	@Test
	void renamePropagatesWithoutPriorLookupAndRejectsCollisionsAtomically() {
		final Catalog catalog = new Catalog("cat");
		final Schema s1 = new Schema("s1");
		final Schema s2 = new Schema("s2");
		catalog.getSchemas().add(s1);
		catalog.getSchemas().add(s2);

		final Type addr = new Type("address");
		final Type existing = new Type("existing");
		final Domain mood = new Domain("mood").setDataType(DataType.ENUM);
		s1.getTypes().add(addr);
		s1.getTypes().add(existing);
		s1.getDomains().add(mood);

		final Type composite = new Type("person");
		final TypeColumn tcAddr = new TypeColumn("home").setTypeStructure(TypeStructure.namedType("address"));
		final TypeColumn tcMood = new TypeColumn("vibe").setDomainName("mood");
		composite.getColumns().add(tcAddr);
		composite.getColumns().add(tcMood);
		s1.getTypes().add(composite);

		final Table t2 = new Table("ext");
		final Column cAddr = new Column("a").setTypeStructure(TypeStructure.namedType("s1", "address"));
		final Column cMood = new Column("m").setDomainSchemaName("s1").setDomainName("mood")
				.setDomainColumnName("label");
		t2.getColumns().add(cAddr);
		t2.getColumns().add(cMood);
		s2.getTables().add(t2);

		// Collision must fail without mutating any reference
		assertThrows(IllegalArgumentException.class, () -> addr.setName("existing"));
		assertEquals("address", addr.getName());
		assertEquals(TypeStructure.namedType("address"), tcAddr.getTypeStructure());
		assertEquals(TypeStructure.namedType("s1", "address"), cAddr.getTypeStructure());

		// Rename Type before any lookup
		addr.setName("postal_address");
		assertEquals(TypeStructure.namedType("postal_address"), tcAddr.getTypeStructure());
		assertNull(tcAddr.getTypeStructure().namedType().schemaName());
		assertEquals(TypeStructure.namedType("s1", "postal_address"), cAddr.getTypeStructure());

		// Rename Domain before any lookup (domainColumnName preserved)
		mood.setName("feeling");
		assertEquals("feeling", tcMood.getDomainName());
		assertNull(tcMood.getDomainSchemaName());
		assertEquals("feeling", cMood.getDomainName());
		assertEquals("s1", cMood.getDomainSchemaName());
		assertEquals("label", cMood.getDomainColumnName());

		// Rename Schema: explicit schema rewritten, omitted stays omitted
		s1.setName("core");
		assertNull(tcAddr.getTypeStructure().namedType().schemaName());
		assertNull(tcMood.getDomainSchemaName());
		assertEquals("core", cAddr.getTypeStructure().namedType().schemaName());
		assertEquals("core", cMood.getDomainSchemaName());

		// Remove target leaves reference unresolved (no deletion of column)
		s1.getTypes().remove(addr);
		assertEquals(NamedTypeReferenceStatus.UNRESOLVED, cAddr.inspectNamedTypeReference().status());
		assertEquals(TypeStructure.namedType("core", "postal_address"), cAddr.getTypeStructure());
	}

	@Test
	void converterAndFormatterDeriveFromResolvedTypeNameDomainAndPreserveOracleAssociation() throws Exception {
		final Schema schema = new Schema("s");
		final Domain mood = new Domain("mood").setDataType(DataType.ENUM);
		mood.getValues().addAll(List.of("HAPPY", "SAD"));
		final Domain amount = new Domain("amount").setDataType(DataType.INT);
		schema.getDomains().add(mood);
		schema.getDomains().add(amount);

		final Table table = new Table("t");
		final Column enumCol = new Column("m").setDataType(DataType.DOMAIN).setDomainName("mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		final Column intDomCol = new Column("a").setDataType(DataType.DOMAIN).setDomainName("amount")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		final Column assocCol = new Column("o").setDataType(DataType.INT).setDomainName("mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION);
		table.getColumns().add(enumCol);
		table.getColumns().add(intDomCol);
		table.getColumns().add(assocCol);
		schema.getTables().add(table);

		// TYPE_NAME named enum Domain uses String conversion/formatting even after dialect-free XML reload
		final Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		final Column rEnum = restored.getTables().get("t").getColumns().get("m");
		assertEquals("123", rEnum.getConverter().convertObject(123));
		assertEquals("HAPPY", rEnum.getFormatter().format("HAPPY"));

		// TYPE_NAME scalar INT Domain uses Integer conversion
		final Column rInt = restored.getTables().get("t").getColumns().get("a");
		assertEquals(42, rInt.getConverter().convertObject("42"));

		// ASSOCIATION preserves physical INT column conversion
		final Column rAssoc = restored.getTables().get("t").getColumns().get("o");
		assertEquals(99, rAssoc.getConverter().convertObject("99"));
	}

	@Test
	void singleColumnDomainSelfComponentResolvesAndFollowsRename() {
		final Schema schema = new Schema("TEST");
		final Domain emailDom = new Domain("EMAIL_DOM").setDataType(DataType.VARCHAR).setLength(100);
		schema.getDomains().add(emailDom);

		final Table customers = new Table("CUSTOMERS");
		final Column email = new Column("EMAIL").setDataType(DataType.VARCHAR).setLength(100)
				.setDomainName("EMAIL_DOM").setDomainColumnName("EMAIL_DOM")
				.setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION);
		customers.getColumns().add(email);
		schema.getTables().add(customers);

		assertEquals(NamedTypeReferenceStatus.RESOLVED, email.inspectNamedTypeReference().status());
		emailDom.setName("EMAIL_DOM_V2");
		assertEquals("EMAIL_DOM_V2", email.getDomainName());
		assertEquals("EMAIL_DOM_V2", email.getDomainColumnName());
		assertEquals(NamedTypeReferenceStatus.RESOLVED, email.inspectNamedTypeReference().status());
	}
}
