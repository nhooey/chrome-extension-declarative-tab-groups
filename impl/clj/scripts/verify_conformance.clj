(ns verify-conformance
  "Stages both the Babashka uberscript package layout and the AOT-compiled JVM
  multicall package layout into temporary directories, checks their host
  manifests, and runs `conformance`'s `cli` and `host` suites against both with
  a strict watchdog timeout."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [build-uberscript :as uber]
            [clojure.string :as str]
            [clojure.test :as t]
            [dtg.conformance.cli-test]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.host-test]
            [dtg.conformance.unix-socket :as us]
            [package :as pkg])
  (:import [java.io BufferedReader InputStreamReader]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels Channels SocketChannel]
           [java.nio.charset StandardCharsets]))

(defn- buffered-connect-client
  "Buffered `AF_UNIX` test client using a persistent `BufferedReader` over
  `Channels/newInputStream` so multiple NDJSON lines arriving in one `read()`
  are preserved across `:read-line` calls."
  [socket-path]
  (let [addr (UnixDomainSocketAddress/of ^String socket-path)
        ch (SocketChannel/open StandardProtocolFamily/UNIX)
        _ (.connect ch addr)
        rdr (BufferedReader. (InputStreamReader. (Channels/newInputStream ch)
                                                 StandardCharsets/UTF_8))
        write-bytes! (fn [^bytes bs]
                       (let [buf (ByteBuffer/wrap bs)]
                         (while (.hasRemaining buf)
                           (.write ch buf))))]
    {:channel ch
     :send-line (fn [^String s]
                  (let [line (if (.endsWith s "\n") s (str s "\n"))]
                    (write-bytes! (.getBytes line StandardCharsets/UTF_8))))
     :send-raw write-bytes!
     :read-line (fn [] (.readLine rdr))
     :shutdown-output (fn [] (.shutdownOutput ch))
     :close (fn [] (.close ch))}))

(defn- median-ms [f ^long runs]
  (let [samples (vec (repeatedly runs
                                 (fn []
                                   (let [t0 (System/nanoTime)]
                                     (f)
                                     (/ (- (System/nanoTime) t0) 1.0e6)))))
        sorted (vec (sort samples))]
    (nth sorted (quot (count sorted) 2))))

(defn- run-suites! [repo-root pkg-dir host-test-cmd-vec label]
  (println (str "=== Running conformance cli + host suites (" label ") ==="))
  (with-redefs [us/connect-client buffered-connect-client]
    (binding [cfg/*config* (assoc cfg/*config*
                                  :package-dir pkg-dir
                                  :repo-root repo-root
                                  :host-test-cmd host-test-cmd-vec)]
      (let [cli-sum (t/run-tests 'dtg.conformance.cli-test)
            host-sum (t/run-tests 'dtg.conformance.host-test)
            bad (+ (:fail cli-sum) (:error cli-sum)
                   (:fail host-sum) (:error host-sum))]
        (when-not (zero? bad)
          (throw (ex-info (str "Conformance failures in " label)
                          {:cli cli-sum :host host-sum})))))))

(defn -main [& raw-args]
  (future
    (Thread/sleep 45000)
    (binding [*out* *err*]
      (println "verify-conformance watchdog timed out after 45s"))
    (System/exit 124))
  (let [{:keys [opts]} (cli/parse-args raw-args
                                       {:spec {:repo-root {}
                                               :bb-bin {}
                                               :java-bin {}
                                               :node-bin {}
                                               :bb-cp {}
                                               :jvm-cp {}}
                                        :restrict true})
        repo-root (str (fs/real-path (or (:repo-root opts) ".")))
        bb-bin (or (:bb-bin opts) "bb")
        java-bin (or (:java-bin opts) "java")
        node-bin (or (:node-bin opts) "node")
        bb-cp (or (:bb-cp opts) (System/getProperty "java.class.path"))
        jvm-cp (:jvm-cp opts)
        runner-cp (str bb-cp ":" repo-root "/conformance/src:" repo-root "/impl/clj/test")
        stage-root (str (fs/real-path (fs/create-temp-dir {:path "/tmp" :prefix "dtg-verify-"})))]
    (try
      ;; 1. Build and stage Babashka uberscript package
      (let [uber-bin (str (fs/path stage-root "build-bb" "declarative-tab-groups.mjs"))
            pkg-bb (str (fs/path stage-root "pkg-bb"))
            bb-host-test-cmd [bb-bin "--config" "/dev/null" "-cp" runner-cp "-m" "dtg.launch-host"]]
        (uber/build-uberscript! {:out uber-bin
                                 :bb bb-bin
                                 :cp bb-cp})
        (pkg/lay-out-package! {:out pkg-bb
                               :program uber-bin
                               :extension-dir (str repo-root "/spec/public")})
        (p/shell {:dir repo-root}
                 node-bin (str repo-root "/impl/ts/scripts/check-host-manifest.ts") pkg-bb)
        (run-suites! repo-root pkg-bb bb-host-test-cmd "Babashka uberscript")
        (p/shell {:out :string} (str pkg-bb "/bin/declarative-tab-groups") "--version")
        (let [med (median-ms #(p/shell {:out :string}
                                       (str pkg-bb "/bin/declarative-tab-groups") "--version")
                             7)]
          (println (format "Babashka uberscript CLI median --version latency: %.1f ms" med))))

      ;; 2. Build and stage AOT-compiled JVM multicall package
      (when (and (some? jvm-cp) (not (str/blank? jvm-cp)))
        (let [classes-dir (str (fs/path stage-root "jvm-classes"))
              jvm-launcher (str (fs/path stage-root "build-jvm" "declarative-tab-groups.mjs"))
              pkg-jvm (str (fs/path stage-root "pkg-jvm"))
              full-jvm-cp (str classes-dir ":" jvm-cp ":" repo-root "/impl/clj/test")
              jvm-host-test-cmd [java-bin "-cp" full-jvm-cp "clojure.main" "-m" "dtg.launch-host"]]
          (fs/create-dirs classes-dir)
          (p/shell {:dir repo-root}
                   java-bin "-cp" full-jvm-cp
                   "clojure.main" "-e"
                   (str "(binding [*compile-path* " (pr-str classes-dir)
                        " *warn-on-reflection* true] (compile (quote dtg.main)) (compile (quote dtg.launch-host)))"))
          (fs/create-dirs (fs/parent jvm-launcher))
          (spit jvm-launcher
                (str "#!/bin/sh\n"
                     "exec " java-bin
                     " -Ddtg.entry=\"$0\""
                     " -Ddtg.argv0=\"$0\""
                     " -cp " full-jvm-cp
                     " dtg.main \"$@\"\n"))
          (fs/set-posix-file-permissions jvm-launcher "rwxr-xr-x")
          (pkg/lay-out-package! {:out pkg-jvm
                                 :program jvm-launcher
                                 :extension-dir (str repo-root "/spec/public")})
          (p/shell {:dir repo-root}
                   node-bin (str repo-root "/impl/ts/scripts/check-host-manifest.ts") pkg-jvm)
          (run-suites! repo-root pkg-jvm jvm-host-test-cmd "JVM multicall")))
      (System/exit 0)
      (finally
        (fs/delete-tree stage-root)))))
