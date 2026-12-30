(ns dtg.host.socket-path
  "Pure Unix domain socket path resolution, sun_path byte-length validation,
  and private parent-folder permission checks."
  (:require ["node:path" :as path]
            [clojure.string :as str]
            [dtg.host.claim :as claim]
            [dtg.host.guard :as guard]))

(def socket-variable "DECLARATIVE_TAB_GROUPS_SOCKET")
(def max-unix-socket-path-bytes 103)
(def max-socket-path-bytes (- max-unix-socket-path-bytes claim/claim-suffix-bytes))
(def ^:private enter-by-others 9)

(defn env-var
  "Reads an environment variable from a Clojure map or JS `process.env` object,
  returning nil when unset or empty."
  [env var-name]
  (let [v (if (map? env)
            (get env var-name)
            (when (some? env) (aget env var-name)))]
    (if (or (nil? v) (= v ""))
      nil
      (str v))))

(defn- state-folder [env]
  (let [xdg (env-var env "XDG_STATE_HOME")]
    (if (and (some? xdg) (path/isAbsolute xdg))
      {"ok" true "value" (path/join xdg "declarative-tab-groups")}
      (let [home (env-var env "HOME")]
        (if (and (some? home) (path/isAbsolute home))
          {"ok" true "value" (path/join home ".local/state/declarative-tab-groups")}
          {"ok" false
           "error" (str "HOME must be an absolute path when neither "
                        socket-variable
                        " nor XDG_STATE_HOME is set")})))))

(defn- check-socket-length [sock-path]
  (let [byte-len (.-length (.encode (js/TextEncoder.) sock-path))]
    (if (> byte-len max-socket-path-bytes)
      {"ok" false
       "error" (str "the socket path " sock-path " is " byte-len
                    " bytes long; it may be at most " max-socket-path-bytes
                    ", since a Unix socket path on macOS holds at most "
                    max-unix-socket-path-bytes " and the host's claim beside it adds "
                    claim/claim-suffix-bytes)}
      {"ok" true "value" sock-path})))

(defn hosts-folder
  "The folder holding per-instance host sockets."
  [env]
  (let [base (state-folder env)]
    (if (get base "ok")
      {"ok" true "value" (path/join (get base "value") "hosts")}
      base)))

(defn instance-socket-name [browser pid]
  (str browser "-" pid ".sock"))

(def ^:private instance-socket-pattern
  (re-pattern (str "^(" (str/join "|" guard/browsers) ")-([1-9]\\d*)\\.sock$")))

(defn parse-instance-socket-name
  "Parses `<browser>-<pid>.sock` into `{\"browser\" b, \"pid\" n}`, or nil."
  [file-name]
  (when-let [[_ browser raw-pid] (re-matches instance-socket-pattern file-name)]
    (let [pid (js/Number raw-pid)]
      (when (js/Number.isSafeInteger pid)
        {"browser" browser "pid" pid}))))

(defn explicit-socket-path
  "Returns the explicit socket path from `--socket` or `DECLARATIVE_TAB_GROUPS_SOCKET`,
  or `{\"ok\" true \"value\" nil}` when neither is set."
  ([env] (explicit-socket-path env nil false))
  ([env override] (explicit-socket-path env override (some? override)))
  ([env override override-given?]
   (let [named (if override-given? override (env-var env socket-variable))]
     (cond
       (nil? named)
       {"ok" true "value" nil}

       (not (path/isAbsolute named))
       {"ok" false
        "error" (if override-given?
                  "--socket must be an absolute path"
                  (str socket-variable " must be an absolute path"))}

       :else
       (check-socket-length named)))))

(defn host-socket-path
  "The socket path a host binds: `DECLARATIVE_TAB_GROUPS_SOCKET` when set,
  else `<hosts-folder>/<browser>-<pid>.sock`."
  [env browser pid]
  (let [explicit (explicit-socket-path env)]
    (cond
      (not (get explicit "ok")) explicit
      (some? (get explicit "value")) explicit
      :else
      (let [folder (hosts-folder env)]
        (if (get folder "ok")
          (check-socket-length (path/join (get folder "value")
                                          (instance-socket-name browser pid)))
          folder)))))

(defn socket-path
  "The default legacy socket path."
  [env]
  (let [explicit (explicit-socket-path env)]
    (cond
      (not (get explicit "ok")) explicit
      (some? (get explicit "value")) explicit
      :else
      (let [base (state-folder env)]
        (if (get base "ok")
          (check-socket-length (path/join (get base "value") "host.sock"))
          base)))))

(defn socket-folder [sock-path]
  (path/dirname sock-path))

(defn folder-problem
  "Returns an explanation if `folder` is unsafe to serve a private socket from, else nil."
  [folder {:keys [directory? symbolic-link? uid mode]} expected-uid]
  (cond
    (or symbolic-link? (not directory?))
    (str folder " is not a folder")

    (not= uid expected-uid)
    (str folder " belongs to another user")

    (not (zero? (bit-and mode enter-by-others)))
    (str folder " can be entered by other users; only its owner may enter it")

    :else nil))
