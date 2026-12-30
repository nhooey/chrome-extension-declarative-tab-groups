(ns dtg.extension.commands
  "Protocol 2 `query` and `apply` command handler with 90-second deadline,
  cooperative `AbortSignal`, file-URL permission guard, and history summary."
  (:require [dtg.compile-apply :as compile-apply]
            [dtg.extension.narrow-tab-strip :as tab-strip]
            [dtg.extension.read-state :as read-state]
            [dtg.extension.run-steps :as run-steps]
            [dtg.history :as history]
            [dtg.protocol :as proto]
            [dtg.query :as query]))

(def request-deadline-ms 90000)

(defn- answer-fault [err]
  (proto/failure "internal"
                 (str "the extension failed to answer: " (tab-strip/message-of err))))

(defn- handle-query [services request]
  (let [meta-only? (= "meta" (get request "depth"))
        opts (cond-> {:meta-only? meta-only?}
               (query/query-needs-forms request)
               (assoc :form-targets :all))]
    (-> (read-state/observe-browser services (:versions services) opts)
        (.then
         (fn [browser-state]
           (let [resp (query/evaluate-query browser-state request)]
             {"response" resp
              "summary" (history/summarize-query request resp)})))
        (.catch
         (fn [err]
           (let [resp (answer-fault err)]
             {"response" resp
              "summary" (history/summarize-query request resp)}))))))

(defn- handle-apply [services request]
  (let [needs-file? (compile-apply/apply-needs-file-access request)
        file-p (if needs-file?
                 (tab-strip/allowed-file-scheme-access? (:tab-strip services))
                 (js/Promise.resolve true))
        state-p (read-state/observe-browser
                 services
                 (:versions services)
                 {:form-targets #(compile-apply/apply-form-target-ids % request)})]
    (-> (js/Promise.all #js [file-p state-p])
        (.then
         (fn [arr]
           (let [file-allowed? (boolean (aget arr 0))
                 browser-state (aget arr 1)
                 compiled (compile-apply/compile-apply browser-state request file-allowed?)]
             (case (get compiled "kind")
               "aborted"
               (let [resp (get compiled "failure")]
                 {"response" resp
                  "summary" (history/summarize-apply
                             request resp (get compiled "affectedTabs"))})

               "dry-run"
               (let [resp (get compiled "response")]
                 {"response" resp
                  "summary" (history/summarize-apply
                             request resp (get compiled "affectedTabs"))})

               "execute"
               (.then (run-steps/run-steps services compiled)
                      (fn [run-res]
                        (let [resp (get run-res "response")]
                          {"response" resp
                           "summary" (history/summarize-apply
                                      request resp (get run-res "affectedTabs"))})))))))
        (.catch
         (fn [err]
           (let [resp (answer-fault err)]
             {"response" resp
              "summary" (history/summarize-apply request resp [])}))))))

(defn- answer [services request]
  (case (get request "command")
    "query" (handle-query services request)
    "apply" (handle-apply services request)))

(defn handle-request
  "Answers one `query` or `apply` request within `request-deadline-ms`, aborting
  its cooperative `AbortSignal` once the deadline elapses."
  [services request]
  (let [deadline (js/AbortController.)
        timed-out (proto/failure
                   "internal"
                   (str "the extension did not answer within "
                        (/ request-deadline-ms 1000)
                        " seconds"))
        fallback {"response" timed-out
                  "summary" (if (= "query" (get request "command"))
                              (history/summarize-query request timed-out)
                              (history/summarize-apply request timed-out []))}]
    (-> (tab-strip/within
         (:clock services)
         request-deadline-ms
         (answer (assoc services :signal (.-signal deadline)) request)
         fallback)
        (.finally
         (fn []
           (.abort deadline
                   (js/Error.
                    (str "the request passed its deadline of "
                         (/ request-deadline-ms 1000)
                         " seconds"))))))))
