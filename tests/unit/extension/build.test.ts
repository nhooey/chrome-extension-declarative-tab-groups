// The unpacked extension `npm run build` writes: manifest, service worker
// (with zero UI dependencies), and toolbar command console page, stylesheet,
// and bundle, with no inline scripts.

import assert from "node:assert/strict";
import { mkdtemp, readdir, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, describe, it } from "node:test";

import { buildExtension } from "../../../scripts/build.ts";

describe("the unpacked extension", () => {
  let parent = "";
  let out = "";

  before(async () => {
    parent = await mkdtemp(join(tmpdir(), "declarative-tab-groups-build-"));
    out = join(parent, "extension");
    await buildExtension(out);
  });

  after(async () => {
    await rm(parent, { recursive: true, force: true });
  });

  it("holds strictly manifest, service worker, and command console files", async () => {
    assert.deepEqual((await readdir(out)).toSorted(), [
      "console.css",
      "console.html",
      "console.js",
      "manifest.json",
      "service-worker.js",
    ]);
    const manifest = JSON.parse(
      await readFile(join(out, "manifest.json"), "utf8"),
    );
    assert.equal(manifest.background.service_worker, "service-worker.js");
    assert.equal(manifest.options_ui, undefined);
    assert.ok(manifest.action !== undefined);

    const html = await readFile(join(out, "console.html"), "utf8");
    assert.ok(html.includes('<link rel="stylesheet" href="console.css" />'));
    assert.ok(
      html.includes('<script type="module" src="console.js" defer></script>'),
    );
  });

  it("puts no inline script on console.html", async () => {
    const page = await readFile(join(out, "console.html"), "utf8");
    assert.equal(page.split("<script").length - 1, 1);
    assert.ok(!page.includes("<script>"));
  });

  it("bundles the service worker into one file with zero UI dependencies", async () => {
    const worker = await readFile(join(out, "service-worker.js"), "utf8");
    assert.doesNotMatch(worker, /^\s*import\s/m);
    assert.match(worker, /io\.github\.nhooey\.declarative_tab_groups/);
    assert.doesNotMatch(worker, /preact|@codemirror|CodeMirror|bulma/i);
  });

  it("bundles the console UI and Bulma CSS into self-contained local files", async () => {
    const consoleBundle = await readFile(join(out, "console.js"), "utf8");
    assert.doesNotMatch(consoleBundle, /^\s*import\s/m);
    assert.ok(consoleBundle.length > 10_000);

    const css = await readFile(join(out, "console.css"), "utf8");
    assert.match(css, /--bulma-/);
    assert.doesNotMatch(css, /https?:\/\//);
  });
});
