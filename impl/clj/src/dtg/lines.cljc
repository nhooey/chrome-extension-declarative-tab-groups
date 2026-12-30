(ns dtg.lines
  "Pure byte-bounded NDJSON line splitter shared by the host router and CLI.
  Chunks are stored as immutable vectors of unsigned UTF-8 byte ints (0..255)
  so multi-byte UTF-8 sequences split across chunks decode identically across
  JVM Clojure, Babashka, GraalVM, and ClojureScript.")

(def initial-line-state
  {"chunks" []
   "length" 0
   "overflowed" false})

(def ^:private overflowed-state
  {"chunks" []
   "length" 0
   "overflowed" true})

(def ^:private newline-byte 0x0a)

(defn utf8-encode
  "Encodes a string into an immutable vector of unsigned UTF-8 byte ints (0..255)."
  [^String s]
  #?(:cljs (vec (js/Array.from (.encode (js/TextEncoder.) s)))
     :default (mapv #(bit-and (int %) 0xff)
                    (.getBytes s java.nio.charset.StandardCharsets/UTF_8))))

(defn utf8-decode
  "Decodes a vector of unsigned UTF-8 byte ints (0..255) into a UTF-8 string."
  [byte-vec]
  #?(:cljs (.decode (js/TextDecoder.) (js/Uint8Array. (clj->js byte-vec)))
     :default (let [n (count byte-vec)
                    arr (byte-array n)]
                (dotimes [i n]
                  (aset-byte arr i (unchecked-byte (nth byte-vec i))))
                (String. arr java.nio.charset.StandardCharsets/UTF_8))))

(defn- join-chunks [chunks]
  (into [] cat chunks))

(defn split-lines
  "Splits a byte-vector `chunk` into UTF-8 lines bounded by `limit` bytes per line."
  [state chunk limit]
  (if (true? (get state "overflowed"))
    {"state" state
     "lines" []
     "overflow" false}
    (let [chunk-v (vec chunk)
          n (count chunk-v)]
      (loop [chunks (vec (get state "chunks"))
             length (long (get state "length"))
             offset 0
             lines []]
        (let [nl-idx (loop [i offset]
                       (cond
                         (>= i n) -1
                         (== newline-byte (nth chunk-v i)) i
                         :else (recur (inc i))))
              part (subvec chunk-v offset (if (neg? nl-idx) n nl-idx))
              next-len (+ length (count part))]
          (cond
            (> next-len limit)
            {"state" overflowed-state
             "lines" lines
             "overflow" true}

            (neg? nl-idx)
            {"state" {"chunks" (if (empty? part) chunks (conj chunks part))
                      "length" next-len
                      "overflowed" false}
             "lines" lines
             "overflow" false}

            :else
            (let [line-bytes (join-chunks (conj chunks part))]
              (recur []
                     0
                     (inc nl-idx)
                     (conj lines (utf8-decode line-bytes))))))))))

(defn finish-lines
  "Returns any trailing non-empty line text when a stream ends without `\\n`, or nil."
  [state]
  (if (or (true? (get state "overflowed"))
          (zero? (get state "length")))
    nil
    (utf8-decode (join-chunks (get state "chunks")))))
