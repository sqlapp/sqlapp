SELECT
  DB_NAME() AS catalog_name
, SCHEMA_NAME(t.schema_id) AS schema_name
, t.name AS domain_name
, t.max_length
, t.precision
, t.scale
, t.collation_name
, t.is_nullable
, bt.name AS base_type_name
, OBJECT_NAME(t.rule_object_id) AS rule_name
, OBJECT_NAME(t.default_object_id) AS default_name
, CASE WHEN t.default_object_id = 0 THEN 0 ELSE 1 END AS has_bound_default
, CASE WHEN t.rule_object_id = 0 THEN 0 ELSE 1 END AS has_bound_rule
FROM sys.types t
INNER JOIN sys.types bt
  ON t.system_type_id = bt.user_type_id
  AND bt.is_user_defined = 0
  AND bt.is_assembly_type = 0
WHERE t.is_user_defined = 1
  AND t.is_assembly_type = 0
  /*if isNotEmpty(schemaName) */
  AND SCHEMA_NAME(t.schema_id) IN /*schemaName;type=NVARCHAR*/('%')
  /*end*/
  /*if isNotEmpty(domainName) */
  AND t.name IN /*domainName;type=NVARCHAR*/('%')
  /*end*/
ORDER BY SCHEMA_NAME(t.schema_id), t.name
