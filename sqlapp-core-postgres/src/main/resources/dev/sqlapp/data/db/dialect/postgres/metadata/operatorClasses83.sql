SELECT
    current_database() AS catalog_name
  , oc.oid AS oid
  , ocn.nspname AS schema_name
  , oc.opcname AS operator_class_name
  , oc.opcdefault AS operator_default
  , opfn.nspname AS operator_family_schema
  , opf.opfname AS operator_family_name
  , am.amname as index_type
  , (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=oc.opcintype) AS data_type
  , CASE WHEN oc.opckeytype NOT IN (0, oc.opcintype) THEN
      (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=oc.opckeytype)
    END AS storage_type
FROM pg_catalog.pg_opclass oc
INNER JOIN pg_catalog.pg_namespace ocn
  ON (oc.opcnamespace=ocn.oid)
INNER JOIN pg_catalog.pg_am am
  ON (oc.opcmethod=am.oid)
INNER JOIN pg_catalog.pg_opfamily opf
  ON (oc.opcfamily=opf.oid)
INNER JOIN pg_catalog.pg_namespace opfn
  ON (opf.opfnamespace=opfn.oid)
WHERE 1=1
  /*if isNotEmpty(schemaName) */
  AND ocn.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(operatorClassName)*/
  AND oc.opcname IN /*operatorClassName*/('%')
  /*end*/
ORDER BY ocn.nspname, oc.opcname
