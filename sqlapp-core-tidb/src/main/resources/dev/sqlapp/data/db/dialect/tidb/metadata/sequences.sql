SELECT
    s.TABLE_CATALOG
  , s.SEQUENCE_SCHEMA
  , s.SEQUENCE_NAME
  , s.CACHE
  , s.CACHE_VALUE
  , s.CYCLE
  , s.INCREMENT
  , s.MAX_VALUE
  , s.MIN_VALUE
  , s.START
  , s.COMMENT
FROM information_schema.SEQUENCES s
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND s.SEQUENCE_SCHEMA IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(sequenceName)*/
  AND s.SEQUENCE_NAME IN /*sequenceName*/('%')
  /*end*/
ORDER BY s.SEQUENCE_SCHEMA, s.SEQUENCE_NAME
