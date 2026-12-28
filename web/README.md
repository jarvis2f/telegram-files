# Create T3 App

This is a [T3 Stack](https://create.t3.gg/) project bootstrapped with `create-t3-app`.

## Preview the static export

Run `npm run preview` to build and serve `out/`, or `npm start` to serve an
existing export. The preview listens on `127.0.0.1:3000` by default (override
`HOST` or `PORT`). It serves static files only, not the Telegram API.
Run `npm run test:preview` to check direct routes and missing pages.

## OIDC browser test

After `npm ci` and `npx playwright install chromium` in `web`, run the
following from `api` with the usual test environment and Node on PATH.

```sh
OIDC_BROWSER_TEST=1 ./gradlew test --rerun --tests '*OidcClientTest'
```

The API CI job runs this test with a synthetic provider and in-memory SQLite.
Chromium follows the cross-site callback and checks transaction isolation,
session and CSRF cookies, authenticated requests, replay rejection and local
password login during an outage. No real identity provider is needed.

## 界面语言 / Interface language

English is the default. Select **简体中文** on the sign-in screen or from the navigation and general settings. The selection is saved in the current browser and applies to both desktop and mobile views.

The frontend uses `useI18n().t()` with English source text as the fallback. Add Simplified Chinese messages to the relevant `src/i18n/*.json` catalog. Use named placeholders (for example, `{count}`) for dynamic messages; keep application data such as filenames, chat names, IDs, and API values out of the catalog.

## What's next? How do I make an app with this?

We try to keep this project as simple as possible, so you can start with just the scaffolding we set up for you, and add additional things later when they become necessary.

If you are not familiar with the different technologies used in this project, please refer to the respective docs. If you still are in the wind, please join our [Discord](https://t3.gg/discord) and ask for help.

- [Next.js](https://nextjs.org)
- [NextAuth.js](https://next-auth.js.org)
- [Prisma](https://prisma.io)
- [Drizzle](https://orm.drizzle.team)
- [Tailwind CSS](https://tailwindcss.com)
- [tRPC](https://trpc.io)

## Learn More

To learn more about the [T3 Stack](https://create.t3.gg/), take a look at the following resources:

- [Documentation](https://create.t3.gg/)
- [Learn the T3 Stack](https://create.t3.gg/en/faq#what-learning-resources-are-currently-available) — Check out these awesome tutorials

You can check out the [create-t3-app GitHub repository](https://github.com/t3-oss/create-t3-app) — your feedback and contributions are welcome!

## How do I deploy this?

Follow our deployment guides for [Vercel](https://create.t3.gg/en/deployment/vercel), [Netlify](https://create.t3.gg/en/deployment/netlify) and [Docker](https://create.t3.gg/en/deployment/docker) for more information.
