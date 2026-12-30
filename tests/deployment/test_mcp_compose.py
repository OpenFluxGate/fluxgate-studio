"""What the second compose file has to keep together. No remote operations."""
import unittest
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]


class McpComposeContracts(unittest.TestCase):
    def setUp(self):
        compose = yaml.load((ROOT / "docker-compose.mcp.yml").read_text(), Loader=yaml.BaseLoader)
        self.services = compose["services"]

    def environment(self, service):
        return self.services[service]["environment"]

    def test_every_service_uses_the_same_name_for_keycloak(self):
        # The tokens carry this address. Claude Code signs in over plain http only to a name like this one.
        issuer = "http://keycloak.localhost:8080/realms/fluxgate"
        self.assertEqual(self.services["keycloak"]["networks"]["default"]["aliases"], ["keycloak.localhost"])
        self.assertEqual(self.environment("admin-api")["KEYCLOAK_ISSUER_URI"], issuer)
        self.assertEqual(self.environment("ui")["KEYCLOAK_ISSUER"], issuer)
        self.assertEqual(self.environment("studio-mcp")["KEYCLOAK_ISSUER_URI"], issuer)

    def test_the_console_shares_no_host_name_with_the_apps(self):
        # Browsers send the cookies of localhost to every port of it, and the apps wait there for a sign in.
        address = self.environment("ui")["NEXTAUTH_URL"]
        self.assertEqual(address, "http://studio.localhost:3000")
        self.assertEqual(self.environment("admin-api")["CORS_ALLOWED_ORIGINS"], address)
        self.assertEqual(self.environment("keycloak-mcp-setup")["STUDIO_CONSOLE_URL"], address)

    def test_the_server_prepares_changes_for_the_console_of_this_stack(self):
        address = self.environment("ui")["NEXTAUTH_URL"]
        for service in ("ui", "studio-mcp"):
            with self.subTest(service=service):
                self.assertEqual(self.environment(service)["STUDIO_CONSOLE_URL"], address)

    def test_the_server_prepares_the_limits_that_the_admin_api_takes(self):
        name = "STUDIO_CHECK_REDIS_LIMITS"
        stock = yaml.load((ROOT / "docker-compose.yml").read_text(), Loader=yaml.BaseLoader)["services"]
        self.assertEqual(self.environment("studio-mcp")[name], stock["admin-api"]["environment"][name])

    def test_the_setup_and_the_server_get_the_same_values(self):
        for name in ("STUDIO_MCP_PUBLIC_URL", "STUDIO_MCP_CLIENT_SECRET"):
            with self.subTest(name=name):
                self.assertEqual(self.environment("keycloak-mcp-setup")[name], self.environment("studio-mcp")[name])

    def test_the_console_shows_the_address_of_the_server(self):
        name = "STUDIO_MCP_PUBLIC_URL"
        self.assertEqual(self.environment("ui")[name], self.environment("studio-mcp")[name])

    def test_the_setup_runs_the_image_of_keycloak(self):
        self.assertEqual(self.services["keycloak-mcp-setup"]["image"], self.services["keycloak"]["image"])


if __name__ == "__main__":
    unittest.main()
