-- TiDB leaves information_schema.GLOBAL_VARIABLES empty and has no
-- performance_schema.global_variables. VARIABLES_INFO lists every system
-- variable with its current value; SESSION-only variables have no global value.
SELECT
  v.VARIABLE_NAME AS variable_name
, v.CURRENT_VALUE AS variable_value
FROM information_schema.VARIABLES_INFO v
WHERE v.VARIABLE_SCOPE <> 'SESSION'
  /*if isNotEmpty(settingName)*/
  AND v.VARIABLE_NAME IN /*settingName*/('%')
  /*end*/
ORDER BY v.VARIABLE_NAME
