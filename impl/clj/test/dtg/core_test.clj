(ns dtg.core-test
  "Direct in-process unit tests running all canonical `spec/vectors/*.json`
  cases against `dtg.eval-core/dispatch-eval-op` on JVM Clojure and Babashka."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [dtg.eval-core :as eval-core]
            [dtg.json :as json]))

(defn- normalize [v]
  (cond
    (map? v) (into (sorted-map) (map (fn [[k val]] [k (normalize val)]) v))
    (sequential? v) (mapv normalize v)
    :else v))

(deftest canonical-vectors-direct-test
  (let [vec-dir (or (some-> (io/resource "vectors") io/file)
                    (io/file "spec" "vectors"))
        files (->> (.listFiles ^java.io.File vec-dir)
                   (filter #(str/ends-with? (.getName ^java.io.File %) ".json"))
                   (sort-by #(.getName ^java.io.File %)))]
    (is (pos? (count files)))
    (doseq [^java.io.File f files]
      (let [parsed (json/parse-json (slurp f))
            cases (get-in parsed ["value" "cases"])]
        (is (true? (get parsed "ok")))
        (doseq [c cases]
          (let [label (str (.getName f) " / " (get c "name"))
                expected (normalize (get c "expected"))
                actual (normalize (eval-core/dispatch-eval-op (get c "op") (get c "input")))]
            (is (= expected actual) label)))))))
