(ns dtg.conformance.framing
  "Chrome native-messaging 4-byte native-endian length-prefixed JSON framing."
  (:require [cheshire.core :as json])
  (:import [java.io EOFException InputStream OutputStream]
           [java.nio ByteBuffer ByteOrder]
           [java.nio.charset StandardCharsets]))

(defn- read-exact!
  [^InputStream in ^long n]
  (let [buf (byte-array n)]
    (loop [offset 0]
      (if (= offset n)
        buf
        (let [got (.read in buf offset (- n offset))]
          (if (neg? got)
            (if (zero? offset)
              nil
              (throw (EOFException. (str "short read: expected " n " bytes, got " offset))))
            (recur (+ offset got))))))))

(defn write-frame!
  "Encodes data as JSON and writes a 4-byte native-endian length-prefixed frame."
  [^OutputStream out data]
  (let [payload (.getBytes (json/generate-string data) StandardCharsets/UTF_8)
        header (-> (ByteBuffer/allocate 4)
                   (.order (ByteOrder/nativeOrder))
                   (.putInt (alength payload))
                   (.array))]
    (.write out header)
    (.write out payload)
    (.flush out)))

(defn read-frame
  "Reads one native-messaging frame and parses JSON with string keys, or nil on EOF."
  [^InputStream in]
  (when-let [header (read-exact! in 4)]
    (let [len (-> (ByteBuffer/wrap header)
                  (.order (ByteOrder/nativeOrder))
                  (.getInt))
          payload (read-exact! in len)]
      (when (nil? payload)
        (throw (EOFException. "unexpected EOF reading frame payload")))
      (json/parse-string (String. ^bytes payload StandardCharsets/UTF_8) false))))
