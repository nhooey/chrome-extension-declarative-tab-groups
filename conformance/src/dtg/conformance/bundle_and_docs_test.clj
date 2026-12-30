(ns dtg.conformance.bundle-and-docs-test
  "Unpacked MV3 extension bundle, host manifest, form-check isolation, and docs checks."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.eval-pool :as pool]))

(defn- fenced-blocks
  [text]
  (let [lines (str/split-lines text)]
    (loop [idx 0
           open nil
           acc []]
      (if (>= idx (count lines))
        acc
        (let [line (nth lines idx)]
          (if (nil? open)
            (if-let [[_ marker info-str] (re-matches #"^\s*(`{3,}|~{3,})\s*(.*)$" line)]
              (let [info (if (str/blank? info-str)
                           []
                           (str/split (str/trim info-str) #"\s+"))]
                (recur (inc idx) {:marker marker :info info :line (inc idx) :body []} acc))
              (recur (inc idx) nil acc))
            (if (and (= (subs (:marker open) 0 1) (when (seq (str/trim line)) (subs (str/trim line) 0 1)))
                     (re-matches (re-pattern (str "^\\s*" (subs (:marker open) 0 1) "{" (count (:marker open)) ",}\\s*$")) line))
              (recur (inc idx) nil (conj acc (update open :body #(str/join "\n" %))))
              (recur (inc idx) (update open :body conj line) acc))))))))

(deftest extension-bundle-and-manifest-test
  (let [ext-dir (cfg/package-ext-dir)
        files (sort (map fs/file-name (fs/list-dir ext-dir)))
        pkg-json (cfg/read-json-file (cfg/repo-file "package.json"))
        spec-manifest (cfg/read-json-file (cfg/repo-file "spec/public/manifest.json"))
        built-manifest (cfg/read-json-file (str (fs/path ext-dir "manifest.json")))
        identity-json (cfg/read-json-file (cfg/repo-file "spec/identity.json"))
        host-manifest-path (str (fs/path (cfg/package-host-manifest-dir)
                                         (str (get identity-json "nativeHostName") ".json")))
        host-manifest (cfg/read-json-file host-manifest-path)
        html (slurp (str (fs/path ext-dir "console.html")))
        sw (slurp (str (fs/path ext-dir "service-worker.js")))
        console-js (slurp (str (fs/path ext-dir "console.js")))
        console-css (slurp (str (fs/path ext-dir "console.css")))]
    (testing "unpacked extension holds strictly the 5 expected files"
      (is (= ["console.css" "console.html" "console.js" "manifest.json" "service-worker.js"]
             files)))

    (testing "manifest matches spec and package version"
      (is (= spec-manifest built-manifest))
      (is (= (get pkg-json "version") (get built-manifest "version"))))

    (testing "host manifest points at package host and exact extension origin"
      (is (= (get identity-json "nativeHostName") (get host-manifest "name")))
      (is (seq (get host-manifest "description")))
      (is (= (cfg/package-host) (get host-manifest "path")))
      (is (= "stdio" (get host-manifest "type")))
      (is (= [(str "chrome-extension://" (get identity-json "extensionId") "/")]
             (get host-manifest "allowed_origins"))))

    (testing "MV3 CSP hygiene: zero inline scripts, eval, new Function, or remote CSS"
      (is (str/includes? html "<script type=\"module\" src=\"console.js\" defer></script>"))
      (is (= 1 (dec (count (str/split html #"<script")))))
      (is (not (str/includes? html "<script>")))
      (is (nil? (re-find #"(?m)^\s*import\s" sw)))
      (is (nil? (re-find #"(?m)^\s*import\s" console-js)))
      (is (nil? (re-find #"\beval\s*\(" sw)))
      (is (nil? (re-find #"new\s+Function\s*\(" sw)))
      (is (nil? (re-find #"\beval\s*\(" console-js)))
      (is (nil? (re-find #"new\s+Function\s*\(" console-js)))
      (is (nil? (re-find #"(?i)preact|@codemirror|CodeMirror|bulma|replicant|reagami" sw)))
      (is (str/includes? console-css "--bulma-"))
      (is (nil? (re-find #"https?://" console-css))))))

(deftest form-check-vm-isolation-test
  (let [fc-ts-path (cfg/repo-file "impl/ts/src/extension/form-check.ts")
        fc-cljs-path (cfg/repo-file "impl/shared/form_check.cljs")
        sw-path (str (fs/path (cfg/package-ext-dir) "service-worker.js"))
        mk-win-js (str "const mkWin = (dirty) => ({"
                       "  document: {"
                       "    querySelectorAll: (sel) => sel === '*' ? [] : (dirty ? [{ localName: 'input', type: 'text', multiple: false, readOnly: false, value: 'draft', defaultValue: '', checked: false, defaultChecked: false, files: null, matches: () => false, checkVisibility: () => true }] : []),"
                       "    createElement: () => ({ type: 'text', multiple: false, value: '' }),"
                       "    createEvent: () => ({ type: '', cancelable: false, defaultPrevented: false, returnValue: '', initEvent(t, _b, c) { this.type = t; this.cancelable = c; }, preventDefault() { this.defaultPrevented = this.cancelable; } })"
                       "  },"
                       "  navigator: { userActivation: { hasBeenActive: true } },"
                       "  dispatchEvent: () => true"
                       "});"
                       "const checkFn = (fn) => {"
                       "  assert.equal(typeof fn, 'function');"
                       "  assert.equal(vm.runInNewContext('(' + fn + ')()', mkWin(true)), true);"
                       "  assert.equal(vm.runInNewContext('(' + fn + ')()', mkWin(false)), false);"
                       "};")
        script (str "import fs from 'node:fs';"
                    "import os from 'node:os';"
                    "import path from 'node:path';"
                    "import { pathToFileURL } from 'node:url';"
                    "import vm from 'node:vm';"
                    "import assert from 'node:assert/strict';"
                    "import { hasUnsubmittedForm as tsFormCheck } from " (pr-str (str "file://" (fs/absolutize fc-ts-path))) ";"
                    mk-win-js
                    "checkFn(tsFormCheck);"
                    (when (fs/exists? fc-cljs-path)
                      (str "const { compileString } = await import('squint-cljs');"
                           "const cljsSrc = fs.readFileSync(" (pr-str (str (fs/absolutize fc-cljs-path))) ", 'utf8');"
                           "const squintJs = compileString(cljsSrc, { 'elide-imports': true });"
                           "assert.equal(squintJs.includes('squint'), false);"
                           "assert.equal(/^\\s*import\\s/m.test(squintJs), false);"
                           "const tmpFile = path.join(os.tmpdir(), `dtg-fc-${process.pid}.mjs`);"
                           "fs.writeFileSync(tmpFile, squintJs, 'utf8');"
                           "try {"
                           "  const squintMod = await import(pathToFileURL(tmpFile).href);"
                           "  checkFn(squintMod.hasUnsubmittedForm);"
                           "} finally { fs.rmSync(tmpFile, { force: true }); }"))
                    "let injectedFn = null;"
                    "let onConsoleMsg = null;"
                    "const noop = { addListener: () => {} };"
                    "Object.defineProperty(globalThis, 'navigator', {"
                    "  configurable: true,"
                    "  value: { userAgentData: { brands: [{ brand: 'Google Chrome', version: '126' }], getHighEntropyValues: async () => ({}) } }"
                    "});"
                    "globalThis.chrome = {"
                    "  runtime: { id: 'ext', lastError: null, connectNative: () => ({ postMessage: () => {}, disconnect: () => {}, onMessage: noop, onDisconnect: noop }), getManifest: () => ({ version: '0.2.0' }), getURL: (p) => p, onStartup: noop, onInstalled: noop, onMessage: { addListener: (fn) => { onConsoleMsg = fn; } } },"
                    "  alarms: { create: async () => {}, clear: async () => true, onAlarm: noop },"
                    "  storage: { local: { get: async () => ({}), set: async () => {} }, onChanged: noop },"
                    "  action: { onClicked: noop },"
                    "  windows: { getAll: async () => [{ id: 1, focused: true, tabs: [{ id: 10, index: 0, windowId: 1, groupId: -1, url: 'https://example.com/', title: 'Ex', status: 'complete', active: false, pinned: false, discarded: false, autoDiscardable: true }] }], getLastFocused: async () => ({ id: 1, focused: true }), create: async () => undefined },"
                    "  tabGroups: { query: async () => [], update: async () => ({}) },"
                    "  tabs: { get: async () => ({ id: 10, status: 'complete' }), create: async () => ({ id: 11 }), update: async () => ({ id: 10 }), move: async () => ({}), group: async () => 1, ungroup: async () => {}, discard: async () => ({ id: 10 }), remove: async () => {} },"
                    "  scripting: { executeScript: async (inj) => { injectedFn = inj.func; return [{ result: false }]; } },"
                    "  extension: { isAllowedFileSchemeAccess: async () => true }"
                    "};"
                    "await import(pathToFileURL(" (pr-str (str (fs/absolutize sw-path))) ").href);"
                    "await new Promise((res) => onConsoleMsg({ type: 'execute', request: { protocol: 2, command: 'query', depth: 'tabs', fields: { tab: { include: ['id', 'form'] } } } }, { id: 'ext' }, res));"
                    "checkFn(injectedFn);")
        res (p/shell {:out :string :err :string :continue true :dir (cfg/repo-root)}
                     "node" "--input-type=module" "-e" script)]
    (is (= 0 (:exit res)) (:err res))))

(deftest docs-protocol-examples-test
  (when-let [[track cmd] (first (:eval-tracks cfg/*config*))]
    (let [worker (pool/start-worker track cmd)
          doc (slurp (cfg/repo-file "docs/protocol.md"))
          blocks (filter (fn [{:keys [marker info]}]
                           (or (str/starts-with? (str/lower-case (or (first info) "")) "json")
                               (str/starts-with? marker "~")))
                         (fenced-blocks doc))
          kind->op {"request" "validate-request"
                    "response" "validate-response"
                    "host-message" "validate-host-message"
                    "extension-message" "validate-extension-message"}]
      (try
        (is (pos? (count blocks)))
        (doseq [{:keys [info line body]} blocks]
          (let [kind (second info)
                op (get kind->op kind)]
            (is (and (= 2 (count info)) (= "json" (first info)) (some? op))
                (str "docs/protocol.md line " line " must tag json <kind>, got " (pr-str info)))
            (when op
              (let [parsed (json/parse-string body false)
                    res (pool/eval-op worker op parsed)]
                (is (= true (get res "ok"))
                    (str "docs/protocol.md " kind " at line " line " failed: " (pr-str res)))))))
        (finally
          (pool/stop-worker worker))))))

(deftest readme-commands-test
  (let [readme (slurp (cfg/repo-file "README.md"))
        known #{"query" "apply" "status" "review-queue" "install" "uninstall"
                "which" "focus" "wake" "--help" "-h" "--version" "-V"}
        sh-blocks (filter (fn [{:keys [info]}]
                            (contains? #{"sh" "bash" "shell"} (first info)))
                          (fenced-blocks readme))]
    (doseq [{:keys [line body]} sh-blocks
            cmd-line (str/split-lines body)]
      (when-let [[_ sub] (re-find #"^\s*declarative-tab-groups\s+(\S+)" cmd-line)]
        (is (contains? known sub)
            (str "README.md line " line " invokes unknown subcommand: " sub))))))
