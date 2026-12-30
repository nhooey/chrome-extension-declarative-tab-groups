(ns dtg.conformance.eval-pool
  "Persistent NDJSON subprocess worker pool for cross-track eval-core harnesses."
  (:require [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.java.io :as io]))

(defn start-worker
  "Starts a persistent NDJSON worker process for track-name using cmd-vec."
  [track-name cmd-vec]
  (let [proc (p/process cmd-vec {:in :pipe :out :pipe :err :inherit})
        writer (io/writer (:in proc))
        reader (io/reader (:out proc))]
    {:track track-name
     :cmd cmd-vec
     :proc proc
     :writer writer
     :reader reader}))

(defn eval-op
  "Sends {op, input} to worker and returns decoded JSON result (string keys)."
  [worker op input]
  (let [^java.io.BufferedWriter w (:writer worker)
        ^java.io.BufferedReader r (:reader worker)]
    (.write w (json/generate-string {"op" op "input" input}))
    (.newLine w)
    (.flush w)
    (let [line (.readLine r)]
      (when (nil? line)
        (throw (ex-info (str "eval-core worker exited unexpectedly for track " (:track worker))
                        {:track (:track worker) :op op})))
      (let [resp (json/parse-string line false)]
        (if (get resp "ok")
          (get resp "result")
          (throw (ex-info (str "eval-core error on " (:track worker) " op " op ": " (get resp "error"))
                          {:track (:track worker) :op op :response resp})))))))

(defn stop-worker
  "Closes stdin and terminates worker cleanly."
  [worker]
  (try (.close ^java.io.Closeable (:writer worker)) (catch Exception _ nil))
  (try (.close ^java.io.Closeable (:reader worker)) (catch Exception _ nil))
  (try (p/destroy (:proc worker)) (catch Exception _ nil)))

(defn normalize-for-parity
  "Normalizes decoded JSON values for cross-track deep equality."
  [v]
  (cond
    (map? v) (into (sorted-map) (map (fn [[k val]] [k (normalize-for-parity val)]) v))
    (sequential? v) (mapv normalize-for-parity v)
    :else v))
