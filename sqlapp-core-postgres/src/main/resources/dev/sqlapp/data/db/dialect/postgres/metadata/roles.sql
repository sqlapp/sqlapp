SELECT
  current_database() AS catalog_name
  , r.*
  , pg_catalog.shobj_description(r.oid, 'pg_authid') AS remarks
FROM pg_catalog.pg_roles r
WHERE 1=1
  /*if isNotEmpty(roleName) */
  AND r.rolname IN /*roleName*/('%')
  /*end*/
  AND r.rolcanlogin=false
ORDER BY r.rolname
