SELECT
    current_database() AS catalog_name
  , n.nspname AS schema_name
  , s.synname AS synonym_name
  , s.synobjschema AS object_schema_name
  , s.synobjname AS object_name
FROM pg_catalog.pg_synonym s
JOIN pg_catalog.pg_namespace n ON n.oid = s.synnamespace
WHERE 0=0
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(synonymName)*/
  AND s.synname IN /*synonymName*/('%')
  /*end*/
ORDER BY n.nspname, s.synname
