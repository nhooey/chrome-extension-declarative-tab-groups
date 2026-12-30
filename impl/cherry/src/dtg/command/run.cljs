(ns dtg.command.run
  "CLI execution edge: discovers live AF_UNIX host sockets, exchanges one
  NDJSON request/response line, and dispatches all subcommands."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:fs/promises" :as fsp]
            ["node:net" :as net]
            ["node:os" :refer [homedir]]
            ["node:path" :as path]
            ["node:stream" :refer [PassThrough Writable]]
            [dtg.command.applescript :as as]
            [dtg.command.arguments :as args]
            [dtg.command.focus :as focus]
            [dtg.command.help :as help]
            [dtg.command.install :as install]
            [dtg.command.layout :as layout]
            [dtg.command.output :as out]
            [dtg.command.review-queue :as rq]
            [dtg.command.which :as which]
            [dtg.discover :as discover]
            [dtg.host.frame :as frame]
            [dtg.host.socket-path :as sp]
            [dtg.lines :as lines]
            [dtg.protocol :as proto]
            [dtg.router :as router]))

(def response-deadline-ms (+ router/request-timeout-ms 10000))
(def ^:private probe-timeout-ms 1000)

(defn- write-stream [stream text]
  (if (or (nil? text) (= text ""))
    (js/Promise.resolve nil)
    (js/Promise.
     (fn [resolve _reject]
       (.write stream text (fn [] (resolve nil)))))))

(defn- read-all [stream]
  (js/Promise.
   (fn [resolve reject]
     (let [chunks (atom [])]
       (.on stream "data"
            (fn [chunk]
              (swap! chunks conj
                     (if (js/Buffer.isBuffer chunk)
                       chunk
                       (js/Buffer.from (str chunk))))))
       (.on stream "end"
            (fn []
              (resolve (.toString (js/Buffer.concat (clj->js @chunks)) "utf8"))))
       (.on stream "error" reject)))))

(defn- message-of [err]
  (or (ex-message err) (str err)))

(defn- code-of [err]
  (when (some? err)
    (when-let [c (.-code err)]
      (str c))))

(defn- probe-socket [sock-path]
  (js/Promise.
   (fn [resolve _reject]
     (let [socket (net/createConnection sock-path)
           timer (js/setTimeout
                  (fn []
                    (.destroy socket)
                    (resolve "other"))
                  probe-timeout-ms)]
       (.once socket "connect"
              (fn []
                (js/clearTimeout timer)
                (.destroy socket)
                (resolve "alive")))
       (.once socket "error"
              (fn [err]
                (js/clearTimeout timer)
                (let [c (code-of err)]
                  (resolve (cond
                             (= c "ECONNREFUSED") "refused"
                             (= c "ENOENT") "gone"
                             :else "other")))))))))

(defn- ^:async prune-if-socket [sock-path]
  (try
    (when (.isSocket (js-await (fsp/lstat sock-path)))
      (js-await (fsp/unlink sock-path)))
    (catch :default _
      nil)))

(defn ^:async discover-live-hosts
  "Discovers live host sockets under `<hosts-folder>`, pruning stale sockets."
  [env]
  (let [folder-res (sp/hosts-folder env)]
    (if-not (get folder-res "ok")
      folder-res
      (let [folder (get folder-res "value")
            entries-res (try
                          {:ok true
                           :entries (vec (js/Array.from (js-await (fsp/readdir folder))))}
                          (catch :default err
                            (if (= "ENOENT" (code-of err))
                              {:ok true :entries []}
                              {:ok false
                               :error (str "cannot read " folder ": " (message-of err))})))]
        (if-not (:ok entries-res)
          {"ok" false "error" (:error entries-res)}
          (let [candidates (into []
                                 (keep (fn [entry]
                                         (when-let [parsed (sp/parse-instance-socket-name entry)]
                                           {"browser" (get parsed "browser")
                                            "pid" (get parsed "pid")
                                            "path" (path/join folder entry)})))
                                 (:entries entries-res))
                probed (loop [idx 0
                              acc []]
                         (if (>= idx (count candidates))
                           acc
                           (let [c (nth candidates idx)
                                 st (js-await (probe-socket (get c "path")))]
                             (recur (inc idx) (conj acc {:candidate c :status st})))))]
            (loop [idx 0]
              (when (< idx (count probed))
                (let [{:keys [candidate status]} (nth probed idx)]
                  (when (= status "refused")
                    (js-await (prune-if-socket (get candidate "path")))))
                (recur (inc idx))))
            {"ok" true
             "value" (into []
                           (comp (filter #(= "alive" (:status %)))
                                 (map :candidate))
                           probed)}))))))

(defn- ^:async read-payload-text [cmd stdin]
  (case (:command cmd)
    "status" nil
    "query" (when-let [w (:where cmd)]
              (if (= "inline" (:kind w))
                (:text w)
                (if (= "-" (:path w))
                  (js-await (read-all stdin))
                  (js-await (fsp/readFile (:path w) "utf8")))))
    "apply" (if (= "-" (:from cmd))
              (js-await (read-all stdin))
              (js-await (fsp/readFile (:from cmd) "utf8")))))

(defn- exchange [sock-path request deadline-ms]
  (js/Promise.
   (fn [resolve _reject]
     (let [line-state (atom lines/initial-line-state)
           settled? (atom false)
           socket-ref (atom nil)
           timer-ref (atom nil)
           settle (fn [outcome]
                    (when-not @settled?
                      (reset! settled? true)
                      (when-let [t @timer-ref] (js/clearTimeout t))
                      (when-let [s @socket-ref] (.destroy s))
                      (resolve outcome)))]
       (reset! timer-ref
               (js/setTimeout
                (fn []
                  (settle {:kind "not-connected"
                           :message (str "the host at " sock-path " did not answer within "
                                         (/ deadline-ms 1000) " seconds")}))
                deadline-ms))
       (let [socket (net/createConnection
                     sock-path
                     (fn []
                       (.write @socket-ref (proto/encode request))))]
         (reset! socket-ref socket)
         (.on socket "data"
              (fn [chunk]
                (let [split (lines/split-lines @line-state chunk frame/max-frame-bytes)
                      first-line (first (get split "lines"))]
                  (reset! line-state (get split "state"))
                  (cond
                    (some? first-line)
                    (settle {:kind "line" :line first-line})

                    (true? (get split "overflow"))
                    (settle {:kind "not-connected"
                             :message (str "the host's response is longer than "
                                           frame/max-frame-bytes " bytes")})))))
         (.on socket "error"
              (fn [err]
                (settle {:kind "not-connected"
                         :message (str "no host answers on " sock-path ": " (message-of err))})))
         (.on socket "close"
              (fn []
                (settle {:kind "not-connected"
                         :message (str "the host at " sock-path
                                       " closed the connection without answering")}))))))))

(defn- default-sleep-ms [ms]
  (js/Promise. (fn [resolve _] (js/setTimeout #(resolve nil) ms))))

(defn- default-clock-seconds []
  (/ (js/performance.now) 1000))

(defn- capture-buffer []
  (let [chunks (atom [])
        stream (Writable.
                #js {:write (fn [chunk _enc callback]
                              (swap! chunks conj
                                     (if (js/Buffer.isBuffer chunk)
                                       chunk
                                       (js/Buffer.from (str chunk))))
                              (callback))})]
    {:stream stream
     :text (fn [] (.toString (js/Buffer.concat (clj->js @chunks)) "utf8"))}))

(defn- ^:async finish [io result]
  (js-await (write-stream (:stdout io) (:stdout result)))
  (js-await (write-stream (:stderr io) (:stderr result)))
  (:status result))

(defn- make-browser-io [io]
  (let [run-proc (or (:run-process io) as/node-run-process)
        sleep-ms (or (:sleep-ms io) default-sleep-ms)]
    {:platform (:platform io)
     :home (or (sp/env-var (:env io) "HOME") (homedir))
     :run-process run-proc
     :read-bundle-id (or (:read-bundle-id io) (as/make-node-read-bundle-id run-proc))
     :sleep-seconds (fn [secs] (sleep-ms (* secs 1000)))
     :clock-seconds (or (:clock-seconds io) default-clock-seconds)}))

(defn- ^:async run-request-command [cmd io]
  (let [sub (:command cmd)
        payload-res (try
                      {:ok true :value (js-await (read-payload-text cmd (:stdin io)))}
                      (catch :default err
                        {:ok false :error (message-of err)}))]
    (if-not (:ok payload-res)
      (do
        (js-await (write-stream (:stderr io)
                                (args/usage-text (str "cannot read input: " (:error payload-res)) sub)))
        (:usage out/exit-codes))
      (let [raw-res (out/build-raw-request cmd (:value payload-res))]
        (if-not (get raw-res "ok")
          (do
            (js-await (write-stream (:stderr io)
                                    (args/usage-text (get raw-res "error") sub)))
            (:usage out/exit-codes))
          (let [req-res (proto/validate-request (get raw-res "value"))]
            (if-not (get req-res "ok")
              (do
                (js-await (write-stream (:stderr io)
                                        (args/usage-text (get-in req-res ["error" "error" "message"]) sub)))
                (:usage out/exit-codes))
              (let [explicit (sp/explicit-socket-path (:env io) (:socket cmd))]
                (if-not (get explicit "ok")
                  (do
                    (js-await (write-stream (:stderr io)
                                            (args/usage-text (get explicit "error") sub)))
                    (:usage out/exit-codes))
                  (let [target-res
                        (if-let [exp-path (get explicit "value")]
                          {:kind "path" :path exp-path}
                          (let [disc (js-await (discover-live-hosts (:env io)))]
                            (if-not (get disc "ok")
                              {:kind "usage-error" :error (get disc "error")}
                              (let [selector (cond-> {}
                                               (some? (:browser cmd)) (assoc "browser" (:browser cmd))
                                               (some? (:pid cmd)) (assoc "pid" (:pid cmd)))
                                    resolved (discover/resolve-target (get disc "value") selector)]
                                (case (get resolved "kind")
                                  "none" {:kind "outcome"
                                          :outcome {:kind "not-connected"
                                                    :message (get resolved "message")}}
                                  "ambiguous" {:kind "outcome"
                                               :outcome {:kind "ambiguous-browser"
                                                         :message (get resolved "message")}}
                                  {:kind "path"
                                   :path (get-in resolved ["host" "path"])})))))]
                    (case (:kind target-res)
                      "usage-error"
                      (do
                        (js-await (write-stream (:stderr io)
                                                (args/usage-text (:error target-res) sub)))
                        (:usage out/exit-codes))

                      "outcome"
                      (js-await (finish io (out/output cmd (:outcome target-res) layout/version)))

                      "path"
                      (let [outcome (js-await (exchange (:path target-res)
                                                        (get req-res "value")
                                                        (:deadline-ms io)))]
                        (js-await (finish io (out/output cmd outcome layout/version)))))))))))))))

(declare run-command)

(defn- ^:async run-sub-tab-group [io sub-args stdin-text]
  (let [out-buf (capture-buffer)
        err-buf (capture-buffer)
        sub-in (PassThrough.)]
    (.end sub-in (or stdin-text ""))
    (let [code (js-await (run-command (assoc io
                                             :args sub-args
                                             :stdin sub-in
                                             :stdout (:stream out-buf)
                                             :stderr (:stream err-buf))))]
      {"exit" code
       "stdout" ((:text out-buf))
       "stderr" ((:text err-buf))})))

(defn ^:async run-command
  "Runs the `declarative-tab-groups` CLI and resolves to its exit status."
  [io]
  (let [inv (args/parse-arguments (:args io))]
    (case (:kind inv)
      "help"
      (do
        (js-await (write-stream (:stdout io) (:text inv)))
        (:success out/exit-codes))

      "version"
      (do
        (js-await (write-stream (:stdout io) (str help/program " " layout/version "\n")))
        (:success out/exit-codes))

      "usage-error"
      (do
        (js-await (write-stream (:stderr io) (args/usage-text (:message inv) (:subcommand inv))))
        (:usage out/exit-codes))

      "run"
      (let [cmd (:command inv)
            sub (:command cmd)]
        (case sub
          ("install" "uninstall")
          (js-await (finish io (js-await (install/run-setup cmd io))))

          "which"
          (js-await (finish io (js-await (which/run-which (:action cmd) (make-browser-io io)))))

          "wake"
          (js-await (finish io (js-await (which/run-wake (:options cmd) (make-browser-io io)))))

          "focus"
          (js-await (finish io (js-await (focus/run-focus (:options cmd)
                                                          {:platform (:platform io)
                                                           :run-process (or (:run-process io)
                                                                            as/node-run-process)}))))

          "review-queue"
          (let [run-proc (or (:run-process io) as/node-run-process)
                path-env (sp/env-var (:env io) "PATH")
                rq-io {:run-process run-proc
                       :spawn-process (or (:spawn-process io) as/node-spawn-process)
                       :which (or (:which-program io) (as/make-node-which path-env))
                       :sleep-ms (or (:sleep-ms io) default-sleep-ms)
                       :read-queue-text (fn [file]
                                          (if (or (nil? file) (= file "-"))
                                            (read-all (:stdin io))
                                            (fsp/readFile file "utf8")))
                       :run-tab-group #(run-sub-tab-group io %1 %2)}]
            (js-await (finish io (js-await (rq/run-review-queue (:options cmd) rq-io)))))

          (js-await (run-request-command cmd io)))))))
