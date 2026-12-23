import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtemp, mkdir, rm, symlink, writeFile } from "node:fs/promises";
import { request } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { createExportServer } from "./serve-export.mjs";

let temporary;
let server;
let port;
before(async () => {
  temporary = await mkdtemp(join(tmpdir(), "telegram-files-export-"));
  const root = join(temporary, "out");
  await mkdir(join(root, "nested"), { recursive: true });
  await mkdir(join(root, "_next"));
  await writeFile(join(root, "index.html"), "home");
  await writeFile(join(root, "accounts.html"), "accounts");
  await writeFile(join(root, "nested/index.html"), "nested index");
  await writeFile(join(root, "_next/app.js"), "export default 1;");
  await writeFile(join(temporary, "outside.txt"), "outside export");
  await symlink(join(temporary, "outside.txt"), join(root, "escape.txt"));
  server = await createExportServer(root);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  port = server.address().port;
});
after(async () => {
  if (server) await new Promise((resolve) => server.close(resolve));
  if (temporary) await rm(temporary, { recursive: true, force: true });
});

function get(path, method = "GET") {
  return new Promise((resolve, reject) => {
    const req = request(
      { host: "127.0.0.1", port, path, method },
      (response) => {
        let body = "";
        response.setEncoding("utf8");
        response.on("data", (part) => {
          body += part;
        });
        response.on("end", () =>
          resolve({
            status: response.statusCode,
            headers: response.headers,
            body,
          }),
        );
      },
    );
    req.on("error", reject);
    req.end();
  });
}

test("serves exported root, extensionless routes and nested indexes", async () => {
  for (const [path, content] of [
    ["/", "home"],
    ["/accounts?id=42", "accounts"],
    ["/nested/", "nested index"],
  ]) {
    const response = await get(path);
    assert.equal(response.status, 200);
    assert.equal(response.body, content);
    assert.match(response.headers["content-type"], /^text\/html/);
  }
});
test("serves assets with their MIME type and honors HEAD", async () => {
  const response = await get("/_next/app.js", "HEAD");
  assert.equal(response.status, 200);
  assert.match(response.headers["content-type"], /^text\/javascript/);
  assert.equal(response.headers["content-length"], "17");
  assert.equal(response.body, "");
});
test("unknown routes stay 404 and mutation methods are rejected", async () => {
  assert.equal((await get("/missing")).status, 404);
  const response = await get("/accounts", "POST");
  assert.equal(response.status, 405);
  assert.equal(response.headers.allow, "GET, HEAD");
});
test("rejects malformed, escaping and symlink paths", async () => {
  assert.equal((await get("/%ZZ")).status, 400);
  assert.equal((await get("/..%2foutside.txt")).status, 400);
  assert.equal((await get("/escape.txt")).status, 404);
});
