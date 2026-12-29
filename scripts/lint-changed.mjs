import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { resolve, join } from "node:path";

const git = (...args) => execFileSync("git", args, { encoding: "utf8" });
const base = process.argv[2];
const paths = git(
  "diff",
  "--cached",
  "--no-renames",
  "--name-only",
  "-z",
  ...(base ? [base] : []),
  "--",
  "api",
  "web",
)
  .split("\0")
  .filter(Boolean);
const java = (p) =>
  /^api\/src\/(main|test)\/java\/(?!org\/drinkless\/tdlib\/).*\.java$/.test(p);
const web = (p) => /^web\/.*\.(?:[cm]?[jt]s|[jt]sx|css|mdx|json)$/.test(p);
const fullApi = paths.some((p) =>
  /^api\/(build\.gradle$|config\/checkstyle\/)/.test(p),
);
const checkApi = fullApi || paths.some(java);
const checkWeb = paths.some((p) => web(p) || p === "web/.prettierignore");
if (!checkApi && !checkWeb) process.exit(0);

// Materialize the index, including partially staged files, without touching the worktree.
const root = mkdtempSync(join(tmpdir(), "telegram-files-lint-"));
function run(dir, command, ...args) {
  execFileSync(command, args, { cwd: join(root, dir), stdio: "inherit" });
}

try {
  const tracked = git("ls-files", "-z", "--", "VERSION", "api", "web");
  execFileSync(
    "git",
    ["checkout-index", "--prefix=" + root + "/", "-z", "--stdin"],
    {
      input: tracked,
    },
  );
  const present = new Set(tracked.split("\0"));
  const changed = paths.filter((p) => present.has(p));
  if (checkApi) {
    const files = changed.filter(java).map((p) => p.slice(4));
    if (fullApi) {
      run("api", "./gradlew", "checkstyleMain", "checkstyleTest");
    } else if (files.length) {
      writeFileSync(join(root, "java.json"), JSON.stringify(files));
      run(
        "api",
        "./gradlew",
        "checkstyleChanged",
        "-PcheckstyleFiles=../java.json",
      );
    }
  }
  if (checkWeb) {
    symlinkSync(
      resolve("web/node_modules"),
      join(root, "web/node_modules"),
      "dir",
    );
    const files = changed.filter(web).map((p) => "./" + p.slice(4));
    const code = files.filter((p) => /\.[cm]?[jt]sx?$/.test(p));
    if (code.length) run("web", "node_modules/.bin/eslint", ...code);
    if (files.length)
      run("web", "node_modules/.bin/prettier", "--check", ...files);
    // Deleting a module can break imports in otherwise unchanged files.
    run("web", "npm", "run", "typecheck");
  }
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
} finally {
  rmSync(root, { recursive: true, force: true });
}
