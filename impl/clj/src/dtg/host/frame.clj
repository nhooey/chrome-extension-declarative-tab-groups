(ns dtg.host.frame
  "Chrome native-messaging framing over standard input and output: each message
  is a 4-byte unsigned length in machine byte order followed by UTF-8 JSON."
  (:require [dtg.json :as json])
  (:import [java.nio ByteBuffer ByteOrder]
           [java.nio.charset StandardCharsets]
           [java.util Arrays]))

(set! *warn-on-reflection* true)

(def ^:const max-frame-bytes (* 64 1024 1024))
(def ^:private ^:const length-bytes 4)

(defn native-byte-order
  "Returns \"LE\" or \"BE\" for the current machine's native endianness."
  []
  (if (= ByteOrder/LITTLE_ENDIAN (ByteOrder/nativeOrder))
    "LE"
    "BE"))

(defn- resolve-byte-order ^ByteOrder [order]
  (cond
    (instance? ByteOrder order) order
    (or (= order "LE") (= order :le)) ByteOrder/LITTLE_ENDIAN
    (or (= order "BE") (= order :be)) ByteOrder/BIG_ENDIAN
    :else (throw (ex-info (str "Unsupported byte order: " (pr-str order)) {:order order}))))

(defn encode-frame
  "Encodes `message` as one 4-byte length-prefixed UTF-8 JSON frame."
  ^bytes [message order]
  (let [json-str ^String (json/write-json message)
        body (.getBytes json-str StandardCharsets/UTF_8)
        body-len (alength body)
        buf (-> (ByteBuffer/allocate (+ length-bytes body-len))
                (.order (resolve-byte-order order)))]
    (.putInt buf body-len)
    (.put buf body)
    (.array buf)))

(def initial-frame-state
  {:chunks []
   :length 0})

(defn- join-chunks ^bytes [chunks ^long count-bytes]
  (let [joined (byte-array count-bytes)]
    (loop [xs chunks
           filled 0]
      (if (or (== filled count-bytes) (empty? xs))
        joined
        (let [^bytes c (first xs)
              take-n (min (alength c) (- count-bytes filled))]
          (System/arraycopy c 0 joined filled take-n)
          (recur (rest xs) (+ filled take-n)))))))

(defn- uint32-at ^long [^bytes bs ^long offset ^ByteOrder bo]
  (let [buf (-> (ByteBuffer/wrap bs (int offset) length-bytes)
                (.order bo))]
    (bit-and (long (.getInt buf)) 0xffffffff)))

(defn decode-frames
  "Pure chunked native-messaging frame decoder. Checks the 4-byte header against
  `max-frame-bytes` before allocating for the body, without mutating inputs."
  [state ^bytes chunk order]
  (let [bo (resolve-byte-order order)
        chunk-copy (Arrays/copyOf chunk (alength chunk))
        chunks (conj (vec (:chunks state)) chunk-copy)
        total-len (+ (long (:length state)) (long (alength chunk-copy)))]
    (if (< total-len length-bytes)
      {:state {:chunks chunks :length total-len}
       :messages []
       :error nil}
      (let [declared (uint32-at (join-chunks chunks length-bytes) 0 bo)]
        (if (and (<= declared max-frame-bytes)
                 (< total-len (+ length-bytes declared)))
          {:state {:chunks chunks :length total-len}
           :messages []
           :error nil}
          (let [^bytes all-bytes (join-chunks chunks total-len)
                all-len (alength all-bytes)]
            (loop [offset 0
                   messages []]
              (if (< (- all-len offset) length-bytes)
                (let [rem-len (- all-len offset)]
                  {:state {:chunks (if (zero? rem-len)
                                     []
                                     [(Arrays/copyOfRange all-bytes (int offset) (int all-len))])
                           :length rem-len}
                   :messages messages
                   :error nil})
                (let [frame-len (uint32-at all-bytes offset bo)]
                  (if (> frame-len max-frame-bytes)
                    {:state initial-frame-state
                     :messages messages
                     :error (str "a native message declares " frame-len
                                 " bytes, over Chrome's limit of " max-frame-bytes)}
                    (let [start (+ offset length-bytes)]
                      (if (< (- all-len start) frame-len)
                        (let [rem-len (- all-len offset)]
                          {:state {:chunks [(Arrays/copyOfRange all-bytes (int offset) (int all-len))]
                                   :length rem-len}
                           :messages messages
                           :error nil})
                        (let [msg (String. all-bytes (int start) (int frame-len) StandardCharsets/UTF_8)]
                          (recur (+ start frame-len)
                                 (conj messages msg)))))))))))))))
