SELECT t.User, t.Host, t.Db, t.Table_name, t.Column_name, t.Column_priv,
  IF(FIND_IN_SET('Grant', p.Table_priv) > 0, 'YES', 'NO') IS_GRANTABLE
FROM mysql.columns_priv t
LEFT JOIN mysql.tables_priv p ON p.User=t.User AND p.Host=t.Host AND p.Db=t.Db AND p.Table_name=t.Table_name
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND t.Db IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND t.Table_name IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(columnName)*/
  AND t.Column_name IN /*columnName*/('%')
  /*end*/
ORDER BY t.Host, t.User, t.Db, t.Table_name, t.Column_name
