(ns dtg.host.host
  "Native-messaging host I/O shell: verifies parent browser and extension origin,
  atomically claims and binds the `AF_UNIX` socket, and bridges a dedicated
  `System/in` reader thread, socket clients, timers, and `SIGTERM`/`SIGINT`
  into the pure `dtg.router/route` state machine."
  (:require [clojure.string :as str]
            [dtg.host.claim :as claim]
            [dtg.host.frame :as frame]
            [dtg.host.guard :as guard]
            [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.router :as router])
  (:import [java.io InputStream OutputStream]
           [java.lang ProcessHandle Runtime]
           [java.net BindException SocketException StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels ClosedChannelException ServerSocketChannel SocketChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files NoSuchFileException StandardCopyOption]
           [java.util Arrays HashMap]
           [java.util.concurrent ConcurrentHashMap LinkedBlockingQueue ScheduledFuture ScheduledThreadPoolExecutor ThreadFactory TimeUnit ThreadLocalRandom]
           [java.util.concurrent.atomic AtomicLong]
           [sun.misc Signal SignalHandler]))

(set! *warn-on-reflection* true)

(def ^:private ^:const probe-ms 2000)
(def ^:private claim-name-regex #"^\.[0-9a-f]{8}\.claim$")
(def ^:private temporary-name-regex #"^\.[0-9a-f]{8}\.new$")

(defn- install-signal-handler! [^String sig-name listener]
  (try
    (Signal/handle
     (Signal. sig-name)
     (reify SignalHandler
       (handle [_ _]
         (listener))))
    (catch Throwable _
      nil)))

(defn process-io
  "Constructs the default `HostIo` record using the current process's streams,
  environment, UID, PID, native byte order, and `SIGTERM`/`SIGINT` handlers."
  ([parent-executable-fn]
   (process-io parent-executable-fn (frame/native-byte-order) router/request-timeout-ms))
  ([parent-executable-fn byte-order]
   (process-io parent-executable-fn byte-order router/request-timeout-ms))
  ([parent-executable-fn byte-order request-timeout-ms]
   {:args []
    :env (into {} (System/getenv))
    :uid (ufs/current-uid)
    :pid (.pid (ProcessHandle/current))
    :byte-order byte-order
    :stdin System/in
    :stdout System/out
    :stderr System/err
    :parent-executable parent-executable-fn
    :on-stop-signal (fn [listener]
                      (install-signal-handler! "TERM" listener)
                      (install-signal-handler! "INT" listener))
    :request-timeout-ms request-timeout-ms}))

(defn- ex-msg [^Throwable t]
  (or (.getMessage t) (str (class t))))

(defn- addr-in-use? [^Throwable t]
  (or (instance? BindException t)
      (and (instance? SocketException t)
           (str/includes? (or (.getMessage t) "") "Address already in use"))))

(defn- random-hex8 ^String []
  (format "%08x" (bit-and (long (.nextInt (ThreadLocalRandom/current))) 0xffffffff)))

(defn- sockets-named [^String sock-path pattern]
  (let [folder (sp/socket-folder sock-path)
        base-name (str (.getFileName (ufs/path-of sock-path)))
        base-len (count base-name)]
    (->> (ufs/list-dir-names folder)
         (keep (fn [^String entry]
                 (when (and (str/starts-with? entry base-name)
                            (some? (re-matches pattern (subs entry base-len))))
                   (let [full (sp/join-path folder entry)
                         st (ufs/lstat-unix full)]
                     (when (:socket? st)
                       full)))))
         vec)))

(defn- probe-claim-or-sock [^String p]
  (ufs/probe-unix-socket p probe-ms :answered :answered))

(defn- remove-stale-temporaries! [^String sock-path]
  (doseq [^String tmp (sockets-named sock-path temporary-name-regex)]
    (when (= :refused (probe-claim-or-sock tmp))
      (Thread/sleep 15)
      (when (= :refused (probe-claim-or-sock tmp))
        (ufs/delete-if-exists! tmp)))))

(defn- start-daemon-thread! ^Thread [^String thread-name f]
  (let [t (Thread. ^Runnable f thread-name)]
    (.setDaemon t true)
    (.start t)
    t))

(defn- start-claim-drainer! [^ServerSocketChannel claim-server]
  (start-daemon-thread!
   "dtg-claim-drainer"
   (fn []
     (loop []
       (when (.isOpen claim-server)
         (let [accepted (try
                          (let [^SocketChannel c (.accept claim-server)]
                            (try (.close c) (catch Throwable _ nil))
                            true)
                          (catch Throwable _
                            false))]
           (when accepted
             (recur))))))))

(defn- make-socket-edge [^String sock-path ^ServerSocketChannel server]
  (let [token (random-hex8)
        claim-path (str sock-path "." token ".claim")
        temp-path (str sock-path "." token ".new")
        ^ServerSocketChannel claim-server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
        bound? (atom false)]
    {:create-claim (fn []
                     (remove-stale-temporaries! sock-path)
                     (.bind claim-server (UnixDomainSocketAddress/of temp-path))
                     (start-claim-drainer! claim-server)
                     (try
                       (Files/move (ufs/path-of temp-path)
                                   (ufs/path-of claim-path)
                                   (into-array java.nio.file.CopyOption [StandardCopyOption/ATOMIC_MOVE]))
                       (catch NoSuchFileException _
                         (throw (ex-info "claim temporary superseded by concurrent host"
                                         {:dtg/claim-in-use true}))))
                     claim-path)
     :list-claims (fn []
                    (sockets-named sock-path claim-name-regex))
     :probe-claim probe-claim-or-sock
     :remove-claim (fn [^String name-path]
                     (ufs/delete-if-exists! name-path))
     :close-claim (fn []
                    (try (.close claim-server) (catch Throwable _ nil))
                    (ufs/delete-if-exists! claim-path)
                    (ufs/delete-if-exists! temp-path))
     :inspect-socket (fn []
                       (if-let [st (ufs/lstat-unix sock-path)]
                         (if (:socket? st) :socket :other)
                         :absent))
     :probe-socket (fn []
                     (probe-claim-or-sock sock-path))
     :remove-socket (fn []
                      (ufs/delete-if-exists! sock-path))
     :bind-socket (fn []
                    (try
                      (.bind server (UnixDomainSocketAddress/of sock-path))
                      (reset! bound? true)
                      {:kind :bound}
                      (catch Throwable t
                        (if (addr-in-use? t)
                          {:kind :in-use}
                          {:kind :problem :message (ex-msg t)}))))
     :close-socket (fn []
                     (try (.close server) (catch Throwable _ nil))
                     (when (compare-and-set! bound? true false)
                       (ufs/delete-if-exists! sock-path)))}))

(defn- prepare-folder [^String folder ^long uid]
  (try
    (ufs/mkdirs-with-perms! folder "rwx------")
    (if-let [st (ufs/lstat-unix folder)]
      (sp/folder-problem folder st uid)
      (str folder " is not a folder"))
    (catch Throwable t
      (str "cannot create " folder ": " (ex-msg t)))))

(defn- write-bytes! [^OutputStream out ^bytes bs]
  (locking out
    (.write out bs)
    (.flush out)))

(defn- write-channel-line! [^SocketChannel ch ^String line]
  (let [buf (ByteBuffer/wrap (.getBytes line StandardCharsets/UTF_8))]
    (while (.hasRemaining buf)
      (.write ch buf))))

(defn- close-channel-cleanly! [^SocketChannel ch]
  (try (.shutdownOutput ch) (catch Throwable _ nil))
  (try (.close ch) (catch Throwable _ nil)))

(defn- bytes->unsigned-vec [^bytes arr ^long n]
  (loop [i 0
         acc (transient [])]
    (if (>= i n)
      (persistent! acc)
      (recur (inc i)
             (conj! acc (bit-and (int (aget arr i)) 0xff))))))

(defn- make-timer-scheduler ^ScheduledThreadPoolExecutor []
  (let [tf (reify ThreadFactory
             (newThread [_ r]
               (let [t (Thread. r "dtg-host-timer")]
                 (.setDaemon t true)
                 t)))
        ex (ScheduledThreadPoolExecutor. 1 tf)]
    (.setRemoveOnCancelPolicy ex true)
    ex))

(defn run
  "Runs the native-messaging host with `io` and returns its integer exit status."
  ^long [io]
  (let [^InputStream stdin (:stdin io)
        ^OutputStream stdout (:stdout io)
        ^OutputStream stderr (:stderr io)
        byte-order (:byte-order io)
        timeout-ms (long (or (:request-timeout-ms io) router/request-timeout-ms))
        report! (fn [^String msg]
                  (try
                    (write-bytes! stderr (.getBytes (str "declarative-tab-groups-host: " msg "\n")
                                                    StandardCharsets/UTF_8))
                    (catch Throwable _ nil)))
        write-frame! (fn [message]
                       (write-bytes! stdout (frame/encode-frame message byte-order)))
        refuse! (fn [^String refused]
                  (try
                    (write-frame! {"hello" {"refused" refused}})
                    (catch Throwable _ nil))
                  1)
        parent (try ((:parent-executable io)) (catch Throwable _ nil))
        browser (guard/browser-from-executable parent)]
    (cond
      (nil? browser)
      (do
        (report! (str "refusing to serve: the browser that started the host is neither Google Chrome nor Brave ("
                      (or parent "unknown") ")"))
        (refuse! "unsupported-browser"))

      (not (guard/extension-origin? (first (:args io))))
      (do
        (report! (str "refusing to serve: started for "
                      (json/write-json (or (first (:args io)) ""))
                      ", not this tool's extension"))
        1)

      :else
      (let [pid (long (or (:pid io) (.pid (ProcessHandle/current))))
            path-res (sp/host-socket-path (:env io) browser pid)]
        (if-not (get path-res "ok")
          (do
            (report! (get path-res "error"))
            1)
          (let [^String sock-path (get path-res "value")
                problem (prepare-folder (sp/socket-folder sock-path) (long (:uid io)))]
            (if (some? problem)
              (do
                (report! (str "refusing to serve: " problem))
                1)
              (let [^ServerSocketChannel server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
                    edge (make-socket-edge sock-path server)
                    bound (try
                            (claim/claim-socket edge)
                            (catch Throwable t
                              (try ((:close-claim edge)) (catch Throwable _ nil))
                              (if (:dtg/claim-in-use (ex-data t))
                                {:kind :in-use}
                                {:kind :problem :message (ex-msg t)})))]
                (case (:kind bound)
                  :in-use
                  (do
                    (try (.close server) (catch Throwable _ nil))
                    (report! (str "another host serves " sock-path))
                    (refuse! "socket-in-use"))

                  :problem
                  (do
                    (try (.close server) (catch Throwable _ nil))
                    (report! (str "cannot listen on " sock-path ": " (:message bound)))
                    1)

                  :bound
                  (let [chmod-err (try
                                    (ufs/set-perms! sock-path "rw-------")
                                    nil
                                    (catch Throwable t
                                      (ex-msg t)))]
                    (if (some? chmod-err)
                      (do
                        (report! (str "cannot make " sock-path " private: " chmod-err))
                        (claim/release-socket edge)
                        1)
                      (let [released? (atom false)
                            release-once! (fn []
                                            (when (compare-and-set! released? false true)
                                              (try (claim/release-socket edge) (catch Throwable _ nil))))
                            ^Thread hook (Thread. ^Runnable release-once! "dtg-host-shutdown-hook")
                            _ (try (.addShutdownHook (Runtime/getRuntime) hook) (catch Throwable _ nil))
                            ^LinkedBlockingQueue queue (LinkedBlockingQueue.)
                            enqueue! (fn [item] (.offer queue item))
                            ^ConcurrentHashMap sockets (ConcurrentHashMap.)
                            ^ConcurrentHashMap open-channels (ConcurrentHashMap.)
                            next-client-id (AtomicLong. 1)
                            ^ScheduledThreadPoolExecutor scheduler (make-timer-scheduler)
                            ^HashMap timers (HashMap.)]
                        (try
                          ;; Signal listener -> clean router port-closed transition
                          ((:on-stop-signal io)
                           (fn [] (enqueue! {:type :router :event {"kind" "port-closed"}})))

                          ;; Socket accept loop
                          (start-daemon-thread!
                           "dtg-host-accept"
                           (fn []
                             (loop []
                               (when (.isOpen server)
                                 (let [^SocketChannel client-ch
                                       (try
                                         (.accept server)
                                         (catch ClosedChannelException _ nil)
                                         (catch Throwable _ nil))]
                                   (when (some? client-ch)
                                     (let [cid (.getAndIncrement next-client-id)]
                                       (.put sockets cid client-ch)
                                       (.put open-channels cid client-ch)
                                       (enqueue! {:type :router
                                                  :event {"kind" "client-connected"
                                                          "client" cid}})
                                       (start-daemon-thread!
                                        (str "dtg-client-" cid)
                                        (fn []
                                          (try
                                            (let [buf (ByteBuffer/allocate 16384)]
                                              (loop []
                                                (.clear buf)
                                                (let [n (try
                                                          (.read client-ch buf)
                                                          (catch ClosedChannelException _ -2)
                                                          (catch Throwable _ -2))]
                                                  (cond
                                                    (pos? n)
                                                    (do
                                                      (if (.containsKey sockets cid)
                                                        (enqueue! {:type :router
                                                                   :event {"kind" "data"
                                                                           "client" cid
                                                                           "chunk" (bytes->unsigned-vec (.array buf) n)}})
                                                        nil)
                                                      (recur))

                                                    (== n -1)
                                                    (enqueue! {:type :router
                                                               :event {"kind" "client-ended"
                                                                       "client" cid}})

                                                    :else
                                                    (do
                                                      (.remove sockets cid)
                                                      (enqueue! {:type :router
                                                                 :event {"kind" "client-closed"
                                                                         "client" cid}}))))))
                                            (finally
                                              (.remove open-channels cid)
                                              (when-not (.containsKey sockets cid)
                                                (try (.close client-ch) (catch Throwable _ nil))))))))
                                     (recur)))))))

                          ;; Dedicated stdin reader loop
                          (start-daemon-thread!
                           "dtg-host-stdin"
                           (fn []
                             (let [buf (byte-array 65536)]
                               (loop []
                                 (let [n (try
                                           (.read stdin buf)
                                           (catch Throwable _ -1))]
                                   (if (pos? n)
                                     (do
                                       (enqueue! {:type :stdin-chunk
                                                  :bytes (Arrays/copyOf buf (int n))})
                                       (recur))
                                     (enqueue! {:type :router
                                                :event {"kind" "port-closed"}})))))))

                          ;; Send initial protocol 2 hello
                          (write-frame! {"hello" {"protocol" proto/protocol-version}})

                          ;; Serialized pure-router event loop
                          (let [final-exit
                                (letfn [(perform-effects! [effects]
                                          (loop [xs effects
                                                 stopped? false]
                                            (if (empty? xs)
                                              stopped?
                                              (let [eff (first xs)]
                                                (case (get eff "kind")
                                                  "write-frame"
                                                  (do
                                                    (try
                                                      (write-frame! (get eff "message"))
                                                      (catch Throwable _
                                                        (enqueue! {:type :router
                                                                   :event {"kind" "port-closed"}})))
                                                    (recur (rest xs) stopped?))

                                                  "write-line"
                                                  (let [cid (get eff "client")
                                                        ^SocketChannel ch (.get sockets cid)]
                                                    (when (some? ch)
                                                      (try
                                                        (write-channel-line! ch (get eff "line"))
                                                        (catch Throwable _
                                                          (.remove sockets cid)
                                                          (try (.close ch) (catch Throwable _ nil))
                                                          (enqueue! {:type :router
                                                                     :event {"kind" "client-closed"
                                                                             "client" cid}}))))
                                                    (recur (rest xs) stopped?))

                                                  "close-client"
                                                  (let [cid (get eff "client")
                                                        ^SocketChannel ch (.remove sockets cid)]
                                                    (when (some? ch)
                                                      (try (.shutdownOutput ch) (catch Throwable _ nil)))
                                                    (recur (rest xs) stopped?))

                                                  "start-timer"
                                                  (let [^String req-id (get eff "id")
                                                        fut (.schedule scheduler
                                                                       ^Runnable (fn []
                                                                                   (enqueue! {:type :router
                                                                                              :event {"kind" "timeout"
                                                                                                      "id" req-id
                                                                                                      "afterMs" timeout-ms}}))
                                                                       timeout-ms
                                                                       TimeUnit/MILLISECONDS)]
                                                    (.put timers req-id fut)
                                                    (recur (rest xs) stopped?))

                                                  "cancel-timer"
                                                  (let [^String req-id (get eff "id")
                                                        ^ScheduledFuture fut (.remove timers req-id)]
                                                    (when (some? fut)
                                                      (.cancel fut false))
                                                    (recur (rest xs) stopped?))

                                                  "log"
                                                  (do
                                                    (report! (get eff "message"))
                                                    (recur (rest xs) stopped?))

                                                  "stop"
                                                  (recur (rest xs) true))))))
                                        (step-event [r-state event]
                                          (let [res (router/route r-state event)
                                                next-r (get res "state")
                                                stop? (perform-effects! (get res "effects"))]
                                            [next-r stop?]))]
                                  (loop [r-state router/initial-router-state
                                         f-state frame/initial-frame-state
                                         exit-code 0]
                                    (let [item (.take queue)]
                                      (case (:type item)
                                        :router
                                        (let [[next-r stop?] (step-event r-state (:event item))]
                                          (if stop?
                                            exit-code
                                            (recur next-r f-state exit-code)))

                                        :stdin-chunk
                                        (let [decoded (frame/decode-frames f-state (:bytes item) byte-order)
                                              next-f (:state decoded)
                                              [r-after-msgs stopped-msgs?]
                                              (loop [msgs (:messages decoded)
                                                     curr-r r-state]
                                                (if (empty? msgs)
                                                  [curr-r false]
                                                  (let [[nr st?] (step-event curr-r {"kind" "extension-message"
                                                                                     "text" (first msgs)})]
                                                    (if st?
                                                      [nr true]
                                                      (recur (rest msgs) nr)))))]
                                          (cond
                                            stopped-msgs?
                                            exit-code

                                            (some? (:error decoded))
                                            (do
                                              (report! (:error decoded))
                                              (let [[_ _] (step-event r-after-msgs {"kind" "port-closed"})]
                                                1))

                                            :else
                                            (recur r-after-msgs next-f exit-code)))))))]
                            final-exit)
                          (finally
                            (doseq [^ScheduledFuture fut (.values timers)]
                              (try (.cancel fut false) (catch Throwable _ nil)))
                            (.clear timers)
                            (try (.shutdownNow scheduler) (catch Throwable _ nil))
                            (release-once!)
                            (doseq [^SocketChannel ch (.values open-channels)]
                              (close-channel-cleanly! ch))
                            (.clear open-channels)
                            (.clear sockets)
                            (try (.flush stdout) (catch Throwable _ nil))
                            (try (.flush stderr) (catch Throwable _ nil))
                            (try (.removeShutdownHook (Runtime/getRuntime) hook) (catch Throwable _ nil))))))))))))))))
