(ns dtg.extension.narrow-tab-strip
  "Narrowed non-focusing `TabStrip` capability boundary wrapping strictly the
  15 safe Chrome operations, plus `Clock`, `within`, and `Edge` helpers.
  Never focuses a window or activates/highlights a tab."
  (:require ["/dtg_form_check.js" :as form-check]
            [goog.object :as gobj]))

(defn- ->clj [v]
  (when (some? v)
    (js->clj v)))

(defn- copy-tab-ids [tab-ids]
  (if (number? tab-ids)
    tab-ids
    (into-array tab-ids)))

(defn tab-form-state
  "Folds frame execution results into `\"unsubmitted\"`, `\"clean\"`, or `\"unchecked\"`."
  [frames]
  (if (nil? frames)
    "unchecked"
    (let [js-frames (into-array
                     (map (fn [f]
                            (cond
                              (nil? f) nil
                              (map? f) (if (contains? f "result")
                                         (js-obj "result" (get f "result"))
                                         (js-obj))
                              :else f))
                          (if (sequential? frames) frames (js/Array.from frames))))]
      (form-check/tabFormState js-frames))))

(defn narrow-tab-strip
  "Wraps a raw Chrome API object in a narrowed map of 15 non-focusing functions.
  Every argument passed to Chrome is rebuilt strictly from allowed keys, forcing
  `active: false` on `tabs.create`, `focused: false` on `windows.create`, and
  `hasUnsubmittedForm` on `scripting.executeScript`."
  [^js source]
  (let [tabs (.-tabs source)
        tab-groups (.-tabGroups source)
        windows (.-windows source)
        scripting (.-scripting source)
        ext (.-extension source)]
    {:get-tab
     (fn [tab-id]
       (.then (.get tabs tab-id) ->clj))

     :create-tab
     (fn [props]
       (let [obj (js-obj "windowId" (get props "windowId")
                         "url" (get props "url")
                         "active" false)]
         (when (contains? props "index")
           (gobj/set obj "index" (get props "index")))
         (when (contains? props "pinned")
           (gobj/set obj "pinned" (get props "pinned")))
         (.then (.create tabs obj) ->clj)))

     :update-tab
     (fn [tab-id props]
       (let [obj (js-obj)]
         (when (contains? props "url")
           (gobj/set obj "url" (get props "url")))
         (when (contains? props "pinned")
           (gobj/set obj "pinned" (get props "pinned")))
         (when (contains? props "autoDiscardable")
           (gobj/set obj "autoDiscardable" (get props "autoDiscardable")))
         (when (contains? props "muted")
           (gobj/set obj "muted" (get props "muted")))
         (.then (.update tabs tab-id obj) ->clj)))

     :move-tab
     (fn [tab-id props]
       (let [obj (js-obj "index" (get props "index"))]
         (when (contains? props "windowId")
           (gobj/set obj "windowId" (get props "windowId")))
         (.move tabs tab-id obj)))

     :group-tabs
     (fn [options]
       (let [obj (if (contains? options "groupId")
                   (js-obj "tabIds" (copy-tab-ids (get options "tabIds"))
                           "groupId" (get options "groupId"))
                   (js-obj "tabIds" (copy-tab-ids (get options "tabIds"))
                           "createProperties"
                           (js-obj "windowId" (get-in options ["createProperties" "windowId"]))))]
         (.group tabs obj)))

     :ungroup-tabs
     (fn [tab-ids]
       (.ungroup tabs (into-array tab-ids)))

     :discard-tab
     (fn [tab-id]
       (.then (.discard tabs tab-id) ->clj))

     :remove-tabs
     (fn [tab-ids]
       (.remove tabs (into-array tab-ids)))

     :query-groups
     (fn []
       (.then (.query tab-groups (js-obj))
              (fn [res] (vec (or (->clj res) [])))))

     :update-group
     (fn [group-id props]
       (let [obj (js-obj)]
         (when (contains? props "title")
           (gobj/set obj "title" (get props "title")))
         (when (contains? props "color")
           (gobj/set obj "color" (get props "color")))
         (when (contains? props "collapsed")
           (gobj/set obj "collapsed" (get props "collapsed")))
         (.update tab-groups group-id obj)))

     :get-all-windows
     (fn []
       (.then (.getAll windows (js-obj "windowTypes" #js ["normal"]
                                       "populate" true))
              (fn [res] (vec (or (->clj res) [])))))

     :get-last-focused-window
     (fn []
       (.then (.getLastFocused windows (js-obj "windowTypes" #js ["normal"]))
              ->clj))

     :create-window
     (fn [data]
       (.then (.create windows (js-obj "url" (get data "url")
                                       "focused" false
                                       "type" "normal"))
              ->clj))

     :execute-form-check
     (fn [tab-id]
       (.executeScript scripting
                       (js-obj "target" (js-obj "tabId" tab-id
                                                "allFrames" true)
                               "func" form-check/hasUnsubmittedForm
                               "injectImmediately" true)))

     :allowed-file-scheme-access?
     (fn []
       (.then (.isAllowedFileSchemeAccess ext) boolean))}))

(defn get-tab [strip tab-id] ((:get-tab strip) tab-id))
(defn create-tab [strip props] ((:create-tab strip) props))
(defn update-tab [strip tab-id props] ((:update-tab strip) tab-id props))
(defn move-tab [strip tab-id props] ((:move-tab strip) tab-id props))
(defn group-tabs [strip options] ((:group-tabs strip) options))
(defn ungroup-tabs [strip tab-ids] ((:ungroup-tabs strip) tab-ids))
(defn discard-tab [strip tab-id] ((:discard-tab strip) tab-id))
(defn remove-tabs [strip tab-ids] ((:remove-tabs strip) tab-ids))
(defn query-groups [strip] ((:query-groups strip)))
(defn update-group [strip group-id props] ((:update-group strip) group-id props))
(defn get-all-windows [strip] ((:get-all-windows strip)))
(defn get-last-focused-window [strip] ((:get-last-focused-window strip)))
(defn create-window [strip data] ((:create-window strip) data))
(defn execute-form-check [strip tab-id] ((:execute-form-check strip) tab-id))
(defn allowed-file-scheme-access? [strip] ((:allowed-file-scheme-access? strip)))

(defn within
  "Resolves to `work-promise`'s value, or `fallback` once `ms` elapses on `clock`."
  [clock ms work-promise fallback]
  (let [timer (js/AbortController.)
        timeout-p (.then ((:sleep clock) ms (.-signal timer))
                         (fn [_] fallback))]
    (-> (js/Promise.race #js [work-promise timeout-p])
        (.finally (fn [] (.abort timer))))))

(defn abandoned?
  "Whether the request served by `edge` has passed its cooperative deadline."
  [edge]
  (when-let [^js sig (:signal edge)]
    (true? (.-aborted sig))))

(defn throw-if-abandoned!
  "Throws an AbortError when `edge`'s cooperative signal has aborted."
  [edge]
  (when-let [^js sig (:signal edge)]
    (.throwIfAborted sig)))

(defn message-of
  "Extracts a readable message string from any thrown or rejected value."
  [err]
  (cond
    (instance? js/Error err) (.-message err)
    (string? err) err
    :else (str err)))
