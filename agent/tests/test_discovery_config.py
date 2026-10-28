from dataclasses import replace
import unittest

from test_llm_client import settings


class DiscoveryConfigurationTests(unittest.TestCase):
    def test_discovery_requires_a_reachable_advertised_ip_instead_of_a_wildcard(self) -> None:
        for address in ("", "0.0.0.0", "::", "agent.example.test", "http://127.0.0.1"):
            with self.subTest(address=address), self.assertRaises(ValueError):
                replace(settings(), nacos_enabled=True, advertised_ip=address)

        configured = replace(settings(), nacos_enabled=True, advertised_ip="127.0.0.1",
                             nacos_password="private-nacos-test-value")
        self.assertNotIn("private-nacos-test-value", repr(configured))
