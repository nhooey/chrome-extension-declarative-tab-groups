(ns dtg.main
  "Reflection-free multicall entry point for Babashka uberscript and GraalVM
  `native-image` (`mkGraalBin`), dispatching native-messaging host vs. CLI on
  `--host-mode` or `argv[0]`."
  (:gen-class)
  (:require [clojure.string :as str]
            [dtg.command.main :as command-main]
            [dtg.host.guard :as guard]
            [dtg.host.main :as host-main]
            [dtg.host.unix-fs :as ufs])
  (:import [java.lang ProcessHandle]))

(set! *warn-on-reflection* true)

(defn- host-program-name? [path-str]
  (when (and (string? path-str) (not= path-str ""))
    (let [fname (some-> (.getFileName (ufs/path-of path-str)) str)
          stem (some-> fname (str/replace #"\.(mjs|bb|clj)$" ""))]
      (and (some? stem)
           (str/ends-with? stem "-host")))))

(defn- invoked-as-host? [args]
  (or (host-program-name? (System/getProperty "dtg.argv0"))
      (host-program-name? (System/getProperty "babashka.file"))
      (host-program-name? (.orElse (.command (.info (ProcessHandle/current))) nil))
      (and (or (empty? args)
               (str/starts-with? (str (first args)) "chrome-extension://"))
           (host-program-name? (guard/ps-comm-for-pid (.pid (ProcessHandle/current)))))))

(defn dispatch-main
  "Runs either the native-messaging host or CLI and returns its integer exit code."
  ^long [args]
  (cond
    (= "--host-mode" (first args))
    (host-main/run-host (rest args))

    (invoked-as-host? args)
    (host-main/run-host args)

    :else
    (command-main/run-cli args)))

(defn -main [& args]
  (System/exit (int (dispatch-main args))))
