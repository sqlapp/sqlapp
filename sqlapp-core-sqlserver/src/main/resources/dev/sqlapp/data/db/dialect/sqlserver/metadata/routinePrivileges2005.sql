SELECT DB_NAME() AS catalog_name
 , s.name AS schema_name
 , o.name AS object_name
 , RTRIM(o.type) AS object_type
 , perm.permission_name
 , perm.state_desc
 , gep.name AS grantee
 , gop.name AS grantor
FROM sys.database_permissions perm
JOIN sys.objects o ON perm.major_id=o.object_id
JOIN sys.schemas s ON s.schema_id=o.schema_id
LEFT JOIN sys.database_principals gep ON gep.principal_id=perm.grantee_principal_id
LEFT JOIN sys.database_principals gop ON gop.principal_id=perm.grantor_principal_id
WHERE perm.class=1 AND perm.minor_id=0
 AND o.type IN ('P','FN','IF','TF')
 /*if isNotEmpty(schemaName) */
 AND s.name IN /*schemaName;type=NVARCHAR*/('%')
 /*end*/
 /*if isNotEmpty(objectName) */
 AND o.name IN /*objectName;type=NVARCHAR*/('%')
 /*end*/
ORDER BY s.name, o.name, gop.name, gep.name, perm.permission_name
