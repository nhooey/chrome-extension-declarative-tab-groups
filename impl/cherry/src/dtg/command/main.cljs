(ns dtg.command.main
  "CLI entrypoint for `declarative-tab-groups`."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:url" :refer [fileURLToPath]]
            [dtg.command.install :as install]
            [dtg.command.run :as run]))

(set! (.-exitCode js/process)
      (js-await
       (run/run-command
        {:args (vec (js/Array.from (.slice (.-argv js/process) 2)))
         :env (.-env js/process)
         :platform (.-platform js/process)
         :entry (fileURLToPath (.-url js/import.meta))
         :files install/node-files
         :stdin (.-stdin js/process)
         :stdout (.-stdout js/process)
         :stderr (.-stderr js/process)
         :deadline-ms run/response-deadline-ms})))
