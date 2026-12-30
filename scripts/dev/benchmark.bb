#!/usr/bin/env bb
;; Cross-track benchmark runner comparing `ts`, `clj`, `clj-native`, and
;; `cherry` for warm-cache CLI startup latency, spawned host idle RSS,
;; extension/program byte sizes, and `eval-core` throughput.
;; Emits a Markdown table to stdout and never writes inside any Nix `$out`.

(ns benchmark
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io BufferedReader Closeable InputStream InputStreamReader]
           [java.nio ByteBuffer ByteOrder]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.util.concurrent TimeUnit]))

(def ^:private all-tracks ["ts" "clj" "clj-native" "cherry"])
(def ^:private default-runs 5)
(def ^:private default-eval-ops 200)
(def ^:private ext-files ["service-worker.js" "console.js" "console.css"])
(def ^:private vector-files ["protocol.json" "json-logic.json" "query.json" "compile-apply.json"])

;; --- Pure helpers ---

(defn- parse-int [s flag]
  (try
    (let [n (Long/parseLong s)]
      (when-not (pos? n)
        (throw (ex-info (str flag " must be positive") {:value s})))
      n)
    (catch NumberFormatException _
      (throw (ex-info (str flag " requires a positive integer, got: " s) {:value s})))))

(defn- parse-args [args]
  (loop [remaining (seq args)
         opts {:tracks all-tracks
               :runs default-runs
               :eval-ops default-eval-ops
               :repo-root nil}]
    (if-not remaining
      opts
      (let [[arg & more] remaining]
        (case arg
          "--tracks"
          (let [v (first more)]
            (when-not v (throw (ex-info "--tracks requires a comma-separated list" {})))
            (let [ts (->> (str/split v #",")
                          (map str/trim)
                          (remove str/blank?)
                          vec)]
              (when (empty? ts)
                (throw (ex-info "--tracks cannot be empty" {})))
              (doseq [t ts]
                (when-not (some #{t} all-tracks)
                  (throw (ex-info (str "Unknown track: " t) {:track t :known all-tracks}))))
              (recur (next more) (assoc opts :tracks ts))))

          "--runs"
          (let [v (first more)]
            (when-not v (throw (ex-info "--runs requires an integer" {})))
            (recur (next more) (assoc opts :runs (parse-int v "--runs"))))

          "--eval-ops"
          (let [v (first more)]
            (when-not v (throw (ex-info "--eval-ops requires an integer" {})))
            (recur (next more) (assoc opts :eval-ops (parse-int v "--eval-ops"))))

          "--repo-root"
          (let [v (first more)]
            (when-not v (throw (ex-info "--repo-root requires a path" {})))
            (recur (next more) (assoc opts :repo-root v)))

          ("--help" "-h")
          (assoc opts :help true)

          (throw (ex-info (str "Unknown argument: " arg) {:arg arg})))))))

(defn- median [xs]
  (when (seq xs)
    (let [s (vec (sort xs))
          n (count s)
          mid (quot n 2)]
      (if (odd? n)
        (double (nth s mid))
        (/ (+ (double (nth s (dec mid))) (double (nth s mid))) 2.0)))))

(defn- fmt-ms [v]
  (if (number? v)
    (format "%.1f ms" (double v))
    "n/a"))

(defn- fmt-mb-from-kb [kb]
  (if (number? kb)
    (format "%.1f MiB" (/ (double kb) 1024.0))
    "n/a"))

(defn- fmt-bytes [n]
  (if (number? n)
    (format "%,d B" (long n))
    "n/a"))

(defn- fmt-ops [v]
  (if (number? v)
    (format "%,d ops/s" (Math/round (double v)))
    "n/a"))

(defn- md-row [label tracks f]
  (str "| " label " | "
       (str/join " | " (map f tracks))
       " |"))

(defn- render-markdown [tracks results meta]
  (let [header (str "| Metric | " (str/join " | " (map #(str "`" % "`") tracks)) " |")
        sep (str "| --- | " (str/join " | " (repeat (count tracks) "---:")) " |")
        rows [(md-row "CLI `--version` (median)" tracks #(fmt-ms (get-in results [% :cli :version-ms])))
              (md-row "CLI `--help` (median)" tracks #(fmt-ms (get-in results [% :cli :help-ms])))
              (md-row "CLI `status` mock socket (median)" tracks #(fmt-ms (get-in results [% :cli :status-ms])))
              (md-row "Host idle RSS (`launch-host`)" tracks #(fmt-mb-from-kb (get-in results [% :host-rss-kb])))
              (md-row "Extension `service-worker.js`" tracks #(fmt-bytes (get-in results [% :sizes "service-worker.js"])))
              (md-row "Extension `console.js`" tracks #(fmt-bytes (get-in results [% :sizes "console.js"])))
              (md-row "Extension `console.css`" tracks #(fmt-bytes (get-in results [% :sizes "console.css"])))
              (md-row "Program `bin/declarative-tab-groups` target" tracks #(fmt-bytes (get-in results [% :sizes :bin])))
              (md-row "Program `libexec/declarative-tab-groups-host` target" tracks #(fmt-bytes (get-in results [% :sizes :host])))
              (md-row "`eval-core` throughput" tracks #(fmt-ops (get-in results [% :eval-ops-per-sec])))]
        notes (cond-> []
                (some #{"clj" "clj-native"} tracks)
                (conj "- `clj` and `clj-native` use multicall entry points, so `bin/declarative-tab-groups` and `libexec/declarative-tab-groups-host` resolve to the same target file.")
                (some #{"clj-native"} tracks)
                (conj "- `clj-native` reports `n/a` for host idle RSS and `eval-core` because no standalone GraalVM `launch-host` or `eval-core` binary is built and its production host exits on the Chrome/Brave parent guard."))]
    (str/join "\n"
              (concat
               ["## Cross-track benchmarks"
                ""
                (format "Host OS: `%s` / `%s`, CLI runs per command: `%d` (median after 1 warmup), `eval-core` ops: `%d` (after warmup)."
                        (:os meta) (:arch meta) (:runs meta) (:eval-ops meta))
                ""
                header
                sep]
               rows
               (when (seq notes)
                 (into [""] notes))))))

;; --- I/O helpers ---

(defn- detect-repo-root [opts]
  (or (:repo-root opts)
      (not-empty (some-> (System/getenv "PRJ_ROOT") str/trim))
      (let [res (p/shell {:out :string :err :string :continue true}
                         "git" "rev-parse" "--show-toplevel")]
        (when (zero? (:exit res))
          (not-empty (str/trim (:out res)))))
      (some-> *file* fs/canonicalize fs/parent fs/parent fs/parent str)))

(defn- resolve-package-path [repo-root track]
  (let [target (str repo-root "#" track)
        res (p/shell {:out :string :err :string :continue true}
                     "nix" "build" target "--no-link" "--print-out-paths")]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "Failed to resolve package " target ": " (str/trim (:err res)))
                      {:track track :exit (:exit res)})))
    (-> (:out res) str/trim-newline str/split-lines last str/trim)))

(defn- read-extension-id [repo-root]
  (-> (fs/path repo-root "spec" "identity.json")
      str
      slurp
      (json/parse-string false)
      (get "extensionId")))

(defn- short-temp-dir []
  (str (Files/createTempDirectory (Path/of "/tmp" (make-array String 0))
                                  "dtg-bench-"
                                  (make-array FileAttribute 0))))

(defn- write-line! [^SocketChannel ch ^String line]
  (let [s (if (.endsWith line "\n") line (str line "\n"))
        buf (ByteBuffer/wrap (.getBytes s StandardCharsets/UTF_8))]
    (while (.hasRemaining buf)
      (.write ch buf))))

(defn- start-mock-status-server [sock-path]
  (fs/create-dirs (fs/parent sock-path))
  (let [addr (UnixDomainSocketAddress/of ^String sock-path)
        server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
        running (atom true)
        resp-line (json/generate-string
                   {"protocol" 2
                    "ok" true
                    "command" "query"
                    "capturedAt" 1000
                    "extension" "0.2.0"
                    "browser" {"name" "Google Chrome" "version" "131.0.0.0"}})]
    (.bind server addr)
    (let [t (Thread.
             (fn []
               (while @running
                 (try
                   (let [client (.accept server)
                         reader (BufferedReader.
                                 (InputStreamReader. (Channels/newInputStream client) StandardCharsets/UTF_8))]
                     (try
                       (when (.readLine reader)
                         (write-line! client resp-line))
                       (finally
                         (.close client))))
                   (catch Exception _ nil)))))]
      (.setDaemon t true)
      (.start t))
    {:close (fn []
              (reset! running false)
              (try (.close server) (catch Exception _ nil)))}))

(defn- time-cli-command [bin args extra-env]
  (let [opts (cond-> {:out :string :err :string :continue true}
               (seq extra-env) (assoc :extra-env extra-env))
        t0 (System/nanoTime)
        res (apply p/shell opts bin args)
        elapsed-ms (/ (double (- (System/nanoTime) t0)) 1e6)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "CLI command failed: " bin " " (str/join " " args)
                           " (exit " (:exit res) "): " (str/trim (:err res)))
                      {:bin bin :args args :exit (:exit res)})))
    elapsed-ms))

(defn- measure-cli [pkg-dir runs sock-path]
  (let [bin (str (fs/path pkg-dir "bin" "declarative-tab-groups"))
        status-env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock-path}
        measure (fn [args env]
                  ;; 1 warmup invocation before measured runs.
                  (time-cli-command bin args env)
                  (median (repeatedly runs #(time-cli-command bin args env))))]
    {:version-ms (measure ["--version"] nil)
     :help-ms (measure ["--help"] nil)
     :status-ms (measure ["status"] status-env)}))

(defn- read-exact-bytes [^InputStream in n]
  (let [buf (byte-array n)]
    (loop [off 0]
      (if (= off n)
        buf
        (let [r (.read in buf off (- n off))]
          (when (neg? r)
            (throw (ex-info "Unexpected EOF reading native-messaging frame" {:expected n :read off})))
          (recur (+ off r)))))))

(defn- read-hello-frame [^InputStream in]
  (let [hdr (read-exact-bytes in 4)
        len (-> (ByteBuffer/wrap hdr)
                (.order (ByteOrder/nativeOrder))
                (.getInt)
                (bit-and 0xffffffff))
        body (read-exact-bytes in len)]
    (json/parse-string (String. body StandardCharsets/UTF_8) false)))

(defn- ps-bin []
  (if (fs/exists? "/bin/ps") "/bin/ps" "ps"))

(defn- read-rss-kb [pid]
  (let [res (p/shell {:out :string :err :string :continue true}
                     (ps-bin) "-o" "rss=" "-p" (str pid))]
    (if (zero? (:exit res))
      (let [s (str/trim (:out res))]
        (when-not (str/blank? s)
          (Long/parseLong s)))
      (do
        (binding [*out* *err*]
          (println (str "Warning: " (ps-bin) " failed for pid " pid ": " (str/trim (:err res)))))
        nil))))

(defn- host-launch-cmd [repo-root track]
  (case track
    "ts" ["node" (str (fs/path repo-root "impl/ts/tests/helpers/launch-host.ts"))]
    "clj" (if-let [cp (not-empty (System/getenv "DTG_CLJ_TEST_CP"))]
            ["bb" "--config" "/dev/null" "-cp" cp "-m" "dtg.launch-host"]
            ["bb" "-m" "dtg.launch-host"])
    "cherry" ["node" (str (fs/path repo-root "impl/cherry/scripts/launch-host.mjs"))]
    nil))

(defn- measure-host-rss [repo-root track origin tmp-dir]
  (when-let [base-cmd (host-launch-cmd repo-root track)]
    (let [sock-path (str (fs/path tmp-dir (str "host-" track ".sock")))
          cmd (conj base-cmd origin)
          proc (p/process cmd {:dir repo-root
                               :in :pipe
                               :out :pipe
                               :err :string
                               :extra-env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock-path}})]
      (try
        (let [hello (read-hello-frame (:out proc))]
          (when-not (map? (get hello "hello"))
            (throw (ex-info (str "Unexpected host hello for " track) {:hello hello})))
          ;; Give runtime a brief moment to settle after socket bind.
          (Thread/sleep 50)
          (read-rss-kb (.pid ^Process (:proc proc))))
        (catch Exception e
          (binding [*out* *err*]
            (println (str "Warning: host RSS unavailable for `" track "`: " (ex-message e))))
          nil)
        (finally
          (try (.close ^Closeable (:in proc)) (catch Exception _ nil))
          (try (.close ^Closeable (:out proc)) (catch Exception _ nil))
          (try (p/destroy proc) (catch Exception _ nil))
          (try (.waitFor ^Process (:proc proc) 500 TimeUnit/MILLISECONDS) (catch Exception _ nil))
          (fs/delete-if-exists sock-path))))))

(defn- file-size-safe [path]
  (when (fs/exists? path)
    (fs/size (fs/real-path path))))

(defn- measure-sizes [pkg-dir]
  (let [ext-dir (fs/path pkg-dir "share" "declarative-tab-groups" "extension")
        ext-sizes (into {} (map (fn [f] [f (file-size-safe (fs/path ext-dir f))]) ext-files))]
    (assoc ext-sizes
           :bin (file-size-safe (fs/path pkg-dir "bin" "declarative-tab-groups"))
           :host (file-size-safe (fs/path pkg-dir "libexec" "declarative-tab-groups-host")))))

(defn- eval-core-cmd [repo-root track]
  (case track
    "ts" ["node" (str (fs/path repo-root "impl/ts/scripts/eval-core.ts"))]
    "clj" (if-let [cp (not-empty (System/getenv "DTG_CLJ_EVAL_CP"))]
            ["bb" "--config" "/dev/null" "-cp" cp "-m" "dtg.eval-core"]
            ["bb" "-m" "dtg.eval-core"])
    "cherry" ["node" (str (fs/path repo-root "impl/cherry/scripts/eval-core.mjs"))]
    nil))

(defn- load-eval-cases [repo-root]
  (->> vector-files
       (mapcat (fn [fname]
                 (let [p (fs/path repo-root "spec" "vectors" fname)]
                   (when (fs/exists? p)
                     (get (json/parse-string (slurp (str p)) false) "cases")))))
       (remove #(= "eval-rule" (get % "op")))
       (mapv (fn [c] {"op" (get c "op") "input" (get c "input")}))))

(defn- send-eval-line! [^java.io.BufferedWriter w ^java.io.BufferedReader r line check-ok?]
  (.write w ^String line)
  (.newLine w)
  (.flush w)
  (let [resp (.readLine r)]
    (when (nil? resp)
      (throw (ex-info "eval-core worker closed stdout unexpectedly" {})))
    (when check-ok?
      (let [parsed (json/parse-string resp false)]
        (when-not (true? (get parsed "ok"))
          (throw (ex-info (str "eval-core returned error: " (get parsed "error"))
                          {:response parsed})))))
    resp))

(defn- measure-eval-core [repo-root track lines eval-ops]
  (when-let [cmd (eval-core-cmd repo-root track)]
    (when (seq lines)
      (let [proc (p/process cmd {:dir repo-root :in :pipe :out :pipe :err :inherit})
            w (io/writer (:in proc))
            r (io/reader (:out proc))]
        (try
          ;; Warmup pass ensures compilation (e.g. Cherry) finishes and ops succeed before timing.
          (let [warmup-n (min 10 (count lines))]
            (dotimes [i warmup-n]
              (send-eval-line! w r (nth lines (mod i (count lines))) true)))
          (let [n-lines (count lines)
                t0 (System/nanoTime)]
            (dotimes [i eval-ops]
              (send-eval-line! w r (nth lines (mod i n-lines)) false))
            (let [elapsed-sec (/ (double (- (System/nanoTime) t0)) 1e9)]
              (when (pos? elapsed-sec)
                (/ (double eval-ops) elapsed-sec))))
          (catch Exception e
            (binding [*out* *err*]
              (println (str "Warning: eval-core throughput unavailable for `" track "`: " (ex-message e))))
            nil)
          (finally
            (try (.close w) (catch Exception _ nil))
            (try (.close r) (catch Exception _ nil))
            (try (p/destroy proc) (catch Exception _ nil))))))))

(defn- print-usage []
  (println "Usage: benchmark [--tracks ts,clj,clj-native,cherry] [--runs N] [--eval-ops N] [--repo-root PATH]"))

(defn -main [& args]
  (let [opts (parse-args args)]
    (if (:help opts)
      (print-usage)
      (let [repo-root (detect-repo-root opts)
            tracks (:tracks opts)
            origin (str "chrome-extension://" (read-extension-id repo-root) "/")
            eval-lines (->> (load-eval-cases repo-root)
                            (mapv json/generate-string))
            tmp-dir (short-temp-dir)
            sock-path (str (fs/path tmp-dir "s.sock"))
            mock (start-mock-status-server sock-path)]
        (try
          (let [results
                (into {}
                      (map (fn [track]
                             (let [pkg-dir (resolve-package-path repo-root track)]
                               [track {:cli (measure-cli pkg-dir (:runs opts) sock-path)
                                       :host-rss-kb (measure-host-rss repo-root track origin tmp-dir)
                                       :sizes (measure-sizes pkg-dir)
                                       :eval-ops-per-sec (measure-eval-core repo-root track eval-lines (:eval-ops opts))}])))
                      tracks)
                meta {:os (System/getProperty "os.name")
                      :arch (System/getProperty "os.arch")
                      :runs (:runs opts)
                      :eval-ops (:eval-ops opts)}]
            (println (render-markdown tracks results meta)))
          (finally
            ((:close mock))
            (try (fs/delete-tree tmp-dir) (catch Exception _ nil))))))))

(apply -main *command-line-args*)
