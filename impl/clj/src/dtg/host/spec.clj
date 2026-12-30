(ns dtg.host.spec
  "Compile-time loaders inlining `spec/` JSON registries, AppleScript templates,
  and package version as literal Clojure data across JVM Clojure, Babashka, and
  GraalVM native-image."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [dtg.json :as json]))

(set! *warn-on-reflection* true)

(defn- read-json-text [s]
  (let [res (json/parse-json s)]
    (if (get res "ok")
      (get res "value")
      (throw (ex-info (str "Invalid spec JSON: " (get res "error")) {:res res})))))

(defn- slurp-spec [rel-path]
  (let [res (or (io/resource rel-path)
                (io/file "spec" rel-path))]
    (when (nil? res)
      (throw (ex-info (str "Missing spec resource: " rel-path) {:path rel-path})))
    (slurp res)))

(defmacro inline-identity []
  (read-json-text (slurp-spec "identity.json")))

(defmacro inline-layout []
  (read-json-text (slurp-spec "layout.json")))

(defmacro inline-applescript-templates []
  {"focus" (str/replace (slurp-spec "applescript/focus.applescript") #"[\r\n]+$" "")
   "windows" (str/replace (slurp-spec "applescript/windows.applescript") #"[\r\n]+$" "")
   "guarded" (str/replace (slurp-spec "applescript/guarded.applescript") #"[\r\n]+$" "")})

(defmacro inline-package-version []
  (let [pkg-file (io/file "package.json")
        raw (if (.exists pkg-file)
              (slurp pkg-file)
              (slurp-spec "public/manifest.json"))]
    (get (read-json-text raw) "version")))
