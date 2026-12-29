import type { Page, Route } from "@playwright/test";
import { expect, test } from "./auth.fixture";

const apiHeaders = {
  "access-control-allow-credentials": "true",
  "access-control-allow-headers": "content-type,x-csrf-token",
  "access-control-allow-methods": "GET,POST,OPTIONS",
  "access-control-allow-origin": "http://localhost:3000",
  "content-type": "application/json",
};

async function json(route: Route, status: number, body: unknown) {
  await route.fulfill({
    status,
    headers: apiHeaders,
    body: JSON.stringify(body),
  });
}

async function installApi(
  page: Page,
  options: {
    bootstrapRequired: boolean;
    oidcEnabled?: boolean;
    oidcProviderName?: string;
    onLogout?: (csrfHeader: string | undefined) => void;
  },
) {
  await page.route("http://localhost:8080/**", async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (request.method() === "OPTIONS") {
      await route.fulfill({ status: 204, headers: apiHeaders });
      return;
    }
    if (path === "/auth/bootstrap/status") {
      await json(route, 200, {
        required: options.bootstrapRequired,
        oidcEnabled: options.oidcEnabled,
        oidcProviderName: options.oidcProviderName,
      });
      return;
    }
    if (path === "/auth/session") {
      await json(route, 401, {
        error: { code: "UNAUTHENTICATED", message: "Sign in" },
      });
      return;
    }
    if (path === "/auth/login" || path === "/auth/bootstrap") {
      await json(route, 200, {
        authenticated: true,
        username: "admin",
        idleExpiresAt: Date.now() + 60_000,
        absoluteExpiresAt: Date.now() + 120_000,
      });
      return;
    }
    if (path === "/auth/logout") {
      options.onLogout?.(request.headers()["x-csrf-token"]);
      await route.fulfill({ status: 204, headers: apiHeaders });
      return;
    }
    if (path === "/telegrams") {
      await json(route, 200, []);
      return;
    }
    if (path === "/files/count") {
      await json(route, 200, {
        downloading: 0,
        completed: 0,
        downloadedSize: 0,
      });
      return;
    }
    await json(route, 404, { error: { code: "NOT_FOUND", message: path } });
  });
}

test("keeps private UI unmounted until login and sends CSRF on logout", async ({
  page,
  csrfToken,
}) => {
  let logoutCsrf: string | undefined;
  await installApi(page, {
    bootstrapRequired: false,
    onLogout: (header) => {
      logoutCsrf = header;
    },
  });

  await page.goto("/");
  await expect(
    page.getByText("Administrator sign in", { exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("link", { name: "Continue with single sign-on" }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("heading", { name: "No Accounts Found" }),
  ).toHaveCount(0);

  await page.getByLabel("Username").fill("admin");
  await page.getByLabel("Password").fill("correct-horse-battery-staple");
  await page.getByRole("button", { name: "Sign in" }).click();

  await expect(
    page.getByRole("heading", { name: "No Accounts Found" }),
  ).toBeVisible();
  const logoutButton = page.getByRole("button", {
    name: "Log out",
    exact: true,
  });
  await logoutButton.hover();
  await expect(page.getByRole("tooltip", { name: "Log out" })).toBeVisible();
  await logoutButton.click();
  await expect(
    page.getByText("Administrator sign in", { exact: true }),
  ).toBeVisible();
  expect(logoutCsrf).toBe(csrfToken);
});

test("supports the local-network first-administrator bootstrap flow", async ({
  page,
}) => {
  await installApi(page, { bootstrapRequired: true });

  await page.goto("/");
  await expect(
    page.getByText("Create the first administrator", { exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: /Switch to .* mode/ }),
  ).toBeVisible();
  await page.getByLabel("One-time bootstrap code").fill("local-bootstrap-code");
  await page.getByLabel("Username").fill("admin");
  await page.getByLabel("Password").fill("correct-horse-battery-staple");
  await page.getByRole("button", { name: "Create administrator" }).click();

  await expect(
    page.getByRole("heading", { name: "No Accounts Found" }),
  ).toBeVisible();
});

test("remembers Simplified Chinese across reload, login, and logout", async ({
  page,
  csrfToken: _csrfToken,
}) => {
  await installApi(page, { bootstrapRequired: false });
  await page.setViewportSize({ width: 393, height: 852 });
  await page.goto("/");
  const language = page.getByRole("button", {
    name: "Language",
    exact: true,
  });
  await expect(language).toHaveAttribute("title", "English");
  await language.click();
  await page.getByRole("menuitem", { name: "简体中文", exact: true }).click();
  await expect(page.locator("html")).toHaveAttribute("lang", "zh-CN");

  await page.reload();
  await expect(
    page.getByRole("button", { name: "语言", exact: true }),
  ).toHaveAttribute("title", "简体中文");
  await page.getByLabel("用户名", { exact: true }).fill("admin");
  await page
    .getByLabel("密码", { exact: true })
    .fill("correct-horse-battery-staple");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "尚未添加账号" }),
  ).toBeVisible();

  await page.getByRole("button", { name: "语言", exact: true }).click();
  await page.getByRole("menuitem", { name: "English", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "No Accounts Found" }),
  ).toBeVisible();
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
  await page.getByRole("button", { name: "Log out", exact: true }).click();
  await expect(
    page.getByText("Administrator sign in", { exact: true }),
  ).toBeVisible();
});

for (const configured of [false, true]) {
  test(`mobile theme controls before sign-in and with ${configured ? "one account" : "no accounts"}`, async ({
    page,
    csrfToken: _csrfToken,
  }) => {
    await installApi(page, { bootstrapRequired: false });
    if (configured) {
      await page.route("http://localhost:8080/telegrams", (route) =>
        json(route, 200, [{ id: "1", name: "Example", status: "inactive" }]),
      );
    }
    await page.setViewportSize({ width: 360, height: 800 });
    await page.goto("/");
    const language = page.getByRole("button", { name: "Language" });
    await language.focus();
    await page.keyboard.press("Tab");
    const dark = page.getByRole("button", { name: "Switch to dark mode" });
    await expect(dark).toBeFocused();
    await page.keyboard.press("Enter");
    await expect(page.locator("html")).toHaveClass(/dark/);
    await page.reload();
    await expect(page.locator("html")).toHaveClass(/dark/);
    await page.getByLabel("Username").fill("admin");
    await page.getByLabel("Password").fill("correct-horse-battery-staple");
    await page.getByRole("button", { name: "Sign in" }).click();
    await expect(
      page.getByRole("heading", {
        name: configured ? "Example" : "No Accounts Found",
      }),
    ).toBeVisible();
    const light = page.getByRole("button", { name: "Switch to light mode" });
    await expect(light).toBeInViewport();
    await light.press("Space");
    await expect(page.locator("html")).toHaveClass(/light/);
    expect(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    ).toBe(true);
  });
}

test("localizes the configured provider and wraps long names on mobile", async ({
  page,
}) => {
  await page.setViewportSize({ width: 360, height: 780 });
  await page.addInitScript(() =>
    localStorage.setItem("telegram-files-locale", "it"),
  );
  const provider = "Pocket ID & " + "x".repeat(52);
  await installApi(page, {
    bootstrapRequired: false,
    oidcEnabled: true,
    oidcProviderName: provider,
  });
  await page.goto("/");
  const link = page.getByRole("link", { name: "Continua con " + provider });
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute(
    "href",
    "http://localhost:8080/auth/oidc/start",
  );
  expect(
    await link.evaluate(
      (el) =>
        el.scrollWidth <= el.clientWidth &&
        el.getBoundingClientRect().right <= innerWidth,
    ),
  ).toBe(true);
});

test("provider failure returns to a working local sign-in", async ({
  page,
}) => {
  await installApi(page, { bootstrapRequired: false, oidcEnabled: true });
  await page.route("http://localhost:8080/auth/oidc/start", (route) =>
    route.fulfill({
      status: 303,
      headers: { location: "http://localhost:3000/?oidc=error" },
    }),
  );
  await page.goto("/");
  await page
    .getByRole("link", { name: "Continue with single sign-on" })
    .click();
  await expect(
    page.getByText("Single sign-on could not complete", { exact: false }),
  ).toBeVisible();
  await expect(page).toHaveURL("http://localhost:3000/");
  await page.getByLabel("Username").fill("admin");
  await page.getByLabel("Password").fill("correct-horse-battery-staple");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(
    page.getByRole("heading", { name: "No Accounts Found" }),
  ).toBeVisible();
});
