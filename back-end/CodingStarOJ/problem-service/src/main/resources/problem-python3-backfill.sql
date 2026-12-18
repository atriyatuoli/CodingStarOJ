UPDATE oj_problem
SET supported_languages = CONCAT_WS(',', NULLIF(TRIM(supported_languages), ''), 'PYTHON3')
WHERE CONCAT(',', REPLACE(supported_languages, ' ', ''), ',') NOT LIKE '%,PYTHON3,%';
