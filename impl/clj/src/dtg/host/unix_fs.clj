(ns dtg.host.unix-fs
  "Reflection-free Java NIO `AF_UNIX` socket probing and POSIX `NOFOLLOW_LINKS`
  `unix:mode,uid` metadata helpers."
  (:require [babashka.fs :as fs]
            [clojure.string :as str])
  (:import [java.io IOException]
           [java.lang ProcessBuilder]
           [java.net ConnectException SocketException StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels SelectionKey Selector SocketChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files LinkOption NoSuchFileException Path]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.util.concurrent TimeUnit]))

(set! *warn-on-reflection* true)

(def ^:const s-ifmt 0170000)
(def ^:const s-ifsock 0140000)
(def ^:const s-iflnk 0120000)
(def ^:const s-ifdir 0040000)

(def ^:private uid-cache (atom nil))

(defn- lookup-uid ^long []
  (let [bins ["/usr/bin/id" "id"]]
    (or (some (fn [^String bin]
                (try
                  (let [^"[Ljava.lang.String;" cmd-arr (into-array String [bin "-u"])
                        pb (ProcessBuilder. cmd-arr)
                        proc (.start pb)
                        out (.readAllBytes (.getInputStream proc))
                        _ (.readAllBytes (.getErrorStream proc))
                        ok? (.waitFor proc 5000 TimeUnit/MILLISECONDS)]
                    (when (and ok? (zero? (.exitValue proc)))
                      (Long/parseLong (str/trim (String. out StandardCharsets/UTF_8)))))
                  (catch Throwable _
                    nil)))
              bins)
        -1)))

(defn current-uid
  "Returns the current user's numeric UID, cached lazily on first runtime call
  so GraalVM `--initialize-at-build-time` never bakes a build-sandbox UID."
  ^long []
  (long (or @uid-cache
            (reset! uid-cache (lookup-uid)))))

(defn path-of ^Path [^String s]
  (Path/of s (make-array String 0)))

(defn lstat-unix
  "Reads `unix:mode,uid` without following symlinks (`NOFOLLOW_LINKS`).
  Returns `{:mode :perm :uid :socket? :directory? :symbolic-link?}` or nil when
  absent."
  [^String path-str]
  (try
    (let [p (path-of path-str)
          ^"[Ljava.nio.file.LinkOption;" opts (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
          attrs (Files/readAttributes p "unix:mode,uid" opts)
          mode (.intValue ^Number (get attrs "mode"))
          uid (.longValue ^Number (get attrs "uid"))
          ftype (bit-and mode s-ifmt)]
      {:mode mode
       :perm (bit-and mode 0777)
       :uid uid
       :socket? (== ftype s-ifsock)
       :directory? (== ftype s-ifdir)
       :symbolic-link? (== ftype s-iflnk)})
    (catch NoSuchFileException _
      nil)
    (catch IOException _
      nil)))

(defn mkdirs-with-perms!
  "Creates `folder-str` and any missing parents with `perm-str` (e.g. `\"rwx------\"`)."
  [^String folder-str ^String perm-str]
  (let [attr (PosixFilePermissions/asFileAttribute
              (PosixFilePermissions/fromString perm-str))]
    (Files/createDirectories (path-of folder-str)
                             (into-array FileAttribute [attr]))
    nil))

(defn set-perms!
  "Sets POSIX file permissions `perm-str` (e.g. `\"rw-------\"`) on `path-str`."
  [^String path-str ^String perm-str]
  (Files/setPosixFilePermissions (path-of path-str)
                                 (PosixFilePermissions/fromString perm-str))
  nil)

(defn delete-if-exists!
  "Deletes `path-str` if it exists, ignoring `NoSuchFileException`."
  [^String path-str]
  (try
    (Files/deleteIfExists (path-of path-str))
    (catch NoSuchFileException _
      false)))

(defn list-dir-names
  "Lists entry basenames inside `folder-str`."
  [^String folder-str]
  (mapv fs/file-name (fs/list-dir (path-of folder-str))))

(defn classify-connect-throwable
  "Classifies a `SocketChannel.connect` error into `:refused`, `:gone`, or
  `on-ambiguous` (fail-safe `:answered` for host claims, `:other` for CLI)."
  [^Throwable t on-ambiguous]
  (let [msg (or (.getMessage t) "")]
    (cond
      (and (instance? ConnectException t)
           (str/includes? msg "Connection refused"))
      :refused

      (or (instance? NoSuchFileException t)
          (and (instance? SocketException t)
               (str/includes? msg "No such file or directory")))
      :gone

      :else
      on-ambiguous)))

(defn probe-unix-socket
  "Probes an `AF_UNIX` socket within `timeout-ms`, returning `on-connected`
  (`:answered` or `:alive`), `:refused`, `:gone`, or `on-ambiguous`."
  [^String socket-path-str ^long timeout-ms on-connected on-ambiguous]
  (try
    (with-open [^SocketChannel ch (SocketChannel/open StandardProtocolFamily/UNIX)]
      (.configureBlocking ch false)
      (let [addr (UnixDomainSocketAddress/of socket-path-str)]
        (if (.connect ch addr)
          on-connected
          (with-open [^Selector sel (Selector/open)]
            (.register ch sel SelectionKey/OP_CONNECT)
            (let [ready (.select sel (max 1 timeout-ms))]
              (if (and (pos? ready) (.finishConnect ch))
                on-connected
                on-ambiguous))))))
    (catch Throwable t
      (classify-connect-throwable t on-ambiguous))))
