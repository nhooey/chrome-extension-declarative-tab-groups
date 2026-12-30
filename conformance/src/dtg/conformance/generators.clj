(ns dtg.conformance.generators
  "test.check generators driven by spec/protocol-schema.json."
  (:require [clojure.test.check.generators :as gen]
            [dtg.conformance.config :as cfg]))

(defn load-schema []
  (cfg/read-json-file (cfg/repo-file "spec/protocol-schema.json")))

(def gen-url
  (gen/elements ["https://example.com"
                 "https://example.org/docs"
                 "https://example.net/items?a=1"
                 "http://localhost:8080/page"]))

(def gen-title
  (gen/elements ["Docs" "Home" "Reading" "Inbox" ""]))

(defn gen-tab
  [id window-id group-id index active? colors form-states tab-statuses]
  (let [_ colors]
    (gen/let [url gen-url
              title gen-title
              pinned gen/boolean
              discarded gen/boolean
              frozen gen/boolean
              auto-discardable gen/boolean
              audible gen/boolean
              muted gen/boolean
              status (gen/elements tab-statuses)
              last-accessed (gen/one-of [(gen/return nil) (gen/choose 0 2000000)])
              form (gen/one-of [(gen/return nil) (gen/elements form-states)])]
      (cond-> {"kind" "tab"
               "id" id
               "windowId" window-id
               "groupId" group-id
               "index" index
               "url" url
               "pendingUrl" nil
               "title" title
               "active" active?
               "pinned" pinned
               "discarded" (if active? false discarded)
               "frozen" frozen
               "autoDiscardable" auto-discardable
               "audible" audible
               "muted" muted
               "status" status
               "lastAccessed" last-accessed}
        (some? form) (assoc "form" form)))))

(defn gen-browser-state
  "Generates a valid canonical BrowserState map (without byId) with string keys."
  [schema]
  (let [colors (get schema "colors")
        form-states (get schema "formStates")
        tab-statuses (get schema "tabStatuses")]
    (gen/let [num-windows (gen/choose 1 2)
              group-counts (gen/vector (gen/choose 0 2) num-windows)
              ungrouped-counts (gen/vector (gen/choose 0 2) num-windows)
              group-tab-counts (gen/vector (gen/choose 1 2) (reduce + group-counts))
              color-picks (gen/vector (gen/elements colors) (reduce + group-counts))
              title-picks (gen/vector gen-title (reduce + group-counts))
              collapsed-picks (gen/vector gen/boolean (reduce + group-counts))
              captured-at (gen/choose 100000 2000000)]
      (let [next-id (atom 1)
            g-cursor (atom 0)
            windows-gen
            (mapv
             (fn [w-idx]
               (let [wid (swap! next-id inc)
                     g-cnt (nth group-counts w-idx)
                     u-cnt (nth ungrouped-counts w-idx)
                     t-idx (atom 0)
                     total-tabs (+ (reduce + (for [gi (range g-cnt)]
                                               (nth group-tab-counts (+ @g-cursor gi))))
                                   u-cnt)
                     active-slot (if (pos? total-tabs) 0 -1)
                     group-gens
                     (vec
                      (for [_ (range g-cnt)]
                        (let [gi @g-cursor
                              _ (swap! g-cursor inc)
                              gid (swap! next-id inc)
                              tc (nth group-tab-counts gi)
                              tab-gens
                              (vec
                               (for [_ (range tc)]
                                 (let [idx @t-idx
                                       _ (swap! t-idx inc)
                                       tid (swap! next-id inc)]
                                   (gen-tab tid wid gid idx (= idx active-slot)
                                            colors form-states tab-statuses))))]
                          (gen/fmap
                           (fn [tabs]
                             {"kind" "group"
                              "id" gid
                              "windowId" wid
                              "title" (nth title-picks gi)
                              "color" (nth color-picks gi)
                              "collapsed" (nth collapsed-picks gi)
                              "tabCount" (count tabs)
                              "tabs" tabs})
                           (apply gen/tuple tab-gens)))))
                     ungrouped-gens
                     (vec
                      (for [_ (range u-cnt)]
                        (let [idx @t-idx
                              _ (swap! t-idx inc)
                              tid (swap! next-id inc)]
                          (gen-tab tid wid nil idx (= idx active-slot)
                                   colors form-states tab-statuses))))]
                 (gen/fmap
                  (fn [items]
                    (let [all-tabs (mapcat (fn [item]
                                             (if (= (get item "kind") "group")
                                               (get item "tabs")
                                               [item]))
                                           items)
                          active-tab (first (filter #(get % "active") all-tabs))]
                      {"kind" "window"
                       "id" wid
                       "focused" (zero? w-idx)
                       "activeTabId" (when active-tab (get active-tab "id"))
                       "groupCount" g-cnt
                       "tabCount" (count all-tabs)
                       "items" (vec items)}))
                  (if (empty? (concat group-gens ungrouped-gens))
                    (gen/return [])
                    (apply gen/tuple (concat group-gens ungrouped-gens))))))
             (range num-windows))]
        (gen/fmap
         (fn [wins]
           {"capturedAt" captured-at
            "extension" "0.2.0"
            "browser" {"name" "Google Chrome" "version" "131.0.0.0"}
            "lastFocusedWindowId" (get (first wins) "id")
            "windows" (vec wins)})
         (apply gen/tuple windows-gen))))))

(defn gen-json-logic-pair
  "Generates {:rule ... :data ...} using strict JsonLogic 1.x operators."
  []
  (gen/let [a (gen/choose -100 100)
            b (gen/choose -100 100)
            s (gen/elements ["alpha" "beta" "example.com" "docs"])
            flag gen/boolean
            rule-kind (gen/choose 0 5)]
    (let [data {"a" a "b" b "s" s "flag" flag}
          rule (case (int rule-kind)
                 0 {"===" [{"var" "a"} a]}
                 1 {"and" [{">=" [{"var" "a"} -50]}
                           {"!==" [{"var" "flag"} (not flag)]}]}
                 2 {"or" [{"<" [{"var" "a"} {"var" "b"}]}
                          {"in" ["ex" {"var" "s"}]}]}
                 3 {"if" [{"var" "flag"}
                          {"+" [{"var" "a"} {"var" "b"}]}
                          {"-" [{"var" "a"} {"var" "b"}]}]}
                 4 {"!" {"var" "flag"}}
                 {"<" [-200 {"var" "a"} 200]})]
      {:rule rule :data data})))

(defn gen-query-request
  "Generates a valid protocol 2 query request."
  [schema]
  (let [depths (get schema "depths")
        grp-fields (get-in schema ["fields" "group"])
        tab-fields (get-in schema ["fields" "tab"])]
    (gen/let [depth (gen/elements depths)
              use-tab-fields gen/boolean
              tab-mode (gen/elements ["include" "exclude"])
              tab-pick (gen/vector-distinct (gen/elements tab-fields) {:min-elements 1 :max-elements 4})
              use-grp-fields gen/boolean
              grp-pick (gen/vector-distinct (gen/elements grp-fields) {:min-elements 1 :max-elements 3})
              use-where gen/boolean
              pinned-val gen/boolean
              prune (gen/one-of [(gen/return nil) gen/boolean])]
      (let [fields (cond-> {}
                     use-tab-fields (assoc "tab" {tab-mode tab-pick})
                     use-grp-fields (assoc "group" {"include" grp-pick}))]
        (cond-> {"protocol" 2
                 "command" "query"
                 "depth" depth}
          (seq fields) (assoc "fields" fields)
          use-where (assoc "where" {"tab" {"===" [{"var" "tab.pinned"} pinned-val]}})
          (some? prune) (assoc "pruneEmpty" prune))))))

(defn gen-apply-request-for-state
  "Generates a valid protocol 2 apply request targeting nodes inside state."
  [state schema]
  (let [modes (get schema "applyModes")
        policies (get schema "mismatchPolicies")
        colors (get schema "colors")
        all-tabs (vec (for [w (get state "windows")
                            item (get w "items")
                            t (if (= (get item "kind") "group") (get item "tabs") [item])]
                        t))
        all-groups (vec (for [w (get state "windows")
                              item (get w "items")
                              :when (= (get item "kind") "group")]
                          item))]
    (gen/let [mode (gen/elements modes)
              on-mismatch (gen/elements policies)
              dry-run gen/boolean
              muted gen/boolean
              discard-attempt gen/boolean
              color (gen/elements colors)
              create-tab? gen/boolean
              url gen-url]
      (let [tab-change (when-let [t (first all-tabs)]
                         {"kind" "tab"
                          "id" (get t "id")
                          "to" (if discard-attempt
                                 {"discarded" true}
                                 {"muted" muted})})
            grp-change (when-let [g (first all-groups)]
                         {"kind" "group"
                          "id" (get g "id")
                          "to" {"color" color}})
            new-change (when create-tab?
                         {"kind" "tab"
                          "ref" "$new1"
                          "to" {"url" url "muted" muted}})
            changes (vec (remove nil? [tab-change grp-change new-change]))]
        {"protocol" 2
         "command" "apply"
         "mode" mode
         "onMismatch" on-mismatch
         "dryRun" dry-run
         "changes" changes}))))
