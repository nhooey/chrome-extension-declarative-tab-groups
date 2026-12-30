(ns dtg.conformance.differential-test
  "Cross-track spec/vectors parity and org.clojure/test.check generative differential suite."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.eval-pool :as pool]
            [dtg.conformance.generators :as gens]))

(defn- start-all-workers []
  (mapv (fn [[track cmd]]
          (pool/start-worker track cmd))
        (:eval-tracks cfg/*config*)))

(defn- stop-all-workers [workers]
  (doseq [w workers]
    (pool/stop-worker w)))

(defn- trial-count []
  (if-let [env (System/getenv "DTG_TEST_TRIALS")]
    (Long/parseLong env)
    (or (:trials cfg/*config*) 200)))

(defn- discard-last? [compiled]
  (if (not= "execute" (get compiled "kind"))
    true
    (let [kinds (mapv #(get % "kind") (get compiled "steps"))
          first-discard (.indexOf kinds "discard-tab")]
      (if (neg? first-discard)
        true
        (every? #(= "discard-tab" %) (subvec kinds first-discard))))))

(defn- all-equal? [results]
  (let [norm (mapv pool/normalize-for-parity results)]
    (every? #(= (first norm) %) (rest norm))))

(deftest spec-vectors-parity-test
  (let [workers (start-all-workers)
        vec-dir (cfg/repo-file "spec/vectors")
        files (sort (filter #(str/ends-with? (str %) ".json")
                            (fs/list-dir vec-dir)))]
    (try
      (is (pos? (count workers)))
      (is (pos? (count files)))
      (doseq [f files]
        (let [cases (get (json/parse-string (slurp (str f)) false) "cases")]
          (doseq [c cases]
            (let [cname (str (fs/file-name f) " / " (get c "name"))
                  op (get c "op")
                  input (get c "input")
                  expected (pool/normalize-for-parity (get c "expected"))
                  results (mapv (fn [w]
                                  [(:track w) (pool/normalize-for-parity (pool/eval-op w op input))])
                                workers)]
              (doseq [[track actual] results]
                (is (= expected actual)
                    (str cname " failed on track " track)))))))
      (finally
        (stop-all-workers workers)))))

(deftest generative-differential-test
  (let [workers (start-all-workers)
        schema (gens/load-schema)
        trials (trial-count)]
    (try
      (testing "JsonLogic parse and eval parity across tracks"
        (let [res (tc/quick-check
                   trials
                   (prop/for-all [{:keys [rule data]} (gens/gen-json-logic-pair)]
                                 (let [parsed (mapv #(pool/eval-op % "parse-rule" rule) workers)
                                       evaluated (mapv #(pool/eval-op % "eval-rule" {"rule" rule "data" data}) workers)]
                                   (and (every? #(= true (get % "ok")) parsed)
                                        (all-equal? evaluated)))))]
          (is (:pass? res) (pr-str res))))

      (testing "query validation, depth invariants, and parity across tracks"
        (let [res (tc/quick-check
                   trials
                   (prop/for-all [state (gens/gen-browser-state schema)
                                  req (gens/gen-query-request schema)]
                                 (let [vreqs (mapv #(pool/eval-op % "validate-request" req) workers)
                                       outs (mapv #(pool/eval-op % "evaluate-query" {"state" state "request" req}) workers)
                                       vresps (mapv #(pool/eval-op % "validate-response" (first outs)) workers)
                                       depth (get req "depth")]
                                   (and (every? #(= true (get % "ok")) vreqs)
                                        (every? #(= true (get % "ok")) vresps)
                                        (all-equal? outs)
                                        (if (= depth "meta")
                                          (not (contains? (first outs) "windows"))
                                          true)
                                        (if (= depth "windows")
                                          (every? #(not (contains? % "items")) (get (first outs) "windows"))
                                          true)))))]
          (is (:pass? res) (pr-str res))))

      (testing "compile-apply discard-last invariant, response validity, and parity across tracks"
        (let [res (tc/quick-check
                   trials
                   (prop/for-all [[state req]
                                  (gen/bind
                                   (gens/gen-browser-state schema)
                                   (fn [st]
                                     (gen/fmap
                                      (fn [rq] [st rq])
                                      (gens/gen-apply-request-for-state st schema))))]
                                 (let [vreqs (mapv #(pool/eval-op % "validate-request" req) workers)
                                       outs (mapv #(pool/eval-op % "compile-apply"
                                                                 {"state" state
                                                                  "request" req
                                                                  "fileAccessAllowed" false})
                                                  workers)
                                       first-out (first outs)]
                                   (and (every? #(= true (get % "ok")) vreqs)
                                        (all-equal? outs)
                                        (discard-last? first-out)
                                        (if (= "dry-run" (get first-out "kind"))
                                          (every? #(= true (get (pool/eval-op % "validate-response" (get first-out "response")) "ok"))
                                                  workers)
                                          true)))))]
          (is (:pass? res) (pr-str res))))

      (testing "deliberate 1-character divergence shrinks and fails quick-check"
        (let [w (first workers)
              mutated (fn [state req]
                        (let [r (pool/eval-op w "compile-apply" {"state" state "request" req "fileAccessAllowed" false})]
                          (if (= "dry-run" (get r "kind"))
                            (update-in r ["response" "skipped"]
                                       (fn [xs]
                                         (mapv (fn [x]
                                                 (if (= "active" (get x "reason"))
                                                   (assoc x "reason" "active!")
                                                   x))
                                               xs)))
                            r)))
              res (tc/quick-check
                   50
                   (prop/for-all [state (gens/gen-browser-state schema)]
                                 (let [first-win (first (get state "windows"))
                                       active-id (get first-win "activeTabId")
                                       req {"protocol" 2
                                            "command" "apply"
                                            "dryRun" true
                                            "onMismatch" "skip"
                                            "changes" (if active-id
                                                        [{"kind" "tab"
                                                          "id" active-id
                                                          "to" {"discarded" true}}]
                                                        [])}
                                       good (pool/eval-op w "compile-apply"
                                                          {"state" state
                                                           "request" req
                                                           "fileAccessAllowed" false})
                                       bad (mutated state req)]
                                   (= (pool/normalize-for-parity good)
                                      (pool/normalize-for-parity bad)))))]
          (is (false? (:pass? res)) "expected divergence check to detect mutated reason")
          (is (some? (get-in res [:shrunk :smallest])))))
      (finally
        (stop-all-workers workers)))))
