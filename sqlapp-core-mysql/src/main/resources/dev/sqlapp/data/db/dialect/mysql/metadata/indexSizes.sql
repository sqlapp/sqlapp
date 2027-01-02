SELECT database_name, table_name, index_name, stat_value * @@innodb_page_size AS data_length
FROM mysql.innodb_index_stats
WHERE stat_name = 'size'
  /*if isNotEmpty(schemaName)*/
  AND database_name IN /*schemaName*/('%')
  /*end*/
