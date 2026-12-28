/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class JsonMappingMetadataTest {
	@DbTable("doc") record Declared(@DbId int id, @DbJson @DbColumn(type = DataType.JSON) Map<String, Object> body) {}
	@DbTable("doc") record Inferred(@DbId int id, @DbJson Map<String, Object> body) {}
	@DbTable("doc") record Text(@DbId int id, @DbJson @DbColumn(type = DataType.VARCHAR, length = 1000) Map<String, Object> body) {}
	@DbTable("doc") record Plain(@DbId int id, Map<String, Object> body) {}
	record Transient(@DbTransient @DbJson Map<String, Object> body) {}
	record Key(@DbId @DbJson String body) {}
	record Generated(@DbGenerated @DbJson String body) {}
	record Version(@DbVersion @DbJson Integer body) {}
	record Audit(@DbCreatedBy @DbJson String body) {}
	record Children(@DbChildren @DbJson List<Declared> body) {}

	Table table(DataType type) {
		Table table = new Table("doc");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("body").setDataType(type).setLength(1000));
		table.setPrimaryKey("pk_doc", table.getColumns().get("id"));
		return table;
	}

	@Test
	void declarationsNeedExplicitStorageForNewColumns() {
		assertNotNull(SchemaDeclaration.builder().declare(Declared.class).build().compile().candidate());
		assertNotNull(SchemaDeclaration.builder().declare(Text.class).build().compile().candidate());
		assertThrows(SchemaDeclarationException.class,
				() -> SchemaDeclaration.builder().declare(Inferred.class).build().compile());
	}

	@Test
	void existingStorageIsPreservedAndOnlyJsonOrTextAccepted() {
		var baseline = new Schema();
		baseline.getTables().add(table(DataType.CLOB));
		var result = SchemaDeclaration.builder().declare(Inferred.class).build().compile(baseline, ManagedScope.EMPTY);
		assertEquals(DataType.CLOB, ((Schema) result.candidate()).getTables().get("doc").getColumns().get("body").getDataType());
		assertNotNull(EntityBinding.compile(EntityMapping.of(Inferred.class), List.of(table(DataType.JSON))).property("body").json());
		assertThrows(MappingException.class,
				() -> EntityBinding.compile(EntityMapping.of(Inferred.class), List.of(table(DataType.INT))));
	}

	@Test
	void builderUsesTheSamePolicyAndUnannotatedMappingsKeepTheirBehavior() {
		assertNull(EntityBinding.compile(EntityMapping.of(Plain.class), List.of(table(DataType.JSON))).property("body").json());
		assertNotNull(EntityBinding.compile(EntityMapping.of(Plain.class).json("body"), List.of(table(DataType.JSON))).property("body").json());
		assertThrows(MappingException.class,
				() -> EntityBinding.compile(EntityMapping.of(Plain.class).json("missing"), List.of(table(DataType.JSON))));
		assertThrows(MappingException.class,
				() -> EntityBinding.compile(EntityMapping.of(Plain.class).json("body").exclude("body"), List.of(table(DataType.JSON))));
	}

	@Test
	void conflictingRolesFailForProjectionsAndDeclarations() {
		for (Class<?> type : List.of(Transient.class, Key.class, Generated.class, Version.class, Audit.class, Children.class)) {
			assertThrows(MappingException.class, () -> ResultTypeMetadata.of(type, null), type.getName());
		}
		assertThrows(SchemaDeclarationException.class,
				() -> SchemaDeclaration.builder().declare(Transient.class).build().compile());
	}
}
