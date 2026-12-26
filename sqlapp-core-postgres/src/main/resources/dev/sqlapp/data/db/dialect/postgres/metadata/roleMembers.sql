SELECT
  current_database() AS catalog_name
, grt.rolname AS grantor_name
, gep.rolname AS grantee
, grp.rolname AS role_name
, am.*
FROM pg_catalog.pg_auth_members am
INNER JOIN pg_catalog.pg_roles grp
  ON (am.roleid=grp.oid)
INNER JOIN pg_catalog.pg_roles gep
  ON (am.member=gep.oid)
LEFT OUTER JOIN pg_catalog.pg_roles grt
  ON (am.grantor=grt.oid)
WHERE 1=1
  /*if isNotEmpty(grantee) */
  AND gep.rolname IN /*grantee*/('%')
  /*end*/
ORDER BY gep.rolname, grp.rolname