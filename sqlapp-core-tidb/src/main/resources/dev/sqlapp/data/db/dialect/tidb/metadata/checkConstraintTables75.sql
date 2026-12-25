SELECT
    t.TABLE_SCHEMA
  , t.TABLE_NAME
FROM information_schema.TABLES t
WHERE t.TABLE_TYPE = 'BASE TABLE'
  /*if isNotEmpty(schemaName)*/
  AND t.TABLE_SCHEMA IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND t.TABLE_NAME IN /*tableName*/('%')
  /*end*/
ORDER BY t.TABLE_SCHEMA, t.TABLE_NAME
