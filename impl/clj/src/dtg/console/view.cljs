(ns dtg.console.view
  "Top-level pure-data Replicant Hiccup view and initial state for the toolbar
  command console (`console.html`)."
  (:require [dtg.console.actions :as actions]
            [dtg.console.editor :as editor]
            [dtg.console.feed :as feed]
            [dtg.console.tree :as tree]
            [dtg.protocol :as proto]))

(def initial-draft
  (actions/format-pretty-request
   (:request (first actions/starter-templates))))

(defn initial-ui-state [now-ms]
  {:view :workbench
   :entries []
   :loading-history? true
   :draft initial-draft
   :filter-key "all"
   :search ""
   :busy? false
   :toast nil
   :clear-armed? false
   :now-ms now-ms
   :tree nil
   :tree-loading? false
   :tree-error nil
   :dev-harness? false})

(defn console-app
  "Renders the full pure-data Replicant Hiccup tree from immutable `ui-state`."
  [{:keys [view entries loading-history? draft filter-key search busy?
           toast clear-armed? now-ms tree tree-loading? tree-error dev-harness?]}]
  (let [validation (editor/validate-draft-text draft)
        valid? (:ok validation)
        valid-req (:request validation)
        no-entries? (empty? entries)]
    [:div
     [:nav {:class ["navbar" "has-shadow"]
            :aria-label "Console navigation"}
      [:div {:class ["navbar-brand"]}
       [:div {:class ["navbar-item"]}
        [:strong {:class ["is-family-monospace" "mr-2"]}
         "declarative-tab-groups"]
        [:span {:class ["tag" "is-light"]}
         (str "protocol " proto/protocol-version)]
        (when dev-harness?
          [:span {:class ["tag" "is-warning" "is-light" "ml-2"]}
           "localhost fake-chrome"])]]

      [:div {:class ["navbar-menu" "is-active"]}
       [:div {:class ["navbar-start"]}
        [:div {:class ["navbar-item"]}
         [:div {:class ["buttons" "has-addons"]}
          [:button {:type "button"
                    :class (cond-> ["button" "is-small"]
                             (= view :workbench) (into ["is-link" "is-selected"]))
                    :on {:click [[:action/set-view :workbench]]}}
           "Workbench & Feed"]
          [:button {:type "button"
                    :class (cond-> ["button" "is-small"]
                             (= view :tree) (into ["is-link" "is-selected"]))
                    :on {:click [[:action/set-view :tree]]}}
           "Live Tree"]]]]

       [:div {:class ["navbar-end"]}
        [:div {:class ["navbar-item"]}
         [:div {:class ["buttons" "are-small"]}
          [:button (cond-> {:type "button"
                            :class ["button" "is-light"]
                            :on {:click [[:action/export-jsonl]]}}
                     no-entries? (assoc :disabled "disabled"))
           "Export JSONL"]
          [:button (cond-> {:type "button"
                            :class ["button" (if clear-armed? "is-danger" "is-light")]
                            :on {:click [[:action/clear-history]]}}
                     (or no-entries? busy?) (assoc :disabled "disabled"))
           (if clear-armed? "Confirm clear history" "Clear history")]
          (when clear-armed?
            [:button {:type "button"
                      :class ["button" "is-light"]
                      :on {:click [[:action/cancel-clear]]}}
             "Cancel"])]]]]]

     (when (some? toast)
       [:div {:class ["container" "is-fluid" "pt-3"]}
        [:div {:class ["notification" "is-light" "py-2" "px-4"
                       (if (= :error (:kind toast)) "is-danger" "is-info")]
               :role "status"}
         [:button {:type "button"
                   :class ["delete"]
                   :aria-label "Dismiss"
                   :on {:click [[:action/dismiss-toast]]}}]
         (:text toast)]])

     (if (= view :workbench)
       [:main {:class ["section" "py-4"]}
        [:div {:class ["container" "is-fluid"]}
         [:div {:class ["columns" "is-desktop"]}
          [:div {:class ["column" "is-5-desktop"]}
           [:section {:class ["box"]
                      :aria-label "Command editor"}
            [:div {:class ["level" "is-mobile" "mb-3"]}
             [:div {:class ["level-left"]}
              [:h2 {:class ["title" "is-5" "mb-0"]} "Command editor"]]
             [:div {:class ["level-right"]}
              [:button (cond-> {:type "button"
                                :class (cond-> ["button" "is-primary" "is-small"]
                                         busy? (conj "is-loading"))
                                :on {:click [[:action/run-draft]]}}
                         (or busy? (not valid?)) (assoc :disabled "disabled"))
               "Run request"]]]

            [:div {:class ["buttons" "are-small" "mb-3"]}
             (map (fn [{:keys [id label request]}]
                    [:button {:replicant/key id
                              :type "button"
                              :class ["button" "is-light"]
                              :on {:click [[:action/set-draft
                                            (actions/format-pretty-request request)]]}}
                     label])
                  actions/starter-templates)]

            [:div {:class ["mb-3"]}
             (editor/json-editor draft)]

            [:div {:class ["notification" "is-light" "py-2" "px-3" "mb-3"
                           "is-family-monospace" "is-size-7"
                           (if valid? "is-success" "is-danger")]}
             (if valid?
               (str "Valid protocol " proto/protocol-version " "
                    (get valid-req "command") " request")
               (:message validation))]

            [:div {:class ["level" "is-mobile"]}
             [:div {:class ["level-left"]}
              [:span {:class ["has-text-grey" "is-size-7"]}
               "Press " [:kbd "Cmd"] "+" [:kbd "Enter"] " to execute."]]
             [:div {:class ["level-right"]}
              [:div {:class ["buttons" "are-small"]}
               [:button (cond-> {:type "button"
                                 :class ["button" "is-light"]
                                 :on {:click (if valid?
                                               [[:action/copy-json valid-req]]
                                               [])}}
                          (not valid?) (assoc :disabled "disabled"))
                "Copy JSON"]
               [:button (cond-> {:type "button"
                                 :class ["button" "is-light"]
                                 :on {:click (if valid?
                                               [[:action/copy-cli valid-req]]
                                               [])}}
                          (not valid?) (assoc :disabled "disabled"))
                "Copy CLI"]]]]]]

          [:div {:class ["column" "is-7-desktop"]}
           (feed/activity-feed {:entries entries
                                :loading? loading-history?
                                :now-ms now-ms
                                :filter-key filter-key
                                :search search
                                :busy? busy?})]]]]
       (tree/tree-inspector {:tree tree
                             :loading? tree-loading?
                             :error tree-error
                             :now-ms now-ms}))]))
