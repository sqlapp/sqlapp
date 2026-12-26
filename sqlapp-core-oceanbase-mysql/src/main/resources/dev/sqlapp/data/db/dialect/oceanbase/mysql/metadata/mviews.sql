SELECT
    'def' AS TABLE_CATALOG
  , m.OWNER AS TABLE_SCHEMA
  , m.MVIEW_NAME AS TABLE_NAME
  , m.QUERY AS MVIEW_QUERY
  , m.REFRESH_METHOD
  , m.REFRESH_MODE
  , m.BUILD_MODE
  , m.REWRITE_ENABLED
FROM oceanbase.DBA_MVIEWS m
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND m.OWNER IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND m.MVIEW_NAME IN /*tableName*/('%')
  /*end*/
ORDER BY m.OWNER, m.MVIEW_NAME
