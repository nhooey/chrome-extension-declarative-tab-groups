(ns dtg.host.guard
  "Parent-browser executable verification and extension-origin guard for the
  native-messaging host."
  (:require [clojure.string :as str]
            [dtg.host.spec :refer [inline-identity]])
  (:import [java.lang ProcessBuilder ProcessHandle]
           [java.nio.charset StandardCharsets]
           [java.util Optional]
           [java.util.concurrent TimeUnit]))

(set! *warn-on-reflection* true)

(def identity-spec (inline-identity))

(def ^String native-host-name (get identity-spec "nativeHostName"))
(def ^String extension-id (get identity-spec "extensionId"))
(def ^String extension-origin (str "chrome-extension://" extension-id "/"))

(def browsers ["chrome" "brave"])

(def ^String google-chrome-executable-suffix
  "/Google Chrome.app/Contents/MacOS/Google Chrome")

(def ^String brave-executable-suffix
  "/Brave Browser.app/Contents/MacOS/Brave Browser")

(defn browser-from-executable
  "Identifies \"chrome\" or \"brave\" from `/bin/ps -o comm=` parent executable
  output, or nil for any unsupported browser or failed lookup."
  [path]
  (when (string? path)
    (cond
      (str/ends-with? path google-chrome-executable-suffix) "chrome"
      (str/ends-with? path brave-executable-suffix) "brave"
      :else nil)))

(defn extension-origin?
  "True iff `argument` is strictly this extension's `chrome-extension://` origin."
  [argument]
  (= argument extension-origin))

(defn ps-comm-for-pid
  "Queries `/bin/ps -o comm= -p <pid>`, returning the executable path without
  trailing newline, or nil on error."
  [^long pid]
  (try
    (let [^"[Ljava.lang.String;" cmd-arr (into-array String ["/bin/ps" "-o" "comm=" "-p" (str pid)])
          pb (ProcessBuilder. cmd-arr)
          proc (.start pb)
          out-bytes (.readAllBytes (.getInputStream proc))
          _ (.readAllBytes (.getErrorStream proc))
          finished? (.waitFor proc 5000 TimeUnit/MILLISECONDS)]
      (if (and finished? (zero? (.exitValue proc)))
        (let [s (String. out-bytes StandardCharsets/UTF_8)]
          (if (str/ends-with? s "\n")
            (subs s 0 (dec (count s)))
            s))
        (do
          (when-not finished? (.destroyForcibly proc))
          nil)))
    (catch Throwable _
      nil)))

(defn parent-executable
  "Resolves this process's parent PID via `ProcessHandle` and queries `/bin/ps`
  for its executable path."
  []
  (try
    (let [^Optional parent-opt (.parent (ProcessHandle/current))]
      (when (.isPresent parent-opt)
        (let [^ProcessHandle parent (.get parent-opt)]
          (ps-comm-for-pid (.pid parent)))))
    (catch Throwable _
      nil)))
