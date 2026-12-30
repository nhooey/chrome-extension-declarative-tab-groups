(ns dtg.json
  "Thin portable JSON parsing and serialization boundary."
  #?(:bb (:require [cheshire.core :as cheshire]
                   [clojure.string :as str])
     :clj (:require [clojure.data.json :as data-json]
                    [clojure.string :as str])))

#?(:bb nil
   :clj
   (defn- read-single-json [s]
     (let [trimmed (str/trim s)]
       (when (empty? trimmed)
         (throw (ex-info "Empty JSON input" {})))
       (let [rdr (java.io.PushbackReader. (java.io.StringReader. trimmed) 64)
             val (data-json/read rdr :eof-error? true)]
         (loop []
           (let [ch (.read rdr)]
             (cond
               (== ch -1) val
               (Character/isWhitespace ch) (recur)
               :else (throw (ex-info "Trailing characters after JSON value" {})))))))))

(defn parse-json
  "Parses a JSON string into string-keyed Clojure data, returning
  {\"ok\" true \"value\" v} or {\"ok\" false \"error\" msg} without throwing."
  [s]
  (if-not (string? s)
    {"ok" false "error" "JSON input must be a string"}
    #?(:bb (try
             (let [trimmed (str/trim s)]
               (if (empty? trimmed)
                 {"ok" false "error" "Empty JSON input"}
                 (let [vals (vec (take 2 (cheshire/parsed-seq (java.io.StringReader. trimmed) false)))]
                   (if (= 1 (count vals))
                     {"ok" true "value" (first vals)}
                     {"ok" false "error" "Expected single JSON value"}))))
             (catch Exception e
               {"ok" false "error" (or (ex-message e) "Invalid JSON")}))
       :clj (try
              {"ok" true "value" (read-single-json s)}
              (catch Exception e
                {"ok" false "error" (or (ex-message e) "Invalid JSON")}))
       :cljs (try
               {"ok" true "value" (js->clj (js/JSON.parse s))}
               (catch :default e
                 {"ok" false "error" (or (ex-message e) "Invalid JSON")})))))

(defn write-json
  "Serializes Clojure data to a compact single-line JSON string matching JSON.stringify."
  [v]
  #?(:bb (cheshire/generate-string v)
     :clj (data-json/write-str v :escape-slash false :escape-unicode false)
     :cljs (js/JSON.stringify (clj->js v))))
