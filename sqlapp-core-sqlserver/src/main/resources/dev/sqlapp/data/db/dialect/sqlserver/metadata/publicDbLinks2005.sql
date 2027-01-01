SELECT
  DB_NAME() AS catalog_name
, ss.server_id
, ss.name
, ss.product
, ss.provider
, ss.data_source
, ss.catalog
, ss.modify_date
, ss.is_linked
, ss.is_data_access_enabled
, ss.is_rpc_out_enabled
, ss.is_collation_compatible
, ss.uses_remote_collation
, ss.collation_name
, ss.connect_timeout
, ss.query_timeout
, ss.lazy_schema_validation
FROM sys.servers ss
WHERE ss.server_id > 0 AND ss.is_linked=1
  /*if isNotEmpty(dbLinkName)*/
  AND ss.name IN /*dbLinkName;type=NVARCHAR*/('%')
  /*end*/
ORDER BY ss.name
