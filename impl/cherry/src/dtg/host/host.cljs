(ns dtg.host.host
  "Node 26 AF_UNIX native-messaging host edge: verifies parent browser and
  extension origin, claims and binds a 0600 socket in a 0700 folder, and
  connects framed stdio and socket clients to the pure router."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:crypto" :refer [randomBytes]]
            ["node:fs/promises" :as fsp]
            ["node:net" :as net]
            ["node:path" :as path]
            [clojure.string :as str]
            [dtg.host.claim :as claim]
            [dtg.host.frame :as frame]
            [dtg.host.guard :as guard]
            [dtg.host.socket-path :as sp]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.router :as router]))

(def ^:private close-grace-ms 1000)
(def ^:private probe-ms 2000)
(def ^:private dir-mode 0x1c0)
(def ^:private sock-mode 0x180)
(def ^:private claim-name-pattern #"^\.[0-9a-f]{8}\.claim$")
(def ^:private temp-name-pattern #"^\.[0-9a-f]{8}\.new$")

(defn process-io
  "Builds the default HostIo map from the live Node process."
  ([parent-executable byte-order]
   (process-io parent-executable byte-order router/request-timeout-ms))
  ([parent-executable byte-order request-timeout-ms]
   (process-io parent-executable
               byte-order
               request-timeout-ms
               (vec (js/Array.from (.slice (.-argv js/process) 2)))))
  ([parent-executable byte-order request-timeout-ms args]
   {:args (vec args)
    :env (.-env js/process)
    :uid (if (fn? (.-getuid js/process)) (.getuid js/process) -1)
    :pid (.-pid js/process)
    :byte-order byte-order
    :stdin (.-stdin js/process)
    :stdout (.-stdout js/process)
    :stderr (.-stderr js/process)
    :parent-executable parent-executable
    :on-stop-signal (fn [listener]
                      (.on js/process "SIGTERM" listener)
                      (.on js/process "SIGINT" listener))
    :request-timeout-ms request-timeout-ms}))

(defn- message-of [err]
  (or (ex-message err) (str err)))

(defn- code-of [err]
  (when (some? err)
    (when-let [c (.-code err)]
      (str c))))

(defn- listen [server sock-path]
  (js/Promise.
   (fn [resolve _reject]
     (let [on-err-ref (atom nil)
           on-listen-ref (atom nil)]
       (reset! on-err-ref
               (fn [err]
                 (.off server "listening" @on-listen-ref)
                 (resolve err)))
       (reset! on-listen-ref
               (fn []
                 (.off server "error" @on-err-ref)
                 (resolve nil)))
       (.once server "error" @on-err-ref)
       (.once server "listening" @on-listen-ref)
       (.listen server sock-path)))))

(defn- probe [sock-path]
  (js/Promise.
   (fn [resolve _reject]
     (let [socket (net/createConnection sock-path)
           timer (js/setTimeout
                  (fn []
                    (.destroy socket)
                    (resolve "answered"))
                  probe-ms)]
       (.once socket "connect"
              (fn []
                (js/clearTimeout timer)
                (.destroy socket)
                (resolve "answered")))
       (.once socket "error"
              (fn [err]
                (js/clearTimeout timer)
                (let [c (code-of err)]
                  (resolve (cond
                             (= c "ECONNREFUSED") "refused"
                             (= c "ENOENT") "gone"
                             :else "answered")))))))))

(defn- ^:async remove-if-present [target-path]
  (try
    (js-await (fsp/unlink target-path))
    (catch :default err
      (when (not= "ENOENT" (code-of err))
        (throw err)))))

(defn- close-server [server]
  (js/Promise.
   (fn [resolve _reject]
     (.close server (fn [] (resolve nil))))))

(defn- ^:async sockets-named [sock-path pattern]
  (let [folder (path/dirname sock-path)
        bname (path/basename sock-path)
        entries (vec (js/Array.from (js-await (fsp/readdir folder))))
        named (into []
                    (comp (filter (fn [entry]
                                    (and (str/starts-with? entry bname)
                                         (some? (re-matches pattern (subs entry (count bname)))))))
                          (map #(path/join folder %)))
                    entries)]
    (loop [idx 0
           acc []]
      (if (>= idx (count named))
        acc
        (let [p (nth named idx)
              is-sock? (try
                         (.isSocket (js-await (fsp/lstat p)))
                         (catch :default _ false))]
          (recur (inc idx) (if is-sock? (conj acc p) acc)))))))

(defn- ^:async remove-stale-temporaries [sock-path]
  (let [temps (js-await (sockets-named sock-path temp-name-pattern))]
    (loop [idx 0]
      (when (< idx (count temps))
        (let [t (nth temps idx)]
          (when (= "refused" (js-await (probe t)))
            (js-await (remove-if-present t))))
        (recur (inc idx))))))

(defn- ^:async create-claim-file [sock-path claim-server token claim-path]
  (js-await (remove-stale-temporaries sock-path))
  (let [temp-path (str sock-path "." token ".new")
        err (js-await (listen claim-server temp-path))]
    (when (some? err)
      (throw err))
    (js-await (fsp/rename temp-path claim-path))
    claim-path))

(defn- ^:async close-claim-file [claim-server claim-path]
  (js-await (close-server claim-server))
  (js-await (remove-if-present claim-path)))

(defn- ^:async inspect-socket-file [sock-path]
  (let [st (try
             (js-await (fsp/lstat sock-path))
             (catch :default _ nil))]
    (cond
      (nil? st) "absent"
      (.isSocket st) "socket"
      :else "other")))

(defn- ^:async bind-socket-file [server sock-path]
  (let [err (js-await (listen server sock-path))]
    (cond
      (nil? err) {"kind" "bound"}
      (= "EADDRINUSE" (code-of err)) {"kind" "in-use"}
      :else {"kind" "problem" "message" (message-of err)})))

(defn- ^:async refuse-hello [write-frame refused]
  (js-await (write-frame {"hello" {"refused" refused}}))
  1)

(defn- socket-edge [sock-path server]
  (let [token (.toString (randomBytes 4) "hex")
        claim-path (str sock-path "." token ".claim")
        claim-server (net/createServer (fn [conn] (.destroy conn)))]
    {:create-claim #(create-claim-file sock-path claim-server token claim-path)
     :list-claims (fn [] (sockets-named sock-path claim-name-pattern))
     :probe-claim probe
     :remove-claim remove-if-present
     :close-claim #(close-claim-file claim-server claim-path)
     :inspect-socket #(inspect-socket-file sock-path)
     :probe-socket (fn [] (probe sock-path))
     :remove-socket (fn [] (remove-if-present sock-path))
     :bind-socket #(bind-socket-file server sock-path)
     :close-socket (fn [] (js/Promise.resolve (.close server)))}))

(defn- ^:async prepare-folder [folder uid]
  (try
    (js-await (fsp/mkdir folder #js {:recursive true :mode dir-mode}))
    (let [st (js-await (fsp/lstat folder))]
      (sp/folder-problem folder
                         {:directory? (.isDirectory st)
                          :symbolic-link? (.isSymbolicLink st)
                          :uid (.-uid st)
                          :mode (.-mode st)}
                         uid))
    (catch :default err
      (str "cannot create " folder ": " (message-of err)))))

(defn- ^:async serve-bound-socket [io server edge report write-frame]
  (let [stdout (:stdout io)
        stdin (:stdin io)
        byte-order (:byte-order io)
        state-atom (atom router/initial-router-state)
        frames-atom (atom frame/initial-frame-state)
        exit-atom (atom 0)
        next-client-atom (atom 1)
        sockets-atom (atom {})
        timers-atom (atom {})
        stopped-fn-atom (atom (fn [] nil))
        stopping (js/Promise.
                  (fn [resolve _reject]
                    (reset! stopped-fn-atom #(resolve nil))))
        timeout-ms (:request-timeout-ms io)]
    (letfn [(perform [effect]
              (case (get effect "kind")
                "write-frame"
                (write-frame (get effect "message"))

                "write-line"
                (when-let [s (get @sockets-atom (get effect "client"))]
                  (.write s (get effect "line")))

                "close-client"
                (when-let [s (get @sockets-atom (get effect "client"))]
                  (.end s))

                "start-timer"
                (let [req-id (get effect "id")
                      handle (js/setTimeout
                              (fn []
                                (swap! timers-atom dissoc req-id)
                                (dispatch {"kind" "timeout"
                                           "id" req-id
                                           "afterMs" timeout-ms}))
                              timeout-ms)]
                  (swap! timers-atom assoc req-id handle))

                "cancel-timer"
                (let [req-id (get effect "id")]
                  (when-let [h (get @timers-atom req-id)]
                    (js/clearTimeout h))
                  (swap! timers-atom dissoc req-id))

                "log"
                (report (get effect "message"))

                "stop"
                (@stopped-fn-atom)))
            (dispatch [event]
              (let [next-step (router/route @state-atom event)]
                (reset! state-atom (get next-step "state"))
                (doseq [eff (get next-step "effects")]
                  (perform eff))))]
      (.on server "connection"
           (fn [socket]
             (let [cid @next-client-atom]
               (swap! next-client-atom inc)
               (swap! sockets-atom assoc cid socket)
               (dispatch {"kind" "client-connected" "client" cid})
               (.on socket "data"
                    (fn [chunk]
                      (dispatch {"kind" "data" "client" cid "chunk" chunk})))
               (.on socket "end"
                    (fn []
                      (dispatch {"kind" "client-ended" "client" cid})))
               (.on socket "error" (fn [_] nil))
               (.on socket "close"
                    (fn []
                      (swap! sockets-atom dissoc cid)
                      (dispatch {"kind" "client-closed" "client" cid}))))))
      (.on stdin "data"
           (fn [chunk]
             (let [decoded (frame/decode-frames @frames-atom chunk byte-order)]
               (reset! frames-atom (get decoded "state"))
               (doseq [text (get decoded "messages")]
                 (dispatch {"kind" "extension-message" "text" text}))
               (when-let [err (get decoded "error")]
                 (report err)
                 (reset! exit-atom 1)
                 (dispatch {"kind" "port-closed"})))))
      (.on stdin "end" (fn [] (dispatch {"kind" "port-closed"})))
      (.on stdin "error" (fn [_] (dispatch {"kind" "port-closed"})))
      (.on stdout "error" (fn [_] (dispatch {"kind" "port-closed"})))
      ((:on-stop-signal io) (fn [] (dispatch {"kind" "port-closed"})))

      (js-await (write-frame {"hello" {"protocol" proto/protocol-version}}))
      (js-await stopping)

      (.pause stdin)
      (doseq [[_ timer] @timers-atom]
        (js/clearTimeout timer))
      (js-await (claim/release-socket edge))
      (let [open-sockets (vec (vals @sockets-atom))
            wait-all (js/Promise.all
                      (clj->js
                       (mapv (fn [s]
                               (js/Promise.
                                (fn [resolve _]
                                  (if (.-destroyed s)
                                    (resolve nil)
                                    (.once s "close" (fn [] (resolve nil)))))))
                             open-sockets)))
            grace (js/Promise.
                   (fn [resolve _]
                     (js/setTimeout #(resolve nil) close-grace-ms)))]
        (js-await (js/Promise.race #js [wait-all grace]))
        (doseq [s (vals @sockets-atom)]
          (.destroy s)))
      (js-await (js/Promise.
                 (fn [resolve _]
                   (.write stdout "" (fn [] (resolve nil))))))
      @exit-atom)))

(defn ^:async run
  "Runs the native-messaging host and resolves to its integer exit code."
  [io]
  (let [stderr (:stderr io)
        stdout (:stdout io)
        byte-order (:byte-order io)
        report (fn [msg]
                 (.write stderr (str "declarative-tab-groups-host: " msg "\n")))
        write-frame (fn [message]
                      (js/Promise.
                       (fn [resolve _reject]
                         (.write stdout
                                 (frame/encode-frame message byte-order)
                                 (fn [] (resolve nil))))))
        refuse #(refuse-hello write-frame %)
        parent (try
                 (js-await ((:parent-executable io)))
                 (catch :default _ nil))
        browser (guard/browser-from-executable parent)]
    (if (nil? browser)
      (do
        (report (str "refusing to serve: the browser that started the host is neither Google Chrome nor Brave ("
                     (or parent "unknown") ")"))
        (js-await (refuse "unsupported-browser")))
      (let [first-arg (first (:args io))]
        (if-not (guard/extension-origin? first-arg)
          (do
            (report (str "refusing to serve: started for "
                         (json/write-json (or first-arg ""))
                         ", not this tool's extension"))
            1)
          (let [path-res (sp/host-socket-path (:env io) browser (or (:pid io) (.-pid js/process)))]
            (if-not (get path-res "ok")
              (do
                (report (get path-res "error"))
                1)
              (let [sock-path (get path-res "value")
                    problem (js-await (prepare-folder (sp/socket-folder sock-path) (:uid io)))]
                (if (some? problem)
                  (do
                    (report (str "refusing to serve: " problem))
                    1)
                  (let [server (net/createServer #js {:allowHalfOpen true})
                        edge (socket-edge sock-path server)
                        bound (try
                                (js-await (claim/claim-socket edge))
                                (catch :default err
                                  (try
                                    (js-await ((:close-claim edge)))
                                    (catch :default _ nil))
                                  {"kind" "problem" "message" (message-of err)}))]
                    (cond
                      (= "in-use" (get bound "kind"))
                      (do
                        (report (str "another host serves " sock-path))
                        (js-await (refuse "socket-in-use")))

                      (= "problem" (get bound "kind"))
                      (do
                        (report (str "cannot listen on " sock-path ": " (get bound "message")))
                        1)

                      :else
                      (let [chmod-err (try
                                        (js-await (fsp/chmod sock-path sock-mode))
                                        nil
                                        (catch :default err err))]
                        (if (some? chmod-err)
                          (do
                            (report (str "cannot make " sock-path " private: " (message-of chmod-err)))
                            (js-await (claim/release-socket edge))
                            1)
                          (js-await (serve-bound-socket io server edge report write-frame)))))))))))))))
