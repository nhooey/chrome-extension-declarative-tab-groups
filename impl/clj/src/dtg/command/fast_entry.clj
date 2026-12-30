(ns dtg.command.fast-entry
  "Lightweight pre-Malli fast-path entry for the Babashka uberscript so
  `--version` and `--help` answer in `<30ms` before loading Malli schemas."
  (:require [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.command.version :as ver])
  (:import [java.nio.file Path]))

(set! *warn-on-reflection* true)

(defn- host-invocation? []
  (when-let [bb-file (System/getProperty "babashka.file")]
    (when-not (= bb-file "")
      (let [fname (some-> (.getFileName (Path/of bb-file (make-array String 0))) str)
            stem (some-> fname (str/replace #"\.(mjs|bb|clj)$" ""))]
        (and (some? stem) (str/ends-with? stem "-host"))))))

(defn -main [& args]
  (when-not (host-invocation?)
    (let [v (vec args)]
      (cond
        (= v ["--version"])
        (do
          (print (str help/program " " ver/version "\n"))
          (flush)
          (System/exit 0))

        (or (= v ["--help"]) (= v ["-h"]))
        (do
          (print help/main-help)
          (flush)
          (System/exit 0))

        :else nil))))
