(ns dtg.spec-macros
  "Compile-time loader inlining spec/protocol-schema.json as literal Clojure data
  across JVM Clojure, Babashka, GraalVM native-image, and ClojureScript."
  #?(:bb (:require [cheshire.core :as json]
                   [clojure.java.io :as io])
     :clj (:require [clojure.data.json :as json]
                    [clojure.java.io :as io])))

#?(:bb
   (defmacro inline-protocol-schema []
     (let [res (or (io/resource "protocol-schema.json")
                   (io/file "spec/protocol-schema.json"))]
       (json/parse-string (slurp res) false)))
   :clj
   (defmacro inline-protocol-schema []
     (let [res (or (io/resource "protocol-schema.json")
                   (io/file "spec/protocol-schema.json"))]
       (json/read-str (slurp res)))))
