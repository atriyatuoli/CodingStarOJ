UPDATE oj_problem
SET supported_languages = CONCAT_WS(',', NULLIF(TRIM(supported_languages), ''), 'C17')
WHERE CONCAT(',', REPLACE(supported_languages, ' ', ''), ',') NOT LIKE '%,C17,%';
