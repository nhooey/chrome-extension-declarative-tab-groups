(ns check-reflection
  "Compiles `dtg.main` and `dtg.launch-host` on JVM Clojure with
  `*warn-on-reflection*` enabled and fails if any `dtg` namespace emits a
  reflection warning."
  (:require [babashka.fs :as fs]
            [clojure.string :as str])
  (:import [java.io StringWriter]))

(def ^:private dtg-namespaces
  '[dtg.host.spec
    dtg.host.frame
    dtg.host.guard
    dtg.host.socket-path
    dtg.host.unix-fs
    dtg.host.claim
    dtg.host.host
    dtg.host.main
    dtg.command.version
    dtg.command.layout
    dtg.command.help
    dtg.command.fast-entry
    dtg.command.output
    dtg.command.install-plan
    dtg.command.install
    dtg.command.discover
    dtg.command.applescript
    dtg.command.which
    dtg.command.focus
    dtg.command.review-queue
    dtg.command.arguments
    dtg.command.run
    dtg.command.main
    dtg.main
    dtg.launch-host])

(defn -main [& _args]
  (let [classes-dir (fs/create-temp-dir {:path "/tmp" :prefix "dtg-aot-"})
        err-writer (StringWriter.)]
    (try
      ;; Pre-load external dependencies so warnings measured below come strictly
      ;; from compiling every dtg namespace with *warn-on-reflection* bound true.
      (doseq [dep '[clojure.data.json malli.core babashka.cli babashka.fs babashka.process]]
        (require dep))
      (binding [*compile-path* (str classes-dir)
                *warn-on-reflection* true
                *err* err-writer]
        (doseq [ns-sym dtg-namespaces]
          (compile ns-sym)))
      (let [warnings (->> (str/split-lines (str err-writer))
                          (filter #(str/includes? % "Reflection warning"))
                          vec)]
        (if (seq warnings)
          (do
            (binding [*out* *err*]
              (doseq [w warnings]
                (println w)))
            (System/exit 1))
          (println "Zero reflection warnings across" (count dtg-namespaces) "namespaces.")))
      (finally
        (fs/delete-tree classes-dir)))))
