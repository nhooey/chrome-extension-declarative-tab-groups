(ns dtg.host.main
  "Native-messaging host entrypoint started by Google Chrome or Brave."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:child_process" :refer [execFile]]
            ["node:os" :refer [endianness]]
            [clojure.string :as str]
            [dtg.host.host :as host]))

(defn- parent-executable []
  (js/Promise.
   (fn [resolve _reject]
     (execFile "/bin/ps"
               #js ["-o" "comm=" "-p" (str (.-ppid js/process))]
               (fn [err stdout _stderr]
                 (resolve
                  (if (nil? err)
                    (if (str/ends-with? stdout "\n")
                      (subs stdout 0 (dec (count stdout)))
                      stdout)
                    nil)))))))

(.exit js/process (js-await (host/run (host/process-io parent-executable (endianness)))))
