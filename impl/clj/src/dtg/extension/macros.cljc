(ns dtg.extension.macros
  "Compile-time spec loader inlining `spec/identity.json` into ClojureScript."
  #?(:bb (:require [cheshire.core :as json]
                   [clojure.java.io :as io])
     :clj (:require [clojure.data.json :as json]
                    [clojure.java.io :as io])))

#?(:bb
   (defmacro inline-identity []
     (let [res (or (io/resource "identity.json")
                   (io/file "spec/identity.json"))]
       (json/parse-string (slurp res) false)))
   :clj
   (defmacro inline-identity []
     (let [res (or (io/resource "identity.json")
                   (io/file "spec/identity.json"))]
       (json/read-str (slurp res)))))
