(ns dtg.host.frame
  "Pure Chrome native-messaging 4-byte length-prefixed UTF-8 JSON framing."
  (:require [dtg.json :as json]))

(def max-frame-bytes (* 64 1024 1024))
(def ^:private length-bytes 4)

(def initial-frame-state
  {"chunks" []
   "length" 0})

(defn encode-frame
  "Encodes `message` as one native-messaging frame (4-byte uint32 length + UTF-8 JSON)."
  [message order]
  (let [body (.encode (js/TextEncoder.) (json/write-json message))
        body-len (.-length body)
        frame (js/Uint8Array. (+ length-bytes body-len))
        view (js/DataView. (.-buffer frame))]
    (.setUint32 view 0 body-len (= order "LE"))
    (.set frame body length-bytes)
    frame))

(defn- join-chunks [chunks byte-count]
  (let [joined (js/Uint8Array. byte-count)
        n (count chunks)]
    (loop [idx 0
           filled 0]
      (if (or (>= idx n) (== filled byte-count))
        joined
        (let [chunk (nth chunks idx)
              part (.subarray chunk 0 (- byte-count filled))]
          (.set joined part filled)
          (recur (inc idx) (+ filled (.-length part))))))))

(defn- length-at [bytes offset order]
  (let [view (js/DataView. (.-buffer bytes) (+ (.-byteOffset bytes) offset) length-bytes)]
    (.getUint32 view 0 (= order "LE"))))

(defn decode-frames
  "Purely decodes all complete frames from `state` + `chunk` (`Uint8Array`)."
  [state chunk order]
  (let [chunk-copy (.slice chunk)
        chunks (conj (vec (get state "chunks")) chunk-copy)
        total-len (+ (get state "length") (.-length chunk-copy))]
    (if (< total-len length-bytes)
      {"state" {"chunks" chunks "length" total-len}
       "messages" []
       "error" nil}
      (let [declared (length-at (join-chunks chunks length-bytes) 0 order)]
        (if (and (<= declared max-frame-bytes)
                 (< total-len (+ length-bytes declared)))
          {"state" {"chunks" chunks "length" total-len}
           "messages" []
           "error" nil}
          (let [bytes (join-chunks chunks total-len)
                total (.-length bytes)
                decoder (js/TextDecoder.)]
            (loop [offset 0
                   messages []]
              (if (< (- total offset) length-bytes)
                (let [rest-bytes (.slice bytes offset)
                      rest-len (.-length rest-bytes)]
                  {"state" {"chunks" (if (zero? rest-len) [] [rest-bytes])
                            "length" rest-len}
                   "messages" messages
                   "error" nil})
                (let [frame-len (length-at bytes offset order)]
                  (if (> frame-len max-frame-bytes)
                    {"state" initial-frame-state
                     "messages" messages
                     "error" (str "a native message declares " frame-len
                                  " bytes, over Chrome's limit of " max-frame-bytes)}
                    (let [start (+ offset length-bytes)]
                      (if (< (- total start) frame-len)
                        (let [rest-bytes (.slice bytes offset)
                              rest-len (.-length rest-bytes)]
                          {"state" {"chunks" (if (zero? rest-len) [] [rest-bytes])
                                    "length" rest-len}
                           "messages" messages
                           "error" nil})
                        (let [msg (.decode decoder (.subarray bytes start (+ start frame-len)))]
                          (recur (+ start frame-len) (conj messages msg)))))))))))))))
