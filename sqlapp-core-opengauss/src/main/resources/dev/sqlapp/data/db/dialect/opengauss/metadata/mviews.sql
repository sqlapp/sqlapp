SELECT
    n.nspname AS schemaname
  , c.relname AS matviewname
  , pg_catalog.pg_get_userbyid(c.relowner) AS matviewowner
  , sp.spcname AS tablespace
  , pg_catalog.pg_get_viewdef(c.oid) AS definition
  , COALESCE(m.ivm, false) AS isincremental
  , pg_catalog.obj_description(c.oid, 'pg_class') AS remarks
FROM pg_catalog.pg_class c
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
LEFT JOIN pg_catalog.gs_matview m ON m.matviewid = c.oid
LEFT JOIN pg_catalog.pg_tablespace sp ON sp.oid = c.reltablespace
WHERE c.relkind = 'm'
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
ORDER BY n.nspname, c.relname
