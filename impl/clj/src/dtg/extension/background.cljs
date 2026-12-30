(ns dtg.extension.background
  "Manifest V3 service worker entry point: the sole extension namespace reading
  `js/chrome`, passing Chrome to `start-service-worker` strictly through
  `narrow-tab-strip`."
  (:require [dtg.extension.browser :as browser]
            [dtg.extension.narrow-tab-strip :as tab-strip]
            [dtg.extension.service-worker :as sw]
            [goog.object :as gobj]))

(defn- open-console-tab!
  "Opens `console.html` on explicit human toolbar icon click, reusing and
  focusing an existing console tab when already open."
  []
  (let [url (.getURL (.-runtime js/chrome) "console.html")
        tabs-api (.-tabs js/chrome)
        wins-api (.-windows js/chrome)
        query-fn (gobj/get tabs-api "query")
        win-update-fn (gobj/get wins-api "update")]
    (if (fn? query-fn)
      (-> (.call query-fn tabs-api (js-obj "url" url))
          (.then
           (fn [existing]
             (let [first-tab (when (and (some? existing) (pos? (.-length existing)))
                               (aget existing 0))
                   tab-id (when (some? first-tab) (gobj/get first-tab "id"))
                   win-id (when (some? first-tab) (gobj/get first-tab "windowId"))]
               (if (some? tab-id)
                 (-> (.update tabs-api tab-id (js-obj "active" true))
                     (.then (fn [_]
                              (when (and (some? win-id) (fn? win-update-fn))
                                (.call win-update-fn wins-api win-id (js-obj "focused" true))))))
                 (.create tabs-api (js-obj "url" url "active" true)))))))
      (.create tabs-api (js-obj "url" url "active" true)))))

(defn- wrap-native-port [^js raw-port]
  {:post-message (fn [envelope] (.postMessage raw-port (clj->js envelope)))
   :disconnect (fn [] (.disconnect raw-port))
   :on-message (fn [cb] (.addListener (.-onMessage raw-port)
                                      (fn [msg] (cb (js->clj msg)))))
   :on-disconnect (fn [cb] (.addListener (.-onDisconnect raw-port) cb))})

(defn init! []
  (when (and (exists? js/chrome) (some? (.-runtime js/chrome)))
    (let [ua-data (when (exists? js/navigator)
                    (.-userAgentData js/navigator))
          brands (when (some? ua-data)
                   (.-brands ua-data))]
      (sw/start-service-worker
       {:brands brands
        :connect-native (fn [app-name]
                          (wrap-native-port (.connectNative (.-runtime js/chrome) app-name)))
        :last-error (fn []
                      (when-let [err (.-lastError (.-runtime js/chrome))]
                        (or (.-message err) nil)))
        :on-startup (fn [cb]
                      (.addListener (.-onStartup (.-runtime js/chrome)) (fn [] (cb))))
        :on-installed (fn [cb]
                        (.addListener (.-onInstalled (.-runtime js/chrome)) (fn [_] (cb))))
        :alarms {:create (fn [alarm-name info]
                           (.create (.-alarms js/chrome) alarm-name (clj->js info)))
                 :clear (fn [alarm-name]
                          (.clear (.-alarms js/chrome) alarm-name))
                 :on-alarm (fn [cb]
                             (.addListener (.-onAlarm (.-alarms js/chrome))
                                           (fn [^js alarm]
                                             (cb (.-name alarm)))))}
        :history {:get (fn [k]
                         (.then (.get (.. js/chrome -storage -local) k)
                                (fn [v] (or (js->clj v) {}))))
                  :set (fn [items]
                         (.set (.. js/chrome -storage -local) (clj->js items)))}
        :on-console-message
        (fn [handler]
          (.addListener (.-onMessage (.-runtime js/chrome))
                        (fn [message ^js sender send-response]
                          (if (not= (gobj/get sender "id") (.-id (.-runtime js/chrome)))
                            false
                            (do
                              (.then (handler (js->clj message))
                                     (fn [reply]
                                       (send-response (clj->js reply))))
                              true)))))
        :on-action-clicked
        (fn [cb]
          (when-let [action (.-action js/chrome)]
            (.addListener (.-onClicked action) (fn [_] (cb)))))
        :open-console open-console-tab!
        :log (fn [msg] (js/console.info (str "declarative-tab-groups: " msg)))
        :services
        {:tab-strip (tab-strip/narrow-tab-strip js/chrome)
         :clock {:now (fn [] (js/Date.now))
                 :sleep (fn [ms & [signal]]
                          (js/Promise.
                           (fn [resolve _reject]
                             (let [timer (js/setTimeout resolve ms)]
                               (when (some? signal)
                                 (.addEventListener
                                  ^js signal
                                  "abort"
                                  (fn [] (js/clearTimeout timer))
                                  (js-obj "once" true)))))))}
         :versions
         (fn []
           (let [ext-ver (.-version (.getManifest (.-runtime js/chrome)))
                 raw-brands (or brands #js [])]
             (if (some? ua-data)
               (-> (.getHighEntropyValues ua-data #js ["fullVersionList"])
                   (.then (fn [^js hi]
                            {"extension" ext-ver
                             "browser" (browser/browser-info
                                        (when (some? hi) (.-fullVersionList hi))
                                        raw-brands)})
                          (fn [_]
                            {"extension" ext-ver
                             "browser" (browser/browser-info nil raw-brands)})))
               (js/Promise.resolve
                {"extension" ext-ver
                 "browser" (browser/browser-info nil raw-brands)}))))}}))))
