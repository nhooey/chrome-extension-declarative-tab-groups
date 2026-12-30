(ns dtg.extension.identity
  "Native-messaging host name and fixed Chrome extension ID from `spec/identity.json`."
  (:require [clojure.string :as str])
  (:require-macros [dtg.extension.macros :refer [inline-identity]]))

(def identity-spec (inline-identity))

(def native-host-name (get identity-spec "nativeHostName"))
(def extension-id (get identity-spec "extensionId"))

(defn- id-digit [nibble]
  (js/String.fromCharCode (+ 0x61 nibble)))

(defn extension-id-from-digest
  "Derives Chrome's 32-character `a`-`p` extension ID from the first 16 bytes
  of a SHA-256 `Uint8Array` digest."
  [digest]
  (let [bytes (js/Array.from (.subarray digest 0 16))]
    (str/join
     ""
     (map (fn [b]
            (str (id-digit (bit-shift-right b 4))
                 (id-digit (bit-and b 0x0f))))
          bytes))))

(defn extension-id-from-key
  "Derives the Chrome extension ID asynchronously from a base64 DER public key."
  [b64-key]
  (let [raw (js/atob b64-key)
        der (js/Uint8Array.from raw (fn [ch] (.charCodeAt ch 0)))]
    (-> (js/crypto.subtle.digest "SHA-256" der)
        (.then (fn [buf]
                 (extension-id-from-digest (js/Uint8Array. buf)))))))
