SELECT
    d.database_name AS TABLE_SCHEMA
  , t.table_name AS TABLE_NAME
  , t.compress_func_name AS COMPRESSION
  , t.block_size AS BLOCK_SIZE
  , g.tablegroup_name AS TABLEGROUP_NAME
  , t.table_mode AS TABLE_MODE
  , t.duplicate_scope AS DUPLICATE_SCOPE
  , COALESCE(cg.ALL_COLUMNS, 0) AS ALL_COLUMNS
  , COALESCE(cg.EACH_COLUMN, 0) AS EACH_COLUMN
  , COALESCE(cg.OTHER_GROUPS, 0) AS OTHER_GROUPS
FROM oceanbase.__all_table t
JOIN oceanbase.__all_database d ON d.database_id = t.database_id
LEFT JOIN oceanbase.__all_tablegroup g ON g.tablegroup_id = t.tablegroup_id
LEFT JOIN (
    SELECT
        table_id
      , SUM(CASE WHEN column_group_type = 1 THEN 1 ELSE 0 END) AS ALL_COLUMNS
      , SUM(CASE WHEN column_group_type = 3 THEN 1 ELSE 0 END) AS EACH_COLUMN
      , SUM(CASE WHEN column_group_type NOT IN (0, 1, 2, 3) THEN 1 ELSE 0 END) AS OTHER_GROUPS
    FROM oceanbase.__all_column_group
    GROUP BY table_id
) cg ON cg.table_id = t.table_id
WHERE t.table_type = 3
  /*if isNotEmpty(schemaName)*/
  AND d.database_name IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND t.table_name IN /*tableName*/('%')
  /*end*/
