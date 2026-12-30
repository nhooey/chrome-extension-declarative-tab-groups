// Asset staging and post-Closure esbuild bundler for Track 1 (`impl/clj/`):
// 1. `--prepare`: compiles `impl/shared/form_check.cljs` with `squint-cljs`
//    (`elide-imports: true`), verifies zero `squint` references and zero
//    `import` statements, verifies `node:vm` `runInNewContext` isolation, and
//    writes `dist/clj/generated/dtg_form_check.js`.
// 2. `--dev-www <dir>`: stages `console.html`, `manifest.json`, and
//    esbuild-bundled Bulma v1 `console.css` into `<dir>` for `repl-cljs`.
// 3. `--finalize-release <out-dir>`: bundles `shadow-cljs release` ESM outputs
//    (`service-worker.js` and `console.js`), `console.css`, `console.html`,
//    and `manifest.json` into `<out-dir>`, and verifies `hasUnsubmittedForm`
//    extracted directly from the `:advanced` `service-worker.js` inside
//    `node:vm` `runInNewContext`.

import assert from "node:assert/strict";
import { copyFile, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import vm from "node:vm";

import { build } from "esbuild";
import { compileString } from "squint-cljs";

const TARGET = "chrome126";
const GENERATED_FORM_CHECK = resolve("dist/clj/generated/dtg_form_check.js");

const makeFakeWindow = (dirty) => ({
  document: {
    querySelectorAll: (sel) =>
      sel === "*"
        ? []
        : dirty
          ? [
              {
                localName: "input",
                type: "text",
                multiple: false,
                readOnly: false,
                value: "draft",
                defaultValue: "",
                checked: false,
                defaultChecked: false,
                files: null,
                matches: () => false,
                checkVisibility: () => true,
              },
            ]
          : [],
    createElement: () => ({ type: "text", multiple: false, value: "" }),
    createEvent: () => ({
      type: "",
      cancelable: false,
      defaultPrevented: false,
      returnValue: "",
      initEvent(t, _b, c) {
        this.type = t;
        this.cancelable = c;
      },
      preventDefault() {
        this.defaultPrevented = this.cancelable;
      },
    }),
  },
  navigator: { userActivation: { hasBeenActive: true } },
  dispatchEvent: () => true,
});

const verifyFnInVm = (fn, label) => {
  assert.equal(typeof fn, "function", `${label} must be a function`);
  assert.equal(
    vm.runInNewContext(`(${fn})()`, makeFakeWindow(true)),
    true,
    `${label} failed dirty form check in isolated node:vm context`,
  );
  assert.equal(
    vm.runInNewContext(`(${fn})()`, makeFakeWindow(false)),
    false,
    `${label} failed clean form check in isolated node:vm context`,
  );
};

const compileSquintFormCheck = async () => {
  const cljsSource = await readFile(resolve("impl/shared/form_check.cljs"), "utf8");
  const compiledJs = compileString(cljsSource, { "elide-imports": true });
  assert.equal(
    compiledJs.includes("squint"),
    false,
    "Squint form_check output must contain zero squint runtime references",
  );
  assert.equal(
    /^\s*import\s/m.test(compiledJs),
    false,
    "Squint form_check output must contain zero import statements",
  );
  await mkdir(resolve("dist/clj/generated"), { recursive: true });
  await writeFile(GENERATED_FORM_CHECK, compiledJs, "utf8");

  const loaded = await import(
    `${pathToFileURL(GENERATED_FORM_CHECK).href}?t=${Date.now()}`
  );
  verifyFnInVm(loaded.hasUnsubmittedForm, "Squint hasUnsubmittedForm");
  assert.equal(
    loaded.tabFormState([{ result: false }, {}, { result: true }]),
    "unsubmitted",
  );
  assert.equal(
    loaded.tabFormState([{ result: false }, { result: false }]),
    "clean",
  );
  assert.equal(loaded.tabFormState([]), "unchecked");
};

const bundleConsoleCss = async (outCssFile) => {
  await build({
    stdin: {
      contents: [
        '@import "bulma/css/bulma.min.css";',
        '@import "./impl/clj/src/dtg/console/console.css";',
      ].join("\n"),
      resolveDir: resolve("."),
      loader: "css",
    },
    outfile: outCssFile,
    bundle: true,
    target: TARGET,
    logLevel: "warning",
  });
};

const stageStaticAssets = async (targetDir) => {
  await mkdir(targetDir, { recursive: true });
  await bundleConsoleCss(join(targetDir, "console.css"));
  await copyFile(resolve("spec/public/console.html"), join(targetDir, "console.html"));
  await copyFile(resolve("spec/public/manifest.json"), join(targetDir, "manifest.json"));
};

const verifyAdvancedServiceWorkerInVm = async (swFile) => {
  let capturedFormCheckFn = null;
  let consoleHandler = null;
  const noopListener = { addListener: () => {} };

  const prevChrome = globalThis.chrome;
  const prevNavigatorDesc = Object.getOwnPropertyDescriptor(globalThis, "navigator");
  const prevSetTimeout = globalThis.setTimeout;
  const timers = new Set();

  globalThis.setTimeout = (fn, ms, ...args) => {
    const id = prevSetTimeout(
      (...cbArgs) => {
        timers.delete(id);
        fn(...cbArgs);
      },
      ms,
      ...args,
    );
    timers.add(id);
    return id;
  };

  Object.defineProperty(globalThis, "navigator", {
    configurable: true,
    value: {
      userAgentData: {
        brands: [{ brand: "Google Chrome", version: "126" }],
        getHighEntropyValues: async () => ({
          fullVersionList: [{ brand: "Google Chrome", version: "126.0.0.0" }],
        }),
      },
    },
  });

  globalThis.chrome = {
    runtime: {
      id: "dtg-test-ext",
      lastError: null,
      connectNative: () => ({
        postMessage: () => {},
        disconnect: () => {},
        onMessage: noopListener,
        onDisconnect: noopListener,
      }),
      getManifest: () => ({ version: "0.2.0" }),
      getURL: (p) => `chrome-extension://dtg-test-ext/${p}`,
      onStartup: noopListener,
      onInstalled: noopListener,
      onMessage: {
        addListener: (fn) => {
          consoleHandler = fn;
        },
      },
    },
    alarms: {
      create: async () => {},
      clear: async () => true,
      onAlarm: noopListener,
    },
    storage: {
      local: {
        get: async () => ({}),
        set: async () => {},
      },
      onChanged: noopListener,
    },
    action: {
      onClicked: noopListener,
    },
    windows: {
      getAll: async () => [
        {
          id: 1,
          focused: true,
          tabs: [
            {
              id: 10,
              index: 0,
              windowId: 1,
              groupId: -1,
              url: "https://example.com/",
              title: "Example",
              status: "complete",
              active: false,
              pinned: false,
              discarded: false,
              autoDiscardable: true,
            },
          ],
        },
      ],
      getLastFocused: async () => ({ id: 1, focused: true }),
      create: async () => undefined,
    },
    tabGroups: {
      query: async () => [],
      update: async () => ({}),
    },
    tabs: {
      get: async () => ({ id: 10, status: "complete" }),
      create: async () => ({ id: 11 }),
      update: async () => ({ id: 10 }),
      move: async () => ({}),
      group: async () => 1,
      ungroup: async () => {},
      discard: async () => ({ id: 10 }),
      remove: async () => {},
    },
    scripting: {
      executeScript: async (injection) => {
        capturedFormCheckFn = injection.func;
        return [{ result: false }];
      },
    },
    extension: {
      isAllowedFileSchemeAccess: async () => true,
    },
  };

  try {
    await import(`${pathToFileURL(swFile).href}?t=${Date.now()}`);
    assert.equal(
      typeof consoleHandler,
      "function",
      "service-worker.js must register chrome.runtime.onMessage listener",
    );
    const reply = await new Promise((resolveReply) => {
      consoleHandler(
        {
          type: "execute",
          request: {
            protocol: 2,
            command: "query",
            depth: "tabs",
            fields: { tab: { include: ["id", "form"] } },
          },
        },
        { id: "dtg-test-ext" },
        resolveReply,
      );
    });
    assert.equal(reply?.ok, true);
    assert.equal(reply?.response?.ok, true);
    verifyFnInVm(
      capturedFormCheckFn,
      "Closure :advanced service-worker.js hasUnsubmittedForm",
    );
  } finally {
    for (const id of timers) {
      clearTimeout(id);
    }
    timers.clear();
    globalThis.setTimeout = prevSetTimeout;
    globalThis.chrome = prevChrome;
    if (prevNavigatorDesc !== undefined) {
      Object.defineProperty(globalThis, "navigator", prevNavigatorDesc);
    }
  }
};

const finalizeRelease = async (outDir) => {
  await rm(outDir, { recursive: true, force: true });
  await stageStaticAssets(outDir);

  const formCheckPlugin = {
    name: "dtg-form-check",
    setup(buildCtx) {
      buildCtx.onResolve({ filter: /^\/dtg_form_check\.js$/ }, () => ({
        path: GENERATED_FORM_CHECK,
      }));
    },
  };

  await build({
    entryPoints: {
      "service-worker": resolve("dist/clj/shadow/service-worker/service-worker.js"),
      console: resolve("dist/clj/shadow/console/console.js"),
    },
    outdir: outDir,
    bundle: true,
    format: "esm",
    platform: "browser",
    target: TARGET,
    plugins: [formCheckPlugin],
    logLevel: "warning",
  });

  await verifyAdvancedServiceWorkerInVm(join(outDir, "service-worker.js"));
};

const mode = process.argv[2];
if (mode === "--prepare") {
  await compileSquintFormCheck();
} else if (mode === "--dev-www") {
  const dir = process.argv[3] ?? "dist/clj/dev-www";
  await compileSquintFormCheck();
  await stageStaticAssets(dir);
} else if (mode === "--finalize-release") {
  const outDir = resolve(process.argv[3] ?? "dist/clj/extension");
  await finalizeRelease(outDir);
} else {
  throw new Error(
    "usage: node impl/clj/scripts/stage_assets.mjs <--prepare | --dev-www <dir> | --finalize-release <out-dir>>",
  );
}
