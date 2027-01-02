(ns dtg.command.plugin
  "CLI plugin discovery and execution (`declarative-tab-groups-<name>` on PATH)."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:child_process" :refer [spawn]]
            ["node:fs" :refer [constants]]
            ["node:fs/promises" :as fsp]
            ["node:path" :as path]
            [clojure.string :as str]
            [dtg.command.help :as help]))

(def ^:private plugin-name-re #"^[a-z0-9][a-z0-9-]*$")

(defn valid-plugin-name?
  "Whether `name` is a valid CLI plugin subcommand name."
  [name]
  (and (string? name) (some? (re-matches plugin-name-re name))))

(defn plugin-executable-name
  "The executable filename on `PATH` for plugin `name`."
  [name]
  (str help/program "-" name))

(defn- ^:async executable-file? [file-path]
  (try
    (let [info (js-await (fsp/stat file-path))]
      (if-not (.isFile info)
        false
        (do
          (js-await (fsp/access file-path (.-X_OK constants)))
          true)))
    (catch :default _
      false)))

(defn ^:async find-plugin
  "Resolves `declarative-tab-groups-<name>` on `path-env`, or `nil` if absent."
  [name path-env]
  (when (and (valid-plugin-name? name)
             (string? path-env)
             (not (str/blank? path-env)))
    (let [filename (plugin-executable-name name)
          dirs (vec (js/Array.from (.split path-env path/delimiter)))]
      (loop [idx 0]
        (when (< idx (count dirs))
          (let [dir (nth dirs idx)]
            (if (= dir "")
              (recur (inc idx))
              (let [candidate (path/join dir filename)]
                (if (js-await (executable-file? candidate))
                  candidate
                  (recur (inc idx)))))))))))

(defn run-plugin-process
  "Runs resolved plugin `executable` with inherited stdio and returns its exit code."
  [executable args env entry]
  (js/Promise.
   (fn [resolve _reject]
     (let [proc-env (js/Object.assign #js {} (or env #js {}) #js {:DECLARATIVE_TAB_GROUPS_BIN (or entry "")})
           child (spawn executable
                        (clj->js (vec args))
                        #js {:stdio "inherit"
                             :env proc-env})]
       (.on child "error" (fn [_] (resolve 1)))
       (.on child "close"
            (fn [code signal]
              (if (some? code)
                (resolve code)
                (resolve (if (nil? signal) 1 128)))))))))
