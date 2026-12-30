<p align="center">
    <img src="./web/public/favicon.svg" align="center" width="30%">
</p>
<p align="center"><h1 align="center">Telegram Files</h1></p>
<p align="center">
	<em><code>A self-hosted Telegram file downloader for continuous, stable, and unattended downloads.</code></em>
</p>
<p align="center">
	<img src="https://img.shields.io/github/license/jarvis2f/telegram-files?style=default&logo=opensourceinitiative&logoColor=white&color=0080ff" alt="license">
	<img src="https://img.shields.io/github/last-commit/jarvis2f/telegram-files?style=default&logo=git&logoColor=white&color=0080ff" alt="last-commit">
	<img src="https://img.shields.io/github/v/release/jarvis2f/telegram-files?style=default&logo=git&logoColor=white&color=0080ff" alt="release">
    <a href="https://codecov.io/gh/jarvis2f/telegram-files" > 
        <img src="https://codecov.io/gh/jarvis2f/telegram-files/graph/badge.svg?token=Y4YN2W8ARV"/> 
    </a>
</p>
<br>

## 🔗 Table of Contents

- [📍 Overview](#-overview)
- [🧩 Screenshots](#-screenshots)
- [🚀 Getting Started](#-getting-started)
- [⌨️ Development](#️-development)
    - [☑️ Prerequisites](#-prerequisites)
    - [⚙️ Installation](#-installation)
- [📌 Project Roadmap](#-project-roadmap)
- [🔰 Contributing](#-contributing)
- [🎗 License](#-license)
- [🆗 FAQs](#-faqs)

---

## 📍 Overview

* Seamless file downloads from Telegram channels and groups
* Support for multiple Telegram accounts to manage and download files simultaneously
* Pause and resume downloads anytime, with automatic file transfer to designated destinations
* Instant preview of downloaded videos and images
* Fully responsive design with mobile-friendly access, Progressive Web App (PWA) support, and offline capabilities
* Easily fetch files from Telegram shared links

---

## 🧩 Screenshots

<div align="center">
    <img src="./misc/preview-files-pc.gif" width="70%">
    <img src="./misc/preview-files-mobile.gif" width="17.6%">
</div>

<details closed>
<summary>More Screenshots</summary>
<div align="center">
    <img src="./misc/screenshot-3.png" align="center" style="width: 300px; height: 500px;">
    <img src="./misc/screenshot-4.png" align="center" style="width: 300px; height: 500px;">
</div>

<div align="center">
    <img src="./misc/screenshot.png" align="center" width="40%">
    <img src="./misc/screenshot-2.png" align="center" width="40%">
</div>
</details>

## 🚀 Getting Started

Before getting started with telegram-files, you should apply a telegram api id and hash. You can apply for it on
the [Telegram API](https://my.telegram.org/apps) page.

**⚡ Docker Script (Recommended)**

Run the interactive script to install, configure, stop, or update `telegram-files` (Supported OS: Linux amd64/arm64):

```sh
curl -fsSL https://raw.githubusercontent.com/jarvis2f/telegram-files/main/scripts/deploy.sh | bash
```

<details closed>
<summary>Script Command Usages</summary>

You can also run subcommands directly:

```sh
./scripts/deploy.sh start    # Install & start service
./scripts/deploy.sh stop     # Stop service
./scripts/deploy.sh update   # Pull latest image & restart
./scripts/deploy.sh restart  # Restart service
./scripts/deploy.sh status   # Check container status
./scripts/deploy.sh logs     # View live logs
./scripts/deploy.sh config   # Modify environment configuration
```

</details>

<br>

**Using `docker`**
&nbsp; [<img align="center" src="https://img.shields.io/badge/Docker-2CA5E0.svg?style={badge_style}&logo=docker&logoColor=white" />](https://www.docker.com/)

```shell
docker run -d \
  --name telegram-files \
  --restart always \
  -e APP_ENV=${APP_ENV:-prod} \
  -e APP_ROOT=${APP_ROOT:-/app/data} \
  -e HTTP_SECURE_COOKIES=${HTTP_SECURE_COOKIES:-false} \
  -e TELEGRAM_API_ID=${TELEGRAM_API_ID} \
  -e TELEGRAM_API_HASH=${TELEGRAM_API_HASH} \
  -p 6543:80 \
  -v ./data:/app/data \
  ghcr.io/jarvis2f/telegram-files:latest
```

**Using `docker-compose`**

Copy [docker-compose.yaml](docker-compose.yaml) and [.env.example](.env.example) to your project directory and run the following command:

```sh
docker-compose up -d
```

**Install on unRaid**

On unRaid, install from the Community Repositories by searching for `telegram-files`.

> **Security note:** Management APIs, file previews, and WebSockets require an administrator session. Use HTTPS,
> configure `HTTP_ALLOWED_ORIGINS`, and complete the first-administrator bootstrap before exposing the service.

On the first start, the API prints a 15-minute one-time bootstrap code. Open the UI from loopback or the same private
LAN and create the first administrator before exposing the service. A reverse proxy must preserve
`X-Real-IP`, `X-Forwarded-Host`, and `X-Forwarded-Proto`; the bundled Nginx configuration already does this.

Password recovery is local-only and revokes every active session:

```sh
java -cp api/build/libs/telegram-files.jar telegram.files.Maintain admin reset-password owner
java -cp api/build/libs/telegram-files.jar telegram.files.Maintain admin apply-reset owner
```

### Optional OpenID Connect sign-in

Complete local setup first. OIDC is off by default. It signs in **one existing
administrator** by an exact issuer and subject match. It never creates users
or matches email addresses. Local password login and recovery remain available
if the provider is offline.

1. Serve the web UI and API on one HTTPS origin. Register a confidential client
   with the exact callback below, authorization code flow, PKCE S256 and
   `client_secret_basic`. Use a signed ID token (RS256, PS256, ES256 or ES384)
   with this client as its only audience. Discovery and all endpoints must
   share the issuer's HTTPS origin.
2. Get the issuer and the administrator's stable `sub` for this client from
   your provider. Configure the Compose environment, replacing the examples.

```dotenv
HTTP_SECURE_COOKIES=true
OIDC_ENABLED=true
OIDC_PROVIDER_NAME=Pocket ID  # optional public label
OIDC_ISSUER=https://id.example.org
OIDC_CLIENT_ID=telegram-files
OIDC_REDIRECT_URI=https://files.example.org/api/auth/oidc/callback
OIDC_ADMIN_SUBJECT=replace-with-the-provider-subject
OIDC_CLIENT_SECRET_FILE=/run/secrets/oidc
```

3. Mount the secret file read-only at that container path, or omit
   `OIDC_CLIENT_SECRET_FILE` and inject `OIDC_CLIENT_SECRET` on the server.
   Do not log callback query strings at the reverse proxy. Recreate the service
   and test **Continue with single sign-on** in a separate browser.
   Set `OIDC_PROVIDER_NAME` to show **Continue with Pocket ID** or another
   public provider name. Leave it blank for the generic label. The server trims
   surrounding spaces and rejects control characters, line separators and names
   longer than 64 Unicode code points. This label does not affect authentication.

   Invalid configuration fails at startup. Set `OIDC_ENABLED=false` and
   recreate the service to recover.

Finish the latest attempt in the same browser and process within five minutes.
Only the temporary transaction cookie uses SameSite=Lax. The normal session and
CSRF cookies remain Strict. Logout ends the application session only.
Disabling OIDC does not revoke existing sessions.

Up to four provider operations can run concurrently in a dedicated worker pool.
When it is full, retry sign-in or use the local password. Starting a new sign-in
in another tab replaces the browser binding. A stale callback cannot consume
the newer attempt.

---

## ⌨️ Development

### ☑️ Prerequisites

Before getting started with telegram-files, ensure your runtime environment meets the following requirements:

- **Programming Language:** JDK25 LTS,TypeScript
- **Package Manager:** Gradle 9.8.2 via the included wrapper, Npm
- **Container Runtime:** Docker

### ⚙️ Installation

Install telegram-files using one of the following methods:

**Build from source:**

1. Clone the telegram-files repository:

```sh
git clone https://github.com/jarvis2f/telegram-files
```

2. Navigate to the project directory:

```sh
cd telegram-files
```

3. Install the project dependencies:

**Using `npm`**
&nbsp; [<img align="center" src="https://img.shields.io/badge/npm-CB3837.svg?style={badge_style}&logo=npm&logoColor=white" />](https://www.npmjs.com/)

```sh
cd web
npm install
```

**Using `gradle`**
&nbsp; [<img align="center" src="https://img.shields.io/badge/Gradle-02303A.svg?style={badge_style}&logo=gradle&logoColor=white" />](https://gradle.org/)

```sh
cd api
./gradlew build
```

**Using `docker`**
&nbsp; [<img align="center" src="https://img.shields.io/badge/Docker-2CA5E0.svg?style={badge_style}&logo=docker&logoColor=white" />](https://www.docker.com/)

```sh
docker build -t jarvis2f/telegram-files .
```

## 📌 Project Roadmap

- ✅ **`Task 1`**: Automatically download files based on set rules.
- ✅ **`Task 2`**: Download statistics and reports.
- ✅ **`Task 3`**: Improve Telegram’s login functionality.
- ✅ **`Task 4`**: Support auto transfer files to other destinations.
- ✅ **`Task 5`**: File table is optimized using virtual lists.
- ✅ **`Task 6`**: Preload file information to support responsible searches.

---

## 🔰 Contributing

- **💬 [Join the Discussions](https://github.com/jarvis2f/telegram-files/discussions)**: Share your insights, provide
  feedback, or ask questions.
- **🐛 [Report Issues](https://github.com/jarvis2f/telegram-files/issues)**: Submit bugs found or log feature requests
  for the `telegram-files` project.
- **💡 [Submit Pull Requests](AGENTS.md)**: People and agents follow the same development and verification rules.

<details closed>
<summary>Contributing Guidelines</summary>

1. Fork the repository and start from `dev` with JDK 25 and Node 22.
   ```sh
   git clone https://github.com/YOUR-USERNAME/telegram-files.git
   cd telegram-files
   git switch -c fix-download origin/dev
   git config --local core.hooksPath .githooks
   (cd web && npm ci)
   ```
2. Make a focused change, run the [relevant tests](AGENTS.md#setup-and-verification) and stage the intended files.
   ```sh
   .githooks/pre-commit
   git commit -m 'fix(download): 🐛 handle interrupted downloads'
   git push -u origin fix-download
   ```
3. Open a PR to `jarvis2f/telegram-files:dev` and complete the template. Maintainers release from the upstream `dev` branch to `main`.

</details>

---

## 🎗 License

This project is protected under the MIT License. For more details,
refer to the [LICENSE](LICENSE) file.

---

## 🆗 FAQs

**Q.** Web's spoiler is static, how to solve it?

**A.** 1. Because `CSS Houdini Paint API` is not supported by all browsers. 2. It is only supported on https.
<details closed>
<summary>Use in http environment, you can use the following method to solve it</summary>

Open the `chrome://flags` page, search for `Insecure origins treated as secure`, and add the address of the web page to
the list.
</details>

**Q.** How to use the telegram-files maintenance tool?

**A.** You can use the following command to run the maintenance tool(**before running the command, you should stop telegram-files container**):
<details closed>
<summary>Command</summary>

```shell
docker run --rm \
  --entrypoint tfm \
  -v $(pwd)/data:/app/data \
  -e APP_ROOT=${APP_ROOT:-/app/data} \
  -e TELEGRAM_API_ID=${TELEGRAM_API_ID} \
  -e TELEGRAM_API_HASH=${TELEGRAM_API_HASH} \
  ghcr.io/jarvis2f/telegram-files:latest ${Maintenance Command}
```

**Maintenance Command:**

- `album-caption`: Fixed issue with missing caption for album messages before `0.1.15`.
- `thumbnail`: Fixed issue with missing clear thumbnail.
- `admin reset-password <username>`: Issue a one-time local administrator recovery code and revoke active sessions.
- `admin apply-reset <username>`: Apply the recovery code and set a new administrator password interactively.
</details>
