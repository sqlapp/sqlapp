SELECT
  current_database() AS catalog_name
, pg_catalog.pg_get_userbyid(x.grantor) AS grantor
, CASE WHEN x.grantee = 0 THEN 'PUBLIC' ELSE pg_catalog.pg_get_userbyid(x.grantee) END AS grantee
, a.schema_name
, a.object_name
, x.privilege_type
, CASE WHEN x.is_grantable THEN 'YES' ELSE 'NO' END AS is_grantable
, CASE WHEN a.object_type = 'TABLE' AND x.privilege_type = 'SELECT' THEN 'YES' ELSE 'NO' END AS with_hierarchy
, a.object_type
FROM
(
	SELECT
		  n.nspname AS schema_name
		, c.relname AS object_name
		, CASE WHEN c.relkind = 'S' THEN 'SEQUENCE' ELSE 'TABLE' END AS object_type
		, COALESCE(c.relacl, pg_catalog.acldefault(CASE WHEN c.relkind = 'S' THEN 's' ELSE 'r' END::"char", c.relowner)) AS acl
	FROM pg_catalog.pg_class c
	INNER JOIN pg_catalog.pg_namespace n
	  ON (c.relnamespace = n.oid)
	WHERE c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
	  /*if isNotEmpty(schemaName)*/
	  AND n.nspname IN /*schemaName*/('%')
	  /*end*/
	  /*if isEmpty(schemaName)*/
	  AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_'
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND c.relname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  n.nspname
		, t.typname
		, CASE WHEN t.typtype = 'd' THEN 'DOMAIN' ELSE 'TYPE' END
		, COALESCE(t.typacl, pg_catalog.acldefault('T'::"char", t.typowner))
	FROM pg_catalog.pg_type t
	INNER JOIN pg_catalog.pg_namespace n
	  ON (t.typnamespace = n.oid)
	LEFT OUTER JOIN pg_catalog.pg_class c
	  ON (t.typrelid = c.oid)
	WHERE t.typtype IN ('b', 'c', 'd', 'e', 'r')
	  AND t.typcategory <> 'A'
	  AND (t.typrelid = 0 OR c.relkind = 'c')
	  /*if isNotEmpty(schemaName)*/
	  AND n.nspname IN /*schemaName*/('%')
	  /*end*/
	  /*if isEmpty(schemaName)*/
	  AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_'
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND t.typname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  n.nspname
		, n.nspname
		, 'SCHEMA'
		, COALESCE(n.nspacl, pg_catalog.acldefault('n'::"char", n.nspowner))
	FROM pg_catalog.pg_namespace n
	WHERE 1=1
	  /*if isNotEmpty(schemaName)*/
	  AND n.nspname IN /*schemaName*/('%')
	  /*end*/
	  /*if isEmpty(schemaName)*/
	  AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_'
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND n.nspname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  NULL
		, w.fdwname
		, 'FOREIGN DATA WRAPPER'
		, COALESCE(w.fdwacl, pg_catalog.acldefault('F'::"char", w.fdwowner))
	FROM pg_catalog.pg_foreign_data_wrapper w
	WHERE 1=1
	  /*if isNotEmpty(schemaName)*/
	  AND 1=0
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND w.fdwname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  NULL
		, s.srvname
		, 'FOREIGN SERVER'
		, COALESCE(s.srvacl, pg_catalog.acldefault('S'::"char", s.srvowner))
	FROM pg_catalog.pg_foreign_server s
	WHERE 1=1
	  /*if isNotEmpty(schemaName)*/
	  AND 1=0
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND s.srvname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  NULL
		, d.datname
		, 'DATABASE'
		, COALESCE(d.datacl, pg_catalog.acldefault('d'::"char", d.datdba))
	FROM pg_catalog.pg_database d
	WHERE d.datname = current_database()
	  /*if isNotEmpty(schemaName)*/
	  AND 1=0
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND d.datname IN /*tableName*/('%')
	  /*end*/
	UNION ALL
	SELECT
		  NULL
		, b.spcname
		, 'TABLESPACE'
		, COALESCE(b.spcacl, pg_catalog.acldefault('t'::"char", b.spcowner))
	FROM pg_catalog.pg_tablespace b
	WHERE (b.spcname !~ '^pg_' OR b.spcacl IS NOT NULL)
	  /*if isNotEmpty(schemaName)*/
	  AND 1=0
	  /*end*/
	  /*if isNotEmpty(tableName)*/
	  AND b.spcname IN /*tableName*/('%')
	  /*end*/
) a
CROSS JOIN LATERAL pg_catalog.aclexplode(a.acl) x
ORDER BY grantor, grantee, schema_name, object_name, object_type, privilege_type
