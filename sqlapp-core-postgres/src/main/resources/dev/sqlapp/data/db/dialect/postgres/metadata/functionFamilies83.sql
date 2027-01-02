SELECT
    current_database() AS catalog_name
  , ocn.nspname AS schema_name
  , opc.opcname AS operator_class_name
  , procn.nspname AS function_schema
  , ampr.amprocnum
  , proc.proname AS function_name
  , (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=ampr.amproclefttype) AS left_type
  , (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=ampr.amprocrighttype) AS right_type
  , CASE WHEN ampr.amproclefttype = opc.opcintype AND ampr.amprocrighttype = opc.opcintype THEN 0 ELSE 1 END AS other_types
  , array_to_string(ARRAY(SELECT (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=proc.proargtypes[s.i])
      FROM generate_series(0, proc.pronargs - 1) AS s(i)
      ORDER BY s.i), ', ') AS function_arguments
FROM pg_catalog.pg_opclass opc
INNER JOIN pg_catalog.pg_namespace ocn
  ON (opc.opcnamespace=ocn.oid)
INNER JOIN pg_catalog.pg_opfamily opf
  ON (opc.opcfamily=opf.oid)
-- INNER JOIN pg_catalog.pg_am opfm
--  ON (opc.opfmethod=pg_am.oid)
INNER JOIN pg_catalog.pg_amproc ampr
  ON (opf.oid=ampr.amprocfamily)
INNER JOIN pg_catalog.pg_proc proc
  ON (ampr.amproc = proc.oid)
INNER JOIN pg_catalog.pg_namespace procn
  ON (proc.pronamespace=procn.oid)
WHERE 1=1
  /* The members of this class. A server may bind a member to the family only: take
     it when no other class can own it, or when its types are those of the class. */
  AND (EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = CAST('pg_catalog.pg_amproc' AS regclass)
        AND d.objid = ampr.oid
        AND d.refclassid = CAST('pg_catalog.pg_opclass' AS regclass)
        AND d.refobjid = opc.oid)
    OR (NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = CAST('pg_catalog.pg_amproc' AS regclass)
        AND d.objid = ampr.oid
        AND d.refclassid = CAST('pg_catalog.pg_opclass' AS regclass))
      AND ((ampr.amproclefttype = opc.opcintype AND ampr.amprocrighttype = opc.opcintype
          AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_opclass same
            WHERE same.opcfamily = opc.opcfamily AND same.opcintype = opc.opcintype AND same.oid < opc.oid))
        OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_opclass other
          WHERE other.opcfamily = opc.opcfamily AND other.oid <> opc.oid))))
  /*if isNotEmpty(schemaName) */
  AND ocn.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(operatorClassName)*/
  AND opc.opcname IN /*operatorClassName*/('%')
  /*end*/
ORDER BY ocn.nspname, opc.opcname, ampr.amprocnum, proc.proname
