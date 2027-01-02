SELECT
  s.name
, s.value
, s.description
FROM duckdb_settings() s
WHERE NOT regexp_matches(s.name, 'password|token|access_key|connection_string|client_secret')
  /*if isNotEmpty(settingName)*/
  AND s.name IN /*settingName*/('%')
  /*end*/
ORDER BY s.name
