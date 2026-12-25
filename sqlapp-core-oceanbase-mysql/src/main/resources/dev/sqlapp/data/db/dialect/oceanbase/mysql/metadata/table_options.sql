SELECT
    d.database_name AS TABLE_SCHEMA
  , t.table_name AS TABLE_NAME
  , t.compress_func_name AS COMPRESSION
  , t.block_size AS BLOCK_SIZE
  , g.tablegroup_name AS TABLEGROUP_NAME
  , t.table_mode AS TABLE_MODE
  , t.duplicate_scope AS DUPLICATE_SCOPE
  , 0 AS ALL_COLUMNS
  , 0 AS EACH_COLUMN
  , 0 AS OTHER_GROUPS
FROM oceanbase.__all_table t
JOIN oceanbase.__all_database d ON d.database_id = t.database_id
LEFT JOIN oceanbase.__all_tablegroup g ON g.tablegroup_id = t.tablegroup_id
WHERE t.table_type = 3
  /*if isNotEmpty(schemaName)*/
  AND d.database_name IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND t.table_name IN /*tableName*/('%')
  /*end*/
