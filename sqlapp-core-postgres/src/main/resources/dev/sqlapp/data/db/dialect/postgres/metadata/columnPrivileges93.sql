SELECT
  current_database() AS catalog_name
, pg_catalog.pg_get_userbyid(x.grantor) AS grantor
, CASE WHEN x.grantee = 0 THEN 'PUBLIC' ELSE pg_catalog.pg_get_userbyid(x.grantee) END AS grantee
, n.nspname AS table_schema
, c.relname AS table_name
, a.attname AS column_name
, x.privilege_type
, CASE WHEN x.is_grantable THEN 'YES' ELSE 'NO' END AS is_grantable
FROM pg_catalog.pg_attribute a
INNER JOIN pg_catalog.pg_class c
  ON (a.attrelid = c.oid)
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
CROSS JOIN LATERAL pg_catalog.aclexplode(a.attacl) x
WHERE a.attacl IS NOT NULL
  AND NOT a.attisdropped
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isEmpty(schemaName)*/
  AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_'
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(columnName)*/
  AND a.attname IN /*columnName*/('%')
  /*end*/
ORDER BY grantor, grantee, table_schema, table_name, column_name, privilege_type
