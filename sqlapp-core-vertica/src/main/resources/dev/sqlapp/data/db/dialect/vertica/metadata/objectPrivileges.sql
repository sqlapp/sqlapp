SELECT
  CURRENT_DATABASE() AS catalog_name
, g.grantor
, g.grantee
, g.object_schema AS schema_name
, g.object_name
, g.object_type
, g.privileges_description
FROM V_CATALOG.GRANTS g
WHERE g.object_type NOT IN ('ROLE', 'PROCEDURE')
  -- Nobody can grant or revoke anything on the virtual schemas
  AND CASE WHEN g.object_type = 'SCHEMA' THEN g.object_name ELSE NVL(g.object_schema, '') END
    NOT IN ('v_catalog', 'v_monitor', 'v_internal')
  /*if isNotEmpty(schemaName) */
  AND g.object_schema IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(objectName) */
  AND g.object_name IN /*objectName*/('%')
  /*end*/
ORDER BY g.grantor, g.grantee, g.object_schema, g.object_name
