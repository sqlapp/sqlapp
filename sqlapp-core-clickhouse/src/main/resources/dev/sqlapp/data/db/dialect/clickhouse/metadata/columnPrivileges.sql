SELECT coalesce(user_name, role_name) AS grantee, *
FROM system.grants
WHERE isNotNull(column)
/*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(tableName)*/
  AND table IN /*tableName*/('%')
/*end*/
/*if isNotEmpty(columnName)*/
  AND column IN /*columnName*/('%')
/*end*/
ORDER BY is_partial_revoke, grantee, database, table, column, access_type
