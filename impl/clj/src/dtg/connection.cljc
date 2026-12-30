(ns dtg.connection
  "Pure native-port connection state machine for the extension service worker."
  (:require [dtg.protocol :as proto]))

(def reconnect-alarm "reconnect")
(def reconnect-period-minutes 0.5)
(def hello-timeout-ms 10000)

(def ^:private disconnected-state {"kind" "disconnected"})
(def ^:private connecting-state {"kind" "connecting"})
(def ^:private serving-state {"kind" "serving"})
(def ^:private stopped-state {"kind" "stopped"})

(def initial-state disconnected-state)

(defn- to-transition [state & effects]
  {"state" state
   "effects" (vec effects)})

(defn- log-effect [message]
  {"kind" "log" "message" message})

(defn- retry-later [message]
  (to-transition
   disconnected-state
   {"kind" "disconnect"}
   {"kind" "schedule-reconnect"}
   (log-effect message)))

(defn- on-hello [state hello]
  (if (not= "connecting" (get state "kind"))
    (to-transition state (log-effect "ignored a hello outside a new connection"))
    (if (contains? hello "protocol")
      (to-transition serving-state {"kind" "cancel-reconnect"})
      (if (= "unsupported-browser" (get hello "refused"))
        (to-transition
         stopped-state
         {"kind" "disconnect"}
         {"kind" "cancel-reconnect"}
         (log-effect "the host refused this browser as unsupported; stopping"))
        (retry-later "the host refused: another host serves the socket")))))

(defn- on-request [state envelope]
  (if (= "serving" (get state "kind"))
    (to-transition state {"kind" "handle" "envelope" envelope})
    (to-transition
     state
     {"kind" "post"
      "envelope" {"id" (get envelope "id")
                  "response" (proto/failure
                              "internal"
                              "the host sent a request before the extension accepted its hello")}})))

(defn- on-fault [state fault]
  (let [id (get fault "id")
        err-msg (get-in fault ["failure" "error" "message"])]
    (cond
      (and (= "connecting" (get state "kind")) (nil? id))
      (retry-later (str "the host's hello is not usable: " err-msg))

      (nil? id)
      (to-transition state (log-effect (str "a message from the host is not usable: " err-msg)))

      :else
      (to-transition state {"kind" "post"
                            "envelope" {"id" id
                                        "response" (get fault "failure")}}))))

(defn event-from-message
  "Classifies a raw message from the native host into a ConnectionEvent."
  [message]
  (let [checked (proto/validate-host-message message)]
    (if-not (get checked "ok")
      {"kind" "fault" "fault" (get checked "error")}
      (let [val (get checked "value")]
        (if (contains? val "hello")
          {"kind" "hello" "hello" (get val "hello")}
          {"kind" "request" "envelope" val})))))

(defn transition
  "Pure transition `(state, event) -> {\"state\" next-state, \"effects\" [...]}`."
  [state event]
  (let [ev-kind (get event "kind")
        st-kind (get state "kind")]
    (case ev-kind
      ("start" "alarm")
      (cond
        (= st-kind "disconnected")
        (to-transition connecting-state {"kind" "connect"} {"kind" "start-hello-timer"})

        (and (= ev-kind "alarm") (not= st-kind "connecting"))
        (to-transition state {"kind" "cancel-reconnect"})

        :else
        (to-transition state))

      "hello"
      (on-hello state (get event "hello"))

      "request"
      (on-request state (get event "envelope"))

      "fault"
      (on-fault state (get event "fault"))

      "disconnected"
      (if (or (= st-kind "connecting") (= st-kind "serving"))
        (let [reason (get event "reason")]
          (to-transition
           disconnected-state
           {"kind" "schedule-reconnect"}
           (log-effect (str "the host's port closed"
                            (if (nil? reason) "" (str ": " reason))))))
        (to-transition state))

      "hello-timeout"
      (if (= st-kind "connecting")
        (retry-later (str "the host sent no hello within " (quot hello-timeout-ms 1000) " seconds"))
        (to-transition state)))))
