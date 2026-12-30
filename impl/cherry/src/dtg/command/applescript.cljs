(ns dtg.command.applescript
  "Shared helpers for running external macOS commands and reading app bundle IDs."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:child_process" :refer [execFile spawn]]
            ["node:fs" :refer [constants]]
            ["node:fs/promises" :as fsp]
            ["node:path" :as path]
            [clojure.string :as str]
            [dtg.json :as json]))

(def ^:private default-timeout-ms 30000)
(def ^:private max-buffer-bytes (* 16 1024 1024))

(defn applescript-string
  "Quotes a string as an AppleScript string literal."
  [value]
  (str "\""
       (-> value
           (str/replace "\\" "\\\\")
           (str/replace "\"" "\\\""))
       "\""))

(defn parse-xml-bundle-id
  "Extracts CFBundleIdentifier from an XML Info.plist string, or nil."
  [xml]
  (when-let [[_ raw] (re-find #"<key>\s*CFBundleIdentifier\s*</key>\s*<string>([^<]+)</string>" xml)]
    (let [trimmed (str/trim raw)]
      (when-not (empty? trimmed)
        trimmed))))

(defn node-run-process
  "Default RunProcess backed by node:child_process.execFile."
  ([argv] (node-run-process argv nil))
  ([argv options]
   (let [file (first argv)
         args (rest argv)]
     (if (nil? file)
       (js/Promise.resolve nil)
       (js/Promise.
        (fn [resolve _reject]
          (execFile
           file
           (clj->js (vec args))
           #js {:encoding "utf8"
                :timeout (or (:timeout-ms options) default-timeout-ms)
                :maxBuffer max-buffer-bytes}
           (fn [err stdout stderr]
             (if (nil? err)
               (resolve {"exit" 0 "stdout" stdout "stderr" stderr})
               (let [killed? (true? (.-killed err))
                     code (.-code err)]
                 (if (or killed? (string? code))
                   (resolve nil)
                   (resolve {"exit" (if (number? code) code 1)
                             "stdout" (or stdout "")
                             "stderr" (or stderr "")}))))))))))))

(defn node-spawn-process
  "Default fire-and-forget SpawnProcess backed by node:child_process.spawn."
  [argv]
  (when-let [file (first argv)]
    (try
      (let [child (spawn file
                         (clj->js (vec (rest argv)))
                         #js {:stdio "ignore" :detached true})]
        (.on child "error" (fn [_] nil))
        (.unref child))
      (catch :default _
        nil))))

(defn- ^:async which-in-path [path-env prog-name]
  (cond
    (= prog-name "")
    false

    (str/includes? prog-name "/")
    (try
      (js-await (fsp/access prog-name (.-X_OK constants)))
      true
      (catch :default _ false))

    :else
    (let [dirs (filterv #(not= % "")
                        (str/split (or path-env "") (re-pattern (if (= ":" path/delimiter) ":" ";"))))]
      (loop [idx 0]
        (if (>= idx (count dirs))
          false
          (let [candidate (path/join (nth dirs idx) prog-name)
                ok? (try
                      (js-await (fsp/access candidate (.-X_OK constants)))
                      true
                      (catch :default _ false))]
            (if ok?
              true
              (recur (inc idx)))))))))

(defn make-node-which
  "Default WhichProgram checking PATH entries for an executable file."
  [path-env]
  #(which-in-path path-env %))

(defn- ^:async read-bundle-id-at [run-proc app-path]
  (let [plist-path (path/join app-path "Contents" "Info.plist")
        raw (try
              (js-await (fsp/readFile plist-path))
              (catch :default _ nil))]
    (if (nil? raw)
      nil
      (let [header (.toString (.subarray raw 0 6) "ascii")]
        (if (not= header "bplist")
          (parse-xml-bundle-id (.toString raw "utf8"))
          (let [converted (js-await (run-proc ["plutil" "-convert" "json" "-o" "-" plist-path]))]
            (when (and (some? converted) (= 0 (get converted "exit")))
              (let [parsed (json/parse-json (get converted "stdout"))]
                (when (and (get parsed "ok") (map? (get parsed "value")))
                  (let [bid (get-in parsed ["value" "CFBundleIdentifier"])]
                    (when (and (string? bid) (not= bid ""))
                      bid)))))))))))

(defn make-node-read-bundle-id
  "Default ReadBundleId reading `<appPath>/Contents/Info.plist` (XML or binary via plutil)."
  [run-proc]
  #(read-bundle-id-at run-proc %))
