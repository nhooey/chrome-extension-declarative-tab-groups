(ns dtg.conformance.config
  "Dynamic runtime configuration for conformance suites."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]))

(def default-eval-tracks
  {"ts" ["node" "impl/ts/scripts/eval-core.ts"]
   "clj" ["bb" "-m" "dtg.eval-core"]})

(def ^:dynamic *config*
  {:package-dir nil
   :repo-root "."
   :host-test-cmd nil
   :eval-tracks default-eval-tracks
   :trials 200})

(defn package-dir []
  (:package-dir *config*))

(defn repo-root []
  (:repo-root *config*))

(defn package-bin []
  (str (fs/path (package-dir) "bin" "declarative-tab-groups")))

(defn package-host []
  (str (fs/path (package-dir) "libexec" "declarative-tab-groups-host")))

(defn package-ext-dir []
  (str (fs/path (package-dir) "share" "declarative-tab-groups" "extension")))

(defn package-host-manifest-dir []
  (str (fs/path (package-dir) "share" "declarative-tab-groups" "native-messaging-host")))

(defn repo-file [rel]
  (str (fs/path (repo-root) rel)))

(defn read-json-file [path]
  (json/parse-string (slurp path) false))
