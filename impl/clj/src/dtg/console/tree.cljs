(ns dtg.console.tree
  "Pure-data Replicant Hiccup Live Tree Inspector styled with Bulma v1."
  (:require [clojure.string :as str]
            [dtg.console.model :as model]))

(defn- http-url? [url]
  (and (string? url)
       (or (str/starts-with? url "http://")
           (str/starts-with? url "https://"))))

(defn- projected-group? [item]
  (or (= "group" (get item "kind"))
      (contains? item "tabs")
      (contains? item "collapsed")))

(defn- render-tab [tab in-group? idx now-ms]
  (let [idle-label (model/format-idle-age (get tab "lastAccessed") now-ms)
        url (or (get tab "url") "")
        title (or (get tab "title") "")
        label (if (not= "" title) title url)
        tid (get tab "id")
        active? (true? (get tab "active"))
        discarded? (true? (get tab "discarded"))]
    [:div {:replicant/key (or tid (str "tab-" idx))
           :class ["panel-block" "is-justify-content-space-between"
                   "is-flex-wrap-wrap" "is-gap-2"]}
     [:div {:class ["is-flex" "is-align-items-center" "is-flex-wrap-wrap"
                    "is-gap-1" "is-size-7"]}
      [:span {:class ["tag" "is-light" "is-family-monospace"]}
       (str "tab #" (or tid "?"))]
      (if (http-url? url)
        [:a {:class ["dtg-truncate"]
             :href url
             :target "_blank"
             :rel "noopener noreferrer"
             :title url}
         label]
        [:span {:class ["dtg-truncate"]
                :title url}
         label])
      (when active?
        [:span {:class ["tag" "is-success" "is-light"]} "active"])
      (when discarded?
        [:span {:class ["tag" "is-info" "is-light"]} "discarded"])
      (when (true? (get tab "frozen"))
        [:span {:class ["tag" "is-light"]} "frozen"])
      (when (true? (get tab "pinned"))
        [:span {:class ["tag" "is-light"]} "pinned"])
      (when (true? (get tab "audible"))
        [:span {:class ["tag" "is-warning" "is-light"]} "audible"])
      (when (true? (get tab "muted"))
        [:span {:class ["tag" "is-light"]} "muted"])
      (when (some? idle-label)
        [:span {:class ["tag" "is-light" "is-family-monospace"]} idle-label])]

     [:div {:class ["buttons" "are-small" "mb-0"]}
      (when (and (not active?) (not discarded?))
        [:button {:type "button"
                  :class ["button" "is-light"]
                  :on {:click [[:action/insert-snippet {:kind "tab"
                                                        :node tab
                                                        :action "discard"}]]}}
         "Discard"])
      (when in-group?
        [:button {:type "button"
                  :class ["button" "is-light"]
                  :on {:click [[:action/insert-snippet {:kind "tab"
                                                        :node tab
                                                        :action "ungroup"}]]}}
         "Ungroup"])
      [:button {:type "button"
                :class ["button" "is-light"]
                :on {:click [[:action/insert-snippet {:kind "tab"
                                                      :node tab
                                                      :action "close"}]]}}
       "Close"]
      [:button {:type "button"
                :class ["button" "is-light"]
                :on {:click [[:action/insert-snippet {:kind "tab"
                                                      :node tab
                                                      :action "query"}]]}}
       "Query"]]]))

(defn- render-group [group idx now-ms]
  (let [gid (get group "id")
        collapsed? (true? (get group "collapsed"))
        title (get group "title")]
    [:div {:replicant/key (or gid (str "group-" idx))
           :class ["message" "is-link" "mb-3"]}
     [:div {:class ["message-header" "is-flex-wrap-wrap" "is-gap-2" "py-2"]}
      [:div {:class ["is-flex" "is-align-items-center" "is-flex-wrap-wrap" "is-gap-1"]}
       [:span {:class ["tag" "is-family-monospace"]}
        (str "group #" (or gid "?"))]
       [:span (if (and (string? title) (not= "" title)) title "(untitled)")]
       (when-let [color (get group "color")]
         [:span {:class ["tag" "is-light"]} color])
       (when collapsed?
         [:span {:class ["tag" "is-light"]} "collapsed"])
       (when (contains? group "tabCount")
         [:span {:class ["is-size-7"]} (str "(" (get group "tabCount") " tabs)")])]
      [:div {:class ["buttons" "are-small" "mb-0"]}
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "group"
                                                       :node group
                                                       :action "toggle-collapse"}]]}}
        (if collapsed? "Expand" "Collapse")]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "group"
                                                       :node group
                                                       :action "close"}]]}}
        "Close"]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "group"
                                                       :node group
                                                       :action "query"}]]}}
        "Query"]]]
     [:div {:class ["message-body" "p-0"]}
      (map-indexed (fn [t-idx tab] (render-tab tab true t-idx now-ms))
                   (or (get group "tabs") []))]]))

(defn- render-window [win idx now-ms]
  (let [wid (get win "id")]
    [:article {:replicant/key (or wid (str "win-" idx))
               :class ["panel" "mb-4"]}
     [:div {:class ["panel-heading" "is-flex" "is-justify-content-space-between"
                    "is-align-items-center" "is-flex-wrap-wrap" "is-gap-2"]}
      [:div {:class ["is-flex" "is-align-items-center" "is-flex-wrap-wrap" "is-gap-2"]}
       [:span {:class ["is-family-monospace" "is-size-6"]}
        (str "window #" (or wid "?"))]
       (when (true? (get win "focused"))
         [:span {:class ["tag" "is-success" "is-light"]} "focused"])
       (when (contains? win "tabCount")
         [:span {:class ["tag" "is-light"]} (str (get win "tabCount") " tabs")])]
      [:div {:class ["buttons" "are-small" "mb-0"]}
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "window"
                                                       :node win
                                                       :action "open-tab"}]]}}
        "+ Tab"]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "window"
                                                       :node win
                                                       :action "close"}]]}}
        "Close"]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/insert-snippet {:kind "window"
                                                       :node win
                                                       :action "query"}]]}}
        "Query"]]]
     [:div {:class ["p-3"]}
      (map-indexed (fn [i-idx item]
                     (if (projected-group? item)
                       (render-group item i-idx now-ms)
                       (render-tab item false i-idx now-ms)))
                   (or (get win "items") []))]]))

(defn tree-inspector
  "Renders pure-data Replicant Hiccup for the Live Tree Inspector view."
  [{:keys [tree loading? error now-ms]}]
  (let [windows (or (get tree "windows") [])]
    [:main {:class ["section" "py-4"]
            :aria-label "Live browser tree"}
     [:div {:class ["container" "is-fluid"]}
      [:div {:class ["box"]}
       [:div {:class ["level" "is-mobile" "mb-3"]}
        [:div {:class ["level-left"]}
         [:div
          [:h2 {:class ["title" "is-5" "mb-1"]} "Live tree inspector"]
          [:p {:class ["has-text-grey" "is-size-7"]}
           (if (some? tree)
             (str (get-in tree ["browser" "name"]) " "
                  (get-in tree ["browser" "version"])
                  " · extension " (get tree "extension")
                  " · captured " (model/format-relative-age (get tree "capturedAt") now-ms))
             "Click any window, group, or tab action to insert a dry-run snippet into the editor.")]]]
        [:div {:class ["level-right"]}
         [:button (cond-> {:type "button"
                           :class (cond-> ["button" "is-primary" "is-small"]
                                    loading? (conj "is-loading"))
                           :on {:click [[:action/refresh-tree]]}}
                    loading? (assoc :disabled "disabled"))
          "Refresh tree"]]]

       (when (some? error)
         [:div {:class ["notification" "is-danger" "is-light"]} error])

       (cond
         (and loading? (nil? tree))
         [:div {:class ["notification" "is-light" "has-text-centered"]}
          "Querying live browser tree..."]

         (or (nil? tree) (empty? windows))
         [:div {:class ["notification" "is-light" "has-text-centered"]}
          "No normal browser windows reported."]

         :else
         [:div
          (map-indexed (fn [idx win] (render-window win idx now-ms)) windows)])]]]))
