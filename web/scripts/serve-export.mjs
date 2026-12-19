#!/usr/bin/env node
import { createReadStream } from "node:fs";
import { realpath, stat } from "node:fs/promises";
import { createServer } from "node:http";
import { extname, isAbsolute, relative, resolve, sep } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { pipeline } from "node:stream/promises";

const types = {
  ".html": "text/html; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".mjs": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".txt": "text/plain; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".gif": "image/gif",
  ".webp": "image/webp",
  ".avif": "image/avif",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
  ".wasm": "application/wasm",
};

function inside(root, file) {
  const path = relative(root, file);
  return path !== ".." && !path.startsWith(`..${sep}`) && !isAbsolute(path);
}

// Match the production Nginx export routing: files, extensionless HTML and indexes.
export async function createExportServer(directory) {
  const root = await realpath(directory);
  return createServer(async (request, response) => {
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("X-Content-Type-Options", "nosniff");
    const reply = (status, message) => {
      response.writeHead(status, {
        "Content-Type": "text/plain; charset=utf-8",
      });
      response.end(request.method === "HEAD" ? undefined : message);
    };
    if (request.method !== "GET" && request.method !== "HEAD") {
      response.setHeader("Allow", "GET, HEAD");
      reply(405, "Method not allowed");
      return;
    }
    let pathname;
    try {
      pathname = decodeURIComponent(
        new URL(request.url, "http://localhost").pathname,
      );
      if (pathname.includes("\0") || pathname.includes("\\"))
        throw new Error("Invalid path");
    } catch {
      reply(400, "Invalid path");
      return;
    }
    const target = resolve(root, `.${pathname}`);
    if (!inside(root, target)) {
      reply(400, "Invalid path");
      return;
    }
    try {
      const candidates = [
        target,
        `${target}.html`,
        resolve(target, "index.html"),
      ];
      for (const candidate of candidates) {
        let file;
        let metadata;
        try {
          file = await realpath(candidate);
          if (!inside(root, file)) continue;
          metadata = await stat(file);
        } catch (error) {
          if (["ENOENT", "ENOTDIR", "EACCES"].includes(error.code)) continue;
          throw error;
        }
        if (!metadata.isFile()) continue;
        response.writeHead(200, {
          "Content-Type": types[extname(file)] ?? "application/octet-stream",
          "Content-Length": metadata.size,
        });
        if (request.method === "HEAD") response.end();
        else await pipeline(createReadStream(file), response);
        return;
      }
      reply(404, "Not found");
    } catch {
      if (!response.headersSent) reply(500, "Unable to read exported file");
      else response.destroy();
    }
  });
}

if (
  process.argv[1] &&
  import.meta.url === pathToFileURL(resolve(process.argv[1])).href
) {
  const host = process.env.HOST ?? "127.0.0.1";
  const port = Number(process.env.PORT ?? "3000");
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    console.error("PORT must be an integer from 1 to 65535.");
    process.exitCode = 1;
  } else {
    try {
      const server = await createExportServer(
        fileURLToPath(new URL("../out/", import.meta.url)),
      );
      server.on("error", (error) => {
        console.error(`Static preview failed: ${error.message}`);
        process.exitCode = 1;
      });
      server.listen(port, host, () =>
        console.log(`Static export: http://${host}:${port}`),
      );
      const stop = () => server.close();
      process.once("SIGINT", stop);
      process.once("SIGTERM", stop);
    } catch (error) {
      console.error(
        `Cannot open web/out. Run npm run build first. ${error.message}`,
      );
      process.exitCode = 1;
    }
  }
}
