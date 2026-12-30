(ns dtg.command.run
  "CLI execution shell: reads payloads, validates protocol `2` requests,
  discovers live `AF_UNIX` host sockets, exchanges one NDJSON request/response
  line within 130 seconds, and dispatches all 9 subcommands."
  (:require [clojure.string :as str]
            [dtg.command.applescript :as as]
            [dtg.command.arguments :as args]
            [dtg.command.discover :as cmd-discover]
            [dtg.command.focus :as focus]
            [dtg.command.help :as help]
            [dtg.command.install :as install]
            [dtg.command.output :as out]
            [dtg.command.review-queue :as rq-edge]
            [dtg.command.version :as ver]
            [dtg.command.which :as which]
            [dtg.discover :as discover]
            [dtg.host.frame :as frame]
            [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.lines :as lines]
            [dtg.protocol :as proto]
            [dtg.router :as router])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream InputStream OutputStream]
           [java.lang ProcessHandle]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels SelectionKey Selector SocketChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]))

(set! *warn-on-reflection* true)

(def ^:const response-deadline-ms (+ router/request-timeout-ms 10000))

(defn current-platform
  "Returns `\"darwin\"` on macOS and the lowercased `os.name` elsewhere."
  ^String []
  (let [os (str/lower-case (or (System/getProperty "os.name") ""))]
    (if (or (str/includes? os "mac") (str/includes? os "darwin"))
      "darwin"
      os)))

(defn default-entry-path
  "Returns the running command's executable/script path prior to `realpath`
  resolution across JVM launchers, Babashka uberscripts, and GraalVM binaries."
  ^String []
  (or (System/getProperty "dtg.entry")
      (System/getProperty "babashka.file")
      (.orElse (.command (.info (ProcessHandle/current))) "")))

(defn- write-out! [^OutputStream stream ^String text]
  (when (and (some? text) (not= text ""))
    (.write stream (.getBytes text StandardCharsets/UTF_8))
    (.flush stream)))

(defn- read-all-stream ^String [^InputStream in]
  (String. (.readAllBytes in) StandardCharsets/UTF_8))

(defn- read-file-utf8 ^String [^String path-str]
  (Files/readString (ufs/path-of path-str) StandardCharsets/UTF_8))

(defn- ex-msg [^Throwable t]
  (or (.getMessage t) (str (class t))))

(defn- read-payload-text [command ^InputStream stdin]
  (case (:command command)
    "status" nil
    "query" (when-let [w (:where command)]
              (case (:kind w)
                :inline (:text w)
                :file (if (= "-" (:path w))
                        (read-all-stream stdin)
                        (read-file-utf8 (:path w)))))
    "apply" (if (= "-" (:from command))
              (read-all-stream stdin)
              (read-file-utf8 (:from command)))))

(defn- bytes->unsigned-vec [^bytes arr ^long n]
  (loop [i 0
         acc (transient [])]
    (if (>= i n)
      (persistent! acc)
      (recur (inc i)
             (conj! acc (bit-and (int (aget arr i)) 0xff))))))

(defn- deadline-seconds-str [^long deadline-ms]
  (if (zero? (rem deadline-ms 1000))
    (str (quot deadline-ms 1000))
    (str (/ (double deadline-ms) 1000.0))))

(defn- remaining-ms ^long [^long deadline-ns]
  (quot (- deadline-ns (System/nanoTime)) 1000000))

(defn exchange
  "Exchanges one NDJSON request line for one NDJSON response line over `AF_UNIX`
  socket `sock-path` within `deadline-ms`."
  [^String sock-path request ^long deadline-ms]
  (let [start-ns (System/nanoTime)
        deadline-ns (+ start-ns (* deadline-ms 1000000))
        timeout-outcome {:kind :not-connected
                         :message (str "the host at " sock-path " did not answer within "
                                       (deadline-seconds-str deadline-ms) " seconds")}]
    (try
      (with-open [^SocketChannel ch (SocketChannel/open StandardProtocolFamily/UNIX)
                  ^Selector sel (Selector/open)]
        (.configureBlocking ch false)
        (let [connected? (if (.connect ch (UnixDomainSocketAddress/of sock-path))
                           true
                           (let [ckey (.register ch sel SelectionKey/OP_CONNECT)
                                 left (remaining-ms deadline-ns)]
                             (if (<= left 0)
                               false
                               (let [ready (.select sel left)]
                                 (.clear (.selectedKeys sel))
                                 (.cancel ckey)
                                 (and (pos? ready) (.finishConnect ch))))))]
          (if-not connected?
            timeout-outcome
            (let [req-bytes (.getBytes ^String (proto/encode request) StandardCharsets/UTF_8)
                  wbuf (ByteBuffer/wrap req-bytes)
                  wrote? (loop []
                           (if-not (.hasRemaining wbuf)
                             true
                             (let [_ (.write ch wbuf)]
                               (if-not (.hasRemaining wbuf)
                                 true
                                 (let [left (remaining-ms deadline-ns)]
                                   (if (<= left 0)
                                     false
                                     (let [wkey (.register ch sel SelectionKey/OP_WRITE)
                                           ready (.select sel left)]
                                       (.clear (.selectedKeys sel))
                                       (.cancel wkey)
                                       (if (pos? ready)
                                         (recur)
                                         false))))))))]
              (if-not wrote?
                timeout-outcome
                (let [rbuf (ByteBuffer/allocate 65536)]
                  (.register ch sel SelectionKey/OP_READ)
                  (loop [line-state lines/initial-line-state]
                    (let [left (remaining-ms deadline-ns)]
                      (if (<= left 0)
                        timeout-outcome
                        (let [ready (.select sel left)]
                          (.clear (.selectedKeys sel))
                          (if-not (pos? ready)
                            timeout-outcome
                            (do
                              (.clear rbuf)
                              (let [n (.read ch rbuf)]
                                (cond
                                  (neg? n)
                                  {:kind :not-connected
                                   :message (str "the host at " sock-path
                                                 " closed the connection without answering")}

                                  (zero? n)
                                  (recur line-state)

                                  :else
                                  (let [chunk (bytes->unsigned-vec (.array rbuf) n)
                                        split (lines/split-lines line-state chunk frame/max-frame-bytes)
                                        first-line (first (get split "lines"))]
                                    (cond
                                      (some? first-line)
                                      {:kind :line :line first-line}

                                      (true? (get split "overflow"))
                                      {:kind :not-connected
                                       :message (str "the host's response is longer than "
                                                     frame/max-frame-bytes " bytes")}

                                      :else
                                      (recur (get split "state"))))))))))))))))))
      (catch Throwable t
        {:kind :not-connected
         :message (str "no host answers on " sock-path ": " (ex-msg t))}))))

(defn- finish! [io {:keys [stdout stderr status]}]
  (write-out! (:stdout io) stdout)
  (write-out! (:stderr io) stderr)
  (long status))

(defn- default-sleep-ms [^long ms]
  (when (pos? ms)
    (Thread/sleep ms)))

(defn- default-clock-seconds ^double []
  (/ (double (System/nanoTime)) 1.0e9))

(defn- make-browser-io [io]
  (let [run-proc (or (:run-process io) as/default-run-process)
        sleep-ms (or (:sleep-ms io) default-sleep-ms)]
    {:platform (:platform io)
     :home (or (get (:env io) "HOME") (System/getProperty "user.home") "")
     :run-process run-proc
     :read-bundle-id (or (:read-bundle-id io) (as/make-read-bundle-id run-proc))
     :sleep-seconds (fn [secs] (sleep-ms (long (* (double secs) 1000.0))))
     :clock-seconds (or (:clock-seconds io) default-clock-seconds)}))

(defn run-command
  "Executes `declarative-tab-groups` with `io` and returns its exit code."
  ^long [io]
  (let [inv (args/parse-arguments (:args io))]
    (case (:kind inv)
      :help
      (do
        (write-out! (:stdout io) (:text inv))
        (:success out/exit-codes))

      :version
      (do
        (write-out! (:stdout io) (str help/program " " ver/version "\n"))
        (:success out/exit-codes))

      :usage-error
      (do
        (write-out! (:stderr io) (args/usage-text (:message inv) (:subcommand inv)))
        (:usage out/exit-codes))

      :run
      (let [cmd (:command inv)]
        (case (:command cmd)
          ("install" "uninstall")
          (finish! io (install/run-setup cmd io args/usage-text))

          "which"
          (finish! io (which/run-which (:action cmd) (make-browser-io io)))

          "wake"
          (finish! io (which/run-wake (:options cmd) (make-browser-io io)))

          "focus"
          (finish! io (focus/run-focus (:options cmd)
                                       {:platform (:platform io)
                                        :run-process (or (:run-process io) as/default-run-process)}))

          "review-queue"
          (let [run-proc (or (:run-process io) as/default-run-process)
                path-env (get (:env io) "PATH")]
            (finish!
             io
             (rq-edge/run-review-queue
              (:options cmd)
              {:run-process run-proc
               :spawn-process (or (:spawn-process io) as/default-spawn-process)
               :which (or (:which-program io) (as/make-which path-env))
               :sleep-ms (or (:sleep-ms io) default-sleep-ms)
               :read-queue-text (fn [file]
                                  (if (or (nil? file) (= file "-"))
                                    (read-all-stream (:stdin io))
                                    (read-file-utf8 file)))
               :run-tab-group (fn [sub-args stdin-text]
                                (let [out-buf (ByteArrayOutputStream.)
                                      err-buf (ByteArrayOutputStream.)
                                      in-bytes (.getBytes (str (or stdin-text "")) StandardCharsets/UTF_8)
                                      sub-in (ByteArrayInputStream. in-bytes)
                                      code (run-command (assoc io
                                                               :args (vec sub-args)
                                                               :stdin sub-in
                                                               :stdout out-buf
                                                               :stderr err-buf))]
                                  {:exit (int code)
                                   :stdout (.toString out-buf StandardCharsets/UTF_8)
                                   :stderr (.toString err-buf StandardCharsets/UTF_8)}))})))

          ("query" "apply" "status")
          (let [subcommand (:command cmd)
                payload-res (try
                              {:ok true :value (read-payload-text cmd (:stdin io))}
                              (catch Throwable t
                                {:ok false :error (ex-msg t)}))]
            (if-not (:ok payload-res)
              (do
                (write-out! (:stderr io)
                            (args/usage-text (str "cannot read input: " (:error payload-res))
                                             subcommand))
                (:usage out/exit-codes))
              (let [raw-res (out/build-raw-request cmd (:value payload-res))]
                (if-not (get raw-res "ok")
                  (do
                    (write-out! (:stderr io) (args/usage-text (get raw-res "error") subcommand))
                    (:usage out/exit-codes))
                  (let [req-res (proto/validate-request (get raw-res "value"))]
                    (if-not (get req-res "ok")
                      (do
                        (write-out! (:stderr io)
                                    (args/usage-text (get-in req-res ["error" "error" "message"])
                                                     subcommand))
                        (:usage out/exit-codes))
                      (let [explicit (sp/explicit-socket-path (:env io) (:socket cmd))]
                        (if-not (get explicit "ok")
                          (do
                            (write-out! (:stderr io)
                                        (args/usage-text (get explicit "error") subcommand))
                            (:usage out/exit-codes))
                          (if-let [exp-path (get explicit "value")]
                            (let [outcome (exchange exp-path
                                                    (get req-res "value")
                                                    (long (:deadline-ms io)))]
                              (finish! io (out/output cmd outcome ver/version)))
                            (let [disc (cmd-discover/discover-live-hosts (:env io))]
                              (if-not (get disc "ok")
                                (do
                                  (write-out! (:stderr io)
                                              (args/usage-text (get disc "error") subcommand))
                                  (:usage out/exit-codes))
                                (let [sel (cond-> {}
                                            (some? (:browser cmd)) (assoc "browser" (:browser cmd))
                                            (some? (:pid cmd)) (assoc "pid" (:pid cmd)))
                                      target (discover/resolve-target (get disc "value") sel)]
                                  (case (get target "kind")
                                    "none"
                                    (finish! io (out/output cmd
                                                            {:kind :not-connected
                                                             :message (get target "message")}
                                                            ver/version))

                                    "ambiguous"
                                    (finish! io (out/output cmd
                                                            {:kind :ambiguous-browser
                                                             :message (get target "message")}
                                                            ver/version))

                                    "selected"
                                    (let [sock-path (get-in target ["host" "path"])
                                          outcome (exchange sock-path
                                                            (get req-res "value")
                                                            (long (:deadline-ms io)))]
                                      (finish! io (out/output cmd outcome ver/version)))))))))))))))))))))
