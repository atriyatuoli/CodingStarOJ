"""Source checks for recurring layer violations in the three judging services."""
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree

BACKEND = Path(__file__).resolve().parents[2]
MODULES = ('problem-service', 'submission-service', 'contest-service')


class ServiceLayerTests(unittest.TestCase):
    def test_business_code_does_not_issue_sql(self):
        jdbc = re.compile(r'\b(?:JdbcTemplate|NamedParameterJdbcTemplate|JdbcClient|JdbcOperations|'
                          r'PreparedStatement|SqlSessionTemplate)\b|\.prepareStatement\(')
        raw_fragment = re.compile(r'\.(?:last|setSql|inSql|apply)\(\s*"')
        for module in MODULES:
            sources = BACKEND / module / 'src/main/java'
            self.assertTrue(sources.is_dir())
            for source in sources.rglob('*.java'):
                if 'mapper' in source.parts:
                    continue
                with self.subTest(source=source.name):
                    code = source.read_text(encoding='utf-8-sig')
                    self.assertNotRegex(code, jdbc)
                    self.assertNotRegex(code, raw_fragment)
                    if re.search(r'@(?:RestController|Controller)\b', code):
                        self.assertNotRegex(code, r'import com\.example\.[\w.]+\.mapper\.')
                        self.assertNotRegex(code, r'\b\w+Store\s+\w+\s*[;,)]')

    def test_each_xml_statement_has_a_mapper_method(self):
        for module in MODULES:
            main = BACKEND / module / 'src/main'
            files = list((main / 'resources/mapper').rglob('*.xml'))
            self.assertTrue(files)
            for xml in files:
                with self.subTest(mapper=xml.name):
                    root = ElementTree.parse(xml).getroot()
                    source = (main / 'java' / Path(*root.attrib['namespace'].split('.'))).with_suffix('.java')
                    code = source.read_text(encoding='utf-8-sig')
                    for node in root:
                        if node.tag in ('select', 'insert', 'update', 'delete'):
                            self.assertRegex(code, r'\b' + re.escape(node.attrib['id']) + r'\s*\(')
