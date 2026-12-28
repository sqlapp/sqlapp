SELECT
    'def' AS SEQUENCE_CATALOG
  , s.SEQUENCE_OWNER
  , s.SEQUENCE_NAME
  , s.MIN_VALUE
  , s.MAX_VALUE
  , s.INCREMENT_BY
  , s.CYCLE_FLAG
  , s.ORDER_FLAG
  , s.CACHE_SIZE
  , s.LAST_NUMBER
FROM oceanbase.DBA_SEQUENCES s
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND s.SEQUENCE_OWNER IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(sequenceName)*/
  AND s.SEQUENCE_NAME IN /*sequenceName*/('%')
  /*end*/
ORDER BY s.SEQUENCE_OWNER, s.SEQUENCE_NAME
