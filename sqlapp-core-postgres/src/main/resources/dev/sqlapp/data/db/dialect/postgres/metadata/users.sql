SELECT
  current_database() AS catalog_name
  , u.usename
  , u.usesysid
  , u.usecreatedb
  , u.usesuper
  , u.useconfig
  , r.*
  , pg_catalog.shobj_description(u.usesysid, 'pg_authid') AS remarks
FROM pg_catalog.pg_user u
INNER JOIN pg_catalog.pg_roles r
  ON (u.usesysid = r.oid)
WHERE 1=1
  /*if isNotEmpty(userName) */
  AND u.usename IN /*userName*/('%')
  /*end*/
ORDER BY u.usename
