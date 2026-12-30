(ns dtg.host.guard
  "Pure parent-browser and extension-origin predicates guarding the native-messaging host."
  (:require ["../spec_data.mjs" :as spec-data]
            [clojure.string :as str]))

(def ^:private identity-map (js->clj (.-identity spec-data)))

(def native-host-name (get identity-map "nativeHostName"))
(def extension-id (get identity-map "extensionId"))

(def browsers ["chrome" "brave"])

(def google-chrome-executable-suffix
  "/Google Chrome.app/Contents/MacOS/Google Chrome")

(def brave-executable-suffix
  "/Brave Browser.app/Contents/MacOS/Brave Browser")

(defn browser-from-executable
  "Returns `\"chrome\"` or `\"brave\"` for a supported macOS parent executable path, else nil."
  [exec-path]
  (cond
    (not (string? exec-path)) nil
    (str/ends-with? exec-path google-chrome-executable-suffix) "chrome"
    (str/ends-with? exec-path brave-executable-suffix) "brave"
    :else nil))

(def extension-origin
  (str "chrome-extension://" extension-id "/"))

(defn extension-origin?
  "Whether the host's first argument is strictly this extension's origin."
  [argument]
  (= argument extension-origin))
