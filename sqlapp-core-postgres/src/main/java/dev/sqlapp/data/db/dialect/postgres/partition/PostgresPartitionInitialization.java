/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.partition;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Security state needed while both the original and replacement table exist. */
final class PostgresPartitionInitialization {

	private PostgresPartitionInitialization() {
	}

	/**
	 * The Schema loaded for maintenance does not include live ACLs or default
	 * privileges. Read them in the initialization transaction, rather than
	 * guessing grants from the connection user. The shared GRANT factories cannot
	 * represent this catalog-driven reset of the replacement's default ACLs.
	 */
	static SqlOperation restoreSecurity(Dialect dialect, Table table, Table original) {
		String source = literal(dialect, name(dialect, original));
		String target = literal(dialect, name(dialect, table));
		String body = """
				DECLARE
				  source_oid oid := pg_catalog.to_regclass(%s);
				  target_oid oid := pg_catalog.to_regclass(%s);
				  owner_oid oid;
				  tree_oids oid[];
				  target_name text;
				  entry record;
				  grantee text;
				BEGIN
				  SELECT c.relowner INTO STRICT owner_oid FROM pg_catalog.pg_class c WHERE c.oid = source_oid;
				  SELECT pg_catalog.format('%%I.%%I', n.nspname, c.relname) INTO STRICT target_name
				    FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
				    WHERE c.oid = target_oid;
				  WITH RECURSIVE tree(id) AS (
				    SELECT target_oid UNION ALL
				    SELECT i.inhrelid FROM pg_catalog.pg_inherits i JOIN tree t ON i.inhparent = t.id
				  ) SELECT pg_catalog.array_agg(id) INTO tree_oids FROM tree;
				  IF EXISTS (
				    SELECT 1 FROM pg_catalog.pg_class c,
				      LATERAL pg_catalog.aclexplode(COALESCE(c.relacl, pg_catalog.acldefault('r', c.relowner))) a
				      WHERE c.oid = source_oid AND a.grantor <> owner_oid
				    UNION ALL
				    SELECT 1 FROM pg_catalog.pg_attribute c, LATERAL pg_catalog.aclexplode(c.attacl) a
				      WHERE c.attrelid = source_oid AND c.attnum > 0 AND NOT c.attisdropped AND a.grantor <> owner_oid
				  ) THEN
				    RAISE EXCEPTION 'Partition initialization cannot preserve a grant chain issued by a non-owner; have the table owner reissue the grants before initializing';
				  END IF;
				  FOR entry IN
				    SELECT pg_catalog.format('%%I.%%I', n.nspname, c.relname) AS table_name
				      FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
				      WHERE c.oid = ANY(tree_oids) ORDER BY c.oid
				  LOOP
				    EXECUTE pg_catalog.format('ALTER TABLE %%s OWNER TO %%I', entry.table_name, pg_catalog.pg_get_userbyid(owner_oid));
				  END LOOP;
				  FOR entry IN
				    SELECT pg_catalog.format('%%I.%%I', n.nspname, c.relname) AS table_name,
				      NULL::text AS column_name, a.privilege_type, a.grantee
				      FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace,
				        LATERAL pg_catalog.aclexplode(COALESCE(c.relacl, pg_catalog.acldefault('r', c.relowner))) a
				      WHERE c.oid = ANY(tree_oids) AND (c.oid = target_oid OR a.grantee <> owner_oid)
				    UNION ALL
				    SELECT pg_catalog.format('%%I.%%I', n.nspname, r.relname), c.attname::text, a.privilege_type, a.grantee
				      FROM pg_catalog.pg_attribute c JOIN pg_catalog.pg_class r ON r.oid = c.attrelid
				        JOIN pg_catalog.pg_namespace n ON n.oid = r.relnamespace, LATERAL pg_catalog.aclexplode(c.attacl) a
				      WHERE c.attrelid = ANY(tree_oids) AND c.attnum > 0 AND NOT c.attisdropped
				  LOOP
				    grantee := CASE WHEN entry.grantee = 0 THEN 'PUBLIC'
				      ELSE pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(entry.grantee)) END;
				    EXECUTE pg_catalog.format('REVOKE %%s%%s ON TABLE %%s FROM %%s CASCADE', entry.privilege_type,
				      CASE WHEN entry.column_name IS NULL THEN '' ELSE pg_catalog.format(' (%%I)', entry.column_name) END,
				      entry.table_name, grantee);
				  END LOOP;
				  FOR entry IN
				    SELECT NULL::text AS column_name, a.privilege_type, a.grantee, a.is_grantable
				      FROM pg_catalog.pg_class c,
				        LATERAL pg_catalog.aclexplode(COALESCE(c.relacl, pg_catalog.acldefault('r', c.relowner))) a
				      WHERE c.oid = source_oid
				    UNION ALL
				    SELECT c.attname::text, a.privilege_type, a.grantee, a.is_grantable
				      FROM pg_catalog.pg_attribute c, LATERAL pg_catalog.aclexplode(c.attacl) a
				      WHERE c.attrelid = source_oid AND c.attnum > 0 AND NOT c.attisdropped
				  LOOP
				    grantee := CASE WHEN entry.grantee = 0 THEN 'PUBLIC'
				      ELSE pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(entry.grantee)) END;
				    EXECUTE pg_catalog.format('GRANT %%s%%s ON TABLE %%s TO %%s%%s', entry.privilege_type,
				      CASE WHEN entry.column_name IS NULL THEN '' ELSE pg_catalog.format(' (%%I)', entry.column_name) END,
				      target_name, grantee, CASE WHEN entry.is_grantable THEN ' WITH GRANT OPTION' ELSE '' END);
				  END LOOP;
				END;
				""".formatted(source, target);
		return new SqlOperation("DO " + literal(dialect, body), SqlType.ALTER, table);
	}

	private static String name(Dialect dialect, Table table) {
		return dialect.createSqlBuilder().name(table, true).toString().trim();
	}

	private static String literal(Dialect dialect, String value) {
		return dialect.toStringLiteral(value);
	}
}
