"""Loopback only. Exercise the SDK's OAuth discovery and PKCE with a simulated browser."""
import asyncio
import os
import re
import sys
from urllib.parse import parse_qs, urlsplit

import httpx
from mcp import ClientSession
from mcp.client.auth import OAuthClientProvider
from mcp.client.streamable_http import streamable_http_client
from mcp.shared.auth import OAuthClientInformationFull

CALLBACK = "http://127.0.0.1:8765/callback"
SCOPE = "promarker:read"


class MemoryStore:
    tokens = None

    def __init__(self, base):
        self.client = OAuthClientInformationFull(
            client_id="mirel-cli", issuer=base, redirect_uris=[CALLBACK],
            grant_types=["authorization_code"], response_types=["code"],
            token_endpoint_auth_method="none", scope=SCOPE,
        )

    async def get_tokens(self):
        return self.tokens

    async def set_tokens(self, tokens):
        self.tokens = tokens

    async def get_client_info(self):
        return self.client

    async def set_client_info(self, client):
        raise AssertionError("Expected a pre-registered client")


async def check(base):
    assert re.fullmatch(r"http://127\.0\.0\.1:\d+", base)
    store = MemoryStore(base)
    async with httpx.AsyncClient(trust_env=False) as browser:
        page = await browser.get(base + "/login")
        csrf = re.search(r'name="_csrf"[^>]*value="([^"]+)"', page.text)
        assert csrf
        login = await browser.post(base + "/login", data={
            "_csrf": csrf[1], "username": "subject@tenant", "password": os.environ["MIREL_MCP_TEST_PASSWORD"],
        })
        assert login.status_code == 302 and "error" not in login.headers["location"]
        callback = {}

        async def approve(url):
            assert url.startswith(base + "/oauth2/authorize?")
            consent = await browser.get(url)
            state = re.search(r'name="state" value="([^"]+)"', consent.text)
            assert state and SCOPE in consent.text
            result = await browser.post(base + "/oauth2/authorize", data={
                "state": state[1], "client_id": store.client.client_id, "scope": SCOPE,
            })
            assert result.status_code == 302 and result.headers["location"].startswith(CALLBACK + "?")
            callback.update(parse_qs(urlsplit(result.headers["location"]).query))

        async def receive():
            return callback["code"][0], callback["state"][0]

        url = base + "/mcp"
        auth = OAuthClientProvider(server_url=url, client_metadata=store.client, storage=store,
                                   redirect_handler=approve, callback_handler=receive)
        async with httpx.AsyncClient(auth=auth, trust_env=False) as http:
            async with streamable_http_client(url, http_client=http, terminate_on_close=False) as (r, w, _):
                async with ClientSession(r, w) as session:
                    await session.initialize()
                    assert {tool.name for tool in (await session.list_tools()).tools} == {
                        "promarker_search", "promarker_describe",
                    }
                    result = await session.call_tool("promarker_search", {"query": "boundary"})
                    assert not result.isError and "python-boundary" in str(result.content)
        assert store.tokens and not store.tokens.refresh_token


if __name__ == "__main__":
    asyncio.run(check(sys.argv[1]))
