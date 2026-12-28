SELECT
    a.*
  , pg_catalog.pg_get_userbyid(a.spcowner) AS usename
  , pg_catalog.pg_tablespace_location(a.oid) AS location
  , pg_catalog.shobj_description(a.oid, 'pg_tablespace') AS remarks
FROM pg_catalog.pg_tablespace a
WHERE 1=1
  /*if isNotEmpty(tableSpaceName)*/
  AND a.spcname IN /*tableSpaceName*/('%')
  /*end*/
ORDER BY a.spcname
