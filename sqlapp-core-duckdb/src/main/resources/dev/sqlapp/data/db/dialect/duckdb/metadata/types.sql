SELECT
  t.database_name AS type_catalog
, t.schema_name AS type_schema
, t.type_name
, t.comment AS remarks
FROM duckdb_types() t
WHERE t.logical_type IS DISTINCT FROM 'ENUM'
  AND NOT t.internal
  AND t.database_name NOT IN ('system', 'temp')
  /*if isNotEmpty(catalogName)*/
  AND t.database_name IN /*catalogName*/('%')
  /*end*/
  /*if isNotEmpty(schemaName)*/
  AND t.schema_name IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(typeName)*/
  AND t.type_name IN /*typeName*/('%')
  /*end*/
ORDER BY t.database_name, t.schema_name, t.type_name
