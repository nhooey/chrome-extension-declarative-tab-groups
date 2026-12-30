(ns dtg.router
  "Pure routing state machine between AF_UNIX socket clients and the native-messaging
  port, preserving per-client FIFO response order regardless of extension reply order."
  (:require [dtg.json :as json]
            [dtg.lines :as lines]
            [dtg.protocol :as proto]))

(def request-timeout-ms 120000)

(def initial-router-state
  {"nextId" 1
   "clients" (array-map)
   "pending" (array-map)
   "stopped" false})

(defn- unchanged [state]
  {"state" state
   "effects" []})

(defn- with-client [clients id client]
  (if (nil? client)
    (into (array-map) (remove (fn [[k _]] (= k id))) clients)
    (assoc clients id client)))

(defn- without-pending [pending ids]
  (let [drop-set (set ids)]
    (into (array-map) (remove (fn [[k _]] (contains? drop-set k))) pending)))

(defn- ready-slot [response]
  {"kind" "ready"
   "line" (proto/encode response)})

(defn- flush-client [state id]
  (let [clients (get state "clients")
        client (get clients id)]
    (if (nil? client)
      (unchanged state)
      (let [q (vec (get client "queue"))
            waiting-idx (loop [i 0]
                          (cond
                            (>= i (count q)) -1
                            (= "waiting" (get (nth q i) "kind")) i
                            :else (recur (inc i))))
            ready (if (neg? waiting-idx) q (subvec q 0 waiting-idx))
            rem-queue (subvec q (count ready))
            writes (into []
                         (keep (fn [slot]
                                 (when (= "ready" (get slot "kind"))
                                   {"kind" "write-line"
                                    "client" id
                                    "line" (get slot "line")})))
                         ready)
            done? (and (true? (get client "closing"))
                       (empty? rem-queue))]
        {"state" (assoc state
                        "clients" (with-client clients
                                    id
                                    (if done?
                                      nil
                                      (assoc client "queue" rem-queue))))
         "effects" (if done?
                     (conj writes {"kind" "close-client" "client" id})
                     writes)}))))

(defn- fill-slot [client id response]
  (update client "queue"
          (fn [q]
            (mapv (fn [slot]
                    (if (and (= "waiting" (get slot "kind"))
                             (= id (get slot "id")))
                      (ready-slot response)
                      slot))
                  q))))

(defn- answer [state id response]
  (let [pending (get state "pending")]
    (when (contains? pending id)
      (let [client-id (get pending id)
            next-pending (without-pending pending [id])
            clients (get state "clients")
            client (get clients client-id)]
        (if (nil? client)
          {"state" (assoc state "pending" next-pending)
           "effects" []}
          (flush-client
           (assoc state
                  "pending" next-pending
                  "clients" (with-client clients client-id (fill-slot client id response)))
           client-id))))))

(defn- then-effects [first-effects next-transition]
  {"state" (get next-transition "state")
   "effects" (into (vec first-effects) (get next-transition "effects"))})

(def ^:private overflow-failure
  (proto/failure
   "invalid-request"
   (str "the request line is longer than " proto/max-request-line-bytes " bytes")))

(defn- take-lines [state id client line-strs closing? overflow?]
  (let [next-id (get state "nextId")
        parsed (vec
                (map-indexed
                 (fn [idx line]
                   (let [req (proto/parse-request line)
                         req-id (str (+ next-id idx))]
                     (if (get req "ok")
                       {:slot {"kind" "waiting" "id" req-id}
                        :envelope {"id" req-id "request" (get req "value")}}
                       {:slot (ready-slot (get req "error"))
                        :envelope nil})))
                 line-strs))
        envelopes (into [] (keep :envelope) parsed)
        next-pending (reduce (fn [acc env]
                               (assoc acc (get env "id") id))
                             (get state "pending")
                             envelopes)
        next-queue (cond-> (into (vec (get client "queue")) (map :slot) parsed)
                     overflow? (conj (ready-slot overflow-failure)))
        pre-effects (into []
                          (mapcat (fn [env]
                                    [{"kind" "write-frame" "message" env}
                                     {"kind" "start-timer" "id" (get env "id")}]))
                          envelopes)]
    (then-effects
     pre-effects
     (flush-client
      (assoc state
             "nextId" (+ next-id (count line-strs))
             "pending" next-pending
             "clients" (with-client (get state "clients")
                         id
                         (assoc client
                                "queue" next-queue
                                "closing" (or (true? (get client "closing"))
                                              closing?
                                              overflow?))))
      id))))

(defn- on-data [state id chunk]
  (let [client (get-in state ["clients" id])]
    (if (or (nil? client) (true? (get client "closing")))
      (unchanged state)
      (let [split (lines/split-lines (get client "lines") chunk proto/max-request-line-bytes)]
        (take-lines state
                    id
                    (assoc client "lines" (get split "state"))
                    (get split "lines")
                    false
                    (true? (get split "overflow")))))))

(defn- on-ended [state id]
  (let [client (get-in state ["clients" id])]
    (if (or (nil? client) (true? (get client "closing")))
      (unchanged state)
      (let [last-line (lines/finish-lines (get client "lines"))]
        (take-lines state
                    id
                    (assoc client "lines" lines/initial-line-state)
                    (if (nil? last-line) [] [last-line])
                    true
                    false)))))

(defn- on-closed [state id]
  (let [clients (get state "clients")]
    (if-not (contains? clients id)
      (unchanged state)
      (let [pending (get state "pending")
            abandoned (into []
                            (keep (fn [[req-id cid]]
                                    (when (= cid id) req-id)))
                            pending)]
        {"state" (assoc state
                        "clients" (with-client clients id nil)
                        "pending" (without-pending pending abandoned))
         "effects" (mapv (fn [req-id]
                           {"kind" "cancel-timer" "id" req-id})
                         abandoned)}))))

(defn- log-effect [message]
  {"kind" "log" "message" message})

(defn- on-extension-message [state text]
  (let [parsed (json/parse-json text)]
    (if-not (get parsed "ok")
      {"state" state
       "effects" [(log-effect "a message from the extension is not JSON")]}
      (let [checked (proto/validate-extension-message (get parsed "value"))]
        (if (get checked "ok")
          (let [val (get checked "value")
                id (get val "id")
                response (get val "response")
                answered (answer state id response)]
            (if (nil? answered)
              {"state" state
               "effects" [(log-effect
                           (str "the extension answered request "
                                (json/write-json id)
                                ", which nobody is waiting for"))]}
              (then-effects [{"kind" "cancel-timer" "id" id}] answered)))
          (let [err (get checked "error")
                id (get err "id")
                fault (get err "failure")
                report (log-effect
                        (str "a message from the extension is not usable: "
                             (get-in fault ["error" "message"])))
                answered (when (some? id) (answer state id fault))]
            (if (or (nil? id) (nil? answered))
              {"state" state
               "effects" [report]}
              (then-effects [report {"kind" "cancel-timer" "id" id}] answered))))))))

(defn seconds-text
  "Formats milliseconds as seconds text matching TypeScript (`1 second`, `120 seconds`, `0.2 seconds`)."
  [ms]
  (if (== ms 1000)
    "1 second"
    #?(:cljs (str (/ ms 1000) " seconds")
       :default (let [secs (/ (double ms) 1000.0)
                      s (if (== secs (Math/rint secs))
                          (str (long secs))
                          (str secs))]
                  (str s " seconds")))))

(defn- on-timeout [state id after-ms]
  (or (answer state
              id
              (proto/failure
               "internal"
               (str "the extension did not answer within " (seconds-text after-ms))))
      (unchanged state)))

(def ^:private not-connected-failure
  (proto/failure
   "not-connected"
   "Chrome closed the connection to the extension before it answered"))

(defn- on-port-closed [state]
  (let [ids (vec (keys (get state "pending")))
        answered (reduce
                  (fn [done id]
                    (then-effects
                     (get done "effects")
                     (or (answer (get done "state") id not-connected-failure)
                         (unchanged (get done "state")))))
                  (unchanged state)
                  ids)
        rem-clients (vec (keys (get-in answered ["state" "clients"])))
        closes (mapv (fn [cid] {"kind" "close-client" "client" cid}) rem-clients)]
    {"state" (assoc (get answered "state")
                    "clients" (array-map)
                    "pending" (array-map)
                    "stopped" true)
     "effects" (-> (mapv (fn [id] {"kind" "cancel-timer" "id" id}) ids)
                   (into (get answered "effects"))
                   (into closes)
                   (conj {"kind" "stop"}))}))

(defn route
  "Pure router transition `(state, event) -> {\"state\" next-state, \"effects\" [...]}`."
  [state event]
  (if (true? (get state "stopped"))
    (unchanged state)
    (case (get event "kind")
      "client-connected"
      (let [cid (get event "client")
            clients (get state "clients")]
        (if (contains? clients cid)
          (unchanged state)
          {"state" (assoc state
                          "clients" (with-client clients
                                      cid
                                      {"lines" lines/initial-line-state
                                       "queue" []
                                       "closing" false}))
           "effects" []}))

      "data"
      (on-data state (get event "client") (get event "chunk"))

      "client-ended"
      (on-ended state (get event "client"))

      "client-closed"
      (on-closed state (get event "client"))

      "extension-message"
      (on-extension-message state (get event "text"))

      "timeout"
      (on-timeout state (get event "id") (get event "afterMs"))

      "port-closed"
      (on-port-closed state))))
