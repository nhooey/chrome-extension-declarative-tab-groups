(ns dtg.extension.browser
  "Supported Chromium browser brand and version resolution from `navigator.userAgentData`."
  (:require [goog.object :as gobj]))

(def google-chrome "Google Chrome")
(def brave "Brave")

(defn- brand-entry [entry]
  (if (map? entry)
    {"brand" (str (or (get entry "brand") (:brand entry) ""))
     "version" (str (or (get entry "version") (:version entry) ""))}
    {"brand" (str (or (gobj/get entry "brand") ""))
     "version" (str (or (gobj/get entry "version") ""))}))

(defn normalize-brands
  "Normalizes a JS brand array or Clojure sequence into `[{\"brand\" ... \"version\" ...}]`."
  [brands]
  (if (nil? brands)
    []
    (mapv brand-entry (if (sequential? brands) brands (js/Array.from brands)))))

(defn supported-brand
  "Returns `\"Google Chrome\"`, `\"Brave\"`, or `nil` for any other brand list."
  [brands]
  (let [items (normalize-brands brands)]
    (cond
      (some #(= google-chrome (get % "brand")) items) google-chrome
      (some #(= brave (get % "brand")) items) brave
      :else nil)))

(defn supported-browser?
  "True when `brands` identifies Google Chrome or Brave."
  [brands]
  (some? (supported-brand brands)))

(defn browser-version
  "Returns the supported browser's version from `full-version-list` when available,
  else from `brands`, or `\"unknown\"`."
  [full-version-list brands]
  (let [all (into (normalize-brands full-version-list)
                  (normalize-brands brands))
        target (supported-brand all)]
    (if (nil? target)
      "unknown"
      (or (some (fn [entry]
                  (when (= target (get entry "brand"))
                    (not-empty (get entry "version"))))
                all)
          "unknown"))))

(defn browser-info
  "Builds protocol 2 `{\"name\" ... \"version\" ...}` metadata."
  [full-version-list brands]
  (let [all (into (normalize-brands full-version-list)
                  (normalize-brands brands))
        target (supported-brand all)]
    {"name" (or target "Unknown")
     "version" (browser-version full-version-list brands)}))
