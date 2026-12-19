/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.ColumnMigration;
import com.sqlapp.data.db.dialect.MigrationDiagnostic;
import com.sqlapp.data.db.dialect.MigrationDiagnostic.Severity;
import com.sqlapp.data.schemas.Column;

/** Explicit migration-boundary conversions; ordinary CREATE remains strict. */
final class HiRDBColumnMigration {
	private HiRDBColumnMigration() {
	}

	static ColumnMigration.Result convert(Column source) {
		if (source.getDataType() == DataType.TIME_WITH_TIMEZONE
				|| source.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE)
			return new ColumnMigration.Result(null,
					List.of(new MigrationDiagnostic(Severity.UNRESOLVED, "HIRDB_TIME_ZONE_TYPE",
							"HiRDB has no time-zone temporal type. Choose an explicit text representation "
									+ "or a reviewed time-zone normalization before converting " + source.getName())),
					null);
		if (source.getDataType() != DataType.BOOLEAN && source.getDataType() != DataType.UUID)
			return null;
		if (source.getArrayDimension() != 0)
			return new ColumnMigration.Result(null,
					List.of("HiRDB Boolean/UUID migration currently requires a scalar column"));
		boolean bool = source.getDataType() == DataType.BOOLEAN;
		Column candidate = source.clone().setDataType(bool ? DataType.SMALLINT : DataType.CHAR).setDataTypeName(null)
				.setLength(bool ? null : 36L).setScale(null).setDefaultValue(null).setOnUpdate(null)
				.setCharacterSemantics((com.sqlapp.data.schemas.CharacterSemantics) null);
		var diagnostics = new ArrayList<MigrationDiagnostic>();
		diagnostics.add(new MigrationDiagnostic(Severity.WARNING,
				bool ? "HIRDB_BOOLEAN_AS_SMALLINT" : "HIRDB_UUID_AS_TEXT",
				bool ? "Boolean values use SMALLINT 0/1; the native numeric column also permits other numbers."
						: "UUID values use canonical 36-character text; native UUID operations are not retained."));
		if (source.getDefaultValue() != null && !source.getDefaultValue().isBlank()) {
			String value = source.getDefaultValue().strip();
			if (bool && ("TRUE".equalsIgnoreCase(value) || "FALSE".equalsIgnoreCase(value)))
				candidate.setDefaultValue("TRUE".equalsIgnoreCase(value) ? "1" : "0");
			else if ("NULL".equalsIgnoreCase(value))
				candidate.setDefaultValue("NULL");
			else
				diagnostics.add(new MigrationDiagnostic(Severity.UNRESOLVED, "HIRDB_TYPE_DEFAULT",
						"Convert DEFAULT with the source-dialect-aware ColumnMigration overload: " + source.getName()));
		}
		if (source.getOnUpdate() != null && !source.getOnUpdate().isBlank())
			diagnostics.add(new MigrationDiagnostic(Severity.UNRESOLVED, "ON_UPDATE_UNSUPPORTED",
					"HiRDB requires a trigger or application logic for ON UPDATE: " + source.getName()));
		return new ColumnMigration.Result(candidate, diagnostics, null);
	}
}
