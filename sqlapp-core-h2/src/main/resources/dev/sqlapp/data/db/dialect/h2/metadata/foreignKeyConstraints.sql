SELECT
  cr.*
FROM INFORMATION_SCHEMA.CROSS_REFERENCES cr
WHERE TRUE
  /*if isNotEmpty(catalogName)*/
  AND cr.fktable_catalog IN /*catalogName*/('%')
  /*end*/
  /*if isNotEmpty(schemaName)*/
  AND cr.fktable_schema IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND cr.fktable_name IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(columnName)*/
  AND cr.fkcolumn_name IN /*columnName*/('%')
  /*end*/
ORDER BY cr.fktable_catalog, cr.fktable_schema, cr.fktable_name, cr.ordinal_position
