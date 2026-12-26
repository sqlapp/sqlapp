SELECT
    current_database() AS catalog_name
  , n.nspname AS schema_name
  , p.pkgname AS package_name
  , p.pkgsecdef AS definer
  , p.pkgspecsrc AS specification_source
  , p.pkgbodydeclsrc AS body_source
  , p.pkgbodyinitsrc AS initialization_source
FROM pg_catalog.gs_package p
JOIN pg_catalog.pg_namespace n ON n.oid = p.pkgnamespace
WHERE 0=0
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(packageName)*/
  AND p.pkgname IN /*packageName*/('%')
  /*end*/
ORDER BY n.nspname, p.pkgname
