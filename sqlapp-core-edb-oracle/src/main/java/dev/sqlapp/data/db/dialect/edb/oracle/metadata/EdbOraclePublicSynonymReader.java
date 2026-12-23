/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.metadata;

import java.sql.Connection;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PublicSynonymReader;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.data.parameter.ParametersContext;

public class EdbOraclePublicSynonymReader extends PublicSynonymReader {
	protected EdbOraclePublicSynonymReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<PublicSynonym> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		return EdbOracleCompatibilityCatalog.read(connection, "all_synonyms",
				"schema_name,synonym_name,table_schema_name,table_name,db_link", "owner = 'PUBLIC'", context,
				Map.of("synonymName", "synonym_name"), rows -> {
					var synonym = new PublicSynonym(rows.getString("synonym_name"));

					synonym.setObjectSchemaName(rows.getString("table_schema_name"));
					synonym.setObjectName(rows.getString("table_name"));
					synonym.setDbLinkName(rows.getString("db_link"));
					return synonym;
				});
	}
}
