(ns dtg.console.feed
  "Pure-data Replicant Hiccup activity feed styled with Bulma v1."
  (:require [clojure.string :as str]
            [dtg.console.actions :as actions]
            [dtg.console.model :as model]))

(defn- http-url? [url]
  (and (string? url)
       (or (str/starts-with? url "http://")
           (str/starts-with? url "https://"))))

(def ^:private status-tag-class
  {"ok" "is-success"
   "dry-run" "is-info"
   "aborted" "is-warning"
   "error" "is-danger"})

(defn- render-diff-item [diff idx busy?]
  (let [url (or (get diff "url") "")
        title (or (get diff "title") "")
        label (if (not= "" title) title url)
        action (or (get diff "action") "")
        group-title (get diff "groupTitle")
        transitions (get diff "transitions")
        reason (get diff "reason")
        item-key (str (or (get diff "id") (get diff "newId") idx) "-" action)]
    [:li {:replicant/key item-key
          :class ["is-flex" "is-align-items-center" "is-flex-wrap-wrap"
                  "is-gap-1" "mb-1" "is-size-7"]}
     [:span {:class ["tag" "is-light" "is-family-monospace"]} action]
     (when (some? group-title)
       [:span {:class ["tag" "is-link" "is-light"]} group-title])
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
     (when (seq transitions)
       [:code {:class ["is-size-7"]} (str/join ", " transitions)])
     (when (some? reason)
       [:span {:class ["tag" "is-warning" "is-light"]} reason])
     (when (and (= "closed" action) (not= "" url))
       [:button (cond-> {:type "button"
                         :class ["button" "is-small" "is-light"]
                         :on {:click [[:action/reopen-tab url title]]}}
                  busy? (assoc :disabled "disabled"))
        "Reopen"])]))

(defn- render-entry-card [entry now-ms busy?]
  (let [req (get entry "request")
        meta-map (get req "meta")
        summary (get entry "summary")
        status (or (get summary "status") "ok")
        tag-cls (get status-tag-class status "is-light")
        affected (or (get summary "affectedTabs") [])
        dry-run-copy (actions/to-dry-run req)
        at (or (get entry "at") now-ms)]
    [:article {:replicant/key (get entry "id")
               :class ["card" "mb-3"]}
     [:div {:class ["card-content" "p-4"]}
      [:div {:class ["is-flex" "is-justify-content-space-between"
                     "is-align-items-flex-start" "is-flex-wrap-wrap"
                     "is-gap-2" "mb-2"]}
       [:div {:class ["is-flex" "is-align-items-center" "is-flex-wrap-wrap" "is-gap-1"]}
        [:span {:class ["tag" "is-family-monospace" tag-cls]} status]
        [:strong {:class ["is-size-6"]} (get summary "headline")]]
       [:div {:class ["tags" "mb-0"]}
        [:span {:class ["tag" "is-light" "is-family-monospace"]}
         (get entry "source")]
        (when-let [caller (get meta-map "caller")]
          [:span {:class ["tag" "is-link" "is-light" "is-family-monospace"]}
           caller])
        [:span {:class ["tag" "is-light"]
                :title (.toLocaleString (js/Date. at))}
         (model/format-relative-age at now-ms)]
        [:span {:class ["tag" "is-light" "is-family-monospace"]}
         (model/format-duration (or (get entry "durationMs") 0))]]]

      (when-let [reason (get meta-map "reason")]
        [:p {:class ["has-text-grey" "is-size-7" "mb-2"]} reason])

      (when (seq affected)
        [:ul {:class ["mb-3"]}
         (map-indexed (fn [idx diff] (render-diff-item diff idx busy?)) affected)])

      [:div {:class ["buttons" "are-small" "mb-2"]}
       [:button (cond-> {:type "button"
                         :class ["button" "is-light"]
                         :on {:click [[:action/execute-request req]]}}
                  busy? (assoc :disabled "disabled"))
        "Re-run"]
       (when (some? dry-run-copy)
         [:button (cond-> {:type "button"
                           :class ["button" "is-info" "is-light"]
                           :on {:click [[:action/execute-request dry-run-copy]]}}
                    busy? (assoc :disabled "disabled"))
          "Dry-run"])
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/load-editor req]]}}
        "Edit copy"]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/copy-json req]]}}
        "Copy JSON"]
       [:button {:type "button"
                 :class ["button" "is-light"]
                 :on {:click [[:action/copy-cli req]]}}
        "Copy CLI"]]

      [:details {:class ["is-size-7"]}
       [:summary {:class ["has-text-grey" "is-clickable"]}
        (str "Raw request & response"
             (if (true? (get entry "responseTruncated"))
               " (response preview truncated)"
               ""))]
       [:pre {:class ["mt-2" "p-2" "is-size-7"]}
        (actions/format-pretty-request req)]
       [:pre {:class ["mt-2" "p-2" "is-size-7"]}
        (actions/format-pretty-request (get entry "responsePreview"))]]]]))

(defn activity-feed
  "Renders pure-data Replicant Hiccup for the console Activity Feed."
  [{:keys [entries loading? now-ms filter-key search busy?]}]
  (let [counts (model/count-by-filter entries)
        visible (model/filter-entries entries filter-key search)]
    [:section {:class ["box"]
               :aria-label "Activity feed"}
     [:div {:class ["level" "is-mobile" "mb-3"]}
      [:div {:class ["level-left"]}
       [:h2 {:class ["title" "is-5" "mb-0"]} "Activity feed"]]
      [:div {:class ["level-right"]}
       [:span {:class ["tag" "is-light"]} (str (count entries) " stored")]]]

     [:div {:class ["field" "is-grouped" "is-grouped-multiline" "mb-3"]}
      [:div {:class ["control"]}
       [:div {:class ["buttons" "has-addons"]
              :role "tablist"
              :aria-label "History filter"}
        (map (fn [k]
               (let [selected? (= filter-key k)]
                 [:button {:replicant/key k
                           :type "button"
                           :role "tab"
                           :aria-selected (str selected?)
                           :class (cond-> ["button" "is-small"]
                                    selected? (into ["is-link" "is-selected"]))
                           :on {:click [[:action/set-filter k]]}}
                  (str (get model/feed-filter-labels k)
                       " (" (get counts k 0) ")")]))
             model/feed-filters)]]
      [:div {:class ["control" "is-expanded"]}
       [:input {:type "search"
                :class ["input" "is-small"]
                :placeholder "Search caller, reason, URL, title..."
                :value search
                :on {:input [[:action/set-search :event/target-value]]}}]]]

     (cond
       loading?
       [:div {:class ["notification" "is-light" "has-text-centered"]}
        "Loading command history..."]

       (empty? entries)
       [:div {:class ["notification" "is-light" "has-text-centered"]}
        "No commands recorded yet. Run a request from the editor or CLI to see live activity here."]

       (empty? visible)
       [:div {:class ["notification" "is-light" "has-text-centered"]}
        "No entries match the current filter and search."]

       :else
       [:div
        (map #(render-entry-card % now-ms busy?) visible)])]))
