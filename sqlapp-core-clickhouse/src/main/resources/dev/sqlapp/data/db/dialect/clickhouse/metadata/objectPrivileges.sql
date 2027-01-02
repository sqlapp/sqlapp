SELECT coalesce(user_name, role_name) AS grantee, *
FROM system.grants
WHERE isNull(column)
/*if isNotEmpty(schemaName)*/
  AND database IN /*schemaName*/('%')
/*end*/
/*if isNotEmpty(objectName)*/
  AND (table IN /*objectName*/('%') OR access_type IN (
    'TABLE ENGINE', 'NAMED COLLECTION', 'NAMED COLLECTION ADMIN', 'CREATE NAMED COLLECTION',
    'ALTER NAMED COLLECTION', 'DROP NAMED COLLECTION', 'SHOW NAMED COLLECTIONS', 'SHOW NAMED COLLECTIONS SECRETS'))
/*end*/
ORDER BY is_partial_revoke, grantee, database, table, column, access_type
