(ns dtg.command.plugin
  "CLI plugin discovery and execution (`declarative-tab-groups-<name>` on PATH)."
  (:require [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.host.unix-fs :as ufs])
  (:import [java.io File]
           [java.lang ProcessBuilder]
           [java.nio.file Files LinkOption]))

(set! *warn-on-reflection* true)

(def ^:private plugin-name-pattern #"^[a-z0-9][a-z0-9-]*$")

(defn valid-plugin-name?
  "Whether `name` is a valid CLI plugin subcommand name."
  [name]
  (boolean (and (string? name) (re-matches plugin-name-pattern name))))

(defn plugin-executable-name
  "The executable filename on `PATH` for plugin `name`."
  ^String [name]
  (str help/program "-" name))

(defn- executable-file? [^String path-str]
  (try
    (let [p (ufs/path-of path-str)]
      (and (Files/isRegularFile p (make-array LinkOption 0))
           (Files/isExecutable p)))
    (catch Throwable _
      false)))

(defn find-plugin
  "Resolves `declarative-tab-groups-<name>` on `path-env`, or `nil` if absent."
  [name path-env]
  (when (and (valid-plugin-name? name)
             (string? path-env)
             (not (str/blank? path-env)))
    (let [filename (plugin-executable-name name)
          sep File/pathSeparator]
      (loop [dirs (str/split path-env (re-pattern (java.util.regex.Pattern/quote sep)) -1)]
        (when (seq dirs)
          (let [^String dir (first dirs)]
            (if (str/blank? dir)
              (recur (rest dirs))
              (let [candidate (str (.resolve (ufs/path-of dir) filename))]
                (if (executable-file? candidate)
                  candidate
                  (recur (rest dirs)))))))))))

(defn run-plugin-process
  "Runs resolved plugin `executable` with inherited stdio and returns its exit code."
  ^long [^String executable args env ^String entry]
  (try
    (let [^java.util.List argv (into [executable] (map str args))
          pb (ProcessBuilder. argv)
          proc-env (.environment pb)]
      (.inheritIO pb)
      (when (map? env)
        (.clear proc-env)
        (doseq [[k v] env]
          (when (and (some? k) (some? v))
            (.put proc-env (str k) (str v)))))
      (.put proc-env "DECLARATIVE_TAB_GROUPS_BIN" (str (or entry "")))
      (long (.waitFor (.start pb))))
    (catch Throwable _
      1)))
