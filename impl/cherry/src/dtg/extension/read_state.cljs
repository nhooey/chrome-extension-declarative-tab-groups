(ns dtg.extension.read-state
  "Thin Chrome observation edge reading normal windows, groups, versions, and
  targeted unsubmitted-form states into pure `dtg.state/build-browser-state`."
  (:require [dtg.extension.narrow-tab-strip :as tab-strip]
            [dtg.state :as state]))

(def form-check-timeout-ms 5000)

(defn form-state-of
  "Checks unsubmitted-form state for one tab within `form-check-timeout-ms`.
  Discarded, frozen, or unloaded tabs return `\"unchecked\"` without injection."
  [edge tab]
  (if (or (true? (get tab "discarded"))
          (true? (get tab "frozen"))
          (= "unloaded" (get tab "status")))
    (js/Promise.resolve "unchecked")
    (try
      (tab-strip/throw-if-abandoned! edge)
      (let [check (-> (tab-strip/execute-form-check (:tab-strip edge) (get tab "id"))
                      (.then tab-strip/tab-form-state
                             (fn [_] "unchecked")))]
        (tab-strip/within (:clock edge) form-check-timeout-ms check "unchecked"))
      (catch :default err
        (js/Promise.reject err)))))

(defn last-focused-window
  "Returns the last-focused normal window's numeric ID, or `nil` when absent."
  [strip]
  (-> (tab-strip/get-last-focused-window strip)
      (.then (fn [win] (get win "id"))
             (fn [_] nil))))

(defn observe-browser
  "Observes Chrome into an immutable string-keyed `BrowserState`."
  ([edge versions-fn]
   (observe-browser edge versions-fn {}))
  ([edge versions-fn {:keys [meta-only? form-targets]}]
   (try
     (tab-strip/throw-if-abandoned! edge)
     (let [captured-at ((:now (:clock edge)))
           strip (:tab-strip edge)]
       (if (true? meta-only?)
         (.then (versions-fn)
                (fn [meta-info]
                  (state/build-browser-state
                   {"capturedAt" captured-at
                    "extension" (get meta-info "extension")
                    "browser" (get meta-info "browser")
                    "lastFocusedWindowId" nil
                    "rawWindows" []
                    "rawGroups" []})))
         (-> (js/Promise.all #js [(tab-strip/get-all-windows strip)
                                  (tab-strip/query-groups strip)
                                  (last-focused-window strip)
                                  (versions-fn)])
             (.then
              (fn [arr]
                (tab-strip/throw-if-abandoned! edge)
                (let [raw-windows (aget arr 0)
                      raw-groups (aget arr 1)
                      last-focused-id (aget arr 2)
                      meta-info (aget arr 3)
                      initial (state/build-browser-state
                               {"capturedAt" captured-at
                                "extension" (get meta-info "extension")
                                "browser" (get meta-info "browser")
                                "lastFocusedWindowId" last-focused-id
                                "rawWindows" raw-windows
                                "rawGroups" raw-groups})]
                  (if (nil? form-targets)
                    initial
                    (let [all-tabs (vec
                                    (for [win raw-windows
                                          t (or (get win "tabs") [])
                                          :when (some? (get t "id"))]
                                      t))
                          target-ids (when (not= :all form-targets)
                                       (form-targets initial))
                          tabs-to-check (if (nil? target-ids)
                                          all-tabs
                                          (filterv #(contains? target-ids (get % "id")) all-tabs))]
                      (if (empty? tabs-to-check)
                        initial
                        (-> (js/Promise.all
                             (into-array
                              (map (fn [t]
                                     (.then (form-state-of edge t)
                                            (fn [fs] [(get t "id") fs])))
                                   tabs-to-check)))
                            (.then
                             (fn [pairs-arr]
                               (let [forms (into {} (seq pairs-arr))]
                                 (state/build-browser-state
                                  {"capturedAt" captured-at
                                   "extension" (get meta-info "extension")
                                   "browser" (get meta-info "browser")
                                   "lastFocusedWindowId" last-focused-id
                                   "rawWindows" raw-windows
                                   "rawGroups" raw-groups
                                   "forms" forms}))))))))))))))
     (catch :default err
       (js/Promise.reject err)))))
