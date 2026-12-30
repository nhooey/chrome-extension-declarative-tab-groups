// Track 2 (`impl/cherry/`) bundler and Nix package assembler:
// 1. `buildExtension`: compiles Cherry `.cljs` + Squint `form_check.cljs`,
//    bundles `service-worker.js`, `console.js`, and Bulma v1 `console.css`
//    targeting `chrome126`, copies `spec/public/{manifest.json,console.html}`,
//    and verifies `service-worker.js` `hasUnsubmittedForm` inside an isolated
//    `node:vm` `runInNewContext`.
// 2. `buildPrograms`: reuses `./build-programs.mjs` to bundle Node 26 `.mjs`
//    CLI and native-messaging host executables.
// 3. `layOutPackage`: assembles the standard Nix package directory structure
//    (`bin/`, `libexec/`, `lib/declarative-tab-groups/`, and `share/`).

import assert from "node:assert/strict";
import { constants } from "node:fs";
import {
  chmod,
  copyFile,
  cp,
  mkdir,
  readFile,
  rm,
  symlink,
  writeFile,
} from "node:fs/promises";
import { basename, dirname, join, relative, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import vm from "node:vm";

import { build } from "esbuild";

import { identity, layout } from "../src/dtg/spec_data.mjs";
import { buildPrograms } from "./build-programs.mjs";
import { compileCherryEphemeral, REPO_ROOT } from "./compile-cherry.mjs";

export { buildPrograms };

const TARGET = "chrome126";

const EXEC_MODE =
  constants.S_IRWXU |
  constants.S_IRGRP |
  constants.S_IXGRP |
  constants.S_IROTH |
  constants.S_IXOTH;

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

export const bundleConsoleCss = async (outCssFile) => {
  await build({
    stdin: {
      contents: [
        '@import "bulma/css/bulma.min.css";',
        '@import "./impl/cherry/src/dtg/console/console.css";',
      ].join("\n"),
      resolveDir: REPO_ROOT,
      loader: "css",
    },
    outfile: outCssFile,
    absWorkingDir: REPO_ROOT,
    bundle: true,
    target: TARGET,
    logLevel: "warning",
  });
};

export const stageStaticAssets = async (targetDir) => {
  await mkdir(targetDir, { recursive: true });
  await bundleConsoleCss(join(targetDir, "console.css"));
  await copyFile(
    join(REPO_ROOT, "spec", "public", "console.html"),
    join(targetDir, "console.html"),
  );
  await copyFile(
    join(REPO_ROOT, "spec", "public", "manifest.json"),
    join(targetDir, "manifest.json"),
  );
};

const verifyBundledServiceWorkerInVm = async (swFile) => {
  const swSource = await readFile(swFile, "utf8");
  assert.equal(
    /preact|@codemirror|CodeMirror|bulma|replicant|reagami/i.test(swSource),
    false,
    "service-worker.js must contain zero UI library imports or references",
  );
  assert.equal(
    /^\s*import\s/m.test(swSource),
    false,
    "service-worker.js must be self-contained with zero import statements",
  );
  assert.equal(
    /\beval\s*\(/.test(swSource),
    false,
    "service-worker.js must contain zero eval() calls",
  );
  assert.equal(
    /new\s+Function\s*\(/.test(swSource),
    false,
    "service-worker.js must contain zero new Function() calls",
  );

  let capturedFormCheckFn = null;
  let consoleHandler = null;
  const noopListener = { addListener: () => {} };

  const prevChrome = globalThis.chrome;
  const prevNavigatorDesc = Object.getOwnPropertyDescriptor(
    globalThis,
    "navigator",
  );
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
      "Cherry bundled service-worker.js hasUnsubmittedForm",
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

export const buildExtension = async (
  outDir = join(REPO_ROOT, "dist", "extension"),
) => {
  const compiled = await compileCherryEphemeral();
  try {
    const squintFile = join(
      compiled.outDir,
      "dtg",
      "extension",
      "form_check_squint.mjs",
    );
    const squintLoaded = await import(
      `${pathToFileURL(squintFile).href}?t=${Date.now()}`
    );
    verifyFnInVm(
      squintLoaded.hasUnsubmittedForm,
      "Squint hasUnsubmittedForm",
    );
    assert.equal(
      squintLoaded.tabFormState([{ result: false }, {}, { result: true }]),
      "unsubmitted",
    );
    assert.equal(
      squintLoaded.tabFormState([{ result: false }, { result: false }]),
      "clean",
    );
    assert.equal(squintLoaded.tabFormState([]), "unchecked");

    const resolvedOut = resolve(outDir);
    await rm(resolvedOut, { recursive: true, force: true });
    await stageStaticAssets(resolvedOut);

    await build({
      entryPoints: {
        "service-worker": join(
          compiled.outDir,
          "dtg",
          "extension",
          "background.mjs",
        ),
        console: join(compiled.outDir, "dtg", "console", "main.mjs"),
      },
      outdir: resolvedOut,
      absWorkingDir: REPO_ROOT,
      bundle: true,
      format: "esm",
      platform: "browser",
      target: TARGET,
      logLevel: "warning",
    });

    await verifyBundledServiceWorkerInVm(
      join(resolvedOut, "service-worker.js"),
    );
  } finally {
    await compiled.dispose();
  }
};

const hostManifest = (hostPath) => ({
  name: identity.nativeHostName,
  description:
    "declarative-tab-groups: relays requests between a Unix socket and the extension",
  path: hostPath,
  type: "stdio",
  allowed_origins: [`chrome-extension://${identity.extensionId}/`],
});

export const layOutPackage = async (outPath, distPath = "dist") => {
  const out = resolve(outPath);
  const dist = resolve(distPath);
  const pkgLayout = layout.package;
  const at = (rel) => join(out, rel);
  const makeFolderOf = (rel) =>
    mkdir(dirname(at(rel)), { recursive: true, mode: EXEC_MODE });

  await makeFolderOf(pkgLayout.extension);
  await cp(join(dist, "extension"), at(pkgLayout.extension), {
    recursive: true,
  });

  const programs = [
    { file: pkgLayout.command, link: pkgLayout.commandLink },
    { file: pkgLayout.host, link: pkgLayout.hostLink },
  ];
  for (const { file, link } of programs) {
    await makeFolderOf(file);
    await cp(join(dist, "programs", basename(file)), at(file));
    await chmod(at(file), EXEC_MODE);
    await makeFolderOf(link);
    await symlink(relative(dirname(at(link)), at(file)), at(link));
  }

  const hostManifestRel = `${pkgLayout.hostManifests}/${identity.nativeHostName}.json`;
  await makeFolderOf(hostManifestRel);
  await writeFile(
    at(hostManifestRel),
    `${JSON.stringify(hostManifest(at(pkgLayout.hostLink)), null, 2)}\n`,
    "utf8",
  );
};

if (import.meta.main) {
  const args = process.argv.slice(2);
  if (args[0] === "--package") {
    const outDir = args[1];
    const distDir = args[2] ?? "dist";
    if (outDir === undefined) {
      throw new Error(
        "usage: node impl/cherry/scripts/build.mjs --package <out-dir> [<dist-dir>]",
      );
    }
    await layOutPackage(outDir, distDir);
  } else {
    const distDir = resolve(args[0] ?? "dist");
    await buildExtension(join(distDir, "extension"));
    await buildPrograms(join(distDir, "programs"));
  }
}
