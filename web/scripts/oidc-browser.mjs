// The Java test supplies the production auth router, SQLite and an isolated
// provider transport. Chromium manages all cookies through the real routes.
import assert from "node:assert/strict";
import { chromium } from "@playwright/test";

const base = `http://127.0.0.1:${Number(process.argv[2])}`;
const issuer = "https://id.example.org";
const transactionName = "__Host-tf_oidc";
const browser = await chromium.launch();

async function api(page, path, options = {}) {
  return page.evaluate(
    async ({ path, options }) => {
      const response = await fetch(`/api/auth/${path}`, options);
      const body =
        response.status === 204 ? undefined : JSON.parse(await response.text());
      return { status: response.status, body };
    },
    { path, options },
  );
}

async function localLogin(page) {
  const result = await api(page, "login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      username: "owner",
      password: "correct horse battery staple",
    }),
  });
  assert.equal(result.status, 200);
  assert.equal(result.body.username, "owner");
}

async function assertSession(page) {
  const session = await api(page, "session");
  assert.equal(session.status, 200);
  assert.equal(session.body.authenticated, true);
  assert.equal(session.body.username, "owner");
}

async function startOidc(page) {
  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Fetch.enable", {
    patterns: [{ urlPattern: `${issuer}/authorize*` }],
  });
  cdp.on("Fetch.requestPaused", ({ requestId }) =>
    cdp.send("Fetch.fulfillRequest", {
      requestId,
      responseCode: 200,
      responseHeaders: [{ name: "Content-Type", value: "text/html" }],
      body: Buffer.from("<title>Synthetic provider</title>").toString("base64"),
    }),
  );
  await page.goto(`${base}/api/auth/oidc/start`);
  const request = new URL(page.url());
  assert.equal(request.origin, issuer);
  const callback = new URL("/api/auth/oidc/callback", base);
  callback.searchParams.set("state", request.searchParams.get("state"));
  callback.searchParams.set("code", request.searchParams.get("nonce"));
  return callback;
}

async function returnFromProvider(page, callback, target) {
  const navigation = page.waitForRequest(callback.href);
  await page.evaluate((url) => location.assign(url), callback.href);
  const request = await navigation;
  assert.equal(await request.headerValue("sec-fetch-site"), "cross-site");
  const sent = await request.headerValue("cookie");
  assert.ok(sent?.includes(`${transactionName}=`));
  assert.doesNotMatch(sent, /\btf_(?:admin|csrf)=/);
  await page.waitForURL(target);
}

try {
  const context = await browser.newContext();
  const firstTab = await context.newPage();
  await firstTab.goto(base);
  assert.equal((await api(firstTab, "session")).status, 401);
  assert.deepEqual((await api(firstTab, "bootstrap/status")).body, {
    required: false,
    oidcEnabled: true,
    oidcProviderName: "Pocket ID",
  });
  await localLogin(firstTab);

  const getCookie = async (name) =>
    (await context.cookies()).find((cookie) => cookie.name === name);
  const previousSession = await getCookie("tf_admin");
  const oldCallback = await startOidc(firstTab);
  const oldBinding = await getCookie(transactionName);
  assert.ok(
    oldBinding?.httpOnly && oldBinding.secure && oldBinding.sameSite === "Lax",
  );

  const secondTab = await context.newPage();
  const callback = await startOidc(secondTab);
  const binding = await getCookie(transactionName);
  assert.notEqual(binding?.value, oldBinding.value);
  await returnFromProvider(firstTab, oldCallback, `${base}/?oidc=error`);
  assert.equal((await getCookie(transactionName))?.value, binding.value);

  await returnFromProvider(secondTab, callback, `${base}/`);
  assert.equal(await getCookie(transactionName), undefined);
  const session = await getCookie("tf_admin");
  const csrf = await getCookie("tf_csrf");
  assert.ok(
    session?.httpOnly &&
      session.secure &&
      session.sameSite === "Strict" &&
      session.path === "/",
  );
  assert.ok(
    csrf &&
      !csrf.httpOnly &&
      csrf.secure &&
      csrf.sameSite === "Strict" &&
      csrf.path === "/",
  );
  assert.notEqual(session.value, previousSession.value);
  const visibleCookies = await secondTab.evaluate(() => document.cookie);
  assert.match(visibleCookies, /\btf_csrf=/);
  assert.doesNotMatch(visibleCookies, /\btf_admin=/);
  await assertSession(secondTab);

  await secondTab.goto(callback.href);
  assert.equal(secondTab.url(), `${base}/?oidc=error`);
  assert.equal((await getCookie("tf_admin"))?.value, session.value);
  assert.equal((await getCookie("tf_csrf"))?.value, csrf.value);

  const missingCsrf = await api(secondTab, "logout", { method: "POST" });
  assert.equal(missingCsrf.status, 403);
  assert.equal(missingCsrf.body.error.code, "CSRF_TOKEN_INVALID");
  const logout = await api(secondTab, "logout", {
    method: "POST",
    headers: { "X-CSRF-Token": csrf.value },
  });
  assert.equal(logout.status, 204);
  assert.equal((await api(secondTab, "session")).status, 401);

  // The next discovery attempt fails in the fixture. The local form's real
  // endpoint still issues a session and can serve an authenticated request.
  await secondTab.goto(`${base}/api/auth/oidc/start`);
  assert.equal(secondTab.url(), `${base}/?oidc=error`);
  assert.equal(await getCookie(transactionName), undefined);
  await localLogin(secondTab);
  await assertSession(secondTab);
} finally {
  await browser.close();
}
