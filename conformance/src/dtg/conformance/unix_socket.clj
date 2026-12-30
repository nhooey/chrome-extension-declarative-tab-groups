(ns dtg.conformance.unix-socket
  "AF_UNIX socket helpers for black-box CLI and native-host conformance tests."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json])
  (:import [java.io BufferedReader InputStreamReader]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files LinkOption Path]
           [java.nio.file.attribute FileAttribute]))

(defn short-temp-dir
  "Creates a short directory under /tmp so macOS 103-byte sun_path limits hold."
  []
  (str (Files/createTempDirectory (Path/of "/tmp" (make-array String 0))
                                  "dtg-"
                                  (make-array FileAttribute 0))))

(defn unix-mode
  "Reads the raw POSIX st_mode integer without following symlinks, or nil."
  [path]
  (let [p (Path/of path (make-array String 0))]
    (try
      (int (Files/getAttribute p "unix:mode" (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
      (catch Exception _
        nil))))

(defn perm-bits
  "Extracts the 0777 permission bits from a POSIX st_mode integer."
  [mode]
  (when mode
    (bit-and mode 0777)))

(defn socket?
  "True iff path exists as an AF_UNIX socket inode (S_IFSOCK = 0140000)."
  [path]
  (when-let [mode (unix-mode path)]
    (= (bit-and mode 0170000) 0140000)))

(defn- channel-reader
  ^BufferedReader [^SocketChannel ch]
  (BufferedReader. (InputStreamReader. (Channels/newInputStream ch) StandardCharsets/UTF_8)))

(defn- write-bytes-to-channel
  [^SocketChannel ch ^bytes bs]
  (let [buf (ByteBuffer/wrap bs)]
    (while (.hasRemaining buf)
      (.write ch buf))))

(defn- write-line-to-channel
  [^SocketChannel ch ^String line]
  (let [s (if (.endsWith line "\n") line (str line "\n"))]
    (write-bytes-to-channel ch (.getBytes s StandardCharsets/UTF_8))))

(defn connect-client
  "Connects a SocketChannel to socket-path with line-based helpers."
  [socket-path]
  (let [addr (UnixDomainSocketAddress/of ^String socket-path)
        ch (SocketChannel/open StandardProtocolFamily/UNIX)]
    (.connect ch addr)
    (let [reader (channel-reader ch)]
      {:channel ch
       :send-line (fn [s] (write-line-to-channel ch s))
       :send-raw (fn [^bytes bs] (write-bytes-to-channel ch bs))
       :read-line (fn [] (.readLine reader))
       :shutdown-output (fn [] (.shutdownOutput ch))
       :close (fn [] (.close ch))})))

(defn start-mock-server
  "Binds an AF_UNIX server serving newline-delimited JSON via handler-fn."
  [socket-path handler-fn]
  (fs/create-dirs (fs/parent socket-path))
  (let [addr (UnixDomainSocketAddress/of ^String socket-path)
        server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
        running (atom true)]
    (.bind server addr)
    (let [t (Thread.
             (fn []
               (while @running
                 (try
                   (let [client (.accept server)
                         reader (channel-reader client)]
                     (try
                       (when-let [line (.readLine reader)]
                         (let [req (json/parse-string line false)
                               resp (handler-fn req)]
                           (when (some? resp)
                             (write-line-to-channel client (json/generate-string resp)))))
                       (finally
                         (.close client))))
                   (catch Exception _
                     nil)))))]
      (.setDaemon t true)
      (.start t))
    {:path socket-path
     :close (fn []
              (reset! running false)
              (try (.close server) (catch Exception _ nil)))}))

(defn create-stale-socket
  "Creates a socket inode at socket-path with no listening server."
  [socket-path]
  (let [parent (fs/parent socket-path)]
    (fs/create-dirs parent)
    (fs/set-posix-file-permissions parent "rwx------"))
  (let [addr (UnixDomainSocketAddress/of ^String socket-path)
        server (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
    (.bind server addr)
    (.close server)
    socket-path))
