(ns dtg.state
  "Immutable observed browser state built purely from raw Chrome reads,
  with canonical ordering and O(1) `byId` lookup maps for JsonLogic."
  (:require [dtg.protocol :as proto]))

(def ^:private color-set (set proto/colors))
(def ^:private status-set #{"loading" "complete" "unloaded"})

(defn tab-url
  "Returns a tab's URL, or its pendingUrl while navigating."
  [tab]
  (let [u (get tab "url")]
    (if (and (string? u) (not= u ""))
      u
      (or (get tab "pendingUrl") ""))))

(defn- color-of [raw]
  (if (contains? color-set raw) raw "grey"))

(defn- status-of [raw]
  (if (contains? status-set raw) raw "complete"))

(defn- to-tab-node [raw window-id group-by-id forms]
  (let [id-res (proto/to-tab-id (get raw "id"))]
    (when (get id-res "ok")
      (let [tid (get id-res "value")
            gid (get group-by-id (get raw "groupId"))
            pending (get raw "pendingUrl")
            last-acc (get raw "lastAccessed")
            form (get forms tid)]
        (cond-> {"kind" "tab"
                 "id" tid
                 "windowId" window-id
                 "groupId" gid
                 "index" (get raw "index")
                 "url" (tab-url raw)
                 "pendingUrl" (if (and (string? pending) (not= pending "")) pending nil)
                 "title" (or (get raw "title") "")
                 "active" (boolean (get raw "active"))
                 "pinned" (boolean (get raw "pinned"))
                 "discarded" (boolean (get raw "discarded"))
                 "frozen" (true? (get raw "frozen"))
                 "autoDiscardable" (boolean (get raw "autoDiscardable"))
                 "audible" (true? (get raw "audible"))
                 "muted" (true? (get-in raw ["mutedInfo" "muted"]))
                 "status" (status-of (get raw "status"))
                 "lastAccessed" (if (proto/finite-number? last-acc) last-acc nil)}
          (some? form) (assoc "form" form))))))

(defn- build-window-items [tabs raw-groups window-id]
  (let [n (count tabs)]
    (loop [idx 0
           acc []]
      (if (>= idx n)
        acc
        (let [tab (nth tabs idx)
              gid (get tab "groupId")
              raw-group (when (some? gid) (get raw-groups gid))]
          (if (or (nil? gid) (nil? raw-group))
            (recur (inc idx) (conj acc tab))
            (let [end (loop [j (inc idx)]
                        (if (or (>= j n)
                                (not= gid (get (nth tabs j) "groupId")))
                          j
                          (recur (inc j))))
                  members (subvec tabs idx end)
                  group-node {"kind" "group"
                              "id" gid
                              "windowId" window-id
                              "title" (or (get raw-group "title") "")
                              "color" (color-of (get raw-group "color"))
                              "collapsed" (boolean (get raw-group "collapsed"))
                              "tabCount" (count members)
                              "tabs" members}]
              (recur end (conj acc group-node)))))))))

(defn index-by-id
  "Builds `byId` lookup tables purely from canonical `windows`."
  [windows]
  (let [win-map (into {}
                      (map (fn [w] [(str (get w "id")) w]))
                      windows)
        grp-map (into {}
                      (for [w windows
                            item (get w "items")
                            :when (= "group" (get item "kind"))]
                        [(str (get item "id")) item]))
        tab-map (into {}
                      (for [w windows
                            item (get w "items")
                            t (if (= "group" (get item "kind"))
                                (get item "tabs")
                                [item])]
                        [(str (get t "id")) t]))]
    {"window" win-map
     "group" grp-map
     "tab" tab-map}))

(defn hydrate-browser-state
  "Attaches `byId` index maps to a decoded BrowserState map."
  [raw]
  (assoc raw "byId" (index-by-id (get raw "windows" []))))

(defn build-browser-state
  "Pure constructor from raw Chrome observations into canonical BrowserState."
  [{:strs [capturedAt extension browser lastFocusedWindowId rawWindows rawGroups forms]}]
  (let [forms-map (or forms {})
        raw-group-map (into {} (map (fn [g] [(get g "id") g])) rawGroups)
        valid-group-map (into {}
                              (keep (fn [g]
                                      (let [res (proto/to-group-id (get g "id"))]
                                        (when (get res "ok")
                                          [(get g "id") (get res "value")]))))
                              rawGroups)
        windows (->> rawWindows
                     (keep (fn [rw]
                             (let [wres (proto/to-window-id (get rw "id"))]
                               (when (get wres "ok")
                                 (let [wid (get wres "value")
                                       tabs (->> (or (get rw "tabs") [])
                                                 (sort-by #(get % "index"))
                                                 (keep #(to-tab-node % wid valid-group-map forms-map))
                                                 vec)
                                       items (build-window-items tabs raw-group-map wid)
                                       active-tab (first (filter #(true? (get % "active")) tabs))
                                       group-count (count (filter #(= "group" (get % "kind")) items))]
                                   {"kind" "window"
                                    "id" wid
                                    "focused" (boolean (get rw "focused"))
                                    "activeTabId" (when active-tab (get active-tab "id"))
                                    "groupCount" group-count
                                    "tabCount" (count tabs)
                                    "items" items})))))
                     (sort-by #(get % "id"))
                     vec)
        last-focused (when (some? lastFocusedWindowId)
                       (let [res (proto/to-window-id lastFocusedWindowId)]
                         (when (and (get res "ok")
                                    (some #(= (get res "value") (get % "id")) windows))
                           (get res "value"))))]
    {"capturedAt" capturedAt
     "extension" extension
     "browser" browser
     "lastFocusedWindowId" last-focused
     "windows" windows
     "byId" (index-by-id windows)}))
