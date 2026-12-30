(ns dtg.host.main
  "Production entry point for the native-messaging host. Always verifies its
  parent process via `/bin/ps` + `ProcessHandle`."
  (:require [dtg.host.guard :as guard]
            [dtg.host.host :as host]))

(set! *warn-on-reflection* true)

(defn run-host
  "Runs the native-messaging host with `args` and returns its exit code."
  ^long [args]
  (let [io (assoc (host/process-io guard/parent-executable)
                  :args (vec args))]
    (host/run io)))

(defn -main [& args]
  (System/exit (int (run-host args))))
