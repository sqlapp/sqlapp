SELECT
    DB_NAME() AS catalog_name
  , dp.name AS user_name
  , dp.is_fixed_role
  , sp.name AS login_user_name
  , dp.type
  , dp.type_desc
  , dp.authentication_type_desc
  , dp.principal_id
  , dp.default_schema_name
  , dp.create_date
  , dp.modify_date
  , dp.owning_principal_id
  , odp.name AS owning_user_name
  , CASE odp.name WHEN 'dbo' THEN 1 ELSE 0 END AS is_system
FROM sys.database_principals dp
LEFT OUTER JOIN sys.database_principals odp
  ON dp.owning_principal_id=odp.principal_id
LEFT OUTER JOIN sys.server_principals sp
  ON dp.sid=sp.sid AND sp.type IN ('S', 'U', 'G')
  AND dp.authentication_type IN (1, 3)
WHERE dp.type IN ('S', 'U')
  /*if isNotEmpty(userName) */
  AND dp.name IN /*userName;type=NVARCHAR*/('%')
  /*end*/
ORDER BY dp.name
