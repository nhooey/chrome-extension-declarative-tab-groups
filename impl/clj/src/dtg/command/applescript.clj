(ns dtg.command.applescript
  "AppleScript template rendering and external macOS process helpers
  (`osascript`, `pgrep`, `mdfind`, `open`, `plutil`, `gh`, `afplay`,
  `terminal-notifier`)."
  (:require [babashka.process :as p]
            [clojure.string :as str]
            [dtg.host.socket-path :as sp]
            [dtg.host.spec :refer [inline-applescript-templates]]
            [dtg.host.unix-fs :as ufs]
            [dtg.json :as json])
  (:import [java.io File]
           [java.lang ProcessBuilder$Redirect]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files LinkOption]))

(set! *warn-on-reflection* true)

(def ^:private ^:const default-timeout-ms 30000)

(def applescript-templates
  (inline-applescript-templates))

(defn render-applescript
  "Replaces `__KEY__` placeholders in a standalone `spec/applescript/` template."
  ^String [^String template-name values]
  (let [base (get applescript-templates template-name)]
    (when (nil? base)
      (throw (ex-info (str "Unknown AppleScript template: " template-name)
                      {:template template-name})))
    (reduce-kv (fn [^String script k v]
                 (str/replace script (str "__" (name k) "__") (str v)))
               base
               values)))

(defn applescript-string
  "Quotes `value` as an AppleScript string literal."
  ^String [^String value]
  (str "\""
       (-> value
           (str/replace "\\" "\\\\")
           (str/replace "\"" "\\\""))
       "\""))

(defn parse-xml-bundle-id
  "Extracts `CFBundleIdentifier` from an XML `Info.plist` string, or nil."
  [xml]
  (when (string? xml)
    (when-let [[_ raw] (re-find #"(?s)<key>\s*CFBundleIdentifier\s*</key>\s*<string>([^<]+)</string>" xml)]
      (let [trimmed (str/trim raw)]
        (when-not (empty? trimmed)
          trimmed)))))

(defn default-run-process
  "Runs `argv` with a bounded timeout, returning `{:exit :stdout :stderr}` or nil
  when the executable cannot be started or times out."
  ([argv]
   (default-run-process argv nil))
  ([argv opts]
   (if (empty? argv)
     nil
     (let [timeout-ms (long (or (:timeout-ms opts) default-timeout-ms))]
       (try
         (let [proc (p/process (mapv str argv) {:out :string :err :string})
               res (deref proc timeout-ms ::timeout)]
           (if (= res ::timeout)
             (do
               (try (p/destroy-tree proc) (catch Throwable _ nil))
               nil)
             {:exit (int (:exit res))
              :stdout (or (:out res) "")
              :stderr (or (:err res) "")}))
         (catch Throwable _
           nil))))))

(defn default-spawn-process
  "Spawns `argv` detached in the background without waiting (fire-and-forget)."
  [argv]
  (when (seq argv)
    (try
      (p/process (mapv str argv)
                 {:in ProcessBuilder$Redirect/DISCARD
                  :out ProcessBuilder$Redirect/DISCARD
                  :err ProcessBuilder$Redirect/DISCARD})
      nil
      (catch Throwable _
        nil))))

(defn- executable-file? [^String p-str]
  (try
    (let [p (ufs/path-of p-str)
          no-opts (make-array LinkOption 0)]
      (and (Files/exists p no-opts)
           (not (Files/isDirectory p no-opts))
           (Files/isExecutable p)))
    (catch Throwable _
      false)))

(defn make-which
  "Returns a `(fn [program-name] -> boolean)` checking `PATH` for an executable."
  [path-env]
  (fn [^String prog]
    (cond
      (or (nil? prog) (= prog ""))
      false

      (str/includes? prog "/")
      (executable-file? prog)

      :else
      (let [dirs (->> (str/split (or path-env "") (re-pattern (java.util.regex.Pattern/quote File/pathSeparator)))
                      (remove str/blank?))]
        (boolean (some #(executable-file? (sp/join-path % prog)) dirs))))))

(defn make-read-bundle-id
  "Returns a `(fn [app-path] -> bundle-id-or-nil)` reading `Contents/Info.plist`
  directly for XML plists and falling back to `plutil` for binary `bplist` files."
  [run-proc]
  (fn [^String app-path]
    (let [plist-path (sp/join-path app-path "Contents" "Info.plist")]
      (try
        (let [raw (Files/readAllBytes (ufs/path-of plist-path))
              hdr-len (min 6 (alength raw))
              hdr (String. raw 0 hdr-len StandardCharsets/US_ASCII)]
          (if (not= hdr "bplist")
            (parse-xml-bundle-id (String. raw StandardCharsets/UTF_8))
            (let [conv (run-proc ["plutil" "-convert" "json" "-o" "-" plist-path])]
              (when (and (some? conv) (zero? (long (:exit conv))))
                (let [parsed (json/parse-json (:stdout conv))
                      val (when (get parsed "ok") (get parsed "value"))
                      bid (when (map? val) (get val "CFBundleIdentifier"))]
                  (when (and (string? bid) (not= bid ""))
                    bid))))))
        (catch Throwable _
          nil)))))
