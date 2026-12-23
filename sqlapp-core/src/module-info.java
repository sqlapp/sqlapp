/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core {
	requires transitive java.xml;
	requires transitive java.sql;
	requires transitive org.apache.poi.poi;
	requires transitive org.apache.poi.scratchpad;
	requires transitive org.apache.poi.ooxml;
	requires transitive java.scripting;
	requires transitive java.desktop;
	requires transitive org.apache.logging.log4j.core;
	requires transitive org.apache.logging.log4j;
	requires transitive tools.jackson.core;
	requires transitive tools.jackson.dataformat.yaml;
	requires transitive tools.jackson.dataformat.toml;
	requires transitive tools.jackson.dataformat.csv;
	requires transitive tools.jackson.databind;
	requires transitive io.github.javadiffutils;
	requires transitive org.locationtech.jts;
	requires transitive org.geolatte.geom;
	requires transitive mvel2;
	requires transitive univocity.parsers;
//	requires super.csv;
	requires static lombok;
	requires static com.zaxxer.hikari;

	exports dev.sqlapp.data;
	exports dev.sqlapp.data.converter;
	exports dev.sqlapp.data.db.datatype;
//	exports dev.sqlapp.data.db.dialect to dev.sqlapp.core.db2mod, dev.sqlapp.core.derby, dev.sqlapp.core.firebird, dev.sqlapp.core.h2mod, dev.sqlapp.core.hirdb, dev.sqlapp.core.hsql, dev.sqlapp.core.informix, dev.sqlapp.core.mariadb, dev.sqlapp.core.mdb, dev.sqlapp.core.mysql, dev.sqlapp.core.phoenix, dev.sqlapp.core.postgres, dev.sqlapp.core.spanner, dev.sqlapp.core.sqlite, dev.sqlapp.core.sqlserver, dev.sqlapp.core.sybase, dev.sqlapp.core.symfoware, dev.sqlapp.core.virtica;
	exports dev.sqlapp.data.db.dialect;
//	exports dev.sqlapp.data.db.dialect.jdbc.metadata  to dev.sqlapp.core.db2mod, dev.sqlapp.core.derby, dev.sqlapp.core.firebird, dev.sqlapp.core.h2mod, dev.sqlapp.core.hirdb, dev.sqlapp.core.hsql, dev.sqlapp.core.informix, dev.sqlapp.core.mariadb, dev.sqlapp.core.mdb, dev.sqlapp.core.mysql, dev.sqlapp.core.phoenix, dev.sqlapp.core.postgres, dev.sqlapp.core.spanner, dev.sqlapp.core.sqlite, dev.sqlapp.core.sqlserver, dev.sqlapp.core.sybase, dev.sqlapp.core.symfoware, dev.sqlapp.core.virtica;
	exports dev.sqlapp.data.db.dialect.jdbc.metadata;
	exports dev.sqlapp.data.db.dialect.resolver;
	exports dev.sqlapp.data.db.dialect.information_schema.metadata;
	exports dev.sqlapp.data.db.dialect.util;
	exports dev.sqlapp.data.db.metadata;
	exports dev.sqlapp.data.db.sql;
	exports dev.sqlapp.data.geometry;
	exports dev.sqlapp.data.interval;
	exports dev.sqlapp.data.parameter;
	exports dev.sqlapp.data.schemas;
	exports dev.sqlapp.data.schemas.migration.assessment;
	exports dev.sqlapp.data.schemas.function;
	exports dev.sqlapp.data.schemas.properties;
	exports dev.sqlapp.data.schemas.properties.complex;
	exports dev.sqlapp.data.schemas.properties.object;
	exports dev.sqlapp.data.schemas.rowiterator;
	exports dev.sqlapp.exceptions;
	exports dev.sqlapp.jdbc;
	exports dev.sqlapp.jdbc.bulk;
	exports dev.sqlapp.jdbc.sql;
	exports dev.sqlapp.jdbc.sql.node;
	exports dev.sqlapp.thread;
	exports dev.sqlapp.util;
	exports dev.sqlapp.util.eval;
	exports dev.sqlapp.util.eval.mvel;
	exports dev.sqlapp.util.eval.script;
	exports dev.sqlapp.util.file;
	exports dev.sqlapp.util.function;
	exports dev.sqlapp.util.iterator;
	exports dev.sqlapp.util.xml;
	uses dev.sqlapp.jdbc.bulk.BulkInsertProvider;
	uses dev.sqlapp.jdbc.bulk.TablePublicationProvider;
	uses dev.sqlapp.data.schemas.migration.assessment.MigrationAssessmentProvider;
	uses dev.sqlapp.jdbc.bulk.BulkUpsertProvider;
	uses dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider;
	uses dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;
}
