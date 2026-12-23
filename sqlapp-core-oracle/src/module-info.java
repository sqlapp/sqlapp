/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License
 * for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle. If not, see
 * &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.oracle {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;

	exports dev.sqlapp.data.db.dialect.oracle;
	exports dev.sqlapp.data.db.dialect.oracle.migration;
	provides dev.sqlapp.data.schemas.migration.assessment.MigrationAssessmentProvider with
		dev.sqlapp.data.db.dialect.oracle.migration.OracleMigrationAssessmentProvider;
	exports dev.sqlapp.data.db.dialect.oracle.metadata;
	exports dev.sqlapp.data.db.dialect.oracle.resolver;
	exports dev.sqlapp.data.db.dialect.oracle.sql to dev.sqlapp.core;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.oracle.bulk.OracleBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
		dev.sqlapp.data.db.dialect.oracle.bulk.OracleBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		dev.sqlapp.data.db.dialect.oracle.bulk.OracleGeneratedKeyCounterProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		dev.sqlapp.data.db.dialect.oracle.bulk.OracleSetBasedMigrationSnapshotProvider;
}
