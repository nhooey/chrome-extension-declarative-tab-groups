(ns dtg.command.main
  "CLI entry point for `declarative-tab-groups`."
  (:require [dtg.command.install :as install]
            [dtg.command.run :as run]))

(set! *warn-on-reflection* true)

(defn run-cli
  "Runs the `declarative-tab-groups` CLI with `args` and returns its exit code."
  ^long [args]
  (run/run-command
   {:args (vec args)
    :env (into {} (System/getenv))
    :platform (run/current-platform)
    :entry (run/default-entry-path)
    :files install/nio-files
    :stdin System/in
    :stdout System/out
    :stderr System/err
    :deadline-ms run/response-deadline-ms}))

(defn -main [& args]
  (System/exit (int (run-cli args))))
