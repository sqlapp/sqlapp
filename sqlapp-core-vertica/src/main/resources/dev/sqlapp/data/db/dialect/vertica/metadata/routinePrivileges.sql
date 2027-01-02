SELECT
  CURRENT_DATABASE() AS catalog_name
, g.grantor
, g.grantee
, g.object_schema AS schema_name
, g.object_name
, g.privileges_description
, p.procedure_type
, p.procedure_argument_types
FROM V_CATALOG.GRANTS g
LEFT JOIN V_INTERNAL.VS_PROCEDURES p
  ON (g.object_id = p.proc_oid)
WHERE g.object_type = 'PROCEDURE'
  /*if isNotEmpty(objectName) */
  AND g.object_name IN /*objectName*/('%')
  /*end*/
ORDER BY g.object_schema, g.object_name, p.procedure_argument_types, g.grantor, g.grantee
