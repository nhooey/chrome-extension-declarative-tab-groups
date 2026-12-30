(ns dtg.host.socket-path
  "Pure socket path computation and folder ownership/permission validation
  shared by the native-messaging host and CLI."
  (:require [clojure.string :as str]
            [dtg.host.guard :as guard]
            [dtg.protocol :as proto])
  (:import [java.nio.charset StandardCharsets]
           [java.nio.file Path]))

(set! *warn-on-reflection* true)

(def ^String socket-variable "DECLARATIVE_TAB_GROUPS_SOCKET")
(def ^:const claim-suffix-bytes 15)
(def ^:const max-unix-socket-path-bytes 103)
(def ^:const max-socket-path-bytes (- max-unix-socket-path-bytes claim-suffix-bytes))

(def ^:private ^:const max-safe-integer 9007199254740991)
(def ^:private ^:const enter-by-others 0011)

(defn- env-var [env ^String k]
  (let [v (get env k)]
    (when (and (string? v) (not= v ""))
      v)))

(defn absolute-path?
  "True iff `p` is a POSIX absolute path starting with `/`."
  [p]
  (and (string? p) (str/starts-with? p "/")))

(defn join-path
  "Joins path segments cleanly under `base` using `java.nio.file.Path`."
  ^String [^String base & more]
  (str (.normalize (Path/of base (into-array String more)))))

(defn socket-folder
  "Returns the parent directory string of `socket-path-str`."
  ^String [^String socket-path-str]
  (let [parent (.getParent (Path/of socket-path-str (make-array String 0)))]
    (if (nil? parent) "." (str parent))))

(defn- state-folder [env]
  (let [xdg (env-var env "XDG_STATE_HOME")]
    (if (and (some? xdg) (absolute-path? xdg))
      (proto/succeed (join-path xdg "declarative-tab-groups"))
      (let [home (env-var env "HOME")]
        (if (and (some? home) (absolute-path? home))
          (proto/succeed (join-path home ".local/state/declarative-tab-groups"))
          (proto/fail (str "HOME must be an absolute path when neither "
                           socket-variable
                           " nor XDG_STATE_HOME is set")))))))

(defn- check-socket-length [^String path-str]
  (let [byte-len (alength (.getBytes path-str StandardCharsets/UTF_8))]
    (if (> byte-len max-socket-path-bytes)
      (proto/fail (str "the socket path " path-str " is " byte-len
                       " bytes long; it may be at most " max-socket-path-bytes
                       ", since a Unix socket path on macOS holds at most "
                       max-unix-socket-path-bytes
                       " and the host's claim beside it adds " claim-suffix-bytes))
      (proto/succeed path-str))))

(defn hosts-folder
  "Folder holding per-instance host sockets:
  `${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts`."
  [env]
  (let [base (state-folder env)]
    (if (get base "ok")
      (proto/succeed (join-path (get base "value") "hosts"))
      base)))

(defn instance-socket-name
  "Socket filename `<browser>-<pid>.sock` for one host instance."
  ^String [browser pid]
  (str browser "-" pid ".sock"))

(def ^:private instance-socket-regex
  (re-pattern (str "^(" (str/join "|" guard/browsers) ")-([1-9]\\d*)\\.sock$")))

(defn parse-instance-socket-name
  "Parses `<browser>-<pid>.sock` into `{\"browser\" b \"pid\" pid}`, or nil."
  [filename]
  (when (string? filename)
    (when-let [[_ browser raw-pid] (re-matches instance-socket-regex filename)]
      (try
        (let [pid (Long/parseLong raw-pid)]
          (when (<= 1 pid max-safe-integer)
            {"browser" browser "pid" pid}))
        (catch NumberFormatException _
          nil)))))

(defn explicit-socket-path
  "Resolves `--socket` override or `DECLARATIVE_TAB_GROUPS_SOCKET` env var,
  returning `{\"ok\" true \"value\" path-or-nil}` or `{\"ok\" false \"error\" msg}`."
  ([env]
   (explicit-socket-path env nil))
  ([env override]
   (let [has-override? (some? override)
         named (if has-override? override (env-var env socket-variable))]
     (cond
       (or (nil? named) (and (not has-override?) (= named "")))
       (proto/succeed nil)

       (not (absolute-path? named))
       (proto/fail (if has-override?
                     "--socket must be an absolute path"
                     (str socket-variable " must be an absolute path")))

       :else
       (check-socket-length named)))))

(defn host-socket-path
  "Socket path a host binds: `DECLARATIVE_TAB_GROUPS_SOCKET` when set, else
  `<hosts-folder>/<browser>-<pid>.sock`."
  [env browser pid]
  (let [explicit (explicit-socket-path env)]
    (cond
      (not (get explicit "ok"))
      explicit

      (some? (get explicit "value"))
      explicit

      :else
      (let [folder (hosts-folder env)]
        (if (get folder "ok")
          (check-socket-length (join-path (get folder "value")
                                          (instance-socket-name browser pid)))
          folder)))))

(defn socket-path
  "Legacy default socket path: `DECLARATIVE_TAB_GROUPS_SOCKET` when set, else
  `<state-folder>/host.sock`."
  [env]
  (let [explicit (explicit-socket-path env)]
    (cond
      (not (get explicit "ok"))
      explicit

      (some? (get explicit "value"))
      explicit

      :else
      (let [base (state-folder env)]
        (if (get base "ok")
          (check-socket-length (join-path (get base "value") "host.sock"))
          base)))))

(defn folder-problem
  "Returns a diagnostic string when `folder` is unsafe to serve a socket from,
  or nil when it is a real directory owned by `uid` with no group/other execute."
  [folder {:keys [directory? symbolic-link? uid mode]} expected-uid]
  (cond
    (or symbolic-link? (not directory?))
    (str folder " is not a folder")

    (not= (long uid) (long expected-uid))
    (str folder " belongs to another user")

    (not (zero? (bit-and (int mode) enter-by-others)))
    (str folder " can be entered by other users; only its owner may enter it")

    :else nil))
