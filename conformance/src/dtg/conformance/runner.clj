(ns dtg.conformance.runner
  "CLI entrypoint for black-box and differential conformance suites."
  (:require [clojure.string :as str]
            [clojure.test :as t]
            [dtg.conformance.bundle-and-docs-test]
            [dtg.conformance.cli-test]
            [dtg.conformance.config :as cfg]
            [dtg.conformance.differential-test]
            [dtg.conformance.host-test]))

(defn- parse-cmd-string [s]
  (vec (remove str/blank? (str/split s #"\s+"))))

(defn- parse-args [args]
  (loop [xs args
         opts {:package-dir nil
               :repo-root "."
               :host-test-cmd nil
               :eval-tracks {}
               :suite "all"
               :trials 200}]
    (if (empty? xs)
      (update opts :eval-tracks #(if (seq %) % cfg/default-eval-tracks))
      (let [[flag val & more] xs]
        (case flag
          "--package-dir" (recur more (assoc opts :package-dir val))
          "--repo-root" (recur more (assoc opts :repo-root val))
          "--host-test-cmd" (recur more (assoc opts :host-test-cmd (parse-cmd-string val)))
          "--eval-track" (let [[track cmd-str] (str/split val #"=" 2)]
                           (recur more (assoc-in opts [:eval-tracks track] (parse-cmd-string cmd-str))))
          "--suite" (recur more (assoc opts :suite val))
          "--trials" (recur more (assoc opts :trials (Long/parseLong val)))
          (throw (ex-info (str "Unknown flag: " flag) {:flag flag})))))))

(defn- suites-for [suite-name]
  (case suite-name
    "all" ['dtg.conformance.cli-test
           'dtg.conformance.host-test
           'dtg.conformance.bundle-and-docs-test
           'dtg.conformance.differential-test]
    "process" ['dtg.conformance.cli-test
               'dtg.conformance.host-test
               'dtg.conformance.bundle-and-docs-test]
    "differential" ['dtg.conformance.differential-test]
    "cli" ['dtg.conformance.cli-test]
    "host" ['dtg.conformance.host-test]
    "bundle" ['dtg.conformance.bundle-and-docs-test]
    (throw (ex-info (str "Unknown suite: " suite-name) {:suite suite-name}))))

(defn -main [& args]
  (let [opts (parse-args args)
        namespaces (suites-for (:suite opts))]
    (binding [cfg/*config* (select-keys opts [:package-dir :repo-root :host-test-cmd :eval-tracks :trials])]
      (let [summary (apply t/run-tests namespaces)]
        (System/exit (if (zero? (+ (:fail summary) (:error summary))) 0 1))))))
