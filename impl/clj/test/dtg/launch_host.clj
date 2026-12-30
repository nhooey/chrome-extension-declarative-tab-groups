(ns dtg.launch-host
  "Test-only launcher matching `impl/ts/tests/helpers/launch-host.ts`: runs the
  real native-messaging host with a simulated Google Chrome parent lookup so
  black-box conformance tests can drive the host over stdio pipes without
  weakening production `dtg.host.guard`."
  (:require [dtg.host.frame :as frame]
            [dtg.host.host :as host]
            [dtg.router :as router]))

(set! *warn-on-reflection* true)

(def ^:private google-chrome
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")

(defn -main [& raw-args]
  (let [args (vec raw-args)
        shortened? (= "--request-timeout-ms" (first args))
        timeout-ms (if shortened?
                     (Long/parseLong (second args))
                     router/request-timeout-ms)
        host-args (if shortened? (subvec args 2) args)
        io (-> (host/process-io (constantly google-chrome)
                                (frame/native-byte-order)
                                timeout-ms)
               (assoc :args host-args))]
    (System/exit (int (host/run io)))))
