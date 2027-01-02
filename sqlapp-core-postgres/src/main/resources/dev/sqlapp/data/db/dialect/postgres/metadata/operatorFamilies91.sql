SELECT
    current_database() AS catalog_name
  , ocn.nspname AS schema_name
  , opc.opcname AS operator_class_name
  , amop.amopstrategy AS operator_family_strategy
  , amop.amopmethod
  , am.amname
  , opn.nspname AS operator_schema
  , op.oprname AS operator_name
  , (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=amop.amoplefttype) AS left_type
  , (SELECT CASE WHEN n.nspname = 'pg_catalog' THEN CASE COALESCE(e.typname, t.typname) WHEN 'char' THEN '"char"' ELSE COALESCE(e.typname, t.typname) END
        ELSE quote_ident(n.nspname) || '.' || quote_ident(COALESCE(e.typname, t.typname)) END
        || CASE WHEN e.oid IS NULL THEN '' ELSE '[]' END
      FROM pg_catalog.pg_type t
      INNER JOIN pg_catalog.pg_namespace n
        ON (t.typnamespace=n.oid)
      LEFT OUTER JOIN pg_catalog.pg_type e
        ON (t.typelem=e.oid AND t.typlen=-1 AND e.typarray=t.oid)
      WHERE t.oid=amop.amoprighttype) AS right_type
  , CASE WHEN amop.amoplefttype = opc.opcintype AND amop.amoprighttype = opc.opcintype THEN 0 ELSE 1 END AS other_types
  , CASE WHEN amop.amoppurpose = 'o' THEN quote_ident(sortn.nspname) || '.' || quote_ident(sortf.opfname) END AS sort_family
FROM pg_catalog.pg_opclass opc
INNER JOIN pg_catalog.pg_namespace ocn
  ON (opc.opcnamespace=ocn.oid)
INNER JOIN pg_catalog.pg_opfamily opf
  ON (opc.opcfamily=opf.oid)
INNER JOIN pg_catalog.pg_amop amop
  ON (opf.oid=amop.amopfamily)
INNER JOIN pg_catalog.pg_am am
  ON (amop.amopmethod=am.oid)
INNER JOIN pg_catalog.pg_operator op
  ON (amop.amopopr = op.oid)
INNER JOIN pg_catalog.pg_namespace opn
  ON (op.oprnamespace=opn.oid)
LEFT OUTER JOIN pg_catalog.pg_opfamily sortf
  ON (amop.amopsortfamily=sortf.oid)
LEFT OUTER JOIN pg_catalog.pg_namespace sortn
  ON (sortf.opfnamespace=sortn.oid)
WHERE 1=1
  /* The members of this class. A server may bind a member to the family only: take
     it when no other class can own it, or when its types are those of the class. */
  AND (EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = CAST('pg_catalog.pg_amop' AS regclass)
        AND d.objid = amop.oid
        AND d.refclassid = CAST('pg_catalog.pg_opclass' AS regclass)
        AND d.refobjid = opc.oid)
    OR (NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = CAST('pg_catalog.pg_amop' AS regclass)
        AND d.objid = amop.oid
        AND d.refclassid = CAST('pg_catalog.pg_opclass' AS regclass))
      AND ((amop.amoplefttype = opc.opcintype AND amop.amoprighttype = opc.opcintype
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
ORDER BY ocn.nspname, opc.opcname, amop.amopstrategy
