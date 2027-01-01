SELECT
  DB_NAME() AS catalog_name
, f.name AS file_group_name
, f.data_space_id
, f.is_default
, f.is_read_only
, f.type
, f.type_desc 
, CAST(CASE WHEN EXISTS (SELECT 1 FROM sys.database_files df WHERE df.data_space_id=f.data_space_id)
    THEN 1 ELSE 0 END AS bit) AS has_files
FROM sys.filegroups f
WHERE 1=1
  /*if isNotEmpty(tableSpaceName)*/
  AND f.name IN /*tableSpaceName;type=NVARCHAR*/('%')
  /*end*/
ORDER BY f.name
