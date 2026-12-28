SELECT
  current_database() AS rule_catalog
, n.nspname AS schemaname
, c.relname AS tablename
, r.rulename
, pg_catalog.pg_get_ruledef(r.oid) AS definition
, r.ev_enabled
, pg_catalog.obj_description(r.oid, 'pg_rewrite') AS remarks
FROM pg_catalog.pg_rewrite r
INNER JOIN pg_catalog.pg_class c
  ON (r.ev_class = c.oid)
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
WHERE r.rulename <> '_RETURN'
  AND NOT EXISTS (
    SELECT 1
    FROM pg_catalog.pg_depend d
    WHERE d.classid = c.tableoid
      AND d.objid = c.oid
      AND d.deptype = 'e'
  )
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(ruleName)*/
  AND r.rulename IN /*ruleName*/('%')
  /*end*/
ORDER BY n.nspname, c.relname, r.rulename
