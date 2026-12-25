SELECT
    cc.CONSTRAINT_CATALOG
  , cc.CONSTRAINT_SCHEMA
  , cc.TABLE_NAME
  , cc.CONSTRAINT_NAME
  , cc.CHECK_CLAUSE
FROM information_schema.TIDB_CHECK_CONSTRAINTS cc
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND cc.CONSTRAINT_SCHEMA IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND cc.TABLE_NAME IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(constraintName)*/
  AND cc.CONSTRAINT_NAME IN /*constraintName*/('%')
  /*end*/
ORDER BY cc.CONSTRAINT_SCHEMA, cc.TABLE_NAME, cc.CONSTRAINT_NAME
