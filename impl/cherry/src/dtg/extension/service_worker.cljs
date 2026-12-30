(ns dtg.extension.service-worker
  "Service worker runtime orchestrator: connects to the native-messaging host,
  serializes all `query` and `apply` requests from both the native port and the
  command console through one bounded FIFO queue, and persists capped command
  history to `chrome.storage.local`."
  (:require [dtg.connection :as conn]
            [dtg.extension.browser :as browser]
            [dtg.extension.commands :as commands]
            [dtg.extension.identity :as identity]
            [dtg.extension.narrow-tab-strip :as tab-strip]
            [dtg.extension.queue :as queue]
            [dtg.history :as history]
            [dtg.protocol :as proto]))

(defn- safe-post! [port envelope]
  (when (some? port)
    (try
      ((:post-message port) envelope)
      (catch :default _
        nil))))

(defn start-service-worker
  "Starts the service worker in a supported browser (Google Chrome or Brave).
  Returns `true` when started, or `false` when the browser is unsupported."
  [runtime]
  (let [brands (:brands runtime)]
    (if (or (nil? brands) (not (browser/supported-browser? brands)))
      false
      (let [conn-state (atom conn/initial-state)
            active-port (atom nil)
            entry-seq (atom 0)
            enqueue (queue/create-queue queue/max-waiting)
            services (:services runtime)
            history-store (:history runtime)
            persist-entry!
            (fn [entry]
              (-> ((:get history-store) history/history-storage-key)
                  (.then (fn [stored]
                           (let [existing (history/parse-stored-history
                                           (get stored history/history-storage-key))
                                 next-hist (history/append-history existing entry)]
                             ((:set history-store)
                              {history/history-storage-key next-hist}))))
                  (.catch (fn [_] nil))))
            execute-serialized!
            (fn [request source]
              (enqueue
               (fn []
                 (let [started ((:now (:clock services)))]
                   (-> (commands/handle-request services request)
                       (.then
                        (fn [handled]
                          (let [finished ((:now (:clock services)))
                                seq-num (swap! entry-seq inc)
                                entry (history/create-history-entry
                                       {"id" (str finished "-" seq-num)
                                        "at" finished
                                        "durationMs" (- finished started)
                                        "source" source
                                        "request" request
                                        "response" (get handled "response")
                                        "summary" (get handled "summary")})]
                            (.then (persist-entry! entry)
                                   (fn [_] (get handled "response")))))))))
               (fn []
                 (proto/failure
                  "busy"
                  (str queue/max-waiting " requests already wait in the queue")))))
            handle-console!
            (fn [raw-msg]
              (if-not (map? raw-msg)
                (js/Promise.resolve {"ok" false "error" "invalid console message"})
                (case (get raw-msg "type")
                  "clear-history"
                  (-> ((:set history-store) {history/history-storage-key []})
                      (.then (fn [_] {"ok" true "cleared" true})
                             (fn [err] {"ok" false "error" (tab-strip/message-of err)})))

                  "execute"
                  (let [checked (proto/validate-request (get raw-msg "request"))]
                    (if-not (get checked "ok")
                      (js/Promise.resolve {"ok" true "response" (get checked "error")})
                      (.then (execute-serialized! (get checked "value") "console")
                             (fn [resp] {"ok" true "response" resp}))))

                  (js/Promise.resolve
                   {"ok" false
                    "error" (str "unknown console message type " (get raw-msg "type"))}))))]
        (letfn [(answer-native! [to-port envelope]
                  (.then (execute-serialized! (get envelope "request") "native-host")
                         (fn [resp]
                           (safe-post! to-port {"id" (get envelope "id")
                                                "response" resp}))))
                (connect! []
                  (try
                    (let [opened ((:connect-native runtime) identity/native-host-name)]
                      (reset! active-port opened)
                      ((:on-message opened)
                       (fn [msg]
                         (when (identical? @active-port opened)
                           (dispatch! (conn/event-from-message msg)))))
                      ((:on-disconnect opened)
                       (fn []
                         (when (identical? @active-port opened)
                           (reset! active-port nil)
                           (dispatch! {"kind" "disconnected"
                                       "reason" ((:last-error runtime))})))))
                    (catch :default err
                      (reset! active-port nil)
                      (dispatch! {"kind" "disconnected"
                                  "reason" (tab-strip/message-of err)}))))
                (perform! [effect]
                  (case (get effect "kind")
                    "connect"
                    (connect!)

                    "start-hello-timer"
                    (let [waiting @active-port]
                      (when (some? waiting)
                        (.then ((:sleep (:clock services)) conn/hello-timeout-ms)
                               (fn [_]
                                 (when (identical? @active-port waiting)
                                   (dispatch! {"kind" "hello-timeout"}))))))

                    "disconnect"
                    (let [closing @active-port]
                      (reset! active-port nil)
                      (when (some? closing)
                        (try
                          ((:disconnect closing))
                          (catch :default _
                            nil))))

                    "schedule-reconnect"
                    ((:create (:alarms runtime))
                     conn/reconnect-alarm
                     {"periodInMinutes" conn/reconnect-period-minutes})

                    "cancel-reconnect"
                    ((:clear (:alarms runtime)) conn/reconnect-alarm)

                    "handle"
                    (answer-native! @active-port (get effect "envelope"))

                    "post"
                    (safe-post! @active-port (get effect "envelope"))

                    "log"
                    ((:log runtime) (get effect "message"))))
                (dispatch! [event]
                  (let [step (conn/transition @conn-state event)]
                    (reset! conn-state (get step "state"))
                    (doseq [eff (get step "effects")]
                      (perform! eff))))]
          ((:on-startup runtime) (fn [] (dispatch! {"kind" "start"})))
          ((:on-installed runtime) (fn [] (dispatch! {"kind" "start"})))
          ((:on-alarm (:alarms runtime))
           (fn [alarm-name]
             (when (= conn/reconnect-alarm alarm-name)
               (dispatch! {"kind" "alarm"}))))
          (when-let [on-console (:on-console-message runtime)]
            (on-console handle-console!))
          (when-let [on-action (:on-action-clicked runtime)]
            (on-action (fn []
                         (when-let [open-fn (:open-console runtime)]
                           (open-fn)))))
          (dispatch! {"kind" "start"})
          true)))))
