(ns dtg.never-focus-test
  "Unit tests verifying `.clj-kondo/hooks/dtg/never_focus.clj` passes on valid
  Clojure/ClojureScript sources and designated Chrome edge namespaces, while
  rejecting unauthorized `js/chrome` references and focusing `tab-strip` keys."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def ^:dynamic *repo-root* ".")

(defn- path [& parts]
  (.getPath ^java.io.File (apply io/file *repo-root* parts)))

(defn- run-kondo
  ([targets]
   (run-kondo targets false))
  ([targets force-negative-linters?]
   (let [base-args ["clj-kondo"
                    "--repro"
                    "--cache" "false"
                    "--config-dir" (path ".clj-kondo")]
         cfg-args (if force-negative-linters?
                    ["--config" "{:config-in-ns ^:replace {}}"]
                    [])
         args (into (into base-args cfg-args)
                    (concat ["--lint"] targets))]
     (apply sh/sh args))))

(deftest repo-kondo-clean-test
  (let [candidates ["deps.edn" "bb.edn" "conformance" "impl/shared" "impl/clj" "impl/cherry"]
        targets (->> candidates
                     (map #(path %))
                     (filter #(.exists (io/file %)))
                     vec)
        res (run-kondo targets false)]
    (is (= 0 (:exit res))
        (str "Expected 0 kondo errors/warnings across repo:\n" (:out res) "\n" (:err res)))
    (is (str/includes? (:out res) "errors: 0, warnings: 0")
        (:out res))))

(deftest positive-fixtures-pass-kondo-test
  (testing "designated Chrome edges and safe tab-strip calls pass static guards"
    (let [fixtures [(path "impl/clj/test/dtg/fixtures/edge/src/dtg/extension/background.cljs")
                    (path "impl/clj/test/dtg/fixtures/edge/src/dtg/console/main.cljs")
                    (path "impl/clj/test/dtg/fixtures/kondo/positive/valid_tab_strip.cljs")]
          res (run-kondo fixtures true)]
      (is (= 0 (:exit res))
          (str "Positive fixtures must pass kondo:\n" (:out res) "\n" (:err res))))))

(deftest negative-fixtures-fail-kondo-test
  (testing "js/chrome outside designated edges emits :dtg/chrome-global error"
    (let [res (run-kondo [(path "impl/clj/test/dtg/fixtures/kondo/negative/bad_chrome_ref.cljs")] true)]
      (is (not= 0 (:exit res)) (:out res))
      (is (str/includes? (:out res) "Direct js/chrome reference") (:out res))))

  (testing ":active on tab-strip call emits :dtg/never-focus error"
    (let [res (run-kondo [(path "impl/clj/test/dtg/fixtures/kondo/negative/bad_focus_active.cljs")] true)]
      (is (not= 0 (:exit res)) (:out res))
      (is (str/includes? (:out res) "tab-strip calls may never supply :active") (:out res))))

  (testing ":highlighted on tab-strip call emits :dtg/never-focus error"
    (let [res (run-kondo [(path "impl/clj/test/dtg/fixtures/kondo/negative/bad_focus_highlighted.cljs")] true)]
      (is (not= 0 (:exit res)) (:out res))
      (is (str/includes? (:out res) "tab-strip calls may never supply :highlighted") (:out res))))

  (testing ":focused true on tab-strip call emits :dtg/never-focus error"
    (let [res (run-kondo [(path "impl/clj/test/dtg/fixtures/kondo/negative/bad_focus_window.cljs")] true)]
      (is (not= 0 (:exit res)) (:out res))
      (is (str/includes? (:out res) "tab-strip calls may never supply truthy :focused") (:out res)))))

(defn -main [& [repo-root]]
  (binding [*repo-root* (or repo-root ".")]
    (let [summary (clojure.test/run-tests 'dtg.never-focus-test)]
      (System/exit (if (zero? (+ (:fail summary) (:error summary))) 0 1)))))
