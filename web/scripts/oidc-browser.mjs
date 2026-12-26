// Started by OidcClientTest. Only the provider is intercepted. Chromium
// navigates to the real Vert.x routes and manages cookies on loopback.
import assert from "node:assert/strict";
import { chromium } from "@playwright/test";

const base = `http://127.0.0.1:${Number(process.argv[2])}`;
const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  const context = page.context();
  await context.addCookies([
    {
      name: "session",
      value: "previous",
      url: base,
      sameSite: "Strict",
      secure: true,
    },
  ]);
  // Intercept the provider even when the browser arrives via a 303.
  const cdp = await context.newCDPSession(page);
  await cdp.send("Fetch.enable", {
    patterns: [{ urlPattern: "https://id.example.org/authorize*" }],
  });
  cdp.on("Fetch.requestPaused", ({ requestId }) =>
    cdp.send("Fetch.fulfillRequest", {
      requestId,
      responseCode: 200,
      responseHeaders: [{ name: "Content-Type", value: "text/html" }],
      body: Buffer.from("<title>Provider</title>").toString("base64"),
    }),
  );
  await page.goto(`${base}/auth/oidc/start`);
  const request = new URL(page.url());
  assert.equal(request.origin, "https://id.example.org");
  const cookies = await context.cookies();
  const binding = cookies.find((cookie) => cookie.name === "__Host-tf_oidc");
  assert.ok(binding?.httpOnly && binding.secure && binding.sameSite === "Lax");
  const callback = new URL("/auth/oidc/callback", base);
  callback.searchParams.set("state", request.searchParams.get("state"));
  callback.searchParams.set("code", request.searchParams.get("nonce"));
  const navigation = page.waitForRequest(callback.href);
  await page.evaluate((url) => location.assign(url), callback.href);
  const sent = await (await navigation).headerValue("cookie");
  assert.ok(sent?.includes("__Host-tf_oidc=") && !sent.includes("session="));
  await page.waitForURL(`${base}/`, { timeout: 10000 });
  const result = await context.cookies();
  assert.ok(!result.some((cookie) => cookie.name === "__Host-tf_oidc"));
  assert.ok(
    result.some(
      (cookie) =>
        cookie.name === "session" &&
        cookie.value === "ok" &&
        cookie.sameSite === "Strict",
    ),
  );
  await page.goto(callback.href);
  assert.equal(page.url(), `${base}/?oidc=error`);
} finally {
  await browser.close();
}
