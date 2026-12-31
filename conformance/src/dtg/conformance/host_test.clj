(ns dtg.conformance.host-test
  "Black-box native-messaging host conformance suite."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.framing :as framing]
            [dtg.conformance.unix-socket :as us])
  (:import [java.nio.file NoSuchFileException]
           [java.util.concurrent TimeUnit]))

(defn- extension-origin []
  (let [id (get (cfg/read-json-file (cfg/repo-file "spec/identity.json")) "extensionId")]
    (str "chrome-extension://" id "/")))

(defn- spawn-host [cmd sock-path]
  (let [proc (p/process cmd {:in :pipe
                             :out :pipe
                             :err :string
                             :extra-env {"DECLARATIVE_TAB_GROUPS_SOCKET" sock-path}})]
    {:proc proc
     :pid (.pid ^Process (:proc proc))
     :in (:in proc)
     :out (:out proc)}))

(defn- stop-host [h]
  (try (.close ^java.io.Closeable (:in h)) (catch Exception _ nil))
  (try (p/destroy (:proc h)) (catch Exception _ nil))
  (try (.waitFor ^Process (:proc (:proc h)) 500 TimeUnit/MILLISECONDS) (catch Exception _ nil)))

(defn- delete-tree-safe! [dir]
  (loop [attempt 0]
    (let [retry? (try
                   (fs/delete-tree dir)
                   false
                   (catch NoSuchFileException _
                     (< attempt 3))
                   (catch Exception _
                     false))]
      (when retry?
        (Thread/sleep 25)
        (recur (inc attempt))))))

(defn- wait-exit [h]
  (:exit @(:proc h)))

(deftest real-host-refuses-outside-browser-test
  (let [dir (us/short-temp-dir)
        sock (str (fs/path dir "h.sock"))
        h (spawn-host [(cfg/package-host) (extension-origin)] sock)]
    (try
      (.close ^java.io.Closeable (:in h))
      (let [hello (framing/read-frame (:out h))
            code (wait-exit h)]
        (is (= {"hello" {"refused" "unsupported-browser"}} hello))
        (is (not= 0 code)))
      (finally
        (stop-host h)
        (delete-tree-safe! dir)))))

(deftest host-protocol-test
  (when-let [base-cmd (:host-test-cmd cfg/*config*)]
    (let [origin (extension-origin)
          cmd (into (vec base-cmd) [origin])]
      (testing "binds 0700 dir and 0600 socket, says hello, exits 0 on port close"
        (let [dir (us/short-temp-dir)
              sock-dir (str (fs/path dir "d"))
              sock (str (fs/path sock-dir "h.sock"))
              h (spawn-host cmd sock)]
          (try
            (is (= {"hello" {"protocol" 2}} (framing/read-frame (:out h))))
            (is (= 0700 (us/perm-bits (us/unix-mode sock-dir))))
            (is (= 0600 (us/perm-bits (us/unix-mode sock))))
            (.close ^java.io.Closeable (:in h))
            (is (= 0 (wait-exit h)))
            (finally
              (stop-host h)
              (delete-tree-safe! dir)))))

      (testing "delivers out-of-order extension responses in FIFO client order"
        (let [dir (us/short-temp-dir)
              sock (str (fs/path dir "d" "h.sock"))
              h (spawn-host cmd sock)]
          (try
            (is (= {"hello" {"protocol" 2}} (framing/read-frame (:out h))))
            (let [client (us/connect-client sock)]
              (try
                ((:send-line client) "{\"protocol\":2,\"command\":\"query\",\"depth\":\"meta\"}")
                ((:send-line client) "{\"protocol\":2,\"command\":\"query\",\"depth\":\"meta\"}")
                (let [m1 (framing/read-frame (:out h))
                      m2 (framing/read-frame (:out h))
                      id1 (get m1 "id")
                      id2 (get m2 "id")
                      r1 {"protocol" 2 "ok" true "command" "query" "capturedAt" 1
                          "extension" "0.2.0" "browser" {"name" "Google Chrome" "version" "first"}}
                      r2 {"protocol" 2 "ok" true "command" "query" "capturedAt" 2
                          "extension" "0.2.0" "browser" {"name" "Google Chrome" "version" "second"}}]
                  ;; Reply out of order: id2 before id1
                  (framing/write-frame! (:in h) {"id" id2 "response" r2})
                  (framing/write-frame! (:in h) {"id" id1 "response" r1})
                  (let [l1 (json/parse-string ((:read-line client)) false)
                        l2 (json/parse-string ((:read-line client)) false)]
                    (is (= "first" (get-in l1 ["browser" "version"])))
                    (is (= "second" (get-in l2 ["browser" "version"])))))
                (finally
                  ((:close client)))))
            (.close ^java.io.Closeable (:in h))
            (is (= 0 (wait-exit h)))
            (finally
              (stop-host h)
              (delete-tree-safe! dir)))))

      (testing "rejects lines over 1 MB with invalid-request"
        (let [dir (us/short-temp-dir)
              sock (str (fs/path dir "d" "h.sock"))
              h (spawn-host cmd sock)]
          (try
            (is (= {"hello" {"protocol" 2}} (framing/read-frame (:out h))))
            (let [client (us/connect-client sock)
                  big (apply str (repeat 1000002 "a"))]
              (try
                ((:send-line client) big)
                (let [resp (json/parse-string ((:read-line client)) false)]
                  (is (= false (get resp "ok")))
                  (is (= "invalid-request" (get-in resp ["error" "code"]))))
                (finally
                  ((:close client)))))
            (.close ^java.io.Closeable (:in h))
            (is (= 0 (wait-exit h)))
            (finally
              (stop-host h)
              (delete-tree-safe! dir)))))

      (testing "replaces stale socket and lets at most 1 of 3 concurrent hosts serve"
        (let [dir (us/short-temp-dir)
              sock (str (fs/path dir "d" "h.sock"))]
          (us/create-stale-socket sock)
          (let [hs (doall (repeatedly 3 #(spawn-host cmd sock)))]
            (try
              (let [hellos (mapv #(framing/read-frame (:out %)) hs)
                    ok-count (count (filter #(= {"hello" {"protocol" 2}} %) hellos))
                    busy-count (count (filter #(= {"hello" {"refused" "socket-in-use"}} %) hellos))]
                (is (<= ok-count 1) (pr-str hellos))
                (is (= 3 (+ ok-count busy-count)) (pr-str hellos)))
              (finally
                (doseq [h hs] (stop-host h))
                (delete-tree-safe! dir))))))

      (testing "refuses symlinked socket parent directory"
        (let [dir (us/short-temp-dir)
              real-dir (str (fs/path dir "real"))
              link-dir (str (fs/path dir "link"))]
          (fs/create-dirs real-dir)
          (fs/create-sym-link link-dir real-dir)
          (let [h (spawn-host cmd (str (fs/path link-dir "h.sock")))]
            (try
              (let [hello (framing/read-frame (:out h))]
                (is (nil? hello))
                (is (not= 0 (wait-exit h))))
              (finally
                (stop-host h)
                (delete-tree-safe! dir))))))

      (testing "SIGTERM answers pending requests not-connected, removes socket, exits 0"
        (let [dir (us/short-temp-dir)
              sock (str (fs/path dir "d" "h.sock"))
              h (spawn-host cmd sock)]
          (try
            (is (= {"hello" {"protocol" 2}} (framing/read-frame (:out h))))
            (let [client (us/connect-client sock)]
              (try
                ((:send-line client) "{\"protocol\":2,\"command\":\"query\",\"depth\":\"meta\"}")
                ;; Wait until host forwards the request frame to Chrome
                (is (some? (framing/read-frame (:out h))))
                (p/shell "kill" "-TERM" (str (:pid h)))
                (let [resp (json/parse-string ((:read-line client)) false)]
                  (is (= "not-connected" (get-in resp ["error" "code"]))))
                (is (= 0 (wait-exit h)))
                (is (not (fs/exists? sock)))
                (finally
                  ((:close client)))))
            (finally
              (stop-host h)
              (delete-tree-safe! dir))))))))
